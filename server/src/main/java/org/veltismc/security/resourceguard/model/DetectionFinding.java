package org.veltismc.security.resourceguard.model;

import java.util.Objects;

/**
 * One structured observation. Unknown content is never treated as malicious
 * merely because a rule does not recognise it.
 */
public record DetectionFinding(
        String id,
        Severity severity,
        Confidence confidence,
        String filePath,
        long byteOffset,
        String explanation,
        String ruleId) {

    public DetectionFinding {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(confidence, "confidence");
        filePath = filePath == null || filePath.isEmpty() ? "<archive>" : filePath;
        ruleId = ruleId == null ? "" : ruleId;
        explanation = explanation == null ? "" : explanation;
    }

    public DetectionFinding(String id, Severity severity, Confidence confidence,
                            String filePath, String explanation, String ruleId) {
        this(id, severity, confidence, filePath, -1L, explanation, ruleId);
    }

    public DetectionFinding at(long offset) {
        return new DetectionFinding(id, severity, confidence, filePath, offset, explanation, ruleId);
    }

    public boolean confirmedThreat() {
        return confidence == Confidence.CONFIRMED
                && (severity == Severity.HIGH || severity == Severity.CRITICAL);
    }
}
