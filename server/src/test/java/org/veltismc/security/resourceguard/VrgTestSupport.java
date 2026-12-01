package org.veltismc.security.resourceguard;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.veltismc.security.resourceguard.archive.ArchiveInspector;
import org.veltismc.security.resourceguard.archive.ArchiveLimits;
import org.veltismc.security.resourceguard.detection.ThreatDatabase;
import org.veltismc.security.resourceguard.detection.ThreatDetector;
import org.veltismc.security.resourceguard.inspection.InspectionContext;
import org.veltismc.security.resourceguard.inspection.ResourcePackInspector;
import org.veltismc.security.resourceguard.intake.ResourcePackSource;
import org.veltismc.security.resourceguard.intake.StagedContent;
import org.veltismc.security.resourceguard.model.ScanDecision;
import org.veltismc.security.resourceguard.policy.PolicyEngine;
import org.veltismc.security.resourceguard.policy.RiskEngine;
import org.veltismc.security.resourceguard.reporting.ScanReport;

/** Shared fixtures for the VRG adversarial suite. */
final class VrgTestSupport {

    private VrgTestSupport() {
    }

    static final byte[] VALID_META = ("{\"pack\":{\"pack_format\":15,"
            + "\"description\":\"VRG test\"}}").getBytes(StandardCharsets.UTF_8);

    static VRGConfig config(Path directory) {
        return config(directory, ArchiveLimits.defaults(), false,
                VRGConfig.defaults(directory).workerThreads(),
                VRGConfig.defaults(directory).queueCapacity(),
                VRGConfig.defaults(directory).maxFontInstructions());
    }

    static VRGConfig config(Path directory, ArchiveLimits limits, boolean allowPrivateUrls) {
        return config(directory, limits, allowPrivateUrls, 2, 128, 200_000);
    }

    static VRGConfig config(Path directory, ArchiveLimits limits, boolean allowPrivateUrls,
                            int workers, int queue, long maxFontInstructions) {
        VRGConfig base = VRGConfig.defaults(directory);
        return new VRGConfig(base.enabled(), base.scanOnIntake(), base.scanOnRegistration(),
                base.scanOnDownload(), base.scanOnDistribution(), base.rescanOnRuleUpdate(),
                base.suspiciousAction(), base.maliciousAction(), base.unsupportedAction(),
                base.scanFailureAction(), limits, base.maxFontTables(), maxFontInstructions,
                workers, queue, base.scanTimeout(), base.cacheEnabled(),
                base.quarantineRetentionDays(), base.nativeAccelerationEnabled(),
                allowPrivateUrls, "127.0.0.1", 0, "", directory);
    }

    static VRGConfig disableIntakeScan(VRGConfig base) {
        return new VRGConfig(base.enabled(), false, base.scanOnRegistration(),
                base.scanOnDownload(), base.scanOnDistribution(), base.rescanOnRuleUpdate(),
                base.suspiciousAction(), base.maliciousAction(), base.unsupportedAction(),
                base.scanFailureAction(), base.limits(), base.maxFontTables(),
                base.maxFontInstructions(), base.workerThreads(), base.queueCapacity(),
                base.scanTimeout(), base.cacheEnabled(), base.quarantineRetentionDays(),
                base.nativeAccelerationEnabled(), base.allowPrivateNetworkUrls(),
                base.distributionBindAddress(), base.distributionPort(),
                base.distributionPublicBaseUrl(), base.serverDirectory());
    }

