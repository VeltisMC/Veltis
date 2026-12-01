package org.veltismc.security.resourceguard.model;

/** Risk classifications used by VRG's policy engine. */
public enum RiskClassification {
    CLEAN,
    INFORMATIONAL,
    SUSPICIOUS,
    MALICIOUS,
    UNSUPPORTED,
    SCAN_INCOMPLETE,
    SCANNER_ERROR
}
