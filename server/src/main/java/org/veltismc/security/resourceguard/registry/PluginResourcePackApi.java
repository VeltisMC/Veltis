package org.veltismc.security.resourceguard.registry;

import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.veltismc.security.resourceguard.VRGManager;
import org.veltismc.security.resourceguard.intake.ResourcePackSource;
import org.veltismc.security.resourceguard.reporting.ScanReport;

/**
 * Supported plugin/extension integration. Registration can never skip scanning:
 * the future completes only after the content hash has a current decision.
 */
public final class PluginResourcePackApi {

    private final VRGManager manager;

    public PluginResourcePackApi(VRGManager manager) {
        this.manager = manager;
    }

    public CompletableFuture<String> registerBytes(String pluginId, byte[] content) {
        requirePluginId(pluginId);
        return manager.registerBytes(content, ResourcePackSource.PLUGIN, pluginId)
                .thenApply(report -> identity(report, pluginId));
    }

    public CompletableFuture<String> registerFile(String pluginId, Path file) {
        requirePluginId(pluginId);
        return manager.registerLocal(file, ResourcePackSource.EXTENSION, pluginId)
                .thenApply(report -> identity(report, pluginId));
    }

    public Optional<String> distributionUrl(String sha256) {
        if (sha256 == null) return Optional.empty();
        var approved = manager.approvedByShaView().get(sha256);
        return approved == null ? Optional.empty() : Optional.of(approved.distributionUrl());
    }

    private static String identity(ScanReport report, String pluginId) {
        if (report == null || !report.decision().distributable()) {
            throw new IllegalStateException("VRG did not approve the pack from " + pluginId);
        }
        return report.sha256();
    }

    private static void requirePluginId(String pluginId) {
        if (pluginId == null || pluginId.isBlank()) {
            throw new IllegalArgumentException("pluginId is required");
        }
    }
}
