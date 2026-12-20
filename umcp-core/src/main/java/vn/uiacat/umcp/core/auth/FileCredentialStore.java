package vn.uiacat.umcp.core.auth;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import vn.uiacat.umcp.core.json.Json;
import vn.uiacat.umcp.core.json.JsonException;

/**
 * Stores the credential snapshot as JSON (hashes only, never the token) with an atomic, fsync'ed replace:
 * the new content is written to a temp file, flushed to disk, then moved over the old file in one step, so a
 * crash can never leave a half-written credentials file.
 */
public final class FileCredentialStore implements CredentialStore {
    private final Path file;

    public FileCredentialStore(Path file) {
        this.file = file.toAbsolutePath();
    }

    public Path file() {
        return file;
    }

    @Override
    public Optional<CredentialSet> load() throws IOException {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        String text = Files.readString(file, StandardCharsets.UTF_8);
        try {
            return Optional.of(CredentialSet.fromMap(Json.parseObject(text)));
        } catch (JsonException | RuntimeException e) {
            Path aside = file.resolveSibling(file.getFileName() + ".corrupt-" + System.currentTimeMillis());
            try {
                Files.move(file, aside, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveError) {
                throw new IOException("credentials file is corrupt and could not be moved aside", moveError);
            }
            throw new CorruptCredentialsException("invalid credentials file (" + e.getMessage() + ")", e);
        }
    }

    @Override
    public void save(CredentialSet set) throws IOException {
        Path dir = file.getParent();
        Files.createDirectories(dir);
        byte[] data = (Json.writePretty(set.toMap()) + "\n").getBytes(StandardCharsets.UTF_8);
        Path tmp = Files.createTempFile(dir, "credentials-", ".tmp");
        try {
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buf = ByteBuffer.wrap(data);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }
            restrictToOwner(tmp);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            syncDirectory(dir);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void restrictToOwner(Path path) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX file system (Windows): the default ACL of the plugin folder applies.
        }
    }

    private static void syncDirectory(Path dir) {
        try (FileChannel ch = FileChannel.open(dir, StandardOpenOption.READ)) {
            ch.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Not supported on every platform; the file itself has already been fsync'ed.
        }
    }
}
