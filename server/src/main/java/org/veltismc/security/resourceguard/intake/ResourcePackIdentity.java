package org.veltismc.security.resourceguard.intake;

import java.nio.file.Path;
import java.time.Instant;
import org.veltismc.security.resourceguard.VRGStatus;

/** Immutable identity of one staged intake. Content-addressed; never keyed by name or URL alone. */
public record ResourcePackIdentity(
        String sha256,
        String sha1,
        long size,
        ResourcePackSource source,
        String sourceId,
        Instant intakeTimestamp,
        String scannerVersion,
        VRGStatus initialStatus,
        Path stagedPath) {

    public String shortHash() {
        return sha256.substring(0, Math.min(12, sha256.length()));
    }
}
