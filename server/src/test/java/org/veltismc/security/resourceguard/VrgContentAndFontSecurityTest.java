package org.veltismc.security.resourceguard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veltismc.security.resourceguard.font.FontInspector;
import org.veltismc.security.resourceguard.font.TrueTypeInstructionAnalyzer;
import org.veltismc.security.resourceguard.inspection.InspectionContext;
import org.veltismc.security.resourceguard.intake.StagedContent;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.RiskClassification;
import org.veltismc.security.resourceguard.model.Severity;
import org.veltismc.security.resourceguard.policy.RiskEngine;
import org.veltismc.security.resourceguard.reporting.ScanReport;

/** Content and font fixtures that must never be decoded, executed, or trusted. */
class VrgContentAndFontSecurityTest {

    @TempDir
    Path directory;

    @Test
    void executablePayloadIsConfirmedMalicious() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("pack.mcmeta", VrgTestSupport.VALID_META);
        entries.put("assets/vrg/payload.exe", "MZ payload".getBytes(StandardCharsets.US_ASCII));
        ScanReport report = scan(VrgTestSupport.zip(entries));
        assertEquals(RiskClassification.MALICIOUS, report.classification());
        assertFalse(report.decision().distributable());
        assertTrue(hasRule(report, "VRG-CONTENT-EXECUTABLE"));
    }

    @Test
    void missingMetadataIsQuarantined() throws IOException {
        byte[] zip = VrgTestSupport.zip("assets/vrg/lang/en_us.json",
                "{\"x\":\"y\"}".getBytes(StandardCharsets.UTF_8));
        ScanReport report = scan(zip);
        assertTrue(hasFinding(report, "VRG-RP-016"));
        assertEquals(RiskClassification.SUSPICIOUS, report.classification());
        assertFalse(report.decision().distributable());
    }

    @Test
    void compressedFontsRemainUnverified() {
        var config = VrgTestSupport.config(directory);
        InspectionContext context = new InspectionContext(config);
        byte[] woff = "wOFF".getBytes(StandardCharsets.US_ASCII);
        new FontInspector(context).inspect("assets/vrg/font.woff", woff);
        assertTrue(context.findings().stream().anyMatch(f -> f.id().equals("VRG-FONT-UNSUPPORTED")));
        assertEquals(RiskClassification.UNSUPPORTED, new RiskEngine().classify(context.findings()));
    }

    @Test
    void malformedSfntDirectoryIsReported() {
        var config = VrgTestSupport.config(directory);
        InspectionContext context = new InspectionContext(config);
        byte[] font = new byte[20];
        font[0] = 0x00;
        font[1] = 0x01;
        font[4] = 0x00;
        font[5] = 0x01;
        new FontInspector(context).inspect("assets/vrg/font.ttf", font);
        assertTrue(context.findings().stream().anyMatch(f -> f.id().equals("VRG-FONT-001")));
    }

    @Test
    void instructionBudgetIsEnforcedAcrossTables() {
        var config = VrgTestSupport.config(directory,
                VrgTestSupport.config(directory).limits(), false, 2, 128, 64);
        InspectionContext context = new InspectionContext(config);
        byte[] code = new byte[100];
        new TrueTypeInstructionAnalyzer(context).analyze(code, "fpgm", 0, "font.ttf");
        assertTrue(context.findings().stream().anyMatch(f -> f.id().equals("VRG-FONT-004")));
    }

    @Test
    void findingCollectionIsBoundedAndFailsClosed() {
        var config = VrgTestSupport.config(directory);
        InspectionContext context = new InspectionContext(config);
        for (int i = 0; i < 600; i++) {
            context.add(new DetectionFinding("VRG-TEST-" + i, Severity.INFO, Confidence.LOW,
                    "fixture", "bounded", "VRG-TEST"));
        }
        assertTrue(context.findings().size() <= 513);
        assertTrue(context.findings().size() >= 512);
        assertTrue(context.findings().stream().anyMatch(f -> f.id().equals("VRG-SCAN-003")));
        assertEquals(RiskClassification.SCAN_INCOMPLETE,
                new RiskEngine().classify(context.findings()));
    }

    private ScanReport scan(byte[] bytes) throws IOException {
        var config = VrgTestSupport.config(directory);
        StagedContent staged = VrgTestSupport.stage(config, bytes);
        return VrgTestSupport.scan(config, staged);
    }

    private static boolean hasFinding(ScanReport report, String id) {
        return report.findings().stream().map(DetectionFinding::id).anyMatch(id::equals);
    }

    private static boolean hasRule(ScanReport report, String ruleId) {
        return report.findings().stream().map(DetectionFinding::ruleId).anyMatch(ruleId::equals);
    }
}
