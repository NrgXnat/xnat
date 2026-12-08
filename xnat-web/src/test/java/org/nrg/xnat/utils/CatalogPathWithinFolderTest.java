/*
 * web: org.nrg.xnat.utils.CatalogPathWithinFolderTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.utils;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.nrg.xdat.bean.CatEntryBean;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the check that keeps the path a catalog entry gives for its file inside the catalog's folder. The path is
 * compared as it is written, so a file linked into the folder from other storage is still inside it.
 */
public class CatalogPathWithinFolderTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private File   resource;
    private String folder;

    @Before
    public void setUp() throws Exception {
        resource = temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "2", "DICOM");
        folder   = resource.getAbsolutePath();
    }

    @Test
    public void aPathInsideTheFolderIsKept() {
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "/1.dcm")).isEqualTo(folder + "/1.dcm");
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "/series/1/1.dcm")).isEqualTo(folder + "/series/1/1.dcm");
        // A file that isn't there yet, such as the local copy of a remote file, is inside too.
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "/missing.dcm")).isEqualTo(folder + "/missing.dcm");
        // A folder written with a trailing slash is the same folder.
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder + "/", folder + "/1.dcm")).isEqualTo(folder + "/1.dcm");
    }

    @Test
    public void aPathThatStepsOutOfASubFolderAndBackIsKeptWorkedOut() {
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "/a/../b.dcm")).isEqualTo(folder + "/b.dcm");
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "/./a/./b.dcm")).isEqualTo(folder + "/a/b.dcm");
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "/../DICOM/b.dcm")).isEqualTo(folder + "/b.dcm");
    }

    @Test
    public void aPathThatClimbsOutIsRefused() {
        for (final String path : new String[]{
                folder + "/../1.dcm",
                folder + "/a/../../1.dcm",
                folder + "/../../1/DICOM/1.dcm",
                folder + "/../../../../../../../../other/1.dcm",
                folder + "/..",
                temporary.getRoot().getAbsolutePath() + "/other/1.dcm"}) {
            assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, path)).as(path).isNull();
        }
    }

    @Test
    public void theFolderItselfIsNotInside() {
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder)).isNull();
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "/a/..")).isNull();
    }

    @Test
    public void aSiblingFolderWithTheSamePrefixIsOutside() throws Exception {
        temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "2", "DICOM2");

        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "2/1.dcm")).isNull();
    }

    @Test
    public void aBlankOrInvalidPathIsRefused() {
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, null)).isNull();
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, " ")).isNull();
        assertThat(CatalogUtils.getPathWithinCatalogFolder(null, folder + "/1.dcm")).isNull();
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "/1.dcm\u0000.txt")).isNull();
    }

    @Test
    public void aFileLinkedIntoTheFolderIsServed() throws Exception {
        // A site or a pipeline may keep a resource's files on other storage and link them into the resource folder.
        final File storage = temporary.newFolder("storage");
        write(new File(storage, "1.dcm"));
        link(new File(resource, "1.dcm"), new File(storage, "1.dcm"));
        link(new File(resource, "linked"), storage);

        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "/1.dcm")).isEqualTo(folder + "/1.dcm");
        assertThat(CatalogUtils.getPathWithinCatalogFolder(folder, folder + "/linked/1.dcm")).isEqualTo(folder + "/linked/1.dcm");
        assertThat(Files.readAllBytes(CatalogUtils.getFile(entry("linked/1.dcm"), folder, "PROJ").toPath())).containsExactly(1);
    }

    @Test
    public void aPathThatReachesTheFolderByAnotherRouteIsKept() throws Exception {
        // XNAT reaches the archive through a link here, and the path is written with the archive's real path.
        final File real = temporary.newFolder("storage", "archive", "PROJ", "arc001", "SESSION", "RESOURCES", "notes");
        write(new File(real, "report.txt"));
        link(new File(temporary.getRoot(), "xnat"), new File(temporary.getRoot(), "storage"));
        final String linked = new File(temporary.getRoot(), "xnat/archive/PROJ/arc001/SESSION/RESOURCES/notes").getAbsolutePath();
        final String path   = linked + "/../../../../../../../storage/archive/PROJ/arc001/SESSION/RESOURCES/notes/report.txt";

        assertThat(CatalogUtils.getPathWithinCatalogFolder(linked, path)).isEqualTo(new File(real, "report.txt").getAbsolutePath());
        // A file that isn't there counts by where its folder really is, since an entry may name a file without the ".gz"
        // that its file has on disk. One whose folder is elsewhere, or isn't there, still doesn't count.
        assertThat(CatalogUtils.getPathWithinCatalogFolder(linked, linked + "/../../../../../../../storage/archive/PROJ/arc001/SESSION/RESOURCES/notes/missing.txt"))
                .isEqualTo(new File(real, "missing.txt").getAbsolutePath());
        assertThat(CatalogUtils.getPathWithinCatalogFolder(linked, linked + "/../../../../../../../storage/archive/PROJ/arc001/SESSION/RESOURCES/missing.txt")).isNull();
        assertThat(CatalogUtils.getPathWithinCatalogFolder(linked, linked + "/../../../../../../../storage/archive/PROJ/arc001/SESSION/RESOURCES/notes/gone/missing.txt")).isNull();
    }

    @Test
    public void anEntryTellsWhetherItsFileIsInsideTheFolder() {
        final CatalogUtils.CatalogEntryPathInfo inside  = new CatalogUtils.CatalogEntryPathInfo(entry("a/../1.dcm"), folder);
        final CatalogUtils.CatalogEntryPathInfo outside = new CatalogUtils.CatalogEntryPathInfo(entry("../../1/DICOM/1.dcm"), folder);

        assertThat(inside.isWithinCatalogFolder()).isTrue();
        assertThat(inside.entryPath).isEqualTo(folder + "/1.dcm");
        assertThat(outside.isWithinCatalogFolder()).isFalse();
    }

    @Test
    public void aRemoteEntryIsCheckedByWhereItsLocalCopyGoes() {
        final CatEntryBean inside = entry("https://storage.example.org/PROJ/1.dcm");
        inside.setCachepath("1.dcm");
        final CatEntryBean outside = entry("https://storage.example.org/PROJ/1.dcm");
        outside.setCachepath("../../1/DICOM/1.dcm");

        final CatalogUtils.CatalogEntryPathInfo remote = new CatalogUtils.CatalogEntryPathInfo(inside, folder);
        assertThat(remote.isWithinCatalogFolder()).isTrue();
        assertThat(remote.entryPath).isEqualTo("https://storage.example.org/PROJ/1.dcm");
        assertThat(remote.entryPathDest).isEqualTo(folder + "/1.dcm");
        assertThat(new CatalogUtils.CatalogEntryPathInfo(outside, folder).isWithinCatalogFolder()).isFalse();
        // The copy may also go to another folder, and has to stay inside that one.
        final File destination = new File(temporary.getRoot(), "cache/PROJ/DICOM");
        assertThat(new CatalogUtils.CatalogEntryPathInfo(inside, folder, destination.getAbsolutePath()).isWithinCatalogFolder()).isTrue();
        assertThat(new CatalogUtils.CatalogEntryPathInfo(outside, folder, destination.getAbsolutePath()).isWithinCatalogFolder()).isFalse();
    }

    private static CatEntryBean entry(final String uri) {
        final CatEntryBean entry = new CatEntryBean();
        entry.setUri(uri);
        return entry;
    }

    private static void write(final File file) throws IOException {
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), new byte[]{1});
    }

    private static void link(final File link, final File target) {
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath());
        } catch (UnsupportedOperationException | IOException e) {
            Assume.assumeNoException("This file system can't make symbolic links", e);
        }
    }
}
