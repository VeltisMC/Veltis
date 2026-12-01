package org.veltismc.security.resourceguard.detection;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.veltismc.security.resourceguard.inspection.InspectionContext;
import org.veltismc.security.resourceguard.model.DetectionFinding;

/** Applies versioned rules to parser findings. Parsing itself stays rule-agnostic. */
public final class ThreatDetector {

    private final ThreatDatabase database;

    public ThreatDetector(ThreatDatabase database) {
        this.database = database;
    }

    private static final int MAX_DETECTION_FINDINGS = 1000;

    public void detect(InspectionContext context, String date) {
        Set<String> emitted = new LinkedHashSet<>();
        for (DetectionFinding finding : List.copyOf(context.findings())) {
            context.checkActive();
            if (context.findings().size() >= MAX_DETECTION_FINDINGS) {
                context.add(new DetectionFinding("VRG-DET-001",
                        org.veltismc.security.resourceguard.model.Severity.HIGH,
                        org.veltismc.security.resourceguard.model.Confidence.HIGH,
                        "<detector>", "detection finding limit exceeded; verdict is incomplete",
                        "VRG-SCAN-INCOMPLETE"));
                return;
            }
            for (ThreatRule rule : database.rules()) {
                context.checkActive();
                if (!rule.activeOn(date) || !rule.matches(finding)) continue;
                String id = rule.id() + "@" + finding.id() + "@" + finding.filePath()
                        + "@" + finding.byteOffset();
                if (!emitted.add(id)) continue;
                String explanation = rule.description();
                if (rule.cve() != null && !rule.cve().isBlank()) {
                    explanation += " (" + rule.cve() + ")";
                }
                context.add(new DetectionFinding(
                        rule.id() + ":" + finding.id(), rule.severity(), rule.confidence(),
                        finding.filePath(), finding.byteOffset(), explanation, rule.id()));
            }
        }
    }
}
