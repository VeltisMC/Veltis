package org.veltismc.security.resourceguard.reporting;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Atomic, content-addressed report storage with restricted permissions. */
public final class ReportWriter {

    private static final Pattern HASH = Pattern.compile("[a-f0-9]{64}");

    private final Path directory;

    public ReportWriter(Path directory) {
        this.directory = directory;
    }

    public Path directory() {
        return directory;
    }

    public void write(ScanReport report) throws IOException {
        requireValid(report);
        writeTo(directory.resolve(report.sha256() + ".json"), report);
    }

    /** Persists an authorized decision without overwriting the original scan report. */
    public void writeOverride(String sha256, ScanReport override) throws IOException {
        requireValid(override);
        if (!HASH.matcher(sha256 == null ? "" : sha256).matches()
                || !sha256.equals(override.sha256())) {
            throw new IOException("refusing to write an override for a mismatched content hash");
        }
        writeTo(directory.resolve(sha256 + ".manual.json"), override);
    }

    private static void requireValid(ScanReport report) throws IOException {
        if (report == null || !HASH.matcher(report.sha256() == null ? "" : report.sha256()).matches()) {
            throw new IOException("refusing to write a report with an invalid content hash");
        }
    }

    private void writeTo(Path target, ScanReport report) throws IOException {
        Files.createDirectories(directory);
        Path temporary = directory.resolve(".report-" + UUID.randomUUID());
        try {
            Files.writeString(temporary, report.toJson());
            try {
                Files.setPosixFilePermissions(temporary, Set.of(
                        PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
            } catch (UnsupportedOperationException | IOException ignored) {
                // Non-POSIX filesystems rely on the server directory's ACLs.
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public ScanReport read(String sha256) throws IOException {
        if (!HASH.matcher(sha256 == null ? "" : sha256).matches()) return null;
        Path file = directory.resolve(sha256 + ".json");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null;
        ScanReport report = ScanReport.fromJson(Files.readString(file));
        return sha256.equals(report.sha256()) ? report : null;
    }

    public boolean exists(String sha256) {
        return HASH.matcher(sha256 == null ? "" : sha256).matches()
                && Files.isRegularFile(directory.resolve(sha256 + ".json"), LinkOption.NOFOLLOW_LINKS);
    }
}
