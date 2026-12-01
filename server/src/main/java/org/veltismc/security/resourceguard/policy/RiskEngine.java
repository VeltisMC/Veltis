package org.veltismc.security.resourceguard.policy;

import java.util.List;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.RiskClassification;
import org.veltismc.security.resourceguard.model.Severity;

/** Aggregates structured findings into one deterministic classification. */
public final class RiskEngine {

    public RiskClassification classify(List<DetectionFinding> findings) {
        if (findings.isEmpty()) return RiskClassification.CLEAN;
        Severity highest = Severity.INFO;
        Confidence strongest = Confidence.LOW;
        boolean unsupported = false;
        boolean incomplete = false;
        for (DetectionFinding finding : findings) {
            if (highest.rank() < finding.severity().rank()) highest = finding.severity();
            if (strongest.rank() < finding.confidence().rank()) strongest = finding.confidence();
            if (finding.id().equals("VRG-FONT-UNSUPPORTED")
                    || finding.ruleId().equals("VRG-FONT-UNSUPPORTED")) unsupported = true;
            if (finding.ruleId().equals("VRG-SCAN-INCOMPLETE")
                    || finding.id().equals("VRG-SCAN-001")) incomplete = true;
            if (finding.confirmedThreat()) return RiskClassification.MALICIOUS;
        }
        if (incomplete) return RiskClassification.SCAN_INCOMPLETE;
        if (highest.rank() >= Severity.HIGH.rank()) {
            return strongest == Confidence.CONFIRMED
                    ? RiskClassification.MALICIOUS : RiskClassification.SUSPICIOUS;
        }
        if (highest == Severity.MEDIUM
                && (strongest.rank() >= Confidence.HIGH.rank())) {
            return RiskClassification.SUSPICIOUS;
        }
        if (unsupported) return RiskClassification.UNSUPPORTED;
        return RiskClassification.INFORMATIONAL;
    }
}
