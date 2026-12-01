package org.veltismc.security.resourceguard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veltismc.security.resourceguard.archive.ArchiveLimits;
import org.veltismc.security.resourceguard.model.ScanDecision;
import org.veltismc.security.resourceguard.registry.ScanCache;
import org.veltismc.security.resourceguard.reporting.ReportWriter;
import org.veltismc.security.resourceguard.reporting.ScanReport;

/** Policy and evidence fixtures: stale or swapped reports must never become approvals. */
class VrgPolicyAndEvidenceSecurityTest {

    @TempDir
    Path directory;

    @Test
    void cacheIsInvalidatedWhenAnyVersionChanges() {
        var config = VrgTestSupport.config(directory);
        var reports = new ReportWriter(config.serverDirectory().resolve(VRGConstants.REPORTS_DIR));
        var cache = new ScanCache(config, reports);
        String sha = VrgTestSupport.sha("a");
        ScanReport report = VrgTestSupport.report(sha, cache.currentVersions()[2],
                ScanDecision.APPROVE);
        cache.put(report);
        assertEquals(report, cache.get(sha));
        cache.threatVersion("99.99.99");
        assertNull(cache.get(sha));
    }

    @Test
    void reportWithSwappedHashIsRejected() throws IOException {
        var config = VrgTestSupport.config(directory);
        var reports = new ReportWriter(config.serverDirectory().resolve(VRGConstants.REPORTS_DIR));
        String sha = VrgTestSupport.sha("a");
        String swapped = VrgTestSupport.sha("b");
        ScanReport original = VrgTestSupport.report(sha, "1.0.0", ScanDecision.APPROVE);
        reports.write(original);
        String tampered = original.toJson()
                .replace("\"sha256\":\"" + sha + "\"", "\"sha256\":\"" + swapped + "\"");
        Files.writeString(reports.directory().resolve(sha + ".json"), tampered);
        assertNull(reports.read(sha));
        var cache = new ScanCache(config, reports);
        cache.load();
        assertNull(cache.get(sha));
    }

    @Test
    void unsafeLimitsAndApprovingMaliciousPolicyAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new ArchiveLimits(
                2L * 1024 * 1024 * 1024, 1024L * 1024, 10, 1024L, 1024L, 10, 4, 64, 1024).validated());
        VRGConfig base = VrgTestSupport.config(directory);
        assertThrows(IllegalArgumentException.class, () -> new VRGConfig(
                base.enabled(), base.scanOnIntake(), base.scanOnRegistration(),
                base.scanOnDownload(), base.scanOnDistribution(), base.rescanOnRuleUpdate(),
                base.suspiciousAction(), ScanDecision.APPROVE, base.unsupportedAction(),
                base.scanFailureAction(), base.limits(), base.maxFontTables(),
                base.maxFontInstructions(), base.workerThreads(), base.queueCapacity(),
                base.scanTimeout(), base.cacheEnabled(), base.quarantineRetentionDays(),
                base.nativeAccelerationEnabled(), base.allowPrivateNetworkUrls(),
                base.distributionBindAddress(), base.distributionPort(),
                base.distributionPublicBaseUrl(), base.serverDirectory()));
    }
}
