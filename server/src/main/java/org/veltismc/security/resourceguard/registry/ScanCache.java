package org.veltismc.security.resourceguard.registry;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.reporting.ReportWriter;
import org.veltismc.security.resourceguard.reporting.ScanReport;

/**
 * Cached decisions are keyed by content hash and every version that can change
 * the verdict. A stale report is never reused, even for identical bytes.
 */
public final class ScanCache {

    private final VRGConfig config;
    private final ReportWriter writer;
    private final ConcurrentHashMap<String, ScanReport> reports = new ConcurrentHashMap<>();

    public ScanCache(VRGConfig config, ReportWriter writer) {
        this.config = config;
        this.writer = writer;
    }

    public void load() {
        reports.clear();
        if (!config.cacheEnabled()) return;
        for (String sha : listStoredHashes()) {
            try {
                ScanReport report = writer.read(sha);
                if (report != null && sha.equals(report.sha256())
                        && report.cachedVersionsMatch(currentVersions())) {
                    reports.put(report.sha256(), report);
                }
            } catch (Exception e) {
                // A corrupt or unreadable report must cause a rescan, never an approval.
            }
        }
    }

    public ScanReport get(String sha256) {
        if (!config.cacheEnabled()) return null;
        ScanReport report = reports.get(sha256);
        return report != null && report.cachedVersionsMatch(currentVersions()) ? report : null;
    }

    public void put(ScanReport report) {
        reports.put(report.sha256(), report);
    }

    public void remove(String sha256) {
        reports.remove(sha256);
    }

    public String[] currentVersions() {
        return new String[]{
                org.veltismc.security.resourceguard.VRGConstants.SCANNER_VERSION,
                org.veltismc.security.resourceguard.VRGConstants.FONT_ANALYZER_VERSION,
                currentThreatVersion,
                org.veltismc.security.resourceguard.VRGConstants.POLICY_VERSION};
    }

    private volatile String currentThreatVersion = org.veltismc.security.resourceguard.detection.ThreatDatabase.BUILTIN_VERSION;

    public void threatVersion(String version) {
        this.currentThreatVersion = version;
    }

    public List<String> listStoredHashes() {
        List<String> hashes = new ArrayList<>();
        try (var stream = java.nio.file.Files.list(writer.directory())) {
            stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .forEach(p -> hashes.add(p.getFileName().toString()
                            .substring(0, p.getFileName().toString().length() - 5)));
        } catch (Exception ignored) {
            // Empty or missing report directory: every pack will be scanned.
        }
        return hashes;
    }

    public int size() {
        return reports.size();
    }
}
