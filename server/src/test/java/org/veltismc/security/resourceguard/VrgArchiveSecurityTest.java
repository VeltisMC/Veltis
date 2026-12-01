package org.veltismc.security.resourceguard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veltismc.security.resourceguard.archive.ArchiveLimits;
import org.veltismc.security.resourceguard.intake.StagedContent;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.RiskClassification;
import org.veltismc.security.resourceguard.reporting.ScanReport;

/** Adversarial ZIP fixtures: nothing here is extracted or executed. */
class VrgArchiveSecurityTest {

    @TempDir
    Path directory;

    @Test
    void pathTraversalIsConfirmedMalicious() throws IOException {
        byte[] zip = VrgTestSupport.zip("../escape.txt", "escape".getBytes(StandardCharsets.UTF_8));
        ScanReport report = scan(zip);
        assertEquals(RiskClassification.MALICIOUS, report.classification());
        assertTrue(hasFinding(report, "VRG-ARCH-001"));
    }

    @Test
    void duplicateNormalizedPathsAreReported() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("a.txt", "first".getBytes(StandardCharsets.UTF_8));
        entries.put("b.txt", "second".getBytes(StandardCharsets.UTF_8));
        byte[] zip = VrgTestSupport.renameNthCentralEntry(VrgTestSupport.zip(entries), 1, "a.txt");
        ScanReport report = scan(zip);
        assertTrue(hasFinding(report, "VRG-ARCH-003"));
        assertEquals(RiskClassification.SUSPICIOUS, report.classification());
    }

    @Test
    void encryptedEntriesAreConfirmedMalicious() throws IOException {
        byte[] zip = VrgTestSupport.setZipFlags(
                VrgTestSupport.zip("pack.mcmeta", VrgTestSupport.VALID_META), 0x1);
        ScanReport report = scan(zip);
        assertEquals(RiskClassification.MALICIOUS, report.classification());
        assertTrue(hasFinding(report, "VRG-ARCH-005"));
    }

    @Test
    void crcMismatchIsConfirmedMalicious() throws IOException {
        byte[] zip = VrgTestSupport.setCentralCrc(
                VrgTestSupport.zip("pack.mcmeta", VrgTestSupport.VALID_META), 0x12345678L);
        ScanReport report = scan(zip);
        assertEquals(RiskClassification.MALICIOUS, report.classification());
        assertTrue(hasFinding(report, "VRG-ARCH-008"));
    }

    @Test
    void declaredBombIsRejectedBeforeInflation() throws IOException {
        ArchiveLimits limits = new ArchiveLimits(
                1024L * 1024, 1024L * 1024, 100, 256, 128, 200, 64, 512, 256);
        byte[] zip = VrgTestSupport.zip("payload.bin", new byte[4_096]);
        ScanReport report = scan(zip, limits);
        assertEquals(RiskClassification.MALICIOUS, report.classification());
        assertTrue(hasFinding(report, "VRG-ARCH-009"));
    }

    @Test
    void inspectionBudgetCannotTurnUnverifiedEntriesIntoClean() throws IOException {
        ArchiveLimits defaults = ArchiveLimits.defaults();
        ArchiveLimits limits = new ArchiveLimits(
                defaults.maxPackBytes(), defaults.maxArchiveBytes(), defaults.maxEntries(),
                defaults.maxUncompressedBytes(), defaults.maxEntryBytes(),
                defaults.maxCompressionRatio(), defaults.maxPathDepth(), defaults.maxPathLength(),
                VrgTestSupport.VALID_META.length);
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("pack.mcmeta", VrgTestSupport.VALID_META);
        entries.put("assets/vrg/unverified.bin", new byte[512]);
        ScanReport report = scan(VrgTestSupport.zip(entries), limits);
        assertEquals(RiskClassification.SCAN_INCOMPLETE, report.classification());
        assertTrue(hasFinding(report, "VRG-ARCH-014"));
        assertTrue(hasFinding(report, "VRG-SCAN-002"));
        assertFalse(report.decision().distributable());
    }

    private ScanReport scan(byte[] bytes) throws IOException {
        return scan(bytes, ArchiveLimits.defaults());
    }

    private ScanReport scan(byte[] bytes, ArchiveLimits limits) throws IOException {
        var config = VrgTestSupport.config(directory, limits, false);
        StagedContent staged = VrgTestSupport.stage(config, bytes);
        return VrgTestSupport.scan(config, staged);
    }

    private static boolean hasFinding(ScanReport report, String id) {
        return report.findings().stream().map(DetectionFinding::id).anyMatch(id::equals);
    }
}
