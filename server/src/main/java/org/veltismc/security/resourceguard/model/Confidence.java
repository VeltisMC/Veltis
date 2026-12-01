package org.veltismc.security.resourceguard.model;

public enum Confidence {
    LOW,
    MEDIUM,
    HIGH,
    CONFIRMED;

    public int rank() {
        return ordinal();
    }
}
