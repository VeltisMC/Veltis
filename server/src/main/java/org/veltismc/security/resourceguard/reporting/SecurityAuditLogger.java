package org.veltismc.security.resourceguard.reporting;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.Set;

/** Append-only security audit log. Never writes source paths or addresses supplied by a pack. */
public final class SecurityAuditLogger {

    private final Path file;

    public SecurityAuditLogger(Path file) {
        this.file = file;
    }

    public void log(String event, String... fields) {
        StringBuilder line = new StringBuilder();
        line.append(Instant.now()).append(" event=").append(sanitize(event));
        for (int i = 0; i + 1 < fields.length; i += 2) {
            line.append(' ').append(sanitize(fields[i])).append('=')
                    .append(sanitize(String.valueOf(fields[i + 1])));
        }
        line.append('\n');
        try {
            Path parent = file.getParent();
            if (parent != null) Files.createDirectories(parent);
            if (Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                    && !Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                System.err.println("[VRG] audit log path is not a regular file");
                return;
            }
            if (!Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                Files.writeString(file, "");
                try {
                    Files.setPosixFilePermissions(file, Set.of(
                            PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
                } catch (UnsupportedOperationException | IOException ignored) {
                    // Non-POSIX filesystem.
                }
            }
            Files.writeString(file, line.toString(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            // Audit failure must never turn into an approval; the scan path handles its own state.
            System.err.println("[VRG] audit write failed: " + e.getMessage());
        }
    }

    private static String sanitize(String value) {
        if (value == null) return "";
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            out.append(Character.isISOControl(c) || c == '\u2028' || c == '\u2029' || c == '='
                    ? ' ' : c);
        }
        return out.toString();
    }
}
