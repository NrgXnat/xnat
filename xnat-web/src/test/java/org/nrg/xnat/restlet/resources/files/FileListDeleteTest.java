/*
 * web: org.nrg.xnat.restlet.resources.files.FileListDeleteTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.resources.files;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.nrg.xdat.bean.CatEntryBean;
import org.nrg.xdat.model.CatEntryI;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks which files a request to delete a resource's files removes. Only an entry whose file is inside the catalog's
 * folder is removed. Any other entry stays in the catalog, and its file is left alone.
 */
public class FileListDeleteTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void theEntriesInsideTheFolderAreRemoved() throws Exception {
        final File      resource = temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "2", "DICOM");
        final CatEntryI first    = entry("1.dcm");
        final CatEntryI second   = entry("series/../2.dcm");

        final Map<CatEntryI, File> files = FileList.filesToRemove(Arrays.asList(first, second), resource.getAbsolutePath());

        assertThat(files.keySet()).containsExactly(first, second);
        assertThat(files.get(first)).isEqualTo(new File(resource, "1.dcm"));
        assertThat(files.get(second)).isEqualTo(new File(resource, "2.dcm"));
    }

    @Test
    public void anEntryWhosePathLeadsOutOfTheFolderIsLeftAlone() throws Exception {
        final File      resource = temporary.newFolder("archive", "PROJ", "arc001", "SESSION", "SCANS", "2", "DICOM");
        final CatEntryI inside   = entry("1.dcm");
        final CatEntryI sibling  = entry("../../1/DICOM/1.dcm");
        final CatEntryI absolute = entry(new File(temporary.getRoot(), "archive/PROJ/arc001/SESSION/SCANS/1/DICOM/1.dcm").getAbsolutePath());

        assertThat(FileList.filesToRemove(Arrays.asList(inside, sibling, absolute), resource.getAbsolutePath())).containsOnlyKeys(inside);
        // A request that matches only entries like that removes nothing, and is answered as one that matched no file.
        assertThat(FileList.filesToRemove(Collections.singletonList(sibling), resource.getAbsolutePath())).isEmpty();
    }

    private static CatEntryI entry(final String uri) {
        final CatEntryBean entry = new CatEntryBean();
        entry.setUri(uri);
        return entry;
    }
}
