package org.veltismc.security.resourceguard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veltismc.security.resourceguard.intake.UrlDownloadIntake;
import org.veltismc.security.resourceguard.model.RiskClassification;
import org.veltismc.security.resourceguard.registry.ApprovedResourcePack;
import org.veltismc.security.resourceguard.reporting.ScanReport;

/** End-to-end manager fixtures for intake, policy, distribution, and fail-closed gates. */
class VrgManagerDistributionSecurityTest {

    @TempDir
    Path directory;

    @Test
    void urlValidationRejectsPrivateAndUnsupportedDestinations() throws IOException {
        var config = VrgTestSupport.config(directory);
        assertThrows(IOException.class,
                () -> UrlDownloadIntake.validateForTests("http://127.0.0.1/pack.zip", config));
        assertThrows(IOException.class,
                () -> UrlDownloadIntake.validateForTests("http://[::1]/pack.zip", config));
        assertThrows(IOException.class,
                () -> UrlDownloadIntake.validateForTests("file:///etc/passwd", config));
        assertThrows(IOException.class, () -> UrlDownloadIntake.validateForTests(
                "http://user@example.invalid/pack.zip", config));
        assertNotNull(UrlDownloadIntake.validateForTests("http://127.0.0.1/pack.zip",
                VrgTestSupport.config(directory,
                        VrgTestSupport.config(directory).limits(), true)));
    }

    @Test
    void approvedPackIsBoundToPacketIdHashAndExactBytes() throws Exception {
        byte[] pack = VrgTestSupport.readablePack();
        HttpServer origin = serve(pack);
        VRGManager manager = start(VrgTestSupport.config(directory,
                VrgTestSupport.config(directory).limits(), true));
        try {
            String url = url(origin) + "/pack.zip";
            UUID id = UUID.randomUUID();
            String sha1 = VrgTestSupport.sha1(pack);
            CompletableFuture<ScanReport> scan = manager.registerConfiguredPack(url, id, sha1);
            CompletableFuture<ApprovedResourcePack> approved = new CompletableFuture<>();
            CompletableFuture<String> denied = new CompletableFuture<>();
            manager.requestDistribution(url, id, sha1, approved::complete, denied::complete);
            ScanReport report = scan.get(15, TimeUnit.SECONDS);
            assertEquals(RiskClassification.CLEAN, report.classification());
            CompletableFuture.anyOf(approved, denied).get(15, TimeUnit.SECONDS);
            assertTrue(approved.isDone(), () -> "distribution denied: " + denied.join());
            ApprovedResourcePack result = approved.get(15, TimeUnit.SECONDS);
            assertEquals(sha1, result.sha1());
            assertTrue(result.ids().contains(id));
            assertTrue(result.distributionUrl().contains("/vrg/packs/"));

            assertTrue(manager.isApprovedPacket(id, result.distributionUrl(), result.sha1()));
            assertFalse(manager.isApprovedPacket(UUID.randomUUID(), result.distributionUrl(), result.sha1()));
            assertFalse(manager.isApprovedPacket(id, result.distributionUrl(), ""));
            assertFalse(manager.isApprovedPacket(id, url, sha1));

            try (InputStream in = new URL(result.distributionUrl()).openStream()) {
                assertEquals(java.util.Arrays.toString(pack), java.util.Arrays.toString(in.readAllBytes()));
            }
        } finally {
            manager.shutdown();
            origin.stop(0);
        }
    }

