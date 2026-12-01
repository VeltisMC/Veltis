package org.veltismc.security.resourceguard.reporting;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.veltismc.security.resourceguard.intake.ResourcePackSource;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.RiskClassification;
import org.veltismc.security.resourceguard.model.ScanDecision;
import org.veltismc.security.resourceguard.model.Severity;

/** Immutable record of one completed scan, including the reason for its decision. */
public record ScanReport(
        String sha256,
        long size,
        ResourcePackSource source,
        String sourceId,
        Instant intakeTimestamp,
        Instant scanTimestamp,
        String scannerVersion,
        String fontAnalyzerVersion,
        String threatDbVersion,
        String policyVersion,
        RiskClassification classification,
        ScanDecision decision,
        List<DetectionFinding> findings,
        String reason,
        long durationMillis) {

    public ScanReport {
        findings = List.copyOf(findings);
    }

    /** Produces an override copy while leaving the original report file untouched. */
    public static ScanReport withDecision(ScanReport original, ScanDecision decision, String reason) {
        return new ScanReport(original.sha256(), original.size(), original.source(),
                original.sourceId(), original.intakeTimestamp(), Instant.now(),
                original.scannerVersion(), original.fontAnalyzerVersion(),
                original.threatDbVersion(), original.policyVersion(),
                original.classification(), decision, original.findings(), reason,
                original.durationMillis());
    }

    public boolean cachedVersionsMatch(String scanner, String font, String rules, String policy) {
        return scannerVersion.equals(scanner) && fontAnalyzerVersion.equals(font)
                && threatDbVersion.equals(rules) && policyVersion.equals(policy);
    }

    public boolean cachedVersionsMatch(String[] versions) {
        return versions != null && versions.length == 4
                && cachedVersionsMatch(versions[0], versions[1], versions[2], versions[3]);
    }

    public String toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("sha256", sha256);
        root.addProperty("size", size);
        root.addProperty("source", source.name());
        root.addProperty("sourceId", sourceId);
        root.addProperty("intakeTimestamp", intakeTimestamp.toString());
        root.addProperty("scanTimestamp", scanTimestamp.toString());
        root.addProperty("scannerVersion", scannerVersion);
        root.addProperty("fontAnalyzerVersion", fontAnalyzerVersion);
        root.addProperty("threatDbVersion", threatDbVersion);
        root.addProperty("policyVersion", policyVersion);
        root.addProperty("classification", classification.name());
        root.addProperty("decision", decision.name());
        root.addProperty("reason", reason);
        root.addProperty("durationMillis", durationMillis);
        JsonArray array = new JsonArray();
        for (DetectionFinding finding : findings) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", finding.id());
            entry.addProperty("severity", finding.severity().name());
            entry.addProperty("confidence", finding.confidence().name());
            entry.addProperty("filePath", finding.filePath());
            entry.addProperty("byteOffset", finding.byteOffset());
            entry.addProperty("explanation", finding.explanation());
            entry.addProperty("ruleId", finding.ruleId());
            array.add(entry);
        }
        root.add("findings", array);
        return root.toString();
    }

    public static ScanReport fromJson(String json) {
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        List<DetectionFinding> findings = new ArrayList<>();
        JsonArray array = root.getAsJsonArray("findings");
        if (array != null) {
            for (var element : array) {
                JsonObject entry = element.getAsJsonObject();
                findings.add(new DetectionFinding(
                        text(entry, "id"), Severity.valueOf(text(entry, "severity")),
                        Confidence.valueOf(text(entry, "confidence")),
                        text(entry, "filePath"), longValue(entry, "byteOffset"),
                        text(entry, "explanation"), text(entry, "ruleId")));
            }
        }
        return new ScanReport(
                text(root, "sha256"), longValue(root, "size"),
                ResourcePackSource.valueOf(text(root, "source")), text(root, "sourceId"),
                Instant.parse(text(root, "intakeTimestamp")),
                Instant.parse(text(root, "scanTimestamp")),
                text(root, "scannerVersion"), text(root, "fontAnalyzerVersion"),
                text(root, "threatDbVersion"), text(root, "policyVersion"),
                RiskClassification.valueOf(text(root, "classification")),
                ScanDecision.valueOf(text(root, "decision")), findings,
                text(root, "reason"), longValue(root, "durationMillis"));
    }

    private static String text(JsonObject object, String name) {
        var value = object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }

    private static long longValue(JsonObject object, String name) {
        var value = object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsLong() : -1L;
    }
}
