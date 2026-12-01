package org.veltismc.security.resourceguard.detection;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;
import org.veltismc.security.resourceguard.model.ThreatCategory;

/** A versioned, deterministic detection rule. Detection logic is kept out of parsers. */
public record ThreatRule(
        String id,
        String version,
        ThreatCategory category,
        String cve,
        String component,
        String affectedFrom,
        String affectedTo,
        String ruleIdPattern,
        String findingIdPattern,
        String pathPattern,
        Severity severity,
        Confidence confidence,
        String description,
        List<String> references,
        String introduced,
        String deprecated) {

    public ThreatRule {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(confidence, "confidence");
        description = description == null ? "" : description;
        references = references == null ? List.of() : List.copyOf(references);
        introduced = introduced == null ? "" : introduced;
    }

    private static final ConcurrentMap<String, Pattern> PATTERNS = new ConcurrentHashMap<>();

    /** Pure, deterministic match against a structured finding. */
    public boolean matches(DetectionFinding finding) {
        if (Thread.currentThread().isInterrupted()) return false;
        if (ruleIdPattern != null && !ruleIdPattern.isBlank()
                && !finding.ruleId().equals(ruleIdPattern)) return false;
        if (findingIdPattern != null && !findingIdPattern.isBlank()
                && !finding.id().equals(findingIdPattern)) return false;
        if (pathPattern != null && !pathPattern.isBlank()) {
            if (PATTERNS.size() > 1024) PATTERNS.clear();
            Pattern pattern = PATTERNS.computeIfAbsent(pathPattern, Pattern::compile);
            if (!pattern.matcher(finding.filePath()).matches()) return false;
        }
        return true;
    }

    public boolean activeOn(String date) {
        return deprecated == null || deprecated.isBlank() || date.compareTo(deprecated) < 0;
    }
}
