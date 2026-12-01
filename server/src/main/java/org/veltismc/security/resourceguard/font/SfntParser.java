package org.veltismc.security.resourceguard.font;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.inspection.InspectionContext;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/** Bounded SFNT container parser. Does not render or execute anything. */
public final class SfntParser {

    public record Result(String format, Map<String, FontTable> tables, byte[] raw,
                         boolean collection, long baseOffset) {
    }

    private final InspectionContext context;
    private final VRGConfig config;

    public SfntParser(InspectionContext context) {
        this.context = context;
        this.config = context.config();
    }

    /** Returns null when the container cannot be parsed safely. */
    public Result parse(byte[] data, String path) {
        if (data.length < 12) {
            finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, 0,
                    "font file is truncated", "VRG-FONT-STRUCTURE");
            return null;
        }
        long signature = u32(data, 0);
        boolean collection = signature == 0x74746366L; // 'ttcf'
        long base = 0;
        String format;
        if (collection) {
            if (data.length < 16) {
                finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, 0,
                        "truncated font collection header", "VRG-FONT-STRUCTURE");
                return null;
            }
            int fontCount = (int) u32(data, 8);
            if (fontCount < 1 || fontCount > 64 || 12L + 4L * fontCount > data.length) {
                finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, 8,
                        "invalid font collection directory", "VRG-FONT-STRUCTURE");
                return null;
            }
            if (fontCount > 1) {
                context.add(new DetectionFinding("VRG-FONT-UNSUPPORTED", Severity.MEDIUM,
                        Confidence.MEDIUM, path, 8,
                        "multi-font collections are left unverified", "VRG-FONT-UNSUPPORTED"));
            }
            base = u32(data, 12);
            if (base + 12 > data.length) {
                finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, 12,
                        "font collection offset is out of bounds", "VRG-FONT-STRUCTURE");
                return null;
            }
            format = "TrueType Collection";
        } else if (signature == 0x00010000L || signature == 0x74727565L || signature == 0x74797031L) {
            format = "TrueType";
        } else if (signature == 0x4F54544FL) { // OTTO
            format = "OpenType/CFF";
        } else {
            context.add(new DetectionFinding("VRG-FONT-UNSUPPORTED", Severity.MEDIUM,
                    Confidence.MEDIUM, path, 0,
                    "unsupported SFNT signature; font left unverified", "VRG-FONT-UNSUPPORTED"));
            return null;
        }

        int tableCount = (int) ((data[(int) base + 4] & 0xFF) << 8) | (data[(int) base + 5] & 0xFF);
        if (tableCount < 1 || tableCount > config.maxFontTables()) {
            finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, base + 4,
                    "invalid SFNT table count " + tableCount, "VRG-FONT-STRUCTURE");
            return null;
        }
        long directoryEnd = base + 12L + 16L * tableCount;
        if (directoryEnd > data.length) {
            finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, base + 4,
                    "SFNT table directory extends past the file", "VRG-FONT-STRUCTURE");
            return null;
        }
        Map<String, FontTable> tables = new LinkedHashMap<>();
        long maxTableBytes = Math.min(config.limits().maxEntryBytes(), 32L * 1024 * 1024);
        long tableBudget = Math.min(config.limits().maxInspectionBytes(), 64L * 1024 * 1024);
        long retained = 0;
        for (int i = 0; i < tableCount; i++) {
            context.checkActive();
            int p = (int) (base + 12L + 16L * i);
            StringBuilder tag = new StringBuilder(4);
            for (int j = 0; j < 4; j++) {
                char c = (char) (data[p + j] & 0xFF);
                if (c < 0x20 || c > 0x7E) {
                    finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, p + j,
                            "non-printable SFNT table tag", "VRG-FONT-STRUCTURE");
                }
                tag.append(c);
            }
            long offset = u32(data, p + 8);
            long length = u32(data, p + 12);
            if (length > maxTableBytes) {
                finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, p + 12,
                        "SFNT table '" + tag + "' exceeds the table size limit", "VRG-FONT-STRUCTURE");
                continue;
            }
            if (offset > data.length || length > data.length - offset) {
                finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, p + 8,
                        "SFNT table '" + tag + "' has invalid offset or length", "VRG-FONT-STRUCTURE");
                continue;
            }
            if (offset < directoryEnd) {
                finding("VRG-FONT-001", Severity.LOW, Confidence.MEDIUM, path, p + 8,
                        "SFNT table '" + tag + "' overlaps the table directory", "VRG-FONT-STRUCTURE");
            }
            if (length > tableBudget - retained) {
                finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, p + 12,
                        "aggregate font table byte budget exhausted", "VRG-FONT-STRUCTURE");
                continue;
            }
            byte[] copy = new byte[(int) length];
            System.arraycopy(data, (int) offset, copy, 0, copy.length);
            retained += length;
            tables.put(tag.toString().trim(), new FontTable(tag.toString(), offset, copy.length, copy));
        }
        return new Result(format, tables, data, collection, base);
    }

    private void finding(String id, Severity severity, Confidence confidence, String path,
                         long offset, String explanation, String ruleId) {
        context.add(new DetectionFinding(id, severity, confidence, path, offset, explanation, ruleId));
    }

    private static long u32(byte[] data, int position) {
        return ((data[position] & 0xFFL) << 24) | ((data[position + 1] & 0xFFL) << 16)
                | ((data[position + 2] & 0xFFL) << 8) | (data[position + 3] & 0xFFL);
    }
}
