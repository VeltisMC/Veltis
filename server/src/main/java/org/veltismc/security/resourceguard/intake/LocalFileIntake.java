package org.veltismc.security.resourceguard.intake;

import java.io.IOException;
import java.nio.file.Path;
import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.VRGConstants;

public record LocalFileIntake(Path file, ResourcePackSource source, String sourceId)
        implements ResourcePackIntake {

    @Override
    public StagedContent stage(VRGConfig config, Path stagingRoot) throws IOException {
        return StagedContent.stageFile(file, stagingRoot, source, sourceId,
                VRGConstants.SCANNER_VERSION, config.limits().maxPackBytes());
    }
}
