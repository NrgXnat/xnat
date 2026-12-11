/*
 * web: org.nrg.xnat.utils.CatalogUtilsGetFileTest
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
import org.nrg.xdat.bean.CatCatalogBean;
import org.nrg.xdat.bean.CatEntryBean;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks which file {@link CatalogUtils#getFile(org.nrg.xdat.model.CatEntryI, String, String)} gives for a catalog
 * entry. An entry names a file inside its catalog's folder, and one whose path leads anywhere else gives no file.
 */
public class CatalogUtilsGetFileTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private File   scan1;
    private File   scan2;
    private String folder;

    @Before
    public void setUp() throws Exception {
        scan1  = temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "1", "DICOM");
        scan2  = temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "2", "DICOM");
        folder = scan2.getAbsolutePath();
        write(new File(scan1, "1.dcm"), 1);
        write(new File(scan2, "1.dcm"), 2);
        write(new File(scan2, "series/2.dcm"), 3);
    }

    @Test
    public void anEntryInsideItsFolderGivesItsFile() throws Exception {
        assertThat(contentOf(CatalogUtils.getFile(entry("1.dcm", null), folder, "PROJ"))).isEqualTo(2);
        assertThat(contentOf(CatalogUtils.getFile(entry("series/2.dcm", null), folder, "PROJ"))).isEqualTo(3);
        // Stepping into a sub-folder and back out of it stays inside.
        assertThat(contentOf(CatalogUtils.getFile(entry("series/../1.dcm", null), folder, "PROJ"))).isEqualTo(2);
        // An absolute URI inside the folder, with the relative path in its ID, as XNAT writes it.
        assertThat(contentOf(CatalogUtils.getFile(entry(new File(scan2, "series/2.dcm").getAbsolutePath(), "series/2.dcm"), folder, "PROJ"))).isEqualTo(3);
    }

    @Test
    public void anEntryWhosePathLeadsOutOfItsFolderGivesNoFile() {
        // Each of these names the file of scan 1 from scan 2's catalog, which exists.
        final String other = new File(scan1, "1.dcm").getAbsolutePath();
        assertThat(CatalogUtils.getFile(entry("../../1/DICOM/1.dcm", null), folder, "PROJ")).isNull();
        assertThat(CatalogUtils.getFile(entry("series/../../../1/DICOM/1.dcm", null), folder, "PROJ")).isNull();
        // For an absolute URI the path comes from the ID, or failing that from the URI.
        assertThat(CatalogUtils.getFile(entry(other, "../../1/DICOM/1.dcm"), folder, "PROJ")).isNull();
        assertThat(CatalogUtils.getFile(entry(other, other), folder, "PROJ")).isNull();
        assertThat(CatalogUtils.getFile(entry(other, null), folder, "PROJ")).isNull();
    }

    @Test
    public void anEntryThatNamesItsFolderGivesNoFile() {
        assertThat(CatalogUtils.getFile(entry("series/..", null), folder, "PROJ")).isNull();
        assertThat(CatalogUtils.getFile(entry("../DICOM", null), folder, "PROJ")).isNull();
    }

    @Test
    public void aSiblingFolderWithTheSamePrefixIsOutside() throws Exception {
        final File sibling = temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "2", "DICOM2");
        write(new File(sibling, "1.dcm"), 4);

        assertThat(CatalogUtils.getFile(entry("../DICOM2/1.dcm", null), folder, "PROJ")).isNull();
    }

    @Test
    public void theLocalCopyOfARemoteFileStaysInsideItsFolder() throws Exception {
        final CatEntryBean inside = entry("https://storage.example.org/PROJ/1.dcm", "1.dcm");
        inside.setCachepath("1.dcm");
        final CatEntryBean outside = entry("https://storage.example.org/PROJ/1.dcm", "1.dcm");
        outside.setCachepath("../../1/DICOM/1.dcm");

        assertThat(contentOf(CatalogUtils.getFile(inside, folder, "PROJ"))).isEqualTo(2);
        assertThat(CatalogUtils.getFile(outside, folder, "PROJ")).isNull();
    }

    @Test
    public void aFileLinkedIntoTheFolderIsServed() throws Exception {
        // A site or a pipeline may keep a resource's files on other storage and link them into the resource folder.
        final File storage = temporary.newFolder("storage");
        write(new File(storage, "3.dcm"), 5);
        link(new File(scan2, "3.dcm"), new File(storage, "3.dcm"));
        link(new File(scan2, "linked"), storage);

        assertThat(contentOf(CatalogUtils.getFile(entry("3.dcm", null), folder, "PROJ"))).isEqualTo(5);
        assertThat(contentOf(CatalogUtils.getFile(entry("linked/3.dcm", null), folder, "PROJ"))).isEqualTo(5);
    }

    @Test
    public void anAbsoluteUriThroughAnotherRouteToTheFolderIsStillServed() throws Exception {
        // XNAT reaches the archive through a link here, and the entry's URI was written with the archive's real path.
        // The ID that formalizing the catalog works out from that URI starts with "..", and the file is still served.
        final File real   = temporary.newFolder("storage", "archive", "PROJ", "arc001", "SESSION", "RESOURCES", "notes");
        final File stored = new File(real, "report.txt");
        write(stored, 6);
        link(new File(temporary.getRoot(), "xnat"), new File(temporary.getRoot(), "storage"));
        final String catalogFolder = new File(temporary.getRoot(), "xnat/archive/PROJ/arc001/SESSION/RESOURCES/notes").getAbsolutePath();

        final CatEntryBean entry = entry(stored.getAbsolutePath(), null);
        final CatCatalogBean catalog = new CatCatalogBean();
        catalog.addEntries_entry(entry);
        CatalogUtils.formalizeCatalog(catalog, catalogFolder, "PROJ", null, null);

        assertThat(entry.getId()).startsWith("../");
        assertThat(contentOf(CatalogUtils.getFile(entry, catalogFolder, "PROJ"))).isEqualTo(6);
    }

    @Test
    public void aGzippedFileNamedWithoutItsGzThroughAnotherRouteToTheFolderIsStillServed() throws Exception {
        // As above, and the file is stored gzipped while the entry names it without ".gz", as older catalogs do. Only the
        // gzipped file exists, so where the named file really leads is worked out from its folder.
        final File real = temporary.newFolder("storage", "archive", "PROJ", "arc001", "SESSION", "SCANS", "3", "DICOM");
        write(new File(real, "1.dcm.gz"), 7);
        link(new File(temporary.getRoot(), "xnat"), new File(temporary.getRoot(), "storage"));
        final String catalogFolder = new File(temporary.getRoot(), "xnat/archive/PROJ/arc001/SESSION/SCANS/3/DICOM").getAbsolutePath();

        final CatEntryBean entry = entry(new File(real, "1.dcm").getAbsolutePath(), null);
        final CatCatalogBean catalog = new CatCatalogBean();
        catalog.addEntries_entry(entry);
        CatalogUtils.formalizeCatalog(catalog, catalogFolder, "PROJ", null, null);

        assertThat(contentOf(CatalogUtils.getFile(entry, catalogFolder, "PROJ"))).isEqualTo(7);
        // A missing file is still outside when its folder is: the folder's real path is what is compared.
        assertThat(CatalogUtils.getFile(entry(new File(scan1, "missing.dcm").getAbsolutePath(), null), catalogFolder, "PROJ")).isNull();
    }

    @Test
    public void anAbsoluteUriOutsideTheFolderGetsNoFileOnceFormalized() {
        final CatEntryBean entry = entry(new File(scan1, "1.dcm").getAbsolutePath(), null);
        final CatCatalogBean catalog = new CatCatalogBean();
        catalog.addEntries_entry(entry);
        CatalogUtils.formalizeCatalog(catalog, folder, "PROJ", null, null);

        assertThat(entry.getId()).isEqualTo("../../1/DICOM/1.dcm");
        assertThat(CatalogUtils.getFile(entry, folder, "PROJ")).isNull();
    }

    @Test
    public void thePathsOfAnEntryInsideItsFolderAreWorkedOut() {
        final CatalogUtils.CatalogEntryPathInfo info = new CatalogUtils.CatalogEntryPathInfo(entry("series/../1.dcm", null), folder);

        assertThat(info.entryPath).isEqualTo(new File(scan2, "1.dcm").getAbsolutePath());
        assertThat(info.entryPathDest).isEqualTo(new File(scan2, "1.dcm").getAbsolutePath());
        assertThat(info.catalogRelativePath).isEqualTo("series/../1.dcm");
    }

    private static CatEntryBean entry(final String uri, final String id) {
        final CatEntryBean entry = new CatEntryBean();
        entry.setUri(uri);
        if (id != null) {
            entry.setId(id);
        }
        return entry;
    }

    private static void write(final File file, final int content) throws IOException {
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), new byte[]{(byte) content});
    }

    private static int contentOf(final File file) throws IOException {
        assertThat(file).isNotNull();
        final byte[] bytes = Files.readAllBytes(file.toPath());
        assertThat(bytes).hasSize(1);
        return bytes[0];
    }

    private static void link(final File link, final File target) {
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath());
        } catch (UnsupportedOperationException | IOException e) {
            Assume.assumeNoException("This file system can't make symbolic links", e);
        }
    }
}
