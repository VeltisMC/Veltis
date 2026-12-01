package org.veltismc.security.resourceguard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.veltismc.security.resourceguard.archive.ArchiveInspector;
import org.veltismc.security.resourceguard.detection.ThreatDatabase;
import org.veltismc.security.resourceguard.detection.ThreatDetector;
import org.veltismc.security.resourceguard.inspection.InspectionContext;
import org.veltismc.security.resourceguard.inspection.ResourcePackInspector;
import org.veltismc.security.resourceguard.intake.BytesIntake;
import org.veltismc.security.resourceguard.intake.ResourcePackIntake;
import org.veltismc.security.resourceguard.intake.ResourcePackSource;
import org.veltismc.security.resourceguard.intake.StagedContent;
import org.veltismc.security.resourceguard.intake.UrlDownloadIntake;
import org.veltismc.security.resourceguard.model.RiskClassification;
import org.veltismc.security.resourceguard.model.ScanDecision;
import org.veltismc.security.resourceguard.policy.PolicyEngine;
import org.veltismc.security.resourceguard.policy.RiskEngine;
import org.veltismc.security.resourceguard.quarantine.QuarantineEntry;
import org.veltismc.security.resourceguard.quarantine.QuarantineManager;
import org.veltismc.security.resourceguard.registry.ApprovedResourcePack;
import org.veltismc.security.resourceguard.registry.ScanCache;
import org.veltismc.security.resourceguard.registry.VRGPackHttpServer;
import org.veltismc.security.resourceguard.reporting.ReportWriter;
import org.veltismc.security.resourceguard.reporting.ScanReport;
import org.veltismc.security.resourceguard.reporting.SecurityAuditLogger;

/**
 * Orchestrates every VRG intake and is the single authority for the distribution
 * decision. All parsing happens on a bounded worker pool; callers never block.
 */
public final class VRGManager {

    private static final Logger LOG = LogManager.getLogger(VRGManager.class);
    private static final Pattern SHA256 = Pattern.compile("[a-f0-9]{64}");
    private static final Pattern SHA1 = Pattern.compile("[a-f0-9]{40}");
    private static final int MAX_RULE_CHANGE_RETRIES = 3;

    private final VRGConfig config;
    private final Path stagingRoot;
    private final Path rulesDir;
    private final SecurityAuditLogger audit;
    private final ReportWriter reports;
    private final ScanCache cache;
    private final QuarantineManager quarantine;
    private final ThreadPoolExecutor workers;
    private final ScheduledExecutorService watchdog;

    private final Map<String, CompletableFuture<ScanReport>> inFlight = new ConcurrentHashMap<>();
    private final Map<String, AtomicReference<InspectionContext>> contextsBySha = new ConcurrentHashMap<>();
    private final Map<String, StagedContent> stagedBySha = new ConcurrentHashMap<>();
    private final Map<String, ApprovedResourcePack> approvedBySha = new ConcurrentHashMap<>();
    private final Map<String, Set<UUID>> idsBySha = new ConcurrentHashMap<>();
    private final Map<String, Set<UUID>> idsByUrl = new ConcurrentHashMap<>();
    private final Map<String, String> expectedSha1ByUrl = new ConcurrentHashMap<>();
    private final Map<String, String> urlToSha = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> urlsBySha = new ConcurrentHashMap<>();
    private final Map<String, List<DistributionRequest>> pendingByUrl = new ConcurrentHashMap<>();

    private volatile ThreatDatabase database = ThreatDatabase.builtin();
    private volatile VRGPackHttpServer distributionServer;
    private volatile boolean initialized;
    private volatile boolean shuttingDown;

