package org.veltismc.security.resourceguard.model;

/** Action taken by VRG for a finished scan. */
public enum ScanDecision {
    APPROVE,
    APPROVE_WITH_WARNING,
    QUARANTINE,
    BLOCK;

    public boolean distributable() {
        return this == APPROVE || this == APPROVE_WITH_WARNING;
    }
}
