/*
 * web: org.nrg.xnat.snapshot.services.impl.SnapshotProviderTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.snapshot.services.impl;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.nrg.xdat.bean.CatEntryBean;
import org.nrg.xdat.model.CatEntryI;
import org.nrg.xnat.snapshot.FileResource;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks which stored snapshot {@link SnapshotProvider#findSnapshot(List, Path, String)} finds among the entries of a
 * scan's SNAPSHOTS catalog. A stored snapshot is served only from a file inside the catalog's folder.
 */
public class SnapshotProviderTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private Path folder;
    private File otherScans;

    @Before
    public void setUp() throws Exception {
        folder     = temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "1", "SNAPSHOTS").toPath();
        otherScans = new File(temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "2", "SNAPSHOTS"), "SESSION_2_qc.gif");
        write(folder.resolve("SESSION_1_qc.gif").toFile(), "scan 1");
        write(otherScans, "scan 2");
    }

    @Test
    public void aSnapshotInsideTheFolderIsFound() throws Exception {
        final Optional<FileResource> found = SnapshotProvider.findSnapshot(List.of(entry("SESSION_1_qc.gif", ORIGINAL)), folder, ORIGINAL);

        assertThat(found).isPresent();
        assertThat(contentOf(found.get())).isEqualTo("scan 1");
        assertThat(found.get().getContent()).isEqualTo(ORIGINAL);
        assertThat(found.get().getFormat()).isEqualTo("GIF");
    }

    @Test
    public void anEntryWhosePathLeadsOutOfTheFolderIsPassedOver() {
        // Each of these names the snapshot of scan 2 from scan 1's catalog, and that file exists.
        for (final String uri : List.of("../../2/SNAPSHOTS/SESSION_2_qc.gif", otherScans.getAbsolutePath())) {
            assertThat(SnapshotProvider.findSnapshot(List.of(entry(uri, ORIGINAL)), folder, ORIGINAL)).as(uri).isEmpty();
        }
    }

    @Test
    public void theSnapshotInsideTheFolderIsFoundAfterAnEntryThatLeadsOutOfIt() throws Exception {
        // When a snapshot is made again, its entry is added to the catalog after the one that was passed over.
        final List<CatEntryI> entries = List.of(entry("../../2/SNAPSHOTS/SESSION_2_qc.gif", ORIGINAL), entry("SESSION_1_qc.gif", ORIGINAL));

        final Optional<FileResource> found = SnapshotProvider.findSnapshot(entries, folder, ORIGINAL);

        assertThat(found).isPresent();
        assertThat(contentOf(found.get())).isEqualTo("scan 1");
    }

    @Test
    public void onlyAnEntryWithTheWantedContentIsFound() {
        assertThat(SnapshotProvider.findSnapshot(List.of(entry("SESSION_1_qc.gif", "THUMBNAIL")), folder, ORIGINAL)).isEmpty();
    }

    private static CatEntryBean entry(final String uri, final String content) {
        final CatEntryBean entry = new CatEntryBean();
        entry.setUri(uri);
        entry.setContent(content);
        entry.setFormat("GIF");
        return entry;
    }

    private static void write(final File file, final String content) throws IOException {
        Files.createDirectories(file.getParentFile().toPath());
        Files.writeString(file.toPath(), content, StandardCharsets.UTF_8);
    }

    private static String contentOf(final FileResource resource) throws IOException {
        return Files.readString(resource.getPath(), StandardCharsets.UTF_8);
    }

    private static final String ORIGINAL = "ORIGINAL";
}
