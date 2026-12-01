package org.veltismc.security.resourceguard.intake;

/** Every supported way resource-pack bytes can enter VeltisMC. */
public enum ResourcePackSource {
    ADMIN_UPLOAD,
    LOCAL_FILE,
    CONFIG_PROPERTY,
    URL_DOWNLOAD,
    PLUGIN,
    EXTENSION,
    CACHE,
    DIRECTORY,
    DISTRIBUTION,
    REPLACEMENT
}
