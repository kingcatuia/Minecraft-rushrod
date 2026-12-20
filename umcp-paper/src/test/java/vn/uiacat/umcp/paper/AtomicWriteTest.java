package vn.uiacat.umcp.paper;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class AtomicWriteTest {
    private Path dir;
    private Path file;

    @Before
    public void setUp() throws IOException {
        dir = Files.createTempDirectory("umcp-atomic");
        file = dir.resolve("config.yml");
    }

    @After
    public void tearDown() throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).collect(Collectors.toList())) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static boolean posix() {
        return FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
    }

    private List<String> names() throws IOException {
        try (Stream<Path> list = Files.list(dir)) {
            return list.map(p -> p.getFileName().toString()).sorted().collect(Collectors.toList());
        }
    }

    @Test
    public void replacesTheContentOfAnExistingFile() throws IOException {
        Files.write(file, bytes("old: 1\n"));
        AtomicWrite.replace(file, bytes("new: 2\n"));
        assertEquals("new: 2\n", Files.readString(file));
    }

    @Test
    public void createsAMissingFileAndKeepsNonAsciiTextIntact() throws IOException {
        AtomicWrite.replace(file, bytes("ten: \"Mèo\"\n"));
        assertEquals("ten: \"Mèo\"\n", Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    public void leavesNoTemporaryFileBehind() throws IOException {
        Files.write(file, bytes("a\n"));
        AtomicWrite.replace(file, bytes("b\n"));
        assertEquals(List.of("config.yml"), names());
    }

    @Test
    public void aPrivateFileStaysPrivate() throws IOException {
        assumeTrue(posix());
        Files.write(file, bytes("providers: key\n"));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        AtomicWrite.replace(file, bytes("providers: other\n"));
        assertEquals("a runtime switch must not make a private config readable by others",
                Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                Files.getPosixFilePermissions(file));
    }

    @Test
    public void permissionsAreKeptExactlyWhateverTheyWere() throws IOException {
        assumeTrue(posix());
        for (String mode : Arrays.asList("rw-r-----", "rw-rw-r--", "rwxr-x---", "rw-------", "rw-r--r--")) {
            Files.write(file, bytes("x\n"));
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode));
            AtomicWrite.replace(file, bytes("y\n"));
            assertEquals(mode, PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
            assertEquals("y\n", Files.readString(file));
        }
    }

    @Test
    public void aReadOnlyFileIsLeftAloneUnlessTheUserCouldWriteItAnyway() throws IOException {
        assumeTrue(posix());
        Files.write(file, bytes("old\n"));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("r--------"));
        boolean writable = Files.isWritable(file); // true for root, false for an ordinary user
        try {
            AtomicWrite.replace(file, bytes("new\n"));
            assertTrue("an ordinary user must not override a read-only config", writable);
            assertEquals("new\n", Files.readString(file));
            assertEquals("r--------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        } catch (java.nio.file.AccessDeniedException refused) {
            assertFalse(writable);
            assertEquals("old\n", Files.readString(file));
        }
        assertEquals(List.of("config.yml"), names());
    }

    @Test
    public void aLeftoverTemporaryFileDoesNotDonateItsPermissions() throws IOException {
        assumeTrue(posix());
        Path stale = dir.resolve("config.yml.tmp");
        Files.write(stale, bytes("half written"));
        Files.setPosixFilePermissions(stale, PosixFilePermissions.fromString("rw-rw-rw-"));
        Files.write(file, bytes("old\n"));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        AtomicWrite.replace(file, bytes("new\n"));
        assertEquals("new\n", Files.readString(file));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
        assertEquals(List.of("config.yml"), names());
    }

    @Test
    public void theOldFileSurvivesAndNoDebrisRemainsWhenTheReplacementCannotBePlaced() throws IOException {
        // The target is a non-empty directory, so the final move must fail.
        Files.createDirectory(file);
        Files.write(file.resolve("inside.txt"), bytes("keep me"));
        try {
            AtomicWrite.replace(file, bytes("new\n"));
            fail("replacing a non-empty directory must fail");
        } catch (IOException expected) {
            // fine
        }
        assertEquals("keep me", Files.readString(file.resolve("inside.txt")));
        assertEquals("the temporary file is removed after a failure", List.of("config.yml"), names());
    }

    @Test
    public void theOldContentIsUntouchedWhenTheTemporaryFileCannotBeCreated() throws IOException {
        Files.write(file, bytes("old\n"));
        Path blocker = dir.resolve("config.yml.tmp"); // a non-empty directory where the temp file must go
        Files.createDirectory(blocker);
        Files.write(blocker.resolve("x"), bytes("x"));
        try {
            AtomicWrite.replace(file, bytes("new\n"));
            fail("must report the failure");
        } catch (IOException expected) {
            // fine
        }
        assertEquals("old\n", Files.readString(file));
    }

    @Test
    public void aReaderNeverSeesAHalfWrittenFile() throws Exception {
        byte[] a = new byte[1_500_000];
        byte[] b = new byte[1_500_000];
        Arrays.fill(a, (byte) 'a');
        Arrays.fill(b, (byte) 'b');
        Files.write(file, a);
        AtomicBoolean stop = new AtomicBoolean();
        AtomicReference<String> problem = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            while (!stop.get() && problem.get() == null) {
                try {
                    byte[] seen = Files.readAllBytes(file);
                    boolean whole = seen.length == a.length && (seen[0] == 'a' || seen[0] == 'b')
                            && seen[seen.length - 1] == seen[0];
                    if (!whole) {
                        problem.set("saw " + seen.length + " bytes");
                    }
                } catch (IOException e) {
                    problem.set("read failed: " + e);
                }
            }
        });
        reader.start();
        try {
            for (int i = 0; i < 40 && problem.get() == null; i++) {
                AtomicWrite.replace(file, i % 2 == 0 ? b : a);
            }
        } finally {
            stop.set(true);
            reader.join(10_000);
        }
        assertEquals(null, problem.get());
        assertFalse(reader.isAlive());
        assertArrayEquals(a, Files.readAllBytes(file)); // 40 swaps starting with b end on a
    }
}
