package org.veltismc.security.resourceguard.archive;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import org.veltismc.security.resourceguard.intake.StagedContent;
import org.veltismc.security.resourceguard.inspection.InspectionContext;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/**
 * Bounded ZIP parser. It reads the central directory and local headers directly
 * and inflates entries into small buffers. Nothing is extracted to disk and no
 * entry is ever executed or followed as a link.
 */
public final class ArchiveInspector {

    private static final long LOCAL_SIGNATURE = 0x04034B50L;
    private static final long CENTRAL_SIGNATURE = 0x02014B50L;
    private static final long EOCD_SIGNATURE = 0x06054B50L;

    public record Entry(String name, byte[] content, boolean truncated, long offset,
                        long crc, int method) {
    }

    public record Result(boolean usable, List<Entry> entries, long uncompressedTotal) {
    }

    private final InspectionContext context;
    private final ArchiveLimits limits;

    public ArchiveInspector(InspectionContext context) {
        this.context = context;
        this.limits = context.config().limits();
    }

    public Result inspect(StagedContent staged) {
        byte[] data;
        try {
            data = staged.bytes();
        } catch (IOException e) {
            finding("VRG-ARCH-006", Severity.MEDIUM, Confidence.HIGH, "<archive>", 0,
                    "archive could not be read: " + e.getMessage(), "VRG-ARCHIVE-MALFORMED");
            return new Result(false, List.of(), 0);
        }
        if (data.length > limits.maxArchiveBytes()) {
            finding("VRG-ARCH-009", Severity.CRITICAL, Confidence.CONFIRMED, "<archive>", 0,
                    "archive size " + data.length + " exceeds limit " + limits.maxArchiveBytes(),
                    "VRG-ARCHIVE-ZIP-BOMB");
            return new Result(false, List.of(), 0);
        }
        if (data.length < 22) {
            finding("VRG-ARCH-006", Severity.MEDIUM, Confidence.HIGH, "<archive>", 0,
                    "file is too small to contain a ZIP end-of-central-directory record",
                    "VRG-ARCHIVE-MALFORMED");
            return new Result(false, List.of(), 0);
        }

        int eocd = findEocd(data);
        if (eocd < 0) {
            finding("VRG-ARCH-006", Severity.MEDIUM, Confidence.HIGH, "<archive>", data.length - 22,
                    "malformed or missing central directory", "VRG-ARCHIVE-MALFORMED");
            return new Result(false, List.of(), 0);
        }
        int disk = u16(data, eocd + 4);
        int cdDisk = u16(data, eocd + 6);
        int entriesThisDisk = u16(data, eocd + 8);
        int totalEntries = u16(data, eocd + 10);
        long cdSize = u32(data, eocd + 12);
        long cdOffset = u32(data, eocd + 16);

        if ((disk != 0 || cdDisk != 0 || entriesThisDisk != totalEntries)
                || totalEntries == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
            finding("VRG-ARCH-006", Severity.MEDIUM, Confidence.HIGH, "<archive>", eocd,
                    "multi-disk or ZIP64 archives are not supported", "VRG-ARCHIVE-MALFORMED");
            return new Result(false, List.of(), 0);
        }
        if (totalEntries > limits.maxEntries()) {
            finding("VRG-ARCH-011", Severity.HIGH, Confidence.CONFIRMED, "<archive>", eocd,
                    "entry count " + totalEntries + " exceeds limit " + limits.maxEntries(),
                    "VRG-ARCHIVE-STRUCTURE");
            return new Result(false, List.of(), 0);
        }
        if (cdOffset > eocd || cdSize > eocd - cdOffset
                || cdSize < (long) totalEntries * 46L) {
            finding("VRG-ARCH-006", Severity.MEDIUM, Confidence.HIGH, "<archive>", eocd,
                    "central directory boundaries are invalid", "VRG-ARCHIVE-MALFORMED");
            return new Result(false, List.of(), 0);
        }

        List<CentralEntry> central = new ArrayList<>(totalEntries);
        Set<String> normalized = new HashSet<>();
        Set<String> caseInsensitive = new HashSet<>();
        long totalUncompressed = 0;
        long cdPos = cdOffset;
        long cdEnd = cdOffset + cdSize;
        boolean structuralFailure = false;

        for (int i = 0; i < totalEntries; i++) {
            context.checkActive();
            if (cdPos + 46 > cdEnd) {
                finding("VRG-ARCH-006", Severity.MEDIUM, Confidence.HIGH, "<archive>", cdPos,
                        "central directory ended before all entries were read", "VRG-ARCHIVE-MALFORMED");
                structuralFailure = true;
                break;
            }
            int p = (int) cdPos;
            if (u32(data, p) != CENTRAL_SIGNATURE) {
                finding("VRG-ARCH-006", Severity.MEDIUM, Confidence.HIGH, "<archive>", p,
                        "invalid central directory signature", "VRG-ARCHIVE-MALFORMED");
                structuralFailure = true;
                break;
            }
            int flags = u16(data, p + 8);
            int method = u16(data, p + 10);
            long crc = u32(data, p + 16);
            long compressed = u32(data, p + 20);
            long uncompressed = u32(data, p + 24);
            int nameLen = u16(data, p + 28);
            int extraLen = u16(data, p + 30);
            int commentLen = u16(data, p + 32);
            int diskStart = u16(data, p + 34);
            long external = u32(data, p + 38);
            long localOffset = u32(data, p + 42);
            long next = cdPos + 46L + nameLen + extraLen + commentLen;
            if (next > cdEnd || next > data.length) {
                finding("VRG-ARCH-006", Severity.MEDIUM, Confidence.HIGH, "<archive>", p,
                        "central directory entry has invalid variable-length fields",
                        "VRG-ARCHIVE-MALFORMED");
                structuralFailure = true;
                break;
            }
            String name = new String(data, p + 46, nameLen, StandardCharsets.UTF_8);
            String safeName = validatePath(name, p);

            if ((flags & 0x1) != 0 || (flags & 0x40) != 0 || (flags & 0x2000) != 0) {
                finding("VRG-ARCH-005", Severity.HIGH, Confidence.CONFIRMED, safeName, p,
                        "encrypted or masked ZIP entries are not supported", "VRG-ARCHIVE-ENCRYPTED");
            }
            if (method != 0 && method != 8) {
                finding("VRG-ARCH-010", Severity.MEDIUM, Confidence.CONFIRMED, safeName, p,
                        "unsupported compression method " + method, "VRG-ARCHIVE-UNSUPPORTED-METHOD");
            }
            if (diskStart != 0) {
                finding("VRG-ARCH-006", Severity.MEDIUM, Confidence.HIGH, safeName, p,
                        "entry refers to a non-zero disk", "VRG-ARCHIVE-MALFORMED");
            }
            int unixMode = (int) (external >>> 16) & 0xFFFF;
            int fileType = (unixMode >>> 12) & 0xF;
            if (fileType == 0xA) {
                finding("VRG-ARCH-004", Severity.HIGH, Confidence.CONFIRMED, safeName, p,
                        "symbolic link entries are never followed or staged", "VRG-ARCHIVE-SYMLINK");
            } else if (fileType != 0 && fileType != 4 && fileType != 5) {
                finding("VRG-ARCH-013", Severity.LOW, Confidence.MEDIUM, safeName, p,
                        "unexpected entry type " + fileType, "VRG-ARCHIVE-STRUCTURE");
            }
            if (uncompressed > limits.maxEntryBytes()) {
                finding("VRG-ARCH-009", Severity.CRITICAL, Confidence.CONFIRMED, safeName, p,
                        "declared entry size exceeds the per-entry limit", "VRG-ARCHIVE-ZIP-BOMB");
                structuralFailure = true;
            }
            if (compressed > 0 && uncompressed / compressed > limits.maxCompressionRatio()) {
                finding("VRG-ARCH-009", Severity.CRITICAL, Confidence.CONFIRMED, safeName, p,
                        "declared compression ratio exceeds the configured limit",
                        "VRG-ARCHIVE-ZIP-BOMB");
            }
            if (uncompressed > Long.MAX_VALUE - totalUncompressed) {
                finding("VRG-ARCH-012", Severity.HIGH, Confidence.CONFIRMED, safeName, p,
                        "uncompressed size total overflow", "VRG-ARCHIVE-OVERFLOW");
                structuralFailure = true;
            } else {
                totalUncompressed += uncompressed;
            }
            if (totalUncompressed > limits.maxUncompressedBytes()) {
                finding("VRG-ARCH-009", Severity.CRITICAL, Confidence.CONFIRMED, safeName, p,
                        "total declared uncompressed size exceeds the limit", "VRG-ARCHIVE-ZIP-BOMB");
                structuralFailure = true;
            }
            if (normalized.contains(safeName)) {
                finding("VRG-ARCH-003", Severity.MEDIUM, Confidence.HIGH, safeName, p,
                        "duplicate normalized path", "VRG-ARCHIVE-DUPLICATE-PATH");
            }
            normalized.add(safeName);
            String folded = safeName.toLowerCase(Locale.ROOT);
            if (caseInsensitive.contains(folded)) {
                finding("VRG-ARCH-003", Severity.LOW, Confidence.MEDIUM, safeName, p,
                        "paths collide when case-insensitive normalization is applied",
                        "VRG-ARCHIVE-DUPLICATE-PATH");
            }
            caseInsensitive.add(folded);

            central.add(new CentralEntry(name, safeName, flags, method, crc, compressed,
                    uncompressed, localOffset, p));
            cdPos = next;
        }
        if (cdPos != cdEnd) {
            finding("VRG-ARCH-006", Severity.MEDIUM, Confidence.HIGH, "<archive>", cdPos,
                    "central directory size does not match its entries", "VRG-ARCHIVE-MALFORMED");
            structuralFailure = true;
        }
        if (structuralFailure) {
            return new Result(false, List.of(), totalUncompressed);
        }

        List<Entry> entries = new ArrayList<>(central.size());
        long retained = 0;
        for (CentralEntry entry : central) {
            context.checkActive();
            Decoded decoded = decode(data, entry, limits.maxInspectionBytes() - retained);
            if (decoded == null) {
                continue;
            }
            if (decoded.actual != entry.uncompressed) {
                finding("VRG-ARCH-008", Severity.HIGH, Confidence.CONFIRMED, entry.safeName,
                        entry.localOffset, "actual uncompressed size " + decoded.actual
                        + " does not match declared size " + entry.uncompressed,
                        "VRG-ARCHIVE-CHECKSUM");
            }
            if (decoded.crc != entry.crc) {
                finding("VRG-ARCH-008", Severity.HIGH, Confidence.CONFIRMED, entry.safeName,
                        entry.localOffset, "CRC-32 mismatch", "VRG-ARCHIVE-CHECKSUM");
            }
            boolean truncated = decoded.content.length < decoded.actual;
            entries.add(new Entry(entry.safeName, decoded.content, truncated,
                    entry.localOffset, entry.crc, entry.method));
            retained += decoded.content.length;
            if (retained >= limits.maxInspectionBytes()
                    && context.findings().stream().noneMatch(f -> f.id().equals("VRG-ARCH-014"))) {
                finding("VRG-ARCH-014", Severity.HIGH, Confidence.HIGH, "<archive>", 0,
                        "inspection byte budget exhausted; remaining entries were counted but not parsed",
                        "VRG-SCAN-INCOMPLETE");
            }
        }
        return new Result(true, List.copyOf(entries), totalUncompressed);
    }