    public VRGManager(VRGConfig config) {
        this.config = config;
        this.stagingRoot = config.serverDirectory().resolve(VRGConstants.STAGED_DIR);
        this.rulesDir = config.serverDirectory().resolve(VRGConstants.RULES_DIR);
        this.audit = new SecurityAuditLogger(config.serverDirectory().resolve(VRGConstants.AUDIT_LOG));
        this.reports = new ReportWriter(config.serverDirectory().resolve(VRGConstants.REPORTS_DIR));
        this.cache = new ScanCache(config, reports);
        this.quarantine = new QuarantineManager(config, audit);
        this.workers = new ThreadPoolExecutor(
                config.workerThreads(), config.workerThreads(), 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(config.queueCapacity()), runnable -> {
            Thread thread = new Thread(runnable, "vrg-scanner");
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
        this.watchdog = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "vrg-timeout");
            thread.setDaemon(true);
            return thread;
        });
    }

    public VRGConfig config() {
        return config;
    }

    public void initialize() {
        if (initialized) return;
        try {
            Files.createDirectories(stagingRoot);
            Files.createDirectories(reports.directory());
            Files.createDirectories(rulesDir);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create VRG storage directories", e);
        }
        try {
            ThreatDatabase loaded = ThreatDatabase.load(rulesDir, database);
            database = loaded;
        } catch (Exception e) {
            LOG.warn("VRG kept the built-in rule database: {}", e.getMessage());
        }
        cache.threatVersion(database.version());
        cache.load();
        startDistributionServer();
        restoreManualApprovals();
        quarantine.applyRetention();
        initialized = true;
        audit.log("START", "scannerVersion", VRGConstants.SCANNER_VERSION,
                "rulesVersion", database.version(), "enabled", String.valueOf(config.enabled()));
        LOG.info("[VRG] initialized: scanner {}, rules {}, workers {}",
                VRGConstants.SCANNER_VERSION, database.version(), config.workerThreads());
    }

    /** Registers the pack configured in server.properties as an intake source. */
    public CompletableFuture<ScanReport> registerConfiguredPack(String url) {
        return registerConfiguredPack(url, null, null);
    }

    /** Configured packs carry a packet id and hash from server.properties; both are bound to the verdict. */
    public CompletableFuture<ScanReport> registerConfiguredPack(String url, UUID id, String hash) {
        if (url == null || url.isBlank()) return CompletableFuture.completedFuture(null);
        try {
            associate(url, id, hash);
        } catch (IllegalArgumentException e) {
            return CompletableFuture.failedFuture(e);
        }
        return registerUrl(url, ResourcePackSource.CONFIG_PROPERTY, url);
    }

    public CompletableFuture<ScanReport> registerUrl(String url, ResourcePackSource source,
                                                      String sourceId) {
        UrlDownloadIntake download = new UrlDownloadIntake(url, source, sourceId);
        ResourcePackIntake tracked = (cfg, root) -> {
            StagedContent staged = download.stage(cfg, root);
            String expected = expectedSha1ByUrl.get(url);
            if (expected != null && !expected.equalsIgnoreCase(staged.sha1())) {
                throw new IOException("configured resource-pack hash does not match the staged bytes");
            }
            urlsBySha.computeIfAbsent(staged.sha256(), key -> ConcurrentHashMap.newKeySet()).add(url);
            urlToSha.put(url, staged.sha256());
            Set<UUID> ids = idsByUrl.remove(url);
            if (ids != null && !ids.isEmpty()) {
                idsBySha.computeIfAbsent(staged.sha256(), key -> ConcurrentHashMap.newKeySet())
                        .addAll(ids);
            }
            return staged;
        };
        return submit(tracked, url, scanGateFor(source), source.name());
    }

    public CompletableFuture<ScanReport> registerLocal(Path file, ResourcePackSource source,
                                                        String sourceId) {
        return submit(new org.veltismc.security.resourceguard.intake.LocalFileIntake(
                        file, source, sourceId),
                sourceId == null ? file.toString() : sourceId,
                config.scanOnIntake(), "intake");
    }

    public CompletableFuture<ScanReport> registerBytes(byte[] bytes, ResourcePackSource source,
                                                        String sourceId) {
        return submit(new BytesIntake(bytes, source, sourceId), sourceId,
                config.scanOnIntake(), "intake");
    }

    private boolean scanGateFor(ResourcePackSource source) {
        return switch (source) {
            case CONFIG_PROPERTY -> config.scanOnRegistration();
            case DISTRIBUTION -> config.scanOnDistribution();
            case URL_DOWNLOAD -> config.scanOnDownload();
            default -> config.scanOnIntake();
        };
    }

    private CompletableFuture<ScanReport> submit(ResourcePackIntake intake, String sourceKey,
                                                 boolean scanEnabled, String gate) {
        if (shuttingDown || !config.enabled()) {
            return CompletableFuture.failedFuture(new IllegalStateException("VRG is not accepting intake"));
        }
        if (!scanEnabled) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "VRG scanning is disabled for " + gate + "; intake was refused"));
        }
        CompletableFuture<StagedContent> staged;
        try {
            staged = CompletableFuture.supplyAsync(() -> {
                try {
                    if (shuttingDown || !config.enabled()) {
                        throw new IOException("VRG is no longer accepting content");
                    }
                    StagedContent content = intake.stage(config, stagingRoot);
                    stagedBySha.put(content.sha256(), content);
                    audit.log("INTAKE", "sha256", content.sha256(),
                            "source", content.identity().source().name(), "sourceId", safe(sourceKey));
                    return content;
                } catch (IOException e) {
                    audit.log("INTAKE_FAILED", "source", stagedSource(intake),
                            "reason", safe(e.getMessage()));
                    throw new IllegalStateException("VRG intake failed: " + e.getMessage(), e);
                }
            }, workers);
        } catch (RejectedExecutionException e) {
            audit.log("QUEUE_FULL", "source", stagedSource(intake));
            return CompletableFuture.failedFuture(
                    new IllegalStateException("VRG scan queue is full; intake rejected", e));
        }
        return staged.thenCompose(this::scan);
    }

    /** Returns a cached decision or submits one bounded scan, coalescing duplicate requests. */
    public CompletableFuture<ScanReport> scan(StagedContent staged) {
        String sha = staged.sha256();
        if (!isValidSha256(sha)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("invalid content hash"));
        }
        try {
            if (!StagedContent.matchesSha256(staged.path(), sha)) {
                return CompletableFuture.failedFuture(new IOException("staged content hash changed"));
            }
        } catch (IOException e) {
            return CompletableFuture.failedFuture(e);
        }
        ScanReport cached = cache.get(sha);
        if (cached != null && distributableOrDenied(cached, sha)) {
            applyDecision(staged, cached, true);
            return CompletableFuture.completedFuture(cached);
        }
        CompletableFuture<ScanReport> existing = inFlight.get(sha);
        if (existing != null) return existing;
        CompletableFuture<ScanReport> future = new CompletableFuture<>();
        CompletableFuture<ScanReport> raced = inFlight.putIfAbsent(sha, future);
        if (raced != null) return raced;

        AtomicBoolean timedOut = new AtomicBoolean();
        AtomicReference<java.util.concurrent.Future<?>> task = new AtomicReference<>();
        AtomicReference<InspectionContext> contextRef = new AtomicReference<>();
        contextsBySha.put(sha, contextRef);
        ScheduledFutureHolder holder = new ScheduledFutureHolder();
        try {
            task.set(workers.submit(() -> {
                try {
                    if (future.isDone() || shuttingDown || !config.enabled()) return;
                    ScanReport report = null;
                    ThreatDatabase used = database;
                    for (int attempt = 0; attempt < MAX_RULE_CHANGE_RETRIES; attempt++) {
                        InspectionContext context = new InspectionContext(config);
                        contextRef.set(context);
                        report = runScan(staged, context, used, timedOut);
                        if (database == used || timedOut.get() || future.isDone()
                                || shuttingDown || !config.enabled()) {
                            break;
                        }
                        used = database;
                    }
                    if (database != used || timedOut.get() || future.isDone()
                            || shuttingDown || !config.enabled()) {
                        String reason = timedOut.get() ? "scan timed out"
                                : database != used ? "rules changed during scan"
                                : "VRG stopped while scanning";
                        future.complete(failureReport(staged, "SCAN_INCOMPLETE", reason));
                        return;
                    }
                    applyDecision(staged, report, false);
                    future.complete(report);
                } catch (Throwable e) {
                    if (!future.isDone()) {
                        String classification = timedOut.get() || Thread.currentThread().isInterrupted()
                                ? "SCAN_INCOMPLETE" : "SCANNER_ERROR";
                        future.complete(failureReport(staged, classification,
                                "scan failed safely: " + e.getClass().getSimpleName()));
                    }
                } finally {
                    contextsBySha.remove(sha, contextRef);
                    inFlight.remove(sha, future);
                }
            }));
            holder.future = watchdog.schedule(() -> {
                timedOut.set(true);
                InspectionContext context = contextRef.get();
                if (context != null) context.cancel();
                java.util.concurrent.Future<?> running = task.get();
                if (running != null) running.cancel(true);
                if (!future.isDone()) {
                    ScanReport failure = failureReport(staged, "SCAN_INCOMPLETE", "scan timed out");
                    future.complete(failure);
                    completeDistribution(sha, failure);
                }
            }, config.scanTimeout().toMillis(), TimeUnit.MILLISECONDS);
            future.whenComplete((report, error) -> {
                if (holder.future != null) holder.future.cancel(false);
            });
        } catch (RejectedExecutionException e) {
            contextsBySha.remove(sha, contextRef);
            inFlight.remove(sha, future);
            ScanReport failure = failureReport(staged, "SCAN_INCOMPLETE", "scan queue full");
            applyDecision(staged, failure, false);
            future.complete(failure);
        }
        return future;
    }

    private ScanReport runScan(StagedContent staged, InspectionContext context,
                               ThreatDatabase rules, AtomicBoolean timedOut) {
        long start = System.nanoTime();
        try {
            context.checkActive();
            ArchiveInspector.Result archive = new ArchiveInspector(context).inspect(staged);
            new ResourcePackInspector(context).inspect(archive);
            new ThreatDetector(rules).detect(context, Instant.now().toString());
            var classification = new RiskEngine().classify(context.findings());
            var decision = new PolicyEngine().decide(classification, config);
            String reason = decision.distributable()
                    ? "no findings requiring action"
                    : "findings: " + context.findings().stream().limit(5)
                    .map(f -> f.id() + "(" + f.severity() + "/" + f.confidence() + ")")
                    .reduce((a, b) -> a + ", " + b).orElse("policy");
            return new ScanReport(staged.sha256(), staged.size(), staged.identity().source(),
                    staged.identity().sourceId(), staged.identity().intakeTimestamp(), Instant.now(),
                    VRGConstants.SCANNER_VERSION, VRGConstants.FONT_ANALYZER_VERSION,
                    rules.version(), VRGConstants.POLICY_VERSION, classification, decision,
                    context.findings(), reason, Duration.ofNanos(System.nanoTime() - start).toMillis());
        } catch (RuntimeException e) {
            boolean incomplete = timedOut.get() || context.isCancelled()
                    || Thread.currentThread().isInterrupted();
            var classification = incomplete
                    ? org.veltismc.security.resourceguard.model.RiskClassification.SCAN_INCOMPLETE
                    : org.veltismc.security.resourceguard.model.RiskClassification.SCANNER_ERROR;
            return new ScanReport(staged.sha256(), staged.size(), staged.identity().source(),
                    staged.identity().sourceId(), staged.identity().intakeTimestamp(), Instant.now(),
                    VRGConstants.SCANNER_VERSION, VRGConstants.FONT_ANALYZER_VERSION,
                    rules.version(), VRGConstants.POLICY_VERSION, classification,
                    config.scanFailureAction(), List.of(),
                    "scan failed safely: " + e.getClass().getSimpleName(),
                    Duration.ofNanos(System.nanoTime() - start).toMillis());
        }
    }

    private ScanReport failureReport(StagedContent staged, String classification, String reason) {
        return new ScanReport(staged.sha256(), staged.size(), staged.identity().source(),
                staged.identity().sourceId(), staged.identity().intakeTimestamp(), Instant.now(),
                VRGConstants.SCANNER_VERSION, VRGConstants.FONT_ANALYZER_VERSION,
                database.version(), VRGConstants.POLICY_VERSION,
                RiskClassification.valueOf(classification),
                config.scanFailureAction(), List.of(), reason, 0);
    }

    private void applyDecision(StagedContent staged, ScanReport report, boolean fromCache) {
        String sha = staged.sha256();
        if (shuttingDown || !config.enabled() || !isValidSha256(sha)
                || report == null || !sha.equals(report.sha256())
                || !report.cachedVersionsMatch(cache.currentVersions())) {
            rejectWithoutApproval(staged, report, "report or runtime state is not current");
            return;
        }
        try {
            if (!StagedContent.matchesSha256(staged.path(), sha)) {
                rejectWithoutApproval(staged, report, "staged bytes changed after intake");
                return;
            }
        } catch (IOException e) {
            rejectWithoutApproval(staged, report, "staged bytes could not be re-verified");
            return;
        }
        ScanReport effective = report;
        boolean persisted;
        try {
            reports.write(effective);
            if (config.cacheEnabled()) cache.put(effective);
            persisted = true;
        } catch (IOException e) {
            LOG.warn("[VRG] report write failed: {}", e.getMessage());
            effective = failureReport(staged, "SCANNER_ERROR", "report could not be persisted");
            try {
                reports.write(effective);
                persisted = true;
            } catch (IOException second) {
                persisted = false;
            }
        }
        boolean mayDistribute = persisted && distributable(effective)
                && distributionServer != null;
        if (mayDistribute) {
            Set<UUID> ids = Set.copyOf(idsBySha.getOrDefault(sha, Set.of()));
            approvedBySha.put(sha, new ApprovedResourcePack(ids, sha, staged.sha1(),
                    distributionServer.urlFor(sha), Instant.now(),
                    effective.source().name(), effective));
            audit.log("APPROVE", "sha256", sha, "classification",
                    effective.classification().name(), "cached", String.valueOf(fromCache),
                    "packetIds", String.valueOf(ids.size()));
        } else {
            approvedBySha.remove(sha);
            try {
                quarantine.quarantine(staged, effective);
            } catch (IOException e) {
                LOG.error("[VRG] quarantine failed: {}", e.getMessage());
            }
            audit.log("DENY", "sha256", sha, "classification",
                    effective.classification().name(), "decision", effective.decision().name(),
                    "reportPersisted", String.valueOf(persisted));
        }
        completeDistribution(sha, effective);
    }

    private void rejectWithoutApproval(StagedContent staged, ScanReport report, String reason) {
        approvedBySha.remove(staged.sha256());
        ScanReport failure = failureReport(staged, "SCAN_INCOMPLETE", reason);
        audit.log("DENY", "sha256", staged.sha256(), "classification",
                report == null ? "UNKNOWN" : report.classification().name(), "reason", safe(reason));
        completeDistribution(staged.sha256(), failure);
    }

    /** Final distribution gate: defer until approved, otherwise deny with a reason. */
    public void requestDistribution(String url, UUID id, String hash,
                                     Consumer<ApprovedResourcePack> onApproved,
                                     Consumer<String> onDenied) {
        if (shuttingDown || !config.enabled()) {
            onDenied.accept("VRG is not running");
            return;
        }
        if (url == null || url.isBlank()) {
            onDenied.accept("resource pack URL is missing");
            return;
        }
        try {
            associate(url, id, hash);
        } catch (IllegalArgumentException e) {
            onDenied.accept(e.getMessage());
            return;
        }
        DistributionRequest request = new DistributionRequest(id, url, hash, onApproved, onDenied);
        pendingByUrl.computeIfAbsent(url, key -> new CopyOnWriteArrayList<>()).add(request);
        String sha = urlToSha.get(url);
        if (sha != null) {
            ScanReport report = cache.get(sha);
            if (report != null) {
                completeDistribution(sha, report);
                return;
            }
            CompletableFuture<ScanReport> pending = inFlight.get(sha);
            if (pending != null && pending.isDone()) {
                try {
                    ScanReport result = pending.join();
                    completeDistribution(sha, result == null
                            ? failureReport(stagedBySha.get(sha), "SCAN_INCOMPLETE", "scan returned no report")
                            : result);
                } catch (RuntimeException e) {
                    denyPending(url, "VRG scan failed");
                }
            }
            return;
        }
        registerUrl(url, ResourcePackSource.DISTRIBUTION, url)
                .thenAccept(report -> {
                    if (report == null) denyPending(url, "VRG intake produced no decision");
                })
                .exceptionally(error -> {
                    Throwable cause = error instanceof java.util.concurrent.CompletionException
                            && error.getCause() != null ? error.getCause() : error;
                    denyPending(url, "VRG intake failed: " + safe(cause.getMessage()));
                    return null;
                });
    }

    private void associate(String url, UUID id, String hash) {
        if (id != null) {
            idsByUrl.computeIfAbsent(url, key -> ConcurrentHashMap.newKeySet()).add(id);
        }
        if (hash != null && !hash.isBlank()) {
            if (!SHA1.matcher(hash).matches()) {
                throw new IllegalArgumentException("resource-pack hash is not a SHA-1 value");
            }
            String normalized = hash.toLowerCase(java.util.Locale.ROOT);
            String existing = expectedSha1ByUrl.putIfAbsent(url, normalized);
            if (existing != null && !existing.equals(normalized)) {
                throw new IllegalArgumentException("conflicting resource-pack hashes for one URL");
            }
        }
    }

    private void completeDistribution(String sha, ScanReport report) {
        Set<String> urls = urlsBySha.getOrDefault(sha, Set.of());
        ApprovedResourcePack approved = approvedBySha.get(sha);
        boolean allowed = !shuttingDown && config.enabled() && report != null
                && sha.equals(report.sha256()) && distributable(report)
                && approved != null && sha.equals(approved.sha256())
                && approved.report() != null
                && approved.report().cachedVersionsMatch(cache.currentVersions());
        for (String url : urls) {
            List<DistributionRequest> requests = pendingByUrl.remove(url);
            if (requests == null) continue;
            for (DistributionRequest request : requests) {
                boolean bound = allowed && request.id() != null
                        && approved.ids().contains(request.id())
                        && (request.hash() == null || request.hash().isBlank()
                        || request.hash().equalsIgnoreCase(approved.sha1()));
                try {
                    if (bound) {
                        request.onApproved().accept(approved);
                    } else {
                        request.onDenied().accept(distributionDenial(sha, report, approved, request));
                    }
                } catch (RuntimeException e) {
                    audit.log("DISTRIBUTION_CALLBACK_FAILED", "sha256", sha);
                }
            }
        }
    }

    private String distributionDenial(String sha, ScanReport report,
                                       ApprovedResourcePack approved, DistributionRequest request) {
        if (shuttingDown || !config.enabled()) return "VRG is not running";
        if (report == null) return "VRG has no decision for this pack";
        if (!distributable(report)) {
            return "VRG decision " + report.decision() + " (" + report.classification()
                    + "): " + report.reason();
        }
        if (approved == null) return "VRG approval registry has no entry for " + sha;
        if (request.id() == null || !approved.ids().contains(request.id())) {
            return "resource-pack packet id is not bound to the approved content";
        }
        return "resource-pack hash does not match the approved content";
    }

    private void denyPending(String url, String reason) {
        List<DistributionRequest> requests = pendingByUrl.remove(url);
        if (requests == null) return;
        for (DistributionRequest request : requests) {
            try {
                request.onDenied().accept(reason);
            } catch (RuntimeException e) {
                audit.log("DISTRIBUTION_CALLBACK_FAILED", "reason", safe(reason));
            }
        }
        audit.log("DISTRIBUTION_DENIED", "url", safe(url), "reason", safe(reason));
    }

    public ApprovedResourcePack approvedPackForUrl(String url) {
        if (shuttingDown || !config.enabled() || url == null) return null;
        String sha = urlToSha.get(url);
        if (sha == null) return null;
        ApprovedResourcePack approved = approvedBySha.get(sha);
        if (approved == null || !sha.equals(approved.sha256())
                || approved.report() == null || !distributable(approved.report())) {
            return null;
        }
        return approved;
    }

    /** Used by the NMS packet gate; id and non-empty hash must both match the scanned bytes. */
    public boolean isApprovedPacket(UUID id, String url, String hash) {
        if (shuttingDown || !config.enabled() || id == null || url == null
                || hash == null || !SHA1.matcher(hash).matches()) {
            return false;
        }
        for (ApprovedResourcePack pack : approvedBySha.values()) {
            if (!pack.distributionUrl().equals(url) || !isValidSha256(pack.sha256())) continue;
            if (!pack.sha1().equalsIgnoreCase(hash)) continue;
            if (!pack.ids().contains(id)) continue;
            if (pack.report() == null || !distributable(pack.report())
                    || !pack.report().cachedVersionsMatch(cache.currentVersions())) continue;
            return true;
        }
        return false;
    }

    public ScanReport report(String sha) {
        if (!isValidSha256(sha)) return null;
        ScanReport cached = cache.get(sha);
        if (cached != null && sha.equals(cached.sha256())) return cached;
        try {
            return reports.read(sha);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    public CompletableFuture<ScanReport> rescan(String sha) {
        if (!isValidSha256(sha)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("unknown pack " + sha));
        }
        Path staged = stagingRoot.resolve(sha).resolve("content.zip").toAbsolutePath().normalize();
        Path quarantined = config.serverDirectory().resolve(VRGConstants.QUARANTINE_DIR)
                .resolve(sha).resolve("content.zip").toAbsolutePath().normalize();
        Path source = Files.isRegularFile(staged, LinkOption.NOFOLLOW_LINKS) ? staged : quarantined;
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("unknown pack " + sha));
        }
        try {
            if (!StagedContent.matchesSha256(source, sha)) {
                return CompletableFuture.failedFuture(new IOException("pack bytes changed since intake"));
            }
        } catch (IOException e) {
            return CompletableFuture.failedFuture(e);
        }
        cache.remove(sha);
        approvedBySha.remove(sha);
        return submit(new org.veltismc.security.resourceguard.intake.LocalFileIntake(
                        source, ResourcePackSource.REPLACEMENT, sha),
                sha, config.scanOnIntake(), "intake");
    }

    public boolean reloadRules() {
        try {
            ThreatDatabase updated = ThreatDatabase.load(rulesDir, database);
            database = updated;
            cache.threatVersion(updated.version());
            audit.log("RULES_RELOAD", "version", updated.version(), "rules",
                    String.valueOf(updated.rules().size()));
            if (config.rescanOnRuleUpdate()) {
                for (String sha : new ArrayList<>(approvedBySha.keySet())) rescan(sha);
            }
            return true;
        } catch (Exception e) {
            audit.log("RULES_RELOAD_FAILED", "reason", safe(e.getMessage()));
            return false;
        }
    }

    public void manualApprove(String id, String actor, String reason) throws IOException {
        if (actor == null || actor.isBlank() || reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("a manual approval actor and reason are required");
        }
        QuarantineEntry entry = quarantine.find(id);
        if (entry == null) throw new IOException("no quarantine entry for " + id);
        String sha = entry.sha256();
        if (!isValidSha256(sha)) throw new IOException("quarantine entry has an invalid content hash");
        ScanReport original = reports.read(sha);
        if (original == null || !sha.equals(original.sha256())
                || !original.cachedVersionsMatch(cache.currentVersions())
                || original.classification() != entry.classification()
                || original.decision() != entry.decision()) {
            throw new IOException("original report is missing or does not match quarantine evidence");
        }
        if (!distributableForReview(original)) {
            throw new IllegalStateException("confirmed malicious packs cannot be manually approved");
        }
        if (distributionServer == null) {
            throw new IOException("VRG distribution endpoint is unavailable");
        }
        Path file = quarantineDirectory().resolve(sha).resolve("content.zip").toAbsolutePath().normalize();
        byte[] bytes = StagedContent.readVerified(file, sha, config.limits().maxPackBytes());
        StagedContent staged = StagedContent.stage(bytes, stagingRoot, entry.source(),
                entry.sourceId(), VRGConstants.SCANNER_VERSION, config.limits().maxPackBytes());
        quarantine.approve(id, actor, reason, original);
        ScanReport override = ScanReport.withDecision(original, ScanDecision.APPROVE_WITH_WARNING,
                "manual approval by " + actor + "; original decision " + original.decision());
        reports.writeOverride(sha, override);
        stagedBySha.put(sha, staged);
        // Keep the override as the current decision so later distribution requests
        // do not re-scan and re-deny content an operator has already reviewed.
        cache.put(override);
        approvedBySha.put(sha, new ApprovedResourcePack(
                Set.copyOf(idsBySha.getOrDefault(sha, Set.of())), sha, staged.sha1(),
                distributionServer.urlFor(sha), Instant.now(), "MANUAL:" + actor, override));
        audit.log("MANUAL_APPROVAL_ACTIVATED", "sha256", sha, "actor", actor);
        completeDistribution(sha, override);
    }

    public void reject(String id, String actor, String reason) throws IOException {
        quarantine.reject(id, actor, reason);
        quarantine.applyRetention();
    }

    public List<QuarantineEntry> quarantineList() {
        return quarantine.list();
    }

    public String status() {
        return "VRG " + VRGConstants.SCANNER_VERSION + " rules=" + database.version()
                + " enabled=" + config.enabled() + " approved=" + approvedBySha.size()
                + " quarantined=" + quarantine.list().size()
                + " queued=" + workers.getQueue().size()
                + " active=" + workers.getActiveCount()
                + " scanning=" + inFlight.size()
                + " cache=" + cache.size();
    }

    public ReportWriter reports() {
        return reports;
    }

    /** Read-only view used by the plugin integration API. */
    public Map<String, ApprovedResourcePack> approvedByShaView() {
        return Map.copyOf(approvedBySha);
    }

    public void shutdown() {
        if (shuttingDown) return;
        shuttingDown = true;
        Map<String, List<DistributionRequest>> pending = new java.util.HashMap<>(pendingByUrl);
        pendingByUrl.clear();
        for (var entry : pending.entrySet()) {
            for (DistributionRequest request : entry.getValue()) {
                try {
                    request.onDenied().accept("VRG is shutting down");
                } catch (RuntimeException ignored) {
                    audit.log("DISTRIBUTION_CALLBACK_FAILED", "reason", "shutdown");
                }
            }
        }
        for (Map.Entry<String, AtomicReference<InspectionContext>> entry : contextsBySha.entrySet()) {
            InspectionContext context = entry.getValue().get();
            if (context != null) context.cancel();
            CompletableFuture<ScanReport> future = inFlight.get(entry.getKey());
            StagedContent staged = stagedBySha.get(entry.getKey());
            if (future != null && !future.isDone()) {
                if (staged != null) {
                    future.complete(failureReport(staged, "SCAN_INCOMPLETE", "VRG shut down"));
                } else {
                    future.completeExceptionally(new IllegalStateException("VRG shut down"));
                }
            }
        }
        approvedBySha.clear();
        if (distributionServer != null) distributionServer.stop();
        workers.shutdownNow();
        watchdog.shutdownNow();
        try {
            if (!workers.awaitTermination(5, TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException e) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
        audit.log("STOP");
    }

    private void restoreManualApprovals() {
        for (QuarantineEntry entry : quarantine.list()) {
            if (!entry.reviewStatus().equals("APPROVED")) continue;
            String sha = entry.sha256();
            if (!isValidSha256(sha) || distributionServer == null) continue;
            try {
                ScanReport original = reports.read(sha);
                if (original == null || !sha.equals(original.sha256())
                        || !original.cachedVersionsMatch(cache.currentVersions())
                        || original.classification() != entry.classification()
                        || !distributableForReview(original)) {
                    continue;
                }
                Path file = quarantineDirectory().resolve(sha).resolve("content.zip").toAbsolutePath().normalize();
                byte[] bytes = StagedContent.readVerified(file, sha, config.limits().maxPackBytes());
                StagedContent staged = StagedContent.stage(bytes, stagingRoot, entry.source(),
                        entry.sourceId(), VRGConstants.SCANNER_VERSION, config.limits().maxPackBytes());
                ScanReport override = ScanReport.withDecision(original, ScanDecision.APPROVE_WITH_WARNING,
                        "restored manual approval by " + entry.reviewer());
                reports.writeOverride(sha, override);
                stagedBySha.put(sha, staged);
                cache.put(override);
                approvedBySha.put(sha, new ApprovedResourcePack(
                        Set.copyOf(idsBySha.getOrDefault(sha, Set.of())), sha, staged.sha1(),
                        distributionServer.urlFor(sha), Instant.now(), "MANUAL:" + entry.reviewer(),
                        override));
                audit.log("RESTORE_APPROVAL", "sha256", sha, "reviewer", safe(entry.reviewer()));
            } catch (Exception e) {
                audit.log("RESTORE_APPROVAL_FAILED", "sha256", sha);
            }
        }
    }

    private Path quarantineDirectory() {
        return config.serverDirectory().resolve(VRGConstants.QUARANTINE_DIR);
    }

    private void startDistributionServer() {
        try {
            distributionServer = new VRGPackHttpServer(config, stagingRoot,
                    sha -> approvedBySha.get(sha));
        } catch (Exception e) {
            distributionServer = null;
            audit.log("DISTRIBUTION_SERVER_FAILED", "reason", safe(e.getMessage()));
            LOG.warn("[VRG] distribution endpoint unavailable; packs will not be distributed: {}",
                    e.getMessage());
        }
    }

    private static boolean distributable(ScanReport report) {
        return report != null && report.decision().distributable()
                && report.classification() != RiskClassification.MALICIOUS
                && report.findings().stream().noneMatch(finding -> finding.confirmedThreat());
    }

    private static boolean distributableForReview(ScanReport report) {
        return report.classification() != RiskClassification.MALICIOUS
                && report.findings().stream().noneMatch(finding -> finding.confirmedThreat());
    }

    private static boolean distributableOrDenied(ScanReport report, String sha) {
        return report != null && sha.equals(report.sha256());
    }

    private static boolean isValidSha256(String value) {
        return value != null && SHA256.matcher(value).matches();
    }

    private static String stagedSource(ResourcePackIntake intake) {
        return intake.getClass().getSimpleName();
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\n', ' ').replace('\r', ' ');
    }

    private static final class ScheduledFutureHolder {
        private java.util.concurrent.ScheduledFuture<?> future;
    }

    private record DistributionRequest(UUID id, String url, String hash,
                                       Consumer<ApprovedResourcePack> onApproved,
                                       Consumer<String> onDenied) {
    }
}
