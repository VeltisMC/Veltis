package org.veltismc.security.resourceguard.intake;

import java.io.IOException;
import java.nio.file.Path;
import org.veltismc.security.resourceguard.VRGConfig;

/**
 * Common intake boundary. Every implementation returns an immutable staged copy;
 * no caller ever receives the source path or a mutable reference to source bytes.
 */
@FunctionalInterface
public interface ResourcePackIntake {

    StagedContent stage(VRGConfig config, Path stagingRoot) throws IOException;
}
