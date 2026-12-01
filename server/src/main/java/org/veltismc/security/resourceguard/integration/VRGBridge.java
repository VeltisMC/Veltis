package org.veltismc.security.resourceguard.integration;

import com.mojang.brigadier.CommandDispatcher;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.server.MinecraftServer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.VRGConstants;
import org.veltismc.security.resourceguard.VRGManager;
import org.veltismc.security.resourceguard.commands.VRGCommand;
import org.veltismc.security.resourceguard.registry.ApprovedResourcePack;

/**
 * Reflectively called by the patched Minecraft integration points. The patched
 * classes never compile against Veltis runtime internals, which keeps Java-only
 * startup working when VRG is absent or disabled.
 */
public final class VRGBridge {

    private static final Logger LOG = LogManager.getLogger(VRGBridge.class);
    private static volatile VRGManager manager;
    private static volatile boolean started;
    private static volatile boolean disabledByConfig;
    private static volatile boolean failedClosed;

    private VRGBridge() {
    }

    /** Called once from DedicatedServer after level load. */
    public static synchronized void initialize(Object serverDirectory, Object server) {
        if (started) return;
        started = true;
        try {
            Path directory = (Path) serverDirectory;
            VRGConfig config = VRGConfig.load(directory, serverProperties(directory));
            if (!config.enabled()) {
                disabledByConfig = true;
                LOG.warn("[VRG] disabled by configuration; resource packs will not be scanned");
                return;
            }
            manager = new VRGManager(config);
            manager.initialize();
            MinecraftServer minecraftServer = (MinecraftServer) server;
            minecraftServer.getServerResourcePack().ifPresent(info ->
                    manager.registerConfiguredPack(info.url(), info.id(), info.hash())
                            .exceptionally(error -> {
                                LOG.warn("[VRG] configured pack intake failed: {}", error.getMessage());
                                return null;
                            }));
        } catch (Exception e) {
            manager = null;
            failedClosed = true;
            LOG.error("[VRG] initialization failed; resource packs will not be distributed", e);
        }
    }

    /** True means the config-task path may add the vanilla resource-pack task. */
    public static boolean approveConfiguredPack(Object infoObject) {
        if (manager == null || failedClosed) return false;
        if (!(infoObject instanceof MinecraftServer.ServerResourcePackInfo info)) return false;
        return manager.approvedPackForUrl(info.url()) != null;
    }

    /** Rewrites distribution to VRG's immutable staged-content endpoint, or refuses. */
    public static Object effectivePackInfo(Object infoObject) {
        if (manager == null || failedClosed
                || !(infoObject instanceof MinecraftServer.ServerResourcePackInfo info)) {
            return null;
        }
        ApprovedResourcePack approved = manager.approvedPackForUrl(info.url());
        if (approved == null) return null;
        return new MinecraftServer.ServerResourcePackInfo(info.id(), approved.distributionUrl(),
                approved.sha1(), info.isRequired(), info.prompt());
    }

    /** Final gate for every outbound resource-pack push packet, including plugin sends. */
    public static boolean allowOutboundPack(Object packet) {
        if (packet instanceof ClientboundResourcePackPushPacket push) {
            if (manager == null || failedClosed) return false;
            return manager.isApprovedPacket(push.id(), push.url(), push.hash());
        }
        return true;
    }

    /** Replaces vanilla ServerPackCommand.pushPack's direct broadcast. */
    public static void pushPackToAll(Object server, String url, Optional<UUID> maybeId,
                                     Optional<String> maybeHash) {
        UUID id = maybeId.orElseGet(() -> UUID.nameUUIDFromBytes(
                url.getBytes(StandardCharsets.UTF_8)));
        if (manager == null || failedClosed) {
            LOG.warn("[VRG] cannot push '{}': VRG is not active", url);
            return;
        }
        manager.requestDistribution(url, id, maybeHash.orElse(""), approved -> {
            ClientboundResourcePackPushPacket packet = new ClientboundResourcePackPushPacket(
                    id, approved.distributionUrl(), approved.sha1(), false, Optional.empty());
            ((MinecraftServer) server).getConnection().getConnections()
                    .forEach(connection -> connection.send(packet));
        }, reason -> LOG.warn("[VRG] push denied for '{}': {}", url, reason));
    }

    /** Reflective command registration keeps patched Minecraft free of Veltis imports. */
    @SuppressWarnings("unchecked")
    public static void registerCommands(Object dispatcher) {
        if (manager == null || !(dispatcher instanceof CommandDispatcher<?>)) return;
        VRGCommand.register((CommandDispatcher<CommandSourceStack>) dispatcher);
    }

    public static boolean reloadRules() {
        return manager != null && manager.reloadRules();
    }

    public static VRGManager manager() {
        return manager;
    }

    public static synchronized void shutdown() {
        if (manager != null) manager.shutdown();
        manager = null;
        failedClosed = true;
    }

    private static Properties serverProperties(Path directory) {
        Properties properties = new Properties();
        Path file = directory.resolve("server.properties");
        if (!Files.isRegularFile(file)) return properties;
        try (InputStream in = Files.newInputStream(file)) {
            properties.load(in);
        } catch (IOException e) {
            LOG.warn("[VRG] could not read server.properties: {}", e.getMessage());
        }
        return properties;
    }
}
