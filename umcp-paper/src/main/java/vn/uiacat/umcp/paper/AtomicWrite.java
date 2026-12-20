package vn.uiacat.umcp.paper;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Set;

/**
 * Replaces a file so that a reader, or a crash, sees either the whole old file or the whole new one.
 *
 * <p>When the file already exists its permissions carry over. An admin who made config.yml private because an API key
 * lives in it must not find it readable by everyone after a runtime switch such as {@code /umcp chat on}. The new file
 * is created with the old permissions from the start, so its content is never readable more widely
 * than before, not even briefly. A file the current user could not write is left alone: renaming over it would work,
 * but it would override a protection the admin chose on purpose.
 */
final class AtomicWrite {
    private AtomicWrite() {
    }

    static void replace(Path target, byte[] content) throws IOException {
        Set<PosixFilePermission> perms = permissionsOf(target);
        if (perms != null && !Files.isWritable(target)) {
            throw new AccessDeniedException(target.toString(), null, "the file is read-only");
        }
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        boolean moved = false;
        try {
            Files.deleteIfExists(tmp); // a leftover from a crash must not donate its own permissions
            if (perms == null) {
                Files.write(tmp, content);
            } else {
                // Created with the old permissions (the umask can only narrow them) before any content is written.
                Files.createFile(tmp, PosixFilePermissions.asFileAttribute(perms));
                Files.write(tmp, content);
                try {
                    Files.setPosixFilePermissions(tmp, perms); // exactly what the old file had, if the umask narrowed it
                } catch (UnsupportedOperationException | IOException ignored) {
                    // the new file is already no more readable than the old one
                }
            }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // the original error is the one worth reporting
                }
            }
        }
    }

    /** The POSIX permissions of an existing file, or null when it does not exist or the file system has none. */
    private static Set<PosixFilePermission> permissionsOf(Path file) {
        try {
            return Files.getPosixFilePermissions(file);
        } catch (UnsupportedOperationException | IOException e) {
            return null;
        }
    }
}