    /** Reads and decompresses one entry using only the declared compressed byte range. */
    private Decoded decode(byte[] data, CentralEntry entry, long inspectionBudget) {
        long start = entry.localOffset;
        if (start < 0 || start + 30 > data.length) {
            finding("VRG-ARCH-007", Severity.HIGH, Confidence.HIGH, entry.safeName, start,
                    "local header offset is out of bounds", "VRG-ARCHIVE-LOCAL-HEADER");
            return null;
        }
        int p = (int) start;
        if (u32(data, p) != LOCAL_SIGNATURE) {
            finding("VRG-ARCH-007", Severity.HIGH, Confidence.HIGH, entry.safeName, p,
                    "invalid local file header signature", "VRG-ARCHIVE-LOCAL-HEADER");
            return null;
        }
        int flags = u16(data, p + 6);
        int method = u16(data, p + 8);
        int nameLen = u16(data, p + 26);
        int extraLen = u16(data, p + 28);
        long dataStart = start + 30L + nameLen + extraLen;
        long dataEnd = dataStart + entry.compressed;
        if (dataEnd > data.length || dataEnd < dataStart) {
            finding("VRG-ARCH-007", Severity.HIGH, Confidence.HIGH, entry.safeName, p,
                    "local header data range is invalid", "VRG-ARCHIVE-LOCAL-HEADER");
            return null;
        }
        if (method != entry.method || (flags & 0x1) != 0) {
            finding("VRG-ARCH-007", Severity.HIGH, Confidence.HIGH, entry.safeName, p,
                    "local header disagrees with central directory", "VRG-ARCHIVE-LOCAL-HEADER");
            return null;
        }
        if ((flags & 0x8) == 0) {
            long localCompressed = u32(data, p + 18);
            long localUncompressed = u32(data, p + 22);
            if (localCompressed != entry.compressed || localUncompressed != entry.uncompressed) {
                finding("VRG-ARCH-008", Severity.HIGH, Confidence.CONFIRMED, entry.safeName, p,
                        "local and central directory sizes disagree", "VRG-ARCHIVE-CHECKSUM");
            }
        }

        CRC32 crc = new CRC32();
        java.io.ByteArrayOutputStream retained = new java.io.ByteArrayOutputStream();
        long remainingBudget = Math.max(0, inspectionBudget);
        long actual = 0;
        int position = (int) dataStart;
        int end = (int) dataEnd;
        try {
            if (method == 0) {
                if (entry.compressed != entry.uncompressed) {
                    finding("VRG-ARCH-008", Severity.HIGH, Confidence.CONFIRMED,
                            entry.safeName, p, "stored entry sizes disagree", "VRG-ARCHIVE-CHECKSUM");
                }
                while (position < end) {
                    context.checkActive();
                    int chunk = Math.min(8192, end - position);
                    if (actual + chunk > limits.maxEntryBytes()) {
                        finding("VRG-ARCH-009", Severity.CRITICAL, Confidence.CONFIRMED,
                                entry.safeName, p, "entry expanded past the per-entry limit",
                                "VRG-ARCHIVE-ZIP-BOMB");
                        break;
                    }
                    if (remainingBudget > 0) {
                        int keep = (int) Math.min(chunk, remainingBudget);
                        retained.write(data, position, keep);
                        remainingBudget -= keep;
                    }
                    crc.update(data, position, chunk);
                    actual += chunk;
                    position += chunk;
                }
            } else {
                Inflater inflater = new Inflater(true);
                try {
                    byte[] output = new byte[8192];
                    while (!inflater.finished()) {
                        context.checkActive();
                        if (inflater.needsInput()) {
                            if (position >= end) {
                                finding("VRG-ARCH-007", Severity.HIGH, Confidence.HIGH,
                                        entry.safeName, p, "truncated deflate stream",
                                        "VRG-ARCHIVE-LOCAL-HEADER");
                                break;
                            }
                            int chunk = Math.min(8192, end - position);
                            inflater.setInput(data, position, chunk);
                            position += chunk;
                        }
                        int produced;
                        try {
                            produced = inflater.inflate(output);
                        } catch (DataFormatException e) {
                            finding("VRG-ARCH-007", Severity.HIGH, Confidence.HIGH,
                                    entry.safeName, p, "invalid deflate stream",
                                    "VRG-ARCHIVE-LOCAL-HEADER");
                            break;
                        }
                        if (produced == 0) {
                            if (inflater.needsDictionary() || position >= end) {
                                finding("VRG-ARCH-007", Severity.HIGH, Confidence.HIGH,
                                        entry.safeName, p, "incomplete deflate stream",
                                        "VRG-ARCHIVE-LOCAL-HEADER");
                                break;
                            }
                            continue;
                        }
                        if (actual + produced > limits.maxEntryBytes()
                                || actual + produced > limits.maxUncompressedBytes()) {
                            finding("VRG-ARCH-009", Severity.CRITICAL, Confidence.CONFIRMED,
                                    entry.safeName, p, "entry expanded past the configured limit",
                                    "VRG-ARCHIVE-ZIP-BOMB");
                            break;
                        }
                        if (remainingBudget > 0) {
                            int keep = (int) Math.min(produced, remainingBudget);
                            retained.write(output, 0, keep);
                            remainingBudget -= keep;
                        }
                        crc.update(output, 0, produced);
                        actual += produced;
                    }
                } finally {
                    inflater.end();
                }
            }
        } catch (InspectionContext.InspectionAbortedException e) {
            throw e;
        } catch (RuntimeException e) {
            finding("VRG-ARCH-007", Severity.HIGH, Confidence.HIGH, entry.safeName, p,
                    "archive entry could not be read safely", "VRG-ARCHIVE-LOCAL-HEADER");
        }
        return new Decoded(actual, crc.getValue(), retained.toByteArray());
    }

