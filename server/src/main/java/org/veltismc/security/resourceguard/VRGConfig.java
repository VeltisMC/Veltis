package org.veltismc.security.resourceguard;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
import org.veltismc.security.resourceguard.archive.ArchiveLimits;
import org.veltismc.security.resourceguard.model.ScanDecision;

/**
 * Validated VRG configuration. Keys are read from {@code resource-guard.properties}
 * in the server directory and from {@code vrg.*} keys in {@code server.properties};
 * the latter win so an operator can override a bundled default at launch.
 */
public record VRGConfig(
        boolean enabled,
        boolean scanOnIntake,
        boolean scanOnRegistration,
        boolean scanOnDownload,
        boolean scanOnDistribution,
        boolean rescanOnRuleUpdate,
        ScanDecision suspiciousAction,
        ScanDecision maliciousAction,
        ScanDecision unsupportedAction,
        ScanDecision scanFailureAction,
        ArchiveLimits limits,
        int maxFontTables,
        long maxFontInstructions,
        int workerThreads,
        int queueCapacity,
        Duration scanTimeout,
        boolean cacheEnabled,
        int quarantineRetentionDays,
        boolean nativeAccelerationEnabled,
        boolean allowPrivateNetworkUrls,
        String distributionBindAddress,
        int distributionPort,
        String distributionPublicBaseUrl,
        Path serverDirectory) {

    public VRGConfig {
        if (maliciousAction != ScanDecision.BLOCK) {
            throw new IllegalArgumentException("vrg.malicious-action must be BLOCK; confirmed threats can never be approved");
        }
        requireDisallowApproval("vrg.suspicious-action", suspiciousAction);
        requireDisallowApproval("vrg.unsupported-action", unsupportedAction);
        requireDisallowApproval("vrg.scan-failure-action", scanFailureAction);
        requireRange("vrg.worker-threads", workerThreads, 1, 16);
        requireRange("vrg.queue-capacity", queueCapacity, 1, 4096);
        requireRange("vrg.max-font-tables", maxFontTables, 8, 4096);
        if (maxFontInstructions < 64 || maxFontInstructions > 4_000_000) {
            throw new IllegalArgumentException("vrg.max-font-instructions must be between 64 and 4000000");
        }
        if (scanTimeout == null || scanTimeout.isNegative() || scanTimeout.isZero()
                || scanTimeout.compareTo(Duration.ofMinutes(10)) > 0) {
            throw new IllegalArgumentException("vrg.scan-timeout must be between 1s and 10m");
        }
        if (quarantineRetentionDays < -1 || quarantineRetentionDays > 3650) {
            throw new IllegalArgumentException("vrg.quarantine-retention-days must be -1 or between 1 and 3650");
        }
        if (distributionPort < 0 || distributionPort > 65535) {
            throw new IllegalArgumentException("vrg.distribution.port must be 0..65535");
        }
        java.util.Objects.requireNonNull(limits, "limits").validated();
        java.util.Objects.requireNonNull(serverDirectory, "serverDirectory");
        if (distributionPublicBaseUrl != null && !distributionPublicBaseUrl.isBlank()) {
            try {
                java.net.URI uri = java.net.URI.create(distributionPublicBaseUrl);
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
                if ((!scheme.equals("http") && !scheme.equals("https")) || uri.getHost() == null) {
                    throw new IllegalArgumentException("vrg.distribution.public-base-url must be an http(s) URL with a host");
                }
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("vrg.distribution.public-base-url must be an http(s) URL with a host", e);
            }
        }
    }

    private static void requireDisallowApproval(String key, ScanDecision value) {
        if (value == null || value.distributable()) {
            throw new IllegalArgumentException(key + " must be QUARANTINE or BLOCK");
        }
    }

    private static void requireRange(String key, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(key + " must be between " + min + " and " + max);
        }
    }

    public static VRGConfig defaults(Path serverDirectory) {
        return new VRGConfig(
                true, true, true, true, true, true,
                ScanDecision.QUARANTINE, ScanDecision.BLOCK, ScanDecision.QUARANTINE,
                ScanDecision.QUARANTINE,
                ArchiveLimits.defaults(), 512, 200_000, 2, 128, Duration.ofSeconds(30),
                true, 90, false, false, "127.0.0.1", 0, "", serverDirectory);
    }

    /** Loads and validates configuration; an invalid file is a startup failure, never a bypass. */
    public static VRGConfig load(Path serverDirectory, Properties serverProperties) {
        Properties merged = new Properties();
        Path file = serverDirectory.resolve(VRGConstants.CONFIG_FILE);
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                merged.load(in);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read " + file + ": " + e.getMessage(), e);
            }
        }
        if (serverProperties != null) {
            for (String name : serverProperties.stringPropertyNames()) {
                if (name.startsWith("vrg.")) {
                    merged.setProperty(name, serverProperties.getProperty(name));
                }
            }
        }
        VRGConfig base = defaults(serverDirectory);
        ArchiveLimits limits = new ArchiveLimits(
                longVal(merged, "vrg.archive.max-pack-bytes", base.limits.maxPackBytes()),
                longVal(merged, "vrg.archive.max-archive-bytes", base.limits.maxArchiveBytes()),
                intVal(merged, "vrg.archive.max-entries", base.limits.maxEntries()),
                longVal(merged, "vrg.archive.max-uncompressed-bytes", base.limits.maxUncompressedBytes()),
                longVal(merged, "vrg.archive.max-entry-bytes", base.limits.maxEntryBytes()),
                longVal(merged, "vrg.archive.max-compression-ratio", base.limits.maxCompressionRatio()),
                intVal(merged, "vrg.archive.max-path-depth", base.limits.maxPathDepth()),
                intVal(merged, "vrg.archive.max-path-length", base.limits.maxPathLength()),
                intVal(merged, "vrg.archive.max-inspection-bytes", base.limits.maxInspectionBytes()));
        return new VRGConfig(
                bool(merged, "vrg.enabled", base.enabled()),
                bool(merged, "vrg.scan-on-intake", base.scanOnIntake()),
                bool(merged, "vrg.scan-on-registration", base.scanOnRegistration()),
                bool(merged, "vrg.scan-on-download", base.scanOnDownload()),
                bool(merged, "vrg.scan-on-distribution", base.scanOnDistribution()),
                bool(merged, "vrg.rescan-on-rule-update", base.rescanOnRuleUpdate()),
                decision(merged, "vrg.suspicious-action", base.suspiciousAction()),
                decision(merged, "vrg.malicious-action", base.maliciousAction()),
                decision(merged, "vrg.unsupported-action", base.unsupportedAction()),
                decision(merged, "vrg.scan-failure-action", base.scanFailureAction()),
                limits,
                intVal(merged, "vrg.max-font-tables", base.maxFontTables()),
                longVal(merged, "vrg.max-font-instructions", base.maxFontInstructions()),
                intVal(merged, "vrg.worker-threads", base.workerThreads()),
                intVal(merged, "vrg.queue-capacity", base.queueCapacity()),
                Duration.ofSeconds(longVal(merged, "vrg.scan-timeout-seconds", base.scanTimeout().toSeconds())),
                bool(merged, "vrg.cache-enabled", base.cacheEnabled()),
                intVal(merged, "vrg.quarantine-retention-days", base.quarantineRetentionDays()),
                bool(merged, "vrg.native-acceleration", base.nativeAccelerationEnabled()),
                bool(merged, "vrg.allow-private-urls", base.allowPrivateNetworkUrls()),
                text(merged, "vrg.distribution.bind-address", base.distributionBindAddress()),
                intVal(merged, "vrg.distribution.port", base.distributionPort()),
                text(merged, "vrg.distribution.public-base-url", base.distributionPublicBaseUrl()),
                serverDirectory);
    }

    private static String text(Properties p, String key, String fallback) {
        String value = p.getProperty(key);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static boolean bool(Properties p, String key, boolean fallback) {
        String value = p.getProperty(key);
        return value == null || value.isBlank() ? fallback : Boolean.parseBoolean(value.trim());
    }

    private static int intVal(Properties p, String key, int fallback) {
        String value = p.getProperty(key);
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be an integer");
        }
    }

    private static long longVal(Properties p, String key, long fallback) {
        String value = p.getProperty(key);
        if (value == null || value.isBlank()) return fallback;
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a long");
        }
    }

    private static ScanDecision decision(Properties p, String key, ScanDecision fallback) {
        String value = p.getProperty(key);
        return value == null || value.isBlank() ? fallback : ScanDecision.valueOf(value.trim().toUpperCase());
    }
}
