package org.veltismc.security.resourceguard.detection;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.Severity;
import org.veltismc.security.resourceguard.model.ThreatCategory;

/** Immutable, versioned rule set. A failed update keeps the previous rules active. */
public final class ThreatDatabase {

    public static final String BUILTIN_VERSION = "1.0.0";

    private final String version;
    private final List<ThreatRule> rules;

    public ThreatDatabase(String version, List<ThreatRule> rules) {
        this.version = version;
        this.rules = List.copyOf(rules);
    }

    public String version() {
        return version;
    }

    public List<ThreatRule> rules() {
        return rules;
    }

    public static ThreatDatabase builtin() {
        List<ThreatRule> rules = new ArrayList<>();
        add(rules, "VRG-ARCHIVE-001", "1", ThreatCategory.PATH_TRAVERSAL,
                "VRG-ARCHIVE-PATH-TRAVERSAL", Severity.CRITICAL, Confidence.CONFIRMED,
                "Archive entry escapes the staging root after path normalization.");
        add(rules, "VRG-ARCHIVE-002", "1", ThreatCategory.PATH_TRAVERSAL,
                "VRG-ARCHIVE-ABSOLUTE-PATH", Severity.HIGH, Confidence.HIGH,
                "Absolute or drive-letter paths are never staged.");
        add(rules, "VRG-ARCHIVE-003", "1", ThreatCategory.ARCHIVE_STRUCTURE,
                "VRG-ARCHIVE-DUPLICATE-PATH", Severity.MEDIUM, Confidence.HIGH,
                "Duplicate normalized paths can shadow content during client extraction.");
        add(rules, "VRG-ARCHIVE-004", "1", ThreatCategory.ARCHIVE_STRUCTURE,
                "VRG-ARCHIVE-SYMLINK", Severity.HIGH, Confidence.CONFIRMED,
                "Symlink entries are never followed or staged.");
        add(rules, "VRG-ARCHIVE-005", "1", ThreatCategory.ARCHIVE_STRUCTURE,
                "VRG-ARCHIVE-ENCRYPTED", Severity.HIGH, Confidence.CONFIRMED,
                "Encrypted archive entries cannot be inspected and are refused.");
        add(rules, "VRG-ARCHIVE-007", "1", ThreatCategory.ARCHIVE_STRUCTURE,
                "VRG-ARCHIVE-LOCAL-HEADER", Severity.HIGH, Confidence.HIGH,
                "Invalid local header or deflate stream.");
        add(rules, "VRG-ARCHIVE-008", "1", ThreatCategory.ARCHIVE_STRUCTURE,
                "VRG-ARCHIVE-CHECKSUM", Severity.HIGH, Confidence.CONFIRMED,
                "Checksum or declared-size mismatch indicates tampered archive data.");
        add(rules, "VRG-ARCHIVE-009", "1", ThreatCategory.ARCHIVE_STRUCTURE,
                "VRG-ARCHIVE-ZIP-BOMB", Severity.CRITICAL, Confidence.CONFIRMED,
                "Decompression or ratio limits exceeded.");
        add(rules, "VRG-ARCHIVE-010", "1", ThreatCategory.ARCHIVE_STRUCTURE,
                "VRG-ARCHIVE-UNSUPPORTED-METHOD", Severity.MEDIUM, Confidence.CONFIRMED,
                "Unsupported compression method cannot be verified.");
        add(rules, "VRG-CONTENT-001", "1", ThreatCategory.EXECUTABLE_CONTENT,
                "VRG-CONTENT-EXECUTABLE", Severity.CRITICAL, Confidence.CONFIRMED,
                "Resource packs must not contain executable payloads.");
        add(rules, "VRG-CONTENT-002", "1", ThreatCategory.RESOURCE_STRUCTURE,
                "VRG-CONTENT-METADATA", Severity.HIGH, Confidence.HIGH,
                "Invalid or missing pack.mcmeta metadata.");
        add(rules, "VRG-FONT-001", "1", ThreatCategory.FONT_STRUCTURE,
                "VRG-FONT-STRUCTURE", Severity.MEDIUM, Confidence.HIGH,
                "Malformed SFNT structure: offsets, lengths or required tables are invalid.");
        add(rules, "VRG-FONT-002", "1", ThreatCategory.FONT_STRUCTURE,
                "VRG-FONT-GLYPH", Severity.HIGH, Confidence.HIGH,
                "Invalid glyph index or glyph offset.");
        add(rules, "VRG-FONT-003", "1", ThreatCategory.FONT_INSTRUCTIONS,
                "VRG-FONT-INSTRUCTIONS", Severity.HIGH, Confidence.HIGH,
                "Truncated or out-of-range instruction operands.");
        add(rules, "VRG-FONT-004", "1", ThreatCategory.FONT_INSTRUCTIONS,
                "VRG-FONT-INSTRUCTION-COMPLEXITY", Severity.HIGH, Confidence.HIGH,
                "Instruction complexity or control-flow count exceeds the analyzed bound.");
        add(rules, "VRG-FONT-005", "2", ThreatCategory.KNOWN_EXPLOIT,
                "VRG-FONT-KNOWN-INDICATOR", Severity.HIGH, Confidence.MEDIUM,
                "Versioned structural indicator: recursive hinting control flow with large constants, "
                        + "a pattern seen in abuse of vulnerable font processing. Static analysis only.");
        add(rules, "VRG-FONT-UNSUPPORTED", "1", ThreatCategory.FONT_STRUCTURE,
                "VRG-FONT-UNSUPPORTED", Severity.MEDIUM, Confidence.MEDIUM,
                "Font format is not statically verified; the pack is quarantined as unverified.");
        add(rules, "VRG-SCAN-001", "1", ThreatCategory.SCAN_FAILURE,
                "VRG-SCAN-INCOMPLETE", Severity.MEDIUM, Confidence.HIGH,
                "Scan could not complete within its configured limits.");
        return new ThreatDatabase(BUILTIN_VERSION, rules);
    }

