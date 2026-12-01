package org.veltismc.security.resourceguard.policy;

import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.model.RiskClassification;
import org.veltismc.security.resourceguard.model.ScanDecision;

/** Deterministic default policy. Confirmed malicious findings are never approvable. */
public final class PolicyEngine {

    public ScanDecision decide(RiskClassification classification, VRGConfig config) {
        return switch (classification) {
            case CLEAN -> ScanDecision.APPROVE;
            case INFORMATIONAL -> ScanDecision.APPROVE_WITH_WARNING;
            case SUSPICIOUS -> config.suspiciousAction();
            case MALICIOUS -> ScanDecision.BLOCK;
            case UNSUPPORTED -> config.unsupportedAction();
            case SCAN_INCOMPLETE, SCANNER_ERROR -> config.scanFailureAction();
        };
    }
}