    @Test
    void confirmedMaliciousPackCannotBeManuallyApproved() throws Exception {
        VRGManager manager = start(VrgTestSupport.config(directory));
        try {
            byte[] executable = VrgTestSupport.zip("assets/vrg/payload.exe",
                    "MZ".getBytes(StandardCharsets.US_ASCII));
            ScanReport report = manager.registerBytes(executable,
                    org.veltismc.security.resourceguard.intake.ResourcePackSource.ADMIN_UPLOAD,
                    "evil").get(15, TimeUnit.SECONDS);
            assertEquals(RiskClassification.MALICIOUS, report.classification());
            assertThrows(IllegalStateException.class,
                    () -> manager.manualApprove(report.sha256(), "admin", "override"));
            assertTrue(manager.approvedByShaView().isEmpty());
            Path audit = directory.resolve("logs/vrg/security-audit.log");
            if (Files.exists(audit)) {
                assertFalse(Files.readString(audit).contains("QUARANTINE_MANUAL_APPROVE"));
            }
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void nonConfirmedPackCanBeManuallyApprovedAndDelivered() throws Exception {
        byte[] pack = VrgTestSupport.suspiciousPack();
        HttpServer origin = serve(pack);
        VRGManager manager = start(VrgTestSupport.config(directory,
                VrgTestSupport.config(directory).limits(), true));
        try {
            String url = url(origin) + "/pack.zip";
            UUID id = UUID.randomUUID();
            String sha1 = VrgTestSupport.sha1(pack);
            CompletableFuture<ScanReport> scan = manager.registerConfiguredPack(url, id, sha1);
            CompletableFuture<ApprovedResourcePack> approved = new CompletableFuture<>();
            CompletableFuture<String> denied = new CompletableFuture<>();
            manager.requestDistribution(url, id, sha1, approved::complete, denied::complete);
            ScanReport report = scan.get(15, TimeUnit.SECONDS);
            assertEquals(RiskClassification.SUSPICIOUS, report.classification());
            assertFalse(approved.isDone());
            assertTrue(denied.get(15, TimeUnit.SECONDS).contains("VRG decision"));
            Path reportFile = manager.reports().directory().resolve(report.sha256() + ".json");
            String originalReport = Files.readString(reportFile);

            manager.manualApprove(report.sha256(), "admin", "reviewed and accepted");
            assertEquals(originalReport, Files.readString(reportFile));
            assertTrue(Files.exists(manager.reports().directory()
                    .resolve(report.sha256() + ".manual.json")));
            CompletableFuture<String> retryDenied = new CompletableFuture<>();
            manager.requestDistribution(url, id, sha1, approved::complete, retryDenied::complete);
            CompletableFuture.anyOf(approved, retryDenied).get(15, TimeUnit.SECONDS);
            assertTrue(approved.isDone(), () -> "manual approval denied: " + retryDenied.join());
            ApprovedResourcePack result = approved.get(15, TimeUnit.SECONDS);
            assertEquals(sha1, result.sha1());
            assertTrue(result.ids().contains(id));
            assertTrue(manager.isApprovedPacket(id, result.distributionUrl(), result.sha1()));
        } finally {
            manager.shutdown();
            origin.stop(0);
        }
    }

    @Test
    void disabledScanToggleRefusesIntake() throws Exception {
        VRGManager manager = start(VrgTestSupport.disableIntakeScan(
                VrgTestSupport.config(directory)));
        try {
            CompletableFuture<ScanReport> scan = manager.registerBytes(
                    VrgTestSupport.readablePack(),
                    org.veltismc.security.resourceguard.intake.ResourcePackSource.ADMIN_UPLOAD,
                    "disabled");
            assertThrows(ExecutionException.class, () -> scan.get(10, TimeUnit.SECONDS));
            assertTrue(manager.approvedByShaView().isEmpty());
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void saturatedQueueRejectsInsteadOfBypassing() throws Exception {
        var config = VrgTestSupport.config(directory,
                VrgTestSupport.config(directory).limits(), false, 1, 1, 200_000);
        VRGManager manager = start(config);
        try {
            byte[] pack = VrgTestSupport.readablePack();
            List<CompletableFuture<Boolean>> failures = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                failures.add(manager.registerBytes(pack,
                        org.veltismc.security.resourceguard.intake.ResourcePackSource.ADMIN_UPLOAD,
                        "queue-" + i).handle((report, error) -> error != null));
            }
            CompletableFuture.allOf(failures.toArray(CompletableFuture[]::new))
                    .get(30, TimeUnit.SECONDS);
            long rejected = failures.stream().map(f -> f.join()).filter(Boolean::booleanValue).count();
            assertTrue(rejected > 0, "a saturated queue must reject work");
            assertFalse(manager.status().contains("approved=40"));
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void concurrentDuplicateIntakeStagesOneImmutableEntry() throws Exception {
        VRGManager manager = start(VrgTestSupport.config(directory));
        try {
            byte[] pack = VrgTestSupport.readablePack();
            List<CompletableFuture<ScanReport>> scans = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                scans.add(manager.registerBytes(pack,
                        org.veltismc.security.resourceguard.intake.ResourcePackSource.ADMIN_UPLOAD,
                        "duplicate-" + i));
            }
            CompletableFuture.allOf(scans.toArray(CompletableFuture[]::new))
                    .get(15, TimeUnit.SECONDS);
            String sha = scans.get(0).join().sha256();
            assertTrue(scans.stream().allMatch(scan -> sha.equals(scan.join().sha256())));
            assertEquals(1, manager.approvedByShaView().size());
            assertTrue(manager.approvedByShaView().containsKey(sha));
        } finally {
            manager.shutdown();
        }
    }

    @Test
    void shutdownClearsApprovalAndDeniesDistribution() throws Exception {
        byte[] pack = VrgTestSupport.readablePack();
        HttpServer origin = serve(pack);
        VRGManager manager = start(VrgTestSupport.config(directory,
                VrgTestSupport.config(directory).limits(), true));
        manager.shutdown();
        try {
            String url = url(origin) + "/pack.zip";
            CompletableFuture<String> denied = new CompletableFuture<>();
            manager.requestDistribution(url, UUID.randomUUID(), VrgTestSupport.sha1(pack),
                    approved -> denied.complete("unexpected approval"), denied::complete);
            assertEquals("VRG is not running", denied.get(5, TimeUnit.SECONDS));
            assertTrue(manager.approvedByShaView().isEmpty());
        } finally {
            origin.stop(0);
        }
    }

    private VRGManager start(VRGConfig config) {
        VRGManager manager = new VRGManager(config);
        manager.initialize();
        return manager;
    }

    private static HttpServer serve(byte[] body) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/pack.zip", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/zip");
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }
}