    static byte[] zip(String name, byte[] content) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put(name, content);
        return zip(entries);
    }

    static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    static byte[] readablePack() throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("pack.mcmeta", VALID_META);
        entries.put("assets/vrg/lang/en_us.json", "{\"x\":\"y\"}".getBytes(StandardCharsets.UTF_8));
        return zip(entries);
    }

    /** A quarantined-but-reviewable pack: structurally valid but missing metadata. */
    static byte[] suspiciousPack() throws IOException {
        return zip("assets/vrg/lang/en_us.json", "{\"x\":\"y\"}".getBytes(StandardCharsets.UTF_8));
    }

    static StagedContent stage(VRGConfig config, byte[] bytes) throws IOException {
        return StagedContent.stage(bytes,
                config.serverDirectory().resolve(VRGConstants.STAGED_DIR),
                ResourcePackSource.ADMIN_UPLOAD, "fixture", VRGConstants.SCANNER_VERSION,
                config.limits().maxPackBytes());
    }

    static ScanReport scan(VRGConfig config, StagedContent staged) {
        InspectionContext context = new InspectionContext(config);
        ArchiveInspector.Result archive = new ArchiveInspector(context).inspect(staged);
        new ResourcePackInspector(context).inspect(archive);
        new ThreatDetector(ThreatDatabase.builtin()).detect(context, Instant.now().toString());
        var classification = new RiskEngine().classify(context.findings());
        var decision = new PolicyEngine().decide(classification, config);
        return new ScanReport(staged.sha256(), staged.size(), staged.identity().source(),
                staged.identity().sourceId(), staged.identity().intakeTimestamp(), Instant.now(),
                VRGConstants.SCANNER_VERSION, VRGConstants.FONT_ANALYZER_VERSION,
                ThreatDatabase.BUILTIN_VERSION, VRGConstants.POLICY_VERSION,
                classification, decision, context.findings(), "test scan", 0);
    }

    static ScanReport report(String sha, String rules, ScanDecision decision) {
        return new ScanReport(sha, 10, ResourcePackSource.ADMIN_UPLOAD, "fixture",
                Instant.now(), Instant.now(), VRGConstants.SCANNER_VERSION,
                VRGConstants.FONT_ANALYZER_VERSION, rules, VRGConstants.POLICY_VERSION,
                org.veltismc.security.resourceguard.model.RiskClassification.CLEAN,
                decision, java.util.List.of(), "fixture", Duration.ZERO.toMillis());
    }

    static String sha256(byte[] bytes) {
        return hex(digest("SHA-256", bytes));
    }

    static String sha1(byte[] bytes) {
        return hex(digest("SHA-1", bytes));
    }

    static String sha(String repeatedDigit) {
        return repeatedDigit.repeat(64);
    }

    static byte[] setZipFlags(byte[] zip, int flags) {
        patchZip(zip, 0x04034B50L, 6, flags, true);
        patchZip(zip, 0x02014B50L, 8, flags, true);
        return zip;
    }

    static byte[] setCentralCrc(byte[] zip, long crc) {
        patchZip(zip, 0x02014B50L, 16, (int) crc, false);
        return zip;
    }

    static byte[] renameNthCentralEntry(byte[] zip, int index, String name) {
        int seen = 0;
        byte[] replacement = name.getBytes(StandardCharsets.UTF_8);
        for (int position = 0; position + 46 <= zip.length; position++) {
            if (u32(zip, position) != 0x02014B50L) continue;
            if (seen++ != index) continue;
            int length = (zip[position + 28] & 0xFF) | ((zip[position + 29] & 0xFF) << 8);
            if (length != replacement.length) {
                throw new IllegalArgumentException("replacement name must have the same length");
            }
            System.arraycopy(replacement, 0, zip, position + 46, replacement.length);
            return zip;
        }
        throw new IllegalArgumentException("central directory entry not found");
    }

    private static void patchZip(byte[] zip, long signature, int offset, int value, boolean twoBytes) {
        for (int position = 0; position + 46 <= zip.length; position++) {
            if (u32(zip, position) != signature) continue;
            if (twoBytes) {
                zip[position + offset] = (byte) value;
                zip[position + offset + 1] = (byte) (value >>> 8);
            } else {
                writeU32(zip, position + offset, value);
            }
            return;
        }
        throw new IllegalArgumentException("ZIP signature not found");
    }

    private static long u32(byte[] data, int position) {
        return (data[position] & 0xFFL)
                | ((data[position + 1] & 0xFFL) << 8)
                | ((data[position + 2] & 0xFFL) << 16)
                | ((data[position + 3] & 0xFFL) << 24);
    }

    private static void writeU32(byte[] data, int position, int value) {
        data[position] = (byte) value;
        data[position + 1] = (byte) (value >>> 8);
        data[position + 2] = (byte) (value >>> 16);
        data[position + 3] = (byte) (value >>> 24);
    }

    private static byte[] digest(String algorithm, byte[] bytes) {
        try {
            return MessageDigest.getInstance(algorithm).digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            out.append(Character.forDigit((value >> 4) & 0xF, 16));
            out.append(Character.forDigit(value & 0xF, 16));
        }
        return out.toString();
    }
}
