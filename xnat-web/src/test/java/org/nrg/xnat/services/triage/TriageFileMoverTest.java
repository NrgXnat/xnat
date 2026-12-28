/*
 * web: org.nrg.xnat.services.triage.TriageFileMoverTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.services.triage;

import com.google.common.collect.ArrayListMultimap;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.nrg.action.ClientException;
import org.nrg.framework.services.ContextService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xnat.helpers.resource.direct.ResourceModifierA;
import org.nrg.xnat.helpers.uri.URIManager;
import org.nrg.xnat.helpers.uri.UriParserUtils;
import org.nrg.xnat.helpers.uri.archive.ResourceURII;
import org.restlet.data.Status;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Tests that approving a quarantined upload takes the files only from the resources folder of the project the triage
 * URI names, and puts them only inside the destination resource.
 */
public class TriageFileMoverTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private MockedStatic<XDAT> _xdat;
    private File               _upload;

    @Before
    public void setUp() throws Exception {
        final File triage = temporary.newFolder("triage");
        _upload = write("triage", "projects", "PROJECT", "resources", "1700000000000", "files", "scan.dcm");
        write("triage", "projects", "OTHER", "resources", "1700000000001", "files", "scan.dcm");
        write("other.txt");

        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.getTriagePath()).thenReturn(triage.getPath());
        _xdat = mockStatic(XDAT.class);
        _xdat.when(XDAT::getSiteConfigPreferences).thenReturn(preferences);
        _xdat.when(XDAT::getContextService).thenReturn(mock(ContextService.class));
    }

    @After
    public void tearDown() {
        _xdat.close();
    }

    @Test
    public void anUploadOfTheProjectIsFound() throws Exception {
        assertThat(source("/services/triage/projects/PROJECT/resources/1700000000000/files/scan.dcm")).isEqualTo(_upload);
        assertThat(source("/data/services/triage/projects/PROJECT/resources/1700000000000/files")).isEqualTo(_upload.getParentFile());
        assertThat(source("/services/triage/projects/PROJECT/resources/1700000000000")).isEqualTo(_upload.getParentFile().getParentFile());
    }

    @Test
    public void aSourceThatClimbsOutThroughItsPathIsRefused() throws Exception {
        assertThat(source("/services/triage/projects/PROJECT/resources/1700000000000/files/../../../../OTHER/resources/1700000000001/files/scan.dcm")).isNull();
        assertThat(source("/services/triage/projects/PROJECT/resources/1700000000000/../../../../../other.txt")).isNull();
    }

    @Test
    public void aSourceThatClimbsOutThroughItsResourceNameIsRefused() throws Exception {
        assertThat(source("/services/triage/projects/PROJECT/resources/..")).isNull();
        assertThat(source("/services/triage/projects/PROJECT/resources/../../OTHER/resources/1700000000001/files")).isNull();
    }

    @Test
    public void aProjectThatIsNotAPlainIdIsRefused() throws Exception {
        // ".." and "." would make the project's resources folder somewhere else in the triage folder.
        assertThat(source("/services/triage/projects/../resources/1700000000000/files")).isNull();
        assertThat(source("/services/triage/projects/./resources/1700000000000/files")).isNull();
        assertThat(new TriageFileMover().getSource(null, triageUri("PROJECT/../OTHER", "1700000000001", "/files"))).isNull();
        assertThat(new TriageFileMover().getSource(null, triageUri("", "1700000000000", "/files"))).isNull();
        assertThat(source("/services/triage")).isNull();
    }

    @Test
    public void aMoveFromASourceThatIsRefusedAddsNothing() throws Exception {
        final ResourceModifierA modifier = mock(ResourceModifierA.class);
        final TriageFileMover   mover    = moverAddingWith(modifier);

        assertThatThrownBy(() -> mover.move(null, 1, false, ArrayListMultimap.create(), UriParserUtils.parseURI("/services/triage/projects/PROJECT/resources/1700000000000/../../../OTHER/resources/1700000000001/files/scan.dcm"), destination("DICOM", null), null))
                .isInstanceOfSatisfying(ClientException.class, e -> assertThat(e.getStatus()).isEqualTo(Status.CLIENT_ERROR_BAD_REQUEST))
                .hasMessageContaining("source");
        verifyNoInteractions(modifier);
    }

    @Test
    public void aMoveToAPlaceOutsideTheResourceAddsNothing() throws Exception {
        final ResourceModifierA   modifier = mock(ResourceModifierA.class);
        final TriageFileMover     mover    = moverAddingWith(modifier);
        final URIManager.DataURIA src      = UriParserUtils.parseURI("/services/triage/projects/PROJECT/resources/1700000000000/files/scan.dcm");

        for (final ResourceURII dest : Arrays.asList(destination("DICOM", "/../scan.dcm"),
                                                     destination("DICOM", "/sub/../../scan.dcm"),
                                                     destination("DICOM", "/.."),
                                                     destination("DICOM", "//data/scan.dcm"),
                                                     destination("..", null),
                                                     destination(".", "/scan.dcm"),
                                                     destination("DICOM", "..", null),
                                                     destination("DICOM", "/..\\scan.dcm"),
                                                     destination("DICOM", "/sub\\..\\..\\scan.dcm"),
                                                     destination("DICOM", "\\\\data\\scan.dcm"))) {
            assertThatThrownBy(() -> mover.move(null, 1, false, ArrayListMultimap.create(), src, dest, null))
                    .as("resource [%s] type [%s] path [%s]", dest.getResourceLabel(), dest.getProps().get(URIManager.TYPE), dest.getResourceFilePath())
                    .isInstanceOfSatisfying(ClientException.class, e -> assertThat(e.getStatus()).isEqualTo(Status.CLIENT_ERROR_BAD_REQUEST))
                    .hasMessageContaining("destination");
        }
        verifyNoInteractions(modifier);
        assertThat(_upload).exists();
    }

    @Test
    public void approvingAFolderRemovesItsManifestAndEmptyFolders() throws Exception {
        write("triage", "projects", "PROJECT", "resources", "1700000000000", "files", ".manifest");
        Files.createDirectories(_upload.getParentFile().toPath().resolve("sub"));
        Files.delete(_upload.toPath());

        new TriageFileMover().cleanup(_upload.getParentFile());

        assertThat(_upload.getParentFile().getParentFile()).doesNotExist();
        assertThat(_upload.getParentFile().getParentFile().getParentFile()).exists();
    }

    @Test
    public void approvingAFolderKeepsFilesThatWereNotStored() throws Exception {
        final File manifest = write("triage", "projects", "PROJECT", "resources", "1700000000000", "files", ".manifest");
        final File added    = write("triage", "projects", "PROJECT", "resources", "1700000000000", "files", "sub", "added.dcm");
        Files.delete(_upload.toPath());

        new TriageFileMover().cleanup(_upload.getParentFile());

        assertThat(added).exists();
        assertThat(manifest).exists();
    }

    @Test
    public void aMoveInsideTheResourceGoesAhead() throws Exception {
        final ResourceModifierA   modifier = mock(ResourceModifierA.class);
        final TriageFileMover     mover    = moverAddingWith(modifier);
        final URIManager.DataURIA src      = UriParserUtils.parseURI("/services/triage/projects/PROJECT/resources/1700000000000/files/scan.dcm");

        mover.move(null, 1, false, ArrayListMultimap.create(), src, destination("DICOM", "/sub/scan.dcm"), null);
        mover.move(null, 1, false, ArrayListMultimap.create(), src, destination("DICOM", "/"), null);
        mover.move(null, 1, false, ArrayListMultimap.create(), src, destination(null, null), null);
        mover.move(null, 1, false, ArrayListMultimap.create(), src, destination("DICOM", "out", null), null);

        verify(modifier).addFile(anyList(), eq("DICOM"), isNull(), eq("/sub/scan.dcm"), isNull(), eq(false));
        verify(modifier).addFile(anyList(), eq("DICOM"), isNull(), isNull(), isNull(), eq(false));
        verify(modifier).addFile(anyList(), isNull(), isNull(), isNull(), isNull(), eq(false));
        verify(modifier).addFile(anyList(), eq("DICOM"), eq("out"), isNull(), isNull(), eq(false));
    }

    @Test
    public void approvingWithOverwriteStoresAFileAsItIs() throws Exception {
        final ResourceModifierA   modifier = mock(ResourceModifierA.class);
        final TriageFileMover     mover    = moverAddingWith(modifier);
        final URIManager.DataURIA src      = UriParserUtils.parseURI("/services/triage/projects/PROJECT/resources/1700000000000/files/scan.dcm");

        mover.move(null, 1, true, ArrayListMultimap.create(), src, destination("DICOM", "/"), null);

        // The last argument is "extract": overwrite must not turn it on.
        verify(modifier).addFile(anyList(), eq("DICOM"), isNull(), isNull(), isNull(), eq(false));
    }

    @Test
    public void approvingAFolderWithOverwriteStoresItsFilesAsTheyAre() throws Exception {
        final ResourceModifierA   modifier = mock(ResourceModifierA.class);
        final TriageFileMover     mover    = moverAddingWith(modifier);
        final URIManager.DataURIA src      = UriParserUtils.parseURI("/services/triage/projects/PROJECT/resources/1700000000000/files");

        mover.move(null, 1, true, ArrayListMultimap.create(), src, destination("DICOM", "/"), null);

        verify(modifier).addFile(anyList(), eq("DICOM"), isNull(), isNull(), isNull(), eq(false));
    }

    @Test
    public void aBackslashInTheDestinationSeparatesFolders() throws Exception {
        final ResourceModifierA   modifier = mock(ResourceModifierA.class);
        final TriageFileMover     mover    = moverAddingWith(modifier);
        final URIManager.DataURIA src      = UriParserUtils.parseURI("/services/triage/projects/PROJECT/resources/1700000000000/files/scan.dcm");

        mover.move(null, 1, false, ArrayListMultimap.create(), src, destination("DICOM", "/sub\\scan.dcm"), null);

        verify(modifier).addFile(anyList(), eq("DICOM"), isNull(), eq("/sub/scan.dcm"), isNull(), eq(false));
    }

    private static File source(final String uri) throws Exception {
        return new TriageFileMover().getSource(null, UriParserUtils.parseURI(uri));
    }

    private static URIManager.TriageURI triageUri(final String project, final String resource, final String remainder) {
        final Map<String, Object> properties = new HashMap<>();
        properties.put(URIManager.PROJECT_ID, project);
        properties.put(URIManager.XNAME, resource);
        properties.put(UriParserUtils._REMAINDER, remainder);
        return new URIManager.TriageURI(properties, "/services/triage/projects/" + project + "/resources/" + resource + remainder);
    }

    private static ResourceURII destination(final String label, final String path) {
        return destination(label, null, path);
    }

    private static ResourceURII destination(final String label, final String type, final String path) {
        final ResourceURII dest = mock(ResourceURII.class);
        when(dest.getResourceLabel()).thenReturn(label);
        when(dest.getResourceFilePath()).thenReturn(path);
        when(dest.getProps()).thenReturn(type == null ? Collections.emptyMap() : Collections.singletonMap(URIManager.TYPE, type));
        return dest;
    }

    private static TriageFileMover moverAddingWith(final ResourceModifierA modifier) throws Exception {
        final TriageFileMover mover = spy(new TriageFileMover());
        doReturn(modifier).when(mover).buildResourceModifier(any(), any(), anyBoolean(), any(), any());
        doReturn(null).when(mover).buildResourceInfo(any(), any(), any());
        return mover;
    }

    private File write(final String... parts) throws IOException {
        final File file = new File(temporary.getRoot(), String.join(File.separator, parts));
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), new byte[]{1});
        return file;
    }
}
