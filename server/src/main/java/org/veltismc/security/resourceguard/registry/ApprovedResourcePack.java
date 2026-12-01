package org.veltismc.security.resourceguard.registry;

import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.veltismc.security.resourceguard.reporting.ScanReport;

/** The only record the distribution boundary may consult. */
public record ApprovedResourcePack(
        Set<UUID> ids,
        String sha256,
        String sha1,
        String distributionUrl,
        Instant approvedAt,
        String approvalSource,
        ScanReport report) {

    public ApprovedResourcePack {
        ids = Set.copyOf(ids);
    }

    public ApprovedResourcePack withId(UUID id) {
        Set<UUID> combined = new HashSet<>(ids);
        combined.add(id);
        return new ApprovedResourcePack(combined, sha256, sha1, distributionUrl,
                approvedAt, approvalSource, report);
    }
}
