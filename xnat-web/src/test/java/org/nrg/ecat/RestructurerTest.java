/*
 * PrearcImporter: org.nrg.ecat.RestructurerTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */
package org.nrg.ecat;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;

public class RestructurerTest {
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    /**
     * An upload is unpacked under java.io.tmpdir, which is often reached through a symlink (catalina.base pointing at
     * a versioned Tomcat directory). The directories the moves empty are removed, and the walk up stops at the temp
     * directory, so neither it nor the symlink above it is touched.
     */
    @Test
    public void testRunStopsAtTheTempDirectory() throws IOException {
        final Path root   = folder.getRoot().toPath();
        final Path tomcat = Files.createDirectories(root.resolve("tomcat-9").resolve("temp"));
        Files.createFile(tomcat.resolveSibling("startup.sh"));
        final Path link   = Files.createSymbolicLink(root.resolve("tomcat"), tomcat.getParent());
        final Path temp   = link.resolve("temp");

        // Two ECAT files in one directory, as an uploaded zip unpacks.
        final Path unpacked = Files.createDirectories(temp.resolve("prearc-unpack1").resolve("ECAT (PET)"));
        writeEcatFile(unpacked.resolve("scan_em.v"), "PATIENT1");
        writeEcatFile(unpacked.resolve("scan_nac.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, unpacked.getParent().toFile());

        assertTrue("the symlink above the temp directory must survive", Files.isSymbolicLink(link));
        assertTrue(Files.isRegularFile(link.resolve("startup.sh")));
        assertTrue("the temp directory must survive", Files.isDirectory(temp));
        assertFalse("the emptied unpack directory is removed", Files.exists(unpacked.getParent()));
        assertSessionHasScans(restructurer, 2);
    }

    /**
     * Files picked out of a directory under the temp directory leave their emptied parents behind; those are removed,
     * up to the first directory that still holds something.
     */
    @Test
    public void testRunDeletesEmptiedParentsUpToAFullDirectory() throws IOException {
        final Path root  = folder.getRoot().toPath();
        final Path temp  = Files.createDirectories(root.resolve("tmp"));
        final Path inbox = Files.createDirectories(temp.resolve("inbox"));
        Files.createFile(inbox.resolve("other.txt"));
        final Path deeper = Files.createDirectories(inbox.resolve("session").resolve("ECAT"));
        final Path em     = writeEcatFile(deeper.resolve("scan_em.v"), "PATIENT1");
        final Path nac    = writeEcatFile(deeper.resolve("scan_nac.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, em.toFile(), nac.toFile());

        assertFalse(Files.exists(inbox.resolve("session")));
        assertTrue(Files.isRegularFile(inbox.resolve("other.txt")));
        assertSessionHasScans(restructurer, 2);
    }

    /**
     * A symlink is never deleted, even when the directory it points at has been emptied, and nothing above it is
     * deleted either.
     */
    @Test
    public void testRunLeavesAnEmptiedSymlinkedDirectory() throws IOException {
        final Path root   = folder.getRoot().toPath();
        final Path temp   = Files.createDirectories(root.resolve("tmp"));
        final Path target = Files.createDirectories(temp.resolve("target"));
        final Path inbox  = Files.createDirectories(temp.resolve("inbox"));
        final Path link   = Files.createSymbolicLink(inbox.resolve("linked"), target);
        final Path em     = writeEcatFile(link.resolve("scan_em.v"), "PATIENT1");
        final Path nac    = writeEcatFile(link.resolve("scan_nac.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, em.toFile(), nac.toFile());

        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.isDirectory(target));
        assertTrue(Files.isDirectory(inbox));
        assertSessionHasScans(restructurer, 2);
    }

    /**
     * XNAT often unpacks an upload into a folder below the one it passes in. Under the temp directory the folders the
     * moves empty are removed above the input too, up to, but not including, the temp directory.
     */
    @Test
    public void testRunDeletesEmptiedParentsAboveTheInputUpToTheTempDirectory() throws IOException {
        final Path root     = folder.getRoot().toPath();
        final Path temp     = Files.createDirectories(root.resolve("tmp"));
        final Path upload   = Files.createDirectories(temp.resolve("upload"));
        final Path unzipped = Files.createDirectories(upload.resolve("unzipped"));
        final Path scans    = Files.createDirectories(unzipped.resolve("ECAT"));
        writeEcatFile(scans.resolve("scan_em.v"), "PATIENT1");
        writeEcatFile(scans.resolve("scan_nac.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, scans.toFile());

        assertFalse("the emptied folders above the input are removed", Files.exists(upload));
        assertTrue("the temp directory must survive", Files.isDirectory(temp));
        assertSessionHasScans(restructurer, 2);
    }

    /**
     * When only the final pruning empties an input under the temp directory, the parents that leaves empty go too, up
     * to the temp directory.
     */
    @Test
    public void testRunDeletesParentsLeftEmptyByPruningAnInput() throws IOException {
        final Path root     = folder.getRoot().toPath();
        final Path temp     = Files.createDirectories(root.resolve("tmp"));
        final Path upload   = Files.createDirectories(temp.resolve("upload"));
        final Path unzipped = Files.createDirectories(upload.resolve("unzipped"));
        Files.createDirectories(unzipped.resolve("__MACOSX").resolve("empty"));
        writeEcatFile(unzipped.resolve("scan_em.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, unzipped.toFile());

        assertFalse("the emptied folders above the input are removed", Files.exists(upload));
        assertTrue("the temp directory must survive", Files.isDirectory(temp));
        assertSessionHasScans(restructurer, 1);
    }

    /**
     * A symlink inside an input, pointing elsewhere under the temp directory, is never walked through: the directories
     * on its far side that the moves empty are left alone, and so is the link.
     */
    @Test
    public void testRunDoesNotDeleteThroughASymlinkInsideAnInput() throws IOException {
        final Path root   = folder.getRoot().toPath();
        final Path temp   = Files.createDirectories(root.resolve("tmp"));
        final Path other  = Files.createDirectories(temp.resolve("other"));
        final Path sub    = Files.createDirectories(other.resolve("sub"));
        final Path upload = Files.createDirectories(temp.resolve("upload"));
        final Path link   = Files.createSymbolicLink(upload.resolve("link"), other);
        writeEcatFile(sub.resolve("scan_em.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, upload.toFile());

        assertTrue("the directory behind the link must survive", Files.isDirectory(sub));
        assertTrue(Files.isDirectory(other));
        assertTrue("the link must survive", Files.isSymbolicLink(link));
        assertSessionHasScans(restructurer, 1);
    }

    /**
     * A directory the final pruning can't delete is logged and skipped, and the rest of the input is still pruned.
     */
    @Test
    public void testRunPrunesPastADirectoryItCannotDelete() throws IOException {
        final Path root     = folder.getRoot().toPath();
        final Path temp     = Files.createDirectories(root.resolve("tmp"));
        final Path upload   = Files.createDirectories(temp.resolve("upload"));
        final Path readOnly = Files.createDirectories(upload.resolve("read-only"));
        final Path stuck    = Files.createDirectories(readOnly.resolve("empty"));
        final List<Path> empties = new ArrayList<>();
        for (final String name : new String[]{"a", "b", "c", "d", "e", "f", "g", "h"}) {
            empties.add(Files.createDirectories(upload.resolve(name).resolve("empty")));
        }
        writeEcatFile(upload.resolve("scan_em.v"), "PATIENT1");
        Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("r-x------"));
        try {
            assumeFalse("running as a user who can write anywhere", Files.isWritable(readOnly));

            final Restructurer restructurer = restructure(root, temp, upload.toFile());

            assertTrue("the directory that can't be deleted stays", Files.isDirectory(stuck));
            for (final Path empty : empties) {
                assertFalse("the empty directories beside it are removed: " + empty.getParent(), Files.exists(empty.getParent()));
            }
            assertTrue(Files.isDirectory(upload));
            assertSessionHasScans(restructurer, 1);
        } finally {
            Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("rwx------"));
        }
    }

    /**
     * A directory passed in from outside the temp directory, such as an inbox on the command line, may itself be
     * removed once the moves empty it, but nothing above it is: the inbox it sits in stays for the next delivery.
     */
    @Test
    public void testRunNeverDeletesAboveADirectoryInputOutsideTheTempDirectory() throws IOException {
        final Path root = folder.getRoot().toPath();
        final Path temp = Files.createDirectories(root.resolve("tmp"));
        final Path inbox  = Files.createDirectories(root.resolve("data").resolve("ecat-inbox"));
        final Path upload = Files.createDirectories(inbox.resolve("upload"));
        writeEcatFile(upload.resolve("scan_em.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, upload.toFile());

        assertTrue("the inbox above the input must survive", Files.isDirectory(inbox));
        assertFalse("the emptied input directory is removed", Files.exists(upload));
        assertSessionHasScans(restructurer, 1);
    }

    /**
     * A file passed in directly from outside the temp directory leaves the directory it was in, even when that is
     * now empty.
     */
    @Test
    public void testRunKeepsTheDirectoryOfAFileInputOutsideTheTempDirectory() throws IOException {
        final Path root = folder.getRoot().toPath();
        final Path temp = Files.createDirectories(root.resolve("tmp"));
        final Path inbox = Files.createDirectories(root.resolve("data").resolve("ecat-inbox"));
        final Path em    = writeEcatFile(inbox.resolve("scan_em.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, em.toFile());

        assertTrue(Files.isDirectory(inbox));
        assertSessionHasScans(restructurer, 1);
    }

    /**
     * A symlink passed in as the directory to restructure is not deleted by the final pruning once its target has been
     * emptied, and neither is the target.
     */
    @Test
    public void testRunLeavesASymlinkedDirectoryInput() throws IOException {
        final Path root   = folder.getRoot().toPath();
        final Path temp = Files.createDirectories(root.resolve("tmp"));
        final Path target = Files.createDirectories(root.resolve("target"));
        final Path inbox  = Files.createDirectories(root.resolve("inbox"));
        final Path link   = Files.createSymbolicLink(inbox.resolve("linked"), target);
        writeEcatFile(link.resolve("scan_em.v"), "PATIENT1");
        writeEcatFile(link.resolve("scan_nac.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, link.toFile());

        assertTrue("the symlinked input must survive", Files.isSymbolicLink(link));
        assertTrue(Files.isDirectory(target));
        assertSessionHasScans(restructurer, 2);
    }

    /**
     * The final pruning does not follow a symlink inside an input: an empty directory it points at, outside the input,
     * is left alone, and so is the link.
     */
    @Test
    public void testRunDoesNotPruneThroughANestedSymlink() throws IOException {
        final Path root    = folder.getRoot().toPath();
        final Path temp = Files.createDirectories(root.resolve("tmp"));
        final Path outside = Files.createDirectories(root.resolve("elsewhere").resolve("empty"));
        final Path upload  = Files.createDirectories(root.resolve("inbox").resolve("upload"));
        final Path link    = Files.createSymbolicLink(upload.resolve("linked"), outside);
        writeEcatFile(upload.resolve("scan_em.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, upload.toFile());

        assertTrue("the empty directory outside the input must survive", Files.isDirectory(outside));
        assertTrue("the nested link must survive", Files.isSymbolicLink(link));
        assertSessionHasScans(restructurer, 1);
    }

    /**
     * The temp directory itself, passed in as the input, is never removed, even once it is empty.
     */
    @Test
    public void testRunNeverRemovesTheTempDirectoryGivenAsInput() throws IOException {
        final Path root = folder.getRoot().toPath();
        final Path temp = Files.createDirectories(root.resolve("tmp"));
        writeEcatFile(temp.resolve("scan_em.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, temp, temp.toFile());

        assertTrue("the temp directory must survive", Files.isDirectory(temp));
        assertSessionHasScans(restructurer, 1);
    }

    /**
     * With java.io.tmpdir set through a symlink (catalina.base), a scan passed by its physical path is still recognized
     * as being under the temp directory, and its emptied unpack directory is removed up to the temp directory.
     */
    @Test
    public void testRunCleansUpAScanPassedByThePhysicalTempPath() throws IOException {
        final Path root     = folder.getRoot().toPath();
        final Path physical = Files.createDirectories(root.resolve("tomcat-9").resolve("temp"));
        final Path link     = Files.createSymbolicLink(root.resolve("tomcat"), physical.getParent());
        final Path unpack   = Files.createDirectories(physical.resolve("unpack").resolve("ECAT"));
        final Path em       = writeEcatFile(unpack.resolve("scan_em.v"), "PATIENT1");

        final Restructurer restructurer = restructure(root, link.resolve("temp"), em.toFile());

        assertFalse("the emptied unpack directory is removed", Files.exists(physical.resolve("unpack")));
        assertTrue("the temp directory must survive", Files.isDirectory(physical));
        assertTrue(Files.isSymbolicLink(link));
        assertSessionHasScans(restructurer, 1);
    }

    private static Restructurer restructure(final Path root, final Path temp, final File... inputs) throws IOException {
        final File         prearc       = Files.createDirectories(root.resolve("prearc")).toFile();
        final Restructurer restructurer = new Restructurer(inputs, prearc, new Variable[]{Variable.PATIENT_ID}, "%1$s", temp.toFile());
        restructurer.run();
        return restructurer;
    }

    private static void assertSessionHasScans(final Restructurer restructurer, final int count) {
        assertEquals(1, restructurer.getSessions().size());
        final File scans = new File(restructurer.getSessions().iterator().next(), "SCANS");
        for (int scan = 1; scan <= count; scan++) {
            final File[] files = new File(scans, scan + "/ECAT").listFiles();
            assertNotNull("scan " + scan, files);
            assertEquals("scan " + scan, 1, files.length);
        }
    }

    /**
     * Writes the smallest ECAT 7 file the reader accepts: a main header, one directory record and one image subheader,
     * each a 512-byte big-endian record.
     */
    private static Path writeEcatFile(final Path file, final String patientId) throws IOException {
        final ByteBuffer buffer = ByteBuffer.allocate(3 * 512);
        buffer.put(0, "MATRIX72v".getBytes(StandardCharsets.US_ASCII));
        buffer.putShort(50, (short) 7);         // FILE_TYPE: image volume 16
        buffer.putInt(62, 1257500000);          // SCAN_START_TIME
        final byte[] id = patientId.getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i < id.length; i++) {
            buffer.put(166 + i, id[i]);         // PATIENT_ID
        }
        buffer.putShort(328, (short) 1);        // ACQUISITION_TYPE

        buffer.putInt(512, 30);                 // directory: entries free
        buffer.putInt(512 + 4, 2);              // next directory record (itself: no more)
        buffer.putInt(512 + 12, 1);             // entries used
        buffer.putInt(512 + 20, 3);             // the subheader's record
        buffer.putInt(512 + 24, 3);             // last data record
        buffer.putInt(512 + 28, 1);             // status: exists
        return Files.write(file, buffer.array());
    }
}
