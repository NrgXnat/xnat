/*
 * core: org.nrg.xft.utils.FileUtilsPathContainmentTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.utils;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the helper that keeps a path or file name from a request inside the folder it belongs in. The path is
 * resolved inside the folder and refused if it leads outside it.
 */
public class FileUtilsPathContainmentTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void aPathInsideTheFolderResolves() throws Exception {
        final File root = temporary.newFolder("cache", "USERS", "7");

        assertThat(FileUtils.resolveWithin(root, "upload.txt")).isEqualTo(new File(root, "upload.txt"));
        assertThat(FileUtils.resolveWithin(root, "resource/files/sub/upload.txt")).isEqualTo(new File(root, "resource/files/sub/upload.txt"));
        // Leaving a sub-folder and coming back is still inside.
        assertThat(FileUtils.resolveWithin(root, "resource/../other/upload.txt").getCanonicalFile()).isEqualTo(new File(root, "other/upload.txt").getCanonicalFile());
        // The folder itself.
        assertThat(FileUtils.resolveWithin(root, "").getCanonicalFile()).isEqualTo(root.getCanonicalFile());
    }

    @Test
    public void aPathThatClimbsOutIsRefused() throws Exception {
        final File root = temporary.newFolder("cache", "USERS", "7");

        for (final String path : new String[]{
                "../8/upload.txt",
                "../../../other/upload.txt",
                "resource/../../8/upload.txt",
                "resource/files/../../../../../../elsewhere/x",
                ".."}) {
            assertThatThrownBy(() -> FileUtils.resolveWithin(root, path)).as("path [%s]", path).isInstanceOf(UnsafePathException.class);
        }
    }

    @Test
    public void aSiblingFolderWithTheSamePrefixIsOutside() throws Exception {
        // .../USERS/7 and .../USERS/70 share a prefix as text. Only one of them is inside user 7's folder.
        final File root = temporary.newFolder("cache", "USERS", "7");
        temporary.newFolder("cache", "USERS", "70");

        assertThatThrownBy(() -> FileUtils.resolveWithin(root, "../70/upload.txt")).isInstanceOf(UnsafePathException.class);
    }

    @Test
    public void anAbsolutePathStaysUnderTheFolder() throws Exception {
        // java.io.File joins an absolute child onto its parent, so this names a file inside the folder and never
        // /outside/file.txt. The helper keeps that behaviour and the test pins it.
        final File root = temporary.newFolder("cache");

        assertThat(FileUtils.resolveWithin(root, "/outside/file.txt").getCanonicalPath()).startsWith(root.getCanonicalPath() + File.separator);
    }

    @Test
    public void aLinkThatLeadsOutIsRefused() throws Exception {
        final File root    = temporary.newFolder("cache", "USERS", "7");
        final File outside = temporary.newFolder("archive");
        final File link    = new File(root, "link");
        try {
            Files.createSymbolicLink(link.toPath(), outside.toPath());
        } catch (UnsupportedOperationException | java.io.IOException e) {
            Assume.assumeNoException("This file system can't make symbolic links", e);
        }

        assertThatThrownBy(() -> FileUtils.resolveWithin(root, "link/upload.txt")).isInstanceOf(UnsafePathException.class);
    }

    @Test
    public void aLinkThatLeadsOutIsRefusedAfterAFolderThatIsNotThere() throws Exception {
        // The ".." follows a folder that doesn't exist, and the link that leads out follows the "..".
        final File root    = temporary.newFolder("cache", "USERS", "7");
        final File outside = temporary.newFolder("archive");
        link(new File(root, "link"), outside);

        assertThatThrownBy(() -> FileUtils.resolveWithin(root, "missing/../link/folder").mkdirs()).isInstanceOf(UnsafePathException.class);
        assertThat(new File(outside, "folder")).doesNotExist();
    }

    @Test
    public void aLinkThatLeadsToNothingIsRefused() throws Exception {
        // Where a link leads can only be checked once that place exists.
        final File root    = temporary.newFolder("cache", "USERS", "7");
        final File outside = temporary.newFolder("archive");
        link(new File(root, "link"), new File(outside, "upload.txt"));
        link(new File(root, "folder"), new File(outside, "folder"));

        assertThatThrownBy(() -> Files.write(FileUtils.resolveWithin(root, "link").toPath(), new byte[]{1})).isInstanceOf(UnsafePathException.class);
        assertThatThrownBy(() -> FileUtils.resolveWithin(root, "folder/upload.txt")).isInstanceOf(UnsafePathException.class);
        assertThat(new File(outside, "upload.txt")).doesNotExist();
    }

    @Test
    public void theFileReturnedIsThePathThatWasChecked() throws Exception {
        final File root    = temporary.newFolder("cache", "USERS", "7");
        final File outside = temporary.newFolder("archive");
        link(new File(root, "link"), outside);

        // The file returned is the path that was checked, so a file can't be written through a link that leads out,
        // even where a folder before it doesn't exist.
        assertThatThrownBy(() -> Files.write(FileUtils.resolveWithin(root, "missing/../link/upload.txt").toPath(), new byte[]{1})).isInstanceOf(UnsafePathException.class);
        assertThat(new File(outside, "upload.txt")).doesNotExist();

        // The ".." parts are taken out, so a file inside can be written through a folder that doesn't exist.
        final File file = FileUtils.resolveWithin(root, "missing/../upload.txt");
        assertThat(file).isEqualTo(new File(root, "upload.txt"));
        Files.write(file.toPath(), new byte[]{1});
        assertThat(new File(root, "upload.txt")).exists();
    }

    @Test
    public void aLinkThatStaysInsideIsFollowed() throws Exception {
        final File root     = temporary.newFolder("cache", "USERS", "7");
        final File resource = temporary.newFolder("cache", "USERS", "7", "resource");
        link(new File(root, "link"), resource);

        assertThat(FileUtils.resolveWithin(root, "link/upload.txt")).isEqualTo(new File(root, "link/upload.txt"));
        assertThat(FileUtils.resolveWithin(root, "missing/../link/folder")).isEqualTo(new File(root, "link/folder"));
        assertThat(FileUtils.resolveWithin(root, "link")).isEqualTo(new File(root, "link"));
    }

    @Test
    public void aFolderThatIsNotThereYetHoldsItsPaths() throws Exception {
        // A user's cache folder may not have been made yet when a path in it is first asked for.
        final File root = new File(temporary.newFolder("cache", "USERS"), "7");

        assertThat(FileUtils.resolveWithin(root, "resource/upload.txt")).isEqualTo(new File(root, "resource/upload.txt"));
        assertThatThrownBy(() -> FileUtils.resolveWithin(root, "../8/upload.txt")).isInstanceOf(UnsafePathException.class);
    }

    @Test
    public void aNullOrNulPathIsRefused() throws Exception {
        final File root = temporary.newFolder("cache");

        assertThatThrownBy(() -> FileUtils.resolveWithin(root, null)).isInstanceOf(UnsafePathException.class);
        assertThatThrownBy(() -> FileUtils.resolveWithin(root, "upload.txt\u0000.dcm")).isInstanceOf(UnsafePathException.class);
    }

    @Test
    public void anUploadNameWithFoldersStaysAsItWasGiven() throws Exception {
        // Upload names keep their folders, as they always have; only a name that leads out of the folder is refused.
        final File root = temporary.newFolder("upload");

        assertThat(FileUtils.resolveWithin(root, "series/1/scan.dcm")).isEqualTo(new File(root, "series/1/scan.dcm"));
        assertThatThrownBy(() -> FileUtils.resolveWithin(root, "series/../../scan.dcm")).isInstanceOf(UnsafePathException.class);
    }

    @Test
    public void aCatalogEntryLinkedFromOtherStorageIsStillServed() throws Exception {
        // A site or pipeline may keep a resource's files elsewhere and link them into the resource folder.
        final File storage  = temporary.newFolder("storage");
        final File resource = temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "1", "DICOM");
        final File stored   = new File(storage, "1.dcm");
        Files.write(stored.toPath(), new byte[]{1});
        try {
            Files.createSymbolicLink(new File(resource, "1.dcm").toPath(), stored.toPath());
            Files.createSymbolicLink(new File(resource, "linked").toPath(), storage.toPath());
        } catch (UnsupportedOperationException | java.io.IOException e) {
            Assume.assumeNoException("This file system can't make symbolic links", e);
        }

        assertThat(FileUtils.resolveWithinAsWritten(resource, "1.dcm")).isEqualTo(new File(resource, "1.dcm"));
        assertThat(FileUtils.resolveWithinAsWritten(resource, "linked/1.dcm")).isEqualTo(new File(resource, "linked/1.dcm"));
        assertThat(Files.readAllBytes(FileUtils.resolveWithinAsWritten(resource, "1.dcm").toPath())).containsExactly(1);
        // The stricter check, used where an upload writes, still refuses a link that leads out.
        assertThatThrownBy(() -> FileUtils.resolveWithin(resource, "1.dcm")).isInstanceOf(UnsafePathException.class);
    }

    @Test
    public void aCatalogEntryThatClimbsOutOfItsFolderIsRefused() throws Exception {
        final File resource = temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "2", "DICOM");

        for (final String path : new String[]{"../1.dcm", "a/../../1.dcm", "../../../../../other/1.dcm", ".."}) {
            assertThatThrownBy(() -> FileUtils.resolveWithinAsWritten(resource, path)).as(path).isInstanceOf(UnsafePathException.class);
        }
        assertThatThrownBy(() -> FileUtils.resolveWithinAsWritten(resource, null)).isInstanceOf(UnsafePathException.class);
        assertThatThrownBy(() -> FileUtils.resolveWithinAsWritten(resource, "1.dcm\u0000.txt")).isInstanceOf(UnsafePathException.class);
        // A path inside, including one that steps out of a sub-folder and back, or one written with a leading slash,
        // names something inside the folder, as new File(folder, path) does.
        assertThat(FileUtils.resolveWithinAsWritten(resource, "a/../1.dcm")).isEqualTo(new File(resource, "a/../1.dcm"));
        assertThat(FileUtils.resolveWithinAsWritten(resource, "/1.dcm")).isEqualTo(new File(resource, "/1.dcm"));
    }

    private static void link(final File link, final File target) {
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath());
        } catch (UnsupportedOperationException | java.io.IOException e) {
            Assume.assumeNoException("This file system can't make symbolic links", e);
        }
    }
}
