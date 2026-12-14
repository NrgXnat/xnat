/*
 * web: org.nrg.xnat.utils.CatalogUploadPathTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.utils;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.nrg.action.ClientException;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the paths that uploaded files are saved at, relative to their resource's folder. Every caller that stores
 * files in a resource passes through these checks, so a path that leads outside of the folder is refused once, here,
 * whichever route it came by.
 */
public class CatalogUploadPathTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void aPathInsideTheFolderIsUsedWithItsDotsWorkedOut() throws ClientException {
        assertThat(CatalogUtils.containedInstance("scan1.dcm")).isEqualTo("scan1.dcm");
        assertThat(CatalogUtils.containedInstance("DICOM/scan1.dcm")).isEqualTo("DICOM/scan1.dcm");
        assertThat(CatalogUtils.containedInstance("DICOM/./scan1.dcm")).isEqualTo("DICOM/scan1.dcm");
        assertThat(CatalogUtils.containedInstance("DICOM/old/../scan1.dcm")).isEqualTo("DICOM/scan1.dcm");
        assertThat(CatalogUtils.containedInstance("notes..txt")).isEqualTo("notes..txt");
        // A backslash separates folders, as in a path from Windows.
        assertThat(CatalogUtils.containedInstance("DICOM\\scan1.dcm")).isEqualTo("DICOM/scan1.dcm");
        assertThat(CatalogUtils.containedInstance("DICOM\\old\\..\\scan1.dcm")).isEqualTo("DICOM/scan1.dcm");
    }

    @Test
    public void aPathThatLeadsOutOfTheFolderOrIsTheFolderIsRefused() {
        for (final String instance : Arrays.asList("../scan1.dcm", "DICOM/../../scan1.dcm", "/data/scan1.dcm", "", ".", "DICOM/..", null,
                                                    "..\\scan1.dcm", "..\\..\\..\\scan2.dcm", "\\data\\scan1.dcm", "DICOM\\..\\..\\scan1.dcm")) {
            assertThatThrownBy(() -> CatalogUtils.containedInstance(instance)).as("path [%s]", instance)
                                                                            .isInstanceOf(ClientException.class)
                                                                            .hasMessage(CatalogUtils.OUTSIDE_RESOURCE_FOLDER);
        }
    }

    @Test
    public void anUploadIsStagedInsideTheStagingFolderHoweverItsPathIsWritten() throws IOException, ClientException {
        final Path staging = temporary.newFolder("resource", ".xnat-tmp-upload-1").toPath();

        assertThat(CatalogUtils.stagingFile(staging, "DICOM/scan1.dcm")).isEqualTo(staging.resolve("DICOM/scan1.dcm").toFile());
        // Paths that reach the staging step as written still name a file inside the staging folder.
        for (final String instance : Arrays.asList("/data/scan1.dcm", "..\\..\\scan1.dcm")) {
            assertThat(CatalogUtils.stagingFile(staging, instance).toPath()).as("path [%s]", instance).startsWithRaw(staging);
        }
        assertThatThrownBy(() -> CatalogUtils.stagingFile(staging, "../../scan1.dcm")).isInstanceOf(ClientException.class)
                                                                                    .hasMessage(CatalogUtils.OUTSIDE_RESOURCE_FOLDER);
    }

    @Test
    public void aFileIsSavedInsideTheFolderEvenWhenALinkInItLeadsElsewhere() throws IOException, ClientException {
        final File resource = temporary.newFolder("resource");
        final File other    = temporary.newFolder("other");
        Files.createDirectories(resource.toPath().resolve("DICOM"));
        Files.createSymbolicLink(resource.toPath().resolve("linked"), other.toPath());
        Files.createDirectories(resource.toPath().resolve("inner"));
        Files.createSymbolicLink(resource.toPath().resolve("shortcut"), resource.toPath().resolve("inner"));

        // A path inside the folder, and one through a link that stays inside it, are accepted.
        CatalogUtils.requireInsideFolder(resource, Arrays.asList("DICOM/scan1.dcm", "new/scan2.dcm", "shortcut/scan3.dcm"));

        // A path through a link that leads out of the folder is refused, and so is one that climbs out.
        for (final String instance : Arrays.asList("linked/scan1.dcm", "../other/scan1.dcm")) {
            assertThatThrownBy(() -> CatalogUtils.requireInsideFolder(resource, Collections.singletonList(instance)))
                    .as("path [%s]", instance)
                    .isInstanceOf(ClientException.class)
                    .hasMessage(CatalogUtils.OUTSIDE_RESOURCE_FOLDER);
        }
    }
}
