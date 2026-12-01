package org.veltismc.security.resourceguard.font;

import java.util.Map;
import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.inspection.InspectionContext;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/** Structural validation of the TrueType tables Minecraft actually reads. */
public final class TrueTypeAnalyzer {

    private final InspectionContext context;
    private final VRGConfig config;
    private final TrueTypeInstructionAnalyzer instructions;

    public TrueTypeAnalyzer(InspectionContext context) {
        this.context = context;
        this.config = context.config();
        this.instructions = new TrueTypeInstructionAnalyzer(context);
    }

    public FontAnalysisResult analyze(SfntParser.Result font, String path) {
        Map<String, FontTable> tables = font.tables();
        long instructionCount = 0;
        FontTable head = tables.get("head");
        FontTable maxp = tables.get("maxp");
        if (head == null || maxp == null) {
            finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, font.baseOffset(),
                    "required head/maxp tables are missing", "VRG-FONT-STRUCTURE");
            return new FontAnalysisResult(false, font.format(), tables.size(), 0, font.collection());
        }
        if (head.data().length < 54 || head.u32(12) != 0x5F0F3CF5L) {
            finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, head.offset() + 12,
                    "invalid head table or missing magic number", "VRG-FONT-STRUCTURE");
        }
        int unitsPerEm = head.u16(18);
        if (unitsPerEm < 16 || unitsPerEm > 16_384) {
            finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, head.offset() + 18,
                    "head.unitsPerEm out of range", "VRG-FONT-STRUCTURE");
        }
        int locaFormat = head.u16(50);
        if (locaFormat != 0 && locaFormat != 1) {
            finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, head.offset() + 50,
                    "invalid indexToLocFormat", "VRG-FONT-STRUCTURE");
            locaFormat = 0;
        }
        long maxpVersion = maxp.data().length >= 4 ? maxp.u32(0) : 0;
        if (maxpVersion != 0x00010000L && maxpVersion != 0x00005000L) {
            finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, maxp.offset(),
                    "unsupported maxp version", "VRG-FONT-STRUCTURE");
        }
        int numGlyphs = maxp.data().length >= 6 ? maxp.u16(4) : 0;
        if (numGlyphs > 65_535) {
            finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, maxp.offset() + 4,
                    "glyph count exceeds the format limit", "VRG-FONT-STRUCTURE");
            numGlyphs = 0;
        }
        if (numGlyphs > 20_000) {
            context.add(new DetectionFinding("VRG-FONT-UNSUPPORTED", Severity.MEDIUM,
                    Confidence.MEDIUM, path, maxp.offset() + 4,
                    "font has more glyphs than this analyzer verifies", "VRG-FONT-UNSUPPORTED"));
        }

        FontTable loca = tables.get("loca");
        FontTable glyf = tables.get("glyf");
        if (numGlyphs > 0 && (loca == null || glyf == null)) {
            finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, font.baseOffset(),
                    "glyph tables are missing", "VRG-FONT-STRUCTURE");
        } else if (loca != null && glyf != null) {
            int[] offsets = readLoca(loca, numGlyphs, locaFormat, path);
            if (offsets != null) {
                for (int glyph = 0; glyph < numGlyphs && instructionCount < config.maxFontInstructions(); glyph++) {
                    context.checkActive();
                    long start = offsets[glyph];
                    long end = offsets[glyph + 1];
                    if (end < start || end > glyf.data().length) {
                        finding("VRG-FONT-002", Severity.HIGH, Confidence.HIGH, path,
                                loca.offset() + (locaFormat == 0 ? (long) glyph * 2 : (long) glyph * 4),
                                "invalid glyph offsets for glyph " + glyph, "VRG-FONT-GLYPH");
                        continue;
                    }
                    if (end == start) continue;
                    if (end - start < 10) {
                        finding("VRG-FONT-002", Severity.HIGH, Confidence.HIGH, path,
                                glyf.offset() + start, "truncated glyph header for glyph " + glyph,
                                "VRG-FONT-GLYPH");
                        continue;
                    }
                    int contours = signed16(glyf.data(), (int) start);
                    if (contours < -1) {
                        finding("VRG-FONT-002", Severity.HIGH, Confidence.HIGH, path,
                                glyf.offset() + start, "invalid contour count for glyph " + glyph,
                                "VRG-FONT-GLYPH");
                        continue;
                    }
                    if (contours >= 0) {
                        int length = unsigned16(glyf.data(), (int) start + 10);
                        if (length < 0 || start + 12L + length > end) {
                            finding("VRG-FONT-003", Severity.HIGH, Confidence.HIGH, path,
                                    glyf.offset() + start + 10,
                                    "glyph instruction length is out of bounds for glyph " + glyph,
                                    "VRG-FONT-INSTRUCTIONS");
                            continue;
                        }
                        byte[] code = new byte[length];
                        System.arraycopy(glyf.data(), (int) start + 12, code, 0, length);
                        long examined = instructions.analyze(code, "glyf glyph " + glyph,
                                glyf.offset() + start + 12, path);
                        if (examined >= 0) instructionCount += examined;
                    } else {
                        instructionCount += validateComposite(glyf, start, end, numGlyphs, glyph, path);
                    }
                }
            }
        }

        FontTable fpgm = tables.get("fpgm");
        FontTable prep = tables.get("prep");
        FontTable cvt = tables.get("cvt ");
        if (cvt != null && (cvt.data().length & 1) != 0) {
            finding("VRG-FONT-001", Severity.LOW, Confidence.HIGH, path, cvt.offset(),
                    "cvt table has odd length", "VRG-FONT-STRUCTURE");
        }
        if (fpgm != null) {
            long examined = instructions.analyze(fpgm.data(), "fpgm", fpgm.offset(), path);
            if (examined >= 0) instructionCount += examined;
        }
        if (prep != null) {
            long examined = instructions.analyze(prep.data(), "prep", prep.offset(), path);
            if (examined >= 0) instructionCount += examined;
        }
        validateCmap(tables.get("cmap"), path);
        validateName(tables.get("name"), path);
        validateHorizontalMetrics(tables.get("hhea"), tables.get("hmtx"), path);
        FontTable os2 = tables.get("OS/2");
        if (os2 != null && os2.data().length < 78) {
            finding("VRG-FONT-001", Severity.LOW, Confidence.HIGH, path, os2.offset(),
                    "OS/2 table is shorter than required", "VRG-FONT-STRUCTURE");
        }
        return new FontAnalysisResult(true, font.format(), tables.size(), instructionCount,
                font.collection());
    }

    private int[] readLoca(FontTable loca, int numGlyphs, int format, String path) {
        long required = (long) (numGlyphs + 1) * (format == 0 ? 2L : 4L);
        if (required > loca.data().length) {
            finding("VRG-FONT-002", Severity.HIGH, Confidence.HIGH, path, loca.offset(),
                    "loca table is too short for the glyph count", "VRG-FONT-GLYPH");
            return null;
        }
        int[] offsets = new int[numGlyphs + 1];
        long previous = -1;
        for (int i = 0; i <= numGlyphs; i++) {
            long value = format == 0
                    ? (long) unsigned16(loca.data(), i * 2) * 2
                    : loca.u32(i * 4);
            if (value < previous || value > Integer.MAX_VALUE) {
                finding("VRG-FONT-002", Severity.HIGH, Confidence.HIGH, path,
                        loca.offset() + (format == 0 ? (long) i * 2 : (long) i * 4),
                        "non-monotonic or overflowing glyph offset", "VRG-FONT-GLYPH");
                return null;
            }
            offsets[i] = (int) value;
            previous = value;
        }
        return offsets;
    }

    private long validateComposite(FontTable glyf, long start, long end, int numGlyphs,
                                   int glyph, String path) {
        int p = (int) start + 10;
        int components = 0;
        boolean hasInstructions = false;
        while (p + 4 <= end && components < 256) {
            int flags = unsigned16(glyf.data(), p);
            int glyphIndex = unsigned16(glyf.data(), p + 1);
            if (glyphIndex >= numGlyphs) {
                finding("VRG-FONT-002", Severity.HIGH, Confidence.HIGH, path, glyf.offset() + p + 2,
                        "composite glyph references invalid glyph index " + glyphIndex,
                        "VRG-FONT-GLYPH");
                return 0;
            }
            p += 4 + (((flags & 0x0001) != 0) ? 4 : 2);
            if ((flags & 0x0008) != 0) p += 2;
            else if ((flags & 0x0040) != 0) p += 4;
            else if ((flags & 0x0080) != 0) p += 8;
            components++;
            hasInstructions = (flags & 0x0100) != 0;
            if ((flags & 0x0020) == 0) break;
        }
        if (components >= 256) {
            finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, glyf.offset() + start,
                    "composite glyph has excessive components", "VRG-FONT-STRUCTURE");
            return 0;
        }
        if (!hasInstructions || p + 2 > end) return 0;
        int length = unsigned16(glyf.data(), p);
        p += 2;
        if (p + length > end) {
            finding("VRG-FONT-003", Severity.HIGH, Confidence.HIGH, path, glyf.offset() + p,
                    "composite glyph instruction length is out of bounds for glyph " + glyph,
                    "VRG-FONT-INSTRUCTIONS");
            return 0;
        }
        byte[] code = new byte[length];
        System.arraycopy(glyf.data(), p, code, 0, length);
        return instructions.analyze(code, "glyf composite glyph " + glyph, glyf.offset() + p, path);
    }

    private void validateCmap(FontTable cmap, String path) {
        if (cmap == null || cmap.data().length < 4) return;
        int tables = cmap.u16(2);
        if (4L + 8L * tables > cmap.data().length) {
            finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, cmap.offset() + 2,
                    "cmap directory is out of bounds", "VRG-FONT-STRUCTURE");
            return;
        }
        for (int i = 0; i < tables; i++) {
            int p = 4 + i * 8;
            long offset = cmap.u32(p + 4);
            if (offset + 2 > cmap.data().length) {
                finding("VRG-FONT-001", Severity.HIGH, Confidence.HIGH, path, cmap.offset() + p + 4,
                        "cmap subtable offset is out of bounds", "VRG-FONT-STRUCTURE");
                continue;
            }
            int format = cmap.u16((int) offset);
            long length = switch (format) {
                case 0, 2, 4, 6 -> format == 0 ? cmap.data().length - offset : cmap.u16((int) offset + 2);
                case 12, 13 -> offset + 12 <= cmap.data().length ? cmap.u32((int) offset + 4) : -1;
                default -> -1;
            };
            if (length < 4 || offset > cmap.data().length || length > cmap.data().length - offset) {
                finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, cmap.offset() + offset,
                        "cmap subtable has invalid length", "VRG-FONT-STRUCTURE");
            }
        }
    }

    private void validateName(FontTable name, String path) {
        if (name == null || name.data().length < 6) return;
        int count = name.u16(2);
        int stringOffset = name.u16(4);
        if (6L + 12L * count > name.data().length) {
            finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, name.offset() + 2,
                    "name record directory is out of bounds", "VRG-FONT-STRUCTURE");
            return;
        }
        for (int i = 0; i < count; i++) {
            int p = 6 + i * 12;
            int length = name.u16(p + 8);
            int offset = name.u16(p + 10);
            if (stringOffset + (long) offset + length > name.data().length) {
                finding("VRG-FONT-001", Severity.LOW, Confidence.HIGH, path, name.offset() + p,
                        "name record string is out of bounds", "VRG-FONT-STRUCTURE");
            }
        }
    }

    private void validateHorizontalMetrics(FontTable hhea, FontTable hmtx, String path) {
        if (hhea == null || hmtx == null) return;
        if (hhea.data().length < 36) {
            finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, hhea.offset(),
                    "hhea table is truncated", "VRG-FONT-STRUCTURE");
            return;
        }
        int metrics = hhea.u16(34);
        if (metrics < 1 || (long) metrics * 4 > hmtx.data().length) {
            finding("VRG-FONT-001", Severity.MEDIUM, Confidence.HIGH, path, hhea.offset() + 34,
                    "numberOfHMetrics does not fit the hmtx table", "VRG-FONT-STRUCTURE");
        }
    }

    private void finding(String id, Severity severity, Confidence confidence, String path,
                         long offset, String explanation, String ruleId) {
        context.add(new DetectionFinding(id, severity, confidence, path, offset, explanation, ruleId));
    }

    private static int unsigned16(byte[] data, int position) {
        return ((data[position] & 0xFF) << 8) | (data[position + 1] & 0xFF);
    }

    private static int signed16(byte[] data, int position) {
        return (short) unsigned16(data, position);
    }
}
