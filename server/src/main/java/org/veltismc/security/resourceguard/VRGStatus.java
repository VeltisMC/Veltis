package org.veltismc.security.resourceguard;

/** Lifecycle state of an intake record. */
public enum VRGStatus {
    /** Accepted into VRG but not yet staged. */
    PENDING,
    /** Immutable copy created; scan not started. */
    STAGED,
    /** Scan in progress on a worker. */
    SCANNING,
    /** Scan finished with an approvable decision. */
    APPROVED,
    /** Scan finished with a suspicious or unverified result. */
    QUARANTINED,
    /** Scan finished with a confirmed malicious result. */
    BLOCKED,
    /** The scan could not complete within its limits. */
    SCAN_INCOMPLETE
}
