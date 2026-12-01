package org.veltismc.security.resourceguard.intake;

import java.io.IOException;
import java.nio.file.Path;
import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.VRGConstants;

/** Intake for administrator uploads, plugin registrations and extension APIs. */
public record BytesIntake(byte[] content, ResourcePackSource source, String sourceId)
        implements ResourcePackIntake {

    @Override
    public StagedContent stage(VRGConfig config, Path stagingRoot) throws IOException {
        if (content.length > config.limits().maxPackBytes()) {
            throw new IOException("resource pack exceeds the configured size limit");
        }
        return StagedContent.stage(content.clone(), stagingRoot, source, sourceId,
                VRGConstants.SCANNER_VERSION, config.limits().maxPackBytes());
    }
}
