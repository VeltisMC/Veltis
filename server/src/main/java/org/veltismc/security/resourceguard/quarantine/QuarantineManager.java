package org.veltismc.security.resourceguard.quarantine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.intake.StagedContent;
import org.veltismc.security.resourceguard.reporting.ScanReport;
import org.veltismc.security.resourceguard.reporting.SecurityAuditLogger;
import org.veltismc.security.resourceguard.model.RiskClassification;

/** Content-addressed quarantine with auditable manual review. */
public final class QuarantineManager {

    private final VRGConfig config;
    private final Path root;
    private final SecurityAuditLogger audit;

    public QuarantineManager(VRGConfig config, SecurityAuditLogger audit) {
        this.config = config;
        this.root = config.serverDirectory().resolve(org.veltismc.security.resourceguard.VRGConstants.QUARANTINE_DIR);
        this.audit = audit;
    }

    public void quarantine(StagedContent content, ScanReport report) throws IOException {
        Path directory = root.resolve(content.sha256());
        Files.createDirectories(directory);
        restrict(directory);
        Path target = directory.resolve("content.zip");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!StagedContent.matchesSha256(target, content.sha256())) {
                throw new IOException("quarantine evidence does not match its content hash");
            }
        } else {
            Path temporary = directory.resolve(".content-" + UUID.randomUUID());
            try {
                Files.copy(content.path(), temporary);
                restrict(temporary);
                try {
                    Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        QuarantineEntry prior = find(content.sha256());
        boolean confirmed = report.classification() == RiskClassification.MALICIOUS
                || report.findings().stream().anyMatch(f -> f.confirmedThreat());
        boolean keepReview = prior != null && !confirmed
                && (prior.reviewStatus().equals("APPROVED") || prior.reviewStatus().equals("REJECTED"));
        String status = keepReview ? prior.reviewStatus() : "PENDING";
        String reviewer = keepReview ? prior.reviewer() : null;
        String reviewReason = keepReview ? prior.reviewReason() : null;
        Instant reviewedAt = keepReview ? prior.reviewedAt() : null;
        QuarantineEntry entry = new QuarantineEntry(content.sha256(), content.identity().source(),
                content.identity().sourceId(), prior == null ? Instant.now() : prior.quarantinedAt(),
                report.classification(), report.decision(), report.reason(), status,
                reviewer, reviewReason, reviewedAt);
        writeEntry(entry);
        audit.log("QUARANTINE", "sha256", content.sha256(), "classification",
                report.classification().name(), "decision", report.decision().name());
    }

    public List<QuarantineEntry> list() {
        List<QuarantineEntry> entries = new ArrayList<>();
        if (!Files.isDirectory(root)) return entries;
        try (var stream = Files.list(root)) {
            for (Path dir : stream.filter(Files::isDirectory).toList()) {
                Path entryFile = dir.resolve("entry.json");
                if (Files.isRegularFile(entryFile, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        QuarantineEntry entry = QuarantineEntry.read(entryFile);
                        if (QuarantineEntry.isValidHash(entry.sha256())) entries.add(entry);
                    } catch (Exception ignored) {
                        audit.log("QUARANTINE_ENTRY_INVALID", "dir", dir.getFileName().toString());
                    }
                }
            }
        } catch (Exception e) {
            audit.log("QUARANTINE_LIST_FAILED", "error", e.getClass().getSimpleName());
        }
        entries.sort((a, b) -> b.quarantinedAt().compareTo(a.quarantinedAt()));
        return entries;
    }

    public QuarantineEntry find(String id) {
        if (id == null) return null;
        return list().stream()
                .filter(entry -> entry.sha256().equalsIgnoreCase(id)
                        || entry.id().equalsIgnoreCase(id))
                .findFirst().orElse(null);
    }

    /** Records a rejection decision; the evidence is always preserved. */
    public void reject(String id, String actor, String reason) throws IOException {
        QuarantineEntry entry = require(id);
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("a rejection reason is required");
        }
        writeEntry(new QuarantineEntry(entry.sha256(), entry.source(), entry.sourceId(),
                entry.quarantinedAt(), entry.classification(), entry.decision(), entry.reason(),
                "REJECTED", actor, reason.trim(), Instant.now()));
        audit.log("QUARANTINE_REJECT", "sha256", entry.sha256(), "actor", actor,
                "reason", reason.trim());
    }

    /**
     * Manual approval is only available for findings that are not confirmed
     * malicious. The original report and audit entry are preserved permanently.
     */
    public void approve(String id, String actor, String reason, ScanReport original)
            throws IOException {
        QuarantineEntry entry = require(id);
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("a manual approval reason is required");
        }
        if (original.classification() == RiskClassification.MALICIOUS
                || original.findings().stream().anyMatch(f -> f.confirmedThreat())) {
            throw new IllegalStateException("confirmed malicious packs cannot be manually approved");
        }
        writeEntry(new QuarantineEntry(entry.sha256(), entry.source(), entry.sourceId(),
                entry.quarantinedAt(), entry.classification(), entry.decision(), entry.reason(),
                "APPROVED", actor, reason.trim(), Instant.now()));
        audit.log("QUARANTINE_MANUAL_APPROVE", "sha256", entry.sha256(), "actor", actor,
                "reason", reason.trim(), "originalClassification", original.classification().name(),
                "originalDecision", original.decision().name());
    }

    /** Applies retention only to entries that are not confirmed threats. */
    public int applyRetention() {
        if (config.quarantineRetentionDays() < 0) return 0;
        int removed = 0;
        Instant cutoff = Instant.now().minus(config.quarantineRetentionDays(), ChronoUnit.DAYS);
        for (QuarantineEntry entry : list()) {
            if (entry.reviewStatus().equals("APPROVED")
                    && entry.quarantinedAt().isBefore(cutoff)
                    && entry.classification() != RiskClassification.MALICIOUS) {
                try {
                    deleteTree(root.resolve(entry.sha256()));
                    removed++;
                    audit.log("QUARANTINE_RETENTION_DELETE", "sha256", entry.sha256());
                } catch (IOException e) {
                    audit.log("QUARANTINE_RETENTION_FAILED", "sha256", entry.sha256());
                }
            }
        }
        return removed;
    }

    private QuarantineEntry require(String id) throws IOException {
        QuarantineEntry entry = find(id);
        if (entry == null) throw new IOException("no quarantine entry for " + id);
        return entry;
    }

    private void writeEntry(QuarantineEntry entry) throws IOException {
        if (!QuarantineEntry.isValidHash(entry.sha256())) {
            throw new IOException("refusing to write a quarantine entry outside the quarantine root");
        }
        Path directory = root.resolve(entry.sha256());
        Files.createDirectories(directory);
        Path target = directory.resolve("entry.json");
        Path temporary = directory.resolve(".entry-" + UUID.randomUUID());
        try {
            Files.writeString(temporary, entry.toJson());
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void restrict(Path path) {
        try {
            Files.setPosixFilePermissions(path, Set.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystem.
        }
    }

    private static void deleteTree(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        try (var stream = Files.walk(path)) {
            for (Path file : stream.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList()) {
                Files.deleteIfExists(file);
            }
        }
    }
}