    private record Decoded(long actual, long crc, byte[] content) {
    }

    private record CentralEntry(String name, String safeName, int flags, int method, long crc,
                                long compressed, long uncompressed, long localOffset,
                                long centralOffset) {
    }

    /** Normalizes separators and rejects any path that could escape the staging root. */
    private String validatePath(String raw, long offset) {
        String safe = "<invalid>";
        if (raw.isEmpty()) {
            finding("VRG-ARCH-001", Severity.HIGH, Confidence.HIGH, safe, offset,
                    "archive contains an empty path", "VRG-ARCHIVE-PATH-TRAVERSAL");
            return safe;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == 0 || c < 0x20 || c == 0x7F) {
                finding("VRG-ARCH-001", Severity.HIGH, Confidence.HIGH, safe, offset,
                        "archive path contains control characters", "VRG-ARCHIVE-PATH-TRAVERSAL");
                break;
            }
        }
        if (raw.startsWith("/") || raw.matches("^[A-Za-z]:.*")) {
            finding("VRG-ARCH-002", Severity.HIGH, Confidence.HIGH, raw, offset,
                    "absolute or drive-letter path in archive", "VRG-ARCHIVE-ABSOLUTE-PATH");
        }
        String normalized = raw.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.length() > limits.maxPathLength()) {
            finding("VRG-ARCH-011", Severity.MEDIUM, Confidence.HIGH, raw, offset,
                    "archive path exceeds the configured length limit", "VRG-ARCHIVE-STRUCTURE");
        }
        int depth = 0;
        for (String segment : normalized.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".")) continue;
            if (segment.equals("..")) {
                finding("VRG-ARCH-001", Severity.CRITICAL, Confidence.CONFIRMED, raw, offset,
                        "archive path traversal segment", "VRG-ARCHIVE-PATH-TRAVERSAL");
                continue;
            }
            depth++;
        }
        if (depth > limits.maxPathDepth()) {
            finding("VRG-ARCH-011", Severity.MEDIUM, Confidence.HIGH, raw, offset,
                    "archive path nesting exceeds the configured limit", "VRG-ARCHIVE-STRUCTURE");
        }
        safe = normalized.endsWith("/")
                ? normalized.substring(0, normalized.length() - 1)
                : normalized;
        return safe.isEmpty() ? "<root>" : safe;
    }

    private int findEocd(byte[] data) {
        int lowest = Math.max(0, data.length - 65_557);
        for (int i = data.length - 22; i >= lowest; i--) {
            if (u32(data, i) == EOCD_SIGNATURE) {
                int commentLength = u16(data, i + 20);
                if (i + 22 + commentLength == data.length) {
                    return i;
                }
            }
        }
        return -1;
    }

    private void finding(String id, Severity severity, Confidence confidence, String path,
                         long offset, String explanation, String ruleId) {
        context.add(new DetectionFinding(id, severity, confidence, path, offset, explanation, ruleId));
    }

    private static int u16(byte[] data, int position) {
        return (data[position] & 0xFF) | ((data[position + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] data, int position) {
        return (data[position] & 0xFFL)
                | ((data[position + 1] & 0xFFL) << 8)
                | ((data[position + 2] & 0xFFL) << 16)
                | ((data[position + 3] & 0xFFL) << 24);
    }
}
