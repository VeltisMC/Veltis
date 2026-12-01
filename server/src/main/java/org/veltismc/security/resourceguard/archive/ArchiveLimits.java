package org.veltismc.security.resourceguard.archive;

/** Bounds applied before and during archive parsing. All are inclusive maxima. */
public record ArchiveLimits(
        long maxPackBytes,
        long maxArchiveBytes,
        int maxEntries,
        long maxUncompressedBytes,
        long maxEntryBytes,
        long maxCompressionRatio,
        int maxPathDepth,
        int maxPathLength,
        int maxInspectionBytes) {

    public ArchiveLimits {
        if (maxPackBytes <= 0 || maxArchiveBytes <= 0 || maxUncompressedBytes <= 0
                || maxEntryBytes <= 0 || maxInspectionBytes <= 0) {
            throw new IllegalArgumentException("archive size limits must be positive");
        }
        if (maxEntries < 1 || maxPathDepth < 1 || maxPathLength < 1) {
            throw new IllegalArgumentException("archive count and path limits must be positive");
        }
        if (maxCompressionRatio < 1) {
            throw new IllegalArgumentException("compression ratio limit must be at least 1");
        }
    }

    public static ArchiveLimits defaults() {
        return new ArchiveLimits(
                64L * 1024 * 1024,   // staged pack size
                64L * 1024 * 1024,   // archive file size
                20_000,              // entries
                512L * 1024 * 1024,  // total decompressed
                32L * 1024 * 1024,   // one entry
                200L,                // compression ratio
                64,                  // path depth
                512,                 // path length
                32 * 1024 * 1024);   // bytes retained for content inspection
    }

    /** Refuses configs that would make the scanner effectively unbounded. */
    public ArchiveLimits validated() {
        if (maxEntries > 500_000 || maxUncompressedBytes > 8L * 1024 * 1024 * 1024
                || maxEntryBytes > 1024L * 1024 * 1024 || maxCompressionRatio > 10_000
                || maxPackBytes > 512L * 1024 * 1024 || maxArchiveBytes > 512L * 1024 * 1024
                || maxInspectionBytes > 256L * 1024 * 1024
                || maxPathLength > 4096 || maxPathDepth > 256) {
            throw new IllegalArgumentException("unsafe archive limits rejected");
        }
        return this;
    }
}
