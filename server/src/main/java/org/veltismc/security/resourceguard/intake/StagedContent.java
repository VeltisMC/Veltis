package org.veltismc.security.resourceguard.intake;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.veltismc.security.resourceguard.VRGStatus;

/**
 * An immutable, content-addressed copy of a resource pack. Every scan and every
 * distribution reads these exact bytes; the original path is never re-read.
 */
public final class StagedContent {

    private static final Pattern SHA256 = Pattern.compile("[a-f0-9]{64}");
    private static final Object[] STAGE_LOCKS = new Object[64];

    static {
        for (int i = 0; i < STAGE_LOCKS.length; i++) {
            STAGE_LOCKS[i] = new Object();
        }
    }

    private final ResourcePackIdentity identity;

    private StagedContent(ResourcePackIdentity identity) {
        this.identity = identity;
    }

    public ResourcePackIdentity identity() {
        return identity;
    }

    public String sha256() {
        return identity.sha256();
    }

    public String sha1() {
        return identity.sha1();
    }

    public long size() {
        return identity.size();
    }

    public Path path() {
        return identity.stagedPath();
    }

    public InputStream open() throws IOException {
        return Files.newInputStream(path(), LinkOption.NOFOLLOW_LINKS);
    }

    /** Returns a private copy of the staged bytes, for bounded in-memory analysis. */
    public byte[] bytes() throws IOException {
        try (InputStream in = open()) {
            return Digests.readBounded(in, identity.size());
        }
    }

    /**
     * Writes bytes into {@code stagingRoot/<sha256>/content.zip} atomically. If
     * identical content is already staged, it is reused; a different file at the
     * same address is never accepted.
     */
    public static StagedContent stage(byte[] bytes, Path stagingRoot, ResourcePackSource source,
                                      String sourceId, String scannerVersion, long maxBytes)
            throws IOException {
        if (bytes.length > maxBytes) {
            throw new IOException("resource pack exceeds the " + maxBytes + " byte intake limit");
        }
        String sha256 = Digests.hex(Digests.sha256().digest(bytes));
        String sha1 = Digests.hex(Digests.sha1().digest(bytes));
        Path directory = stagingRoot.resolve(sha256).toAbsolutePath().normalize();
        if (!directory.startsWith(stagingRoot.toAbsolutePath().normalize())) {
            throw new IOException("staging path escapes the VRG staging root");
        }
        Path target = directory.resolve("content.zip");
        // Duplicate intakes of the same bytes are common (configured + distribution
        // paths). Serialize writes to a content address so two workers cannot race
        // on the same Windows file or publish a partially written target.
        synchronized (STAGE_LOCKS[(target.hashCode() >>> 12) & (STAGE_LOCKS.length - 1)]) {
            Files.createDirectories(directory);
            restrict(directory);
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                verifyStagedTarget(target, bytes.length, sha256);
            } else {
                Path temporary = directory.resolve(".content-" + UUID.randomUUID());
                try {
                    Files.write(temporary, bytes);
                    restrict(temporary);
                    try {
                        Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException e) {
                        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException e) {
                        // A concurrent or external writer may have published the same
                        // content first. Accept only an identical verified target.
                        try {
                            verifyStagedTarget(target, bytes.length, sha256);
                        } catch (IOException rejected) {
                            throw e;
                        }
                    }
                } finally {
                    Files.deleteIfExists(temporary);
                }
            }
        }
        ResourcePackIdentity identity = new ResourcePackIdentity(
                sha256, sha1, bytes.length, source, sourceId == null ? "" : sourceId,
                Instant.now(), scannerVersion, VRGStatus.STAGED, target);
        return new StagedContent(identity);
    }

    /** Copies a local file into staging after size and symlink checks. */
    public static StagedContent stageFile(Path file, Path stagingRoot, ResourcePackSource source,
                                          String sourceId, String scannerVersion, long maxBytes)
            throws IOException {
        Path real = file.toAbsolutePath().normalize();
        if (!Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("resource pack is not a regular file: " + file.getFileName());
        }
        long size = Files.size(real);
        if (size > maxBytes) {
            throw new IOException("resource pack exceeds the " + maxBytes + " byte intake limit");
        }
        try (InputStream in = Files.newInputStream(real, LinkOption.NOFOLLOW_LINKS)) {
            return stage(Digests.readBounded(in, maxBytes), stagingRoot, source,
                    sourceId == null ? real.getFileName().toString() : sourceId,
                    scannerVersion, maxBytes);
        }
    }

    /** Re-hashes a stored file before it is trusted as content-addressed evidence. */
    public static boolean matchesSha256(Path file, String expected) throws IOException {
        if (!isValidSha256(expected) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        MessageDigest digest = Digests.sha256();
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return Digests.hex(digest.digest()).equals(expected);
    }

    /** Reads the exact bytes once and refuses them unless their SHA-256 matches. */
    public static byte[] readVerified(Path file, String expected, long maxBytes) throws IOException {
        if (!isValidSha256(expected) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("content-addressed file is missing or has an invalid hash address");
        }
        if (Files.size(file) > maxBytes) {
            throw new IOException("content-addressed file exceeds the configured size limit");
        }
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = Digests.readBounded(in, maxBytes);
        }
        if (!Digests.hex(Digests.sha256().digest(bytes)).equals(expected)) {
            throw new IOException("content-addressed file hash changed");
        }
        return bytes;
    }

    public static boolean isValidSha256(String value) {
        return value != null && SHA256.matcher(value).matches();
    }

    private static void verifyStagedTarget(Path target, long size, String sha256) throws IOException {
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                || Files.size(target) != size || !matchesSha256(target, sha256)) {
            throw new IOException("content-addressed staging entry does not match its hash");
        }
    }

    private static void restrict(Path path) {
        try {
            Files.setPosixFilePermissions(path, Set.of(
                    PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows and filesystems without POSIX attributes keep their defaults.
        }
    }
}