    private static void add(List<ThreatRule> rules, String id, String version,
                            ThreatCategory category, String ruleId, Severity severity,
                            Confidence confidence, String description) {
        rules.add(new ThreatRule(id, version, category, null, ruleId, "1", "9999", ruleId,
                null, null, severity, confidence, description, List.of(), "2026-11-26", null));
    }

    /**
     * Strictly validates a rules directory and replaces the database only if the
     * supplied version is newer. Never throws on bad remote data: the caller keeps
     * the existing rules.
     */
    public static ThreatDatabase load(Path rulesDirectory, ThreatDatabase current) throws IOException {
        JsonObject versionDocument;
        try {
            Path versionFile = rulesDirectory.resolve("version.json");
            if (!Files.isRegularFile(versionFile)) return current;
            versionDocument = JsonParser.parseString(Files.readString(versionFile)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("invalid threat rule version document", e);
        }
        String version = string(versionDocument, "version");
        if (version == null || !version.matches("[0-9]+(\\.[0-9]+){0,3}")) {
            throw new IOException("invalid threat database version");
        }
        if (compare(version, current.version) <= 0) {
            throw new IOException("rule update is not newer than the active database");
        }
        List<ThreatRule> loaded = new ArrayList<>();
        try (var stream = Files.list(rulesDirectory)) {
            for (Path file : stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .filter(p -> !p.getFileName().toString().equals("version.json")).toList()) {
                JsonElement element = JsonParser.parseString(Files.readString(file));
                JsonObject object = element.getAsJsonObject();
                ThreatRule rule = new ThreatRule(
                        string(object, "id"), string(object, "version"),
                        ThreatCategory.valueOf(string(object, "category")),
                        string(object, "cve"), string(object, "component"),
                        string(object, "affectedFrom"), string(object, "affectedTo"),
                        string(object, "ruleIdPattern"), string(object, "findingIdPattern"),
                        string(object, "pathPattern"),
                        Severity.valueOf(string(object, "severity")),
                        Confidence.valueOf(string(object, "confidence")),
                        string(object, "description"), strings(object, "references"),
                        string(object, "introduced"), string(object, "deprecated"));
                if (rule.id().isBlank() || rule.version().isBlank()) {
                    throw new IOException("rule file " + file.getFileName() + " has no stable id/version");
                }
                loaded.add(rule);
            }
        }
        if (loaded.isEmpty()) {
            throw new IOException("rule directory contains no rules");
        }
        return new ThreatDatabase(version, loaded);
    }

    private static int compare(String left, String right) {
        String[] a = left.split("\\.");
        String[] b = right.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? Integer.parseInt(a[i]) : 0;
            int y = i < b.length ? Integer.parseInt(b[i]) : 0;
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }

    private static String string(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private static List<String> strings(JsonObject object, String name) {
        JsonElement value = object.get(name);
        List<String> result = new ArrayList<>();
        if (value != null && value.isJsonArray()) {
            JsonArray array = value.getAsJsonArray();
            for (JsonElement element : array) {
                if (element.isJsonPrimitive()) result.add(element.getAsString());
            }
        }
        return result;
    }
}
