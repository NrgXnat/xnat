package org.nrg.xnat.helpers.merge;

import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.nrg.action.ClientException;
import org.nrg.xdat.bean.CatCatalogBean;
import org.nrg.xdat.bean.CatDcmentryBean;
import org.nrg.xdat.bean.XnatImagescandataBean;
import org.nrg.xdat.bean.XnatImagesessiondataBean;
import org.nrg.xdat.bean.XnatResourcecatalogBean;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xnat.utils.ThreadAndProcessFileLock;
import org.restlet.data.Status;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.Writer;
import java.nio.file.Files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The check for files that are already archived, run again on a session whose scan was renamed after the first check.
 *
 * <p>A merge looks for already archived files before the project's anonymization script runs, and compares scans that
 * have the same ID. When the script gives a scan the UID of an archived scan with another ID, the scan is renamed onto
 * that scan afterward, and {@code MergePrearcToArchiveSession} then runs the check again on the renamed session. Here
 * the archived session holds a series as scan "10-CT1", and the same series arrives on its own as scan "10".</p>
 */
public class MergeSessionsAOverwriteCheckTest {
    private static final String PROJECT  = "PROJECT";
    private static final String ARCHIVED = "1.2.840.1.1";
    private static final String NEW      = "1.2.840.1.2";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static Object _savedPreferences;

    private File                     _upload;
    private File                     _existing;
    private XnatImagesessiondataBean _archived;

    /**
     * Reading a catalog takes a file lock, and the lock keeps its files under the site's cache path. It asks the site
     * preferences for that path once and keeps them. Left to ask, it would go to whatever application context an
     * earlier test in the same JVM left behind, which may be closed by now.
     */
    @BeforeClass
    public static void useATemporaryCachePath() {
        _savedPreferences = ReflectionTestUtils.getField(ThreadAndProcessFileLock.class, "PREFERENCES");
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.getCachePath()).thenReturn(System.getProperty("java.io.tmpdir"));
        ReflectionTestUtils.setField(ThreadAndProcessFileLock.class, "PREFERENCES", preferences);
    }

    @AfterClass
    public static void restoreTheCachePath() {
        ReflectionTestUtils.setField(ThreadAndProcessFileLock.class, "PREFERENCES", _savedPreferences);
    }

    @Before
    public void setUp() throws Exception {
        _upload = new File(folder.newFolder("prearchive"), "SESSION");
        _existing = new File(folder.newFolder("archive"), "SESSION");

        instance(_existing, "10-CT1", "archived.dcm", ARCHIVED);
        _archived = session(null, "10-CT1", new File(_existing, catalogPath("10-CT1")).getPath());
    }

    @Test
    public void aRenamedScanWithAnInstanceThatIsAlreadyArchivedUnderAnotherFileNameIsRefused() throws Exception {
        final Merge merge = uploaded("sent-again.dcm", ARCHIVED, false);
        merge.checkForConflict();

        final ClientException refused = catchThrowableOfType(() -> merge.checkForOverwrite(renamed()), ClientException.class);

        assertThat(refused).isNotNull();
        assertThat(refused.getStatus()).isEqualTo(Status.CLIENT_ERROR_CONFLICT);
        assertThat(refused).hasMessage(MergeSessionsA.CAT_ENTRY_MATCH);
    }

    @Test
    public void aRenamedScanWithAFileNameThatIsAlreadyArchivedIsRefused() throws Exception {
        final Merge merge = uploaded("archived.dcm", NEW, false);
        merge.checkForConflict();

        final ClientException refused = catchThrowableOfType(() -> merge.checkForOverwrite(renamed()), ClientException.class);

        assertThat(refused).isNotNull();
        assertThat(refused.getStatus()).isEqualTo(Status.CLIENT_ERROR_CONFLICT);
        assertThat(refused).hasMessage(MergeSessionsA.HAS_FILES);
    }

    @Test
    public void aRenamedScanWithOnlyNewInstancesIsNotRefused() throws Exception {
        final Merge merge = uploaded("new.dcm", NEW, false);
        merge.checkForConflict();

        merge.checkForOverwrite(renamed());
    }

    @Test
    public void aRenamedScanIsNotCheckedWhenFilesMayBeOverwritten() throws Exception {
        final Merge merge = uploaded("sent-again.dcm", ARCHIVED, true);
        merge.checkForConflict();

        merge.checkForOverwrite(renamed());
    }

    /**
     * Puts one instance in the prearchive session as scan "10", and returns the merge of that session into the
     * archived one.
     */
    private Merge uploaded(final String fileName, final String uid, final boolean overwriteFiles) throws Exception {
        instance(_upload, "10", fileName, uid);
        return new Merge(session(_upload.getPath(), "10", catalogPath("10")), overwriteFiles);
    }

    /**
     * Renames scan "10" in the prearchive session to "10-CT1", the way {@code ScanIdValidator} does, and returns the
     * session as it is rebuilt afterward.
     */
    private XnatImagesessiondataBean renamed() throws Exception {
        final File from = new File(_upload, "SCANS/10/DICOM");
        final File to   = new File(_upload, "SCANS/10-CT1/DICOM");
        Files.createDirectories(to.getParentFile().toPath());
        Files.move(from.toPath(), to.toPath());
        Files.move(new File(to, "scan_10_catalog.xml").toPath(), new File(_upload, catalogPath("10-CT1")).toPath());
        return session(_upload.getPath(), "10-CT1", catalogPath("10-CT1"));
    }

    private static String catalogPath(final String scanId) {
        return "SCANS/" + scanId + "/DICOM/scan_" + scanId + "_catalog.xml";
    }

    /**
     * Writes a file and a catalog that lists it as a DICOM instance, in the standard layout for the scan.
     */
    private static void instance(final File sessionDir, final String scanId, final String fileName, final String uid) throws Exception {
        final File catalogFile = new File(sessionDir, catalogPath(scanId));
        Files.createDirectories(catalogFile.getParentFile().toPath());
        Files.write(new File(catalogFile.getParentFile(), fileName).toPath(), new byte[]{1, 2, 3});

        final CatDcmentryBean entry = new CatDcmentryBean();
        entry.setUri(fileName);
        entry.setUid(uid);
        final CatCatalogBean catalog = new CatCatalogBean();
        catalog.addEntries_entry(entry);
        try (final Writer writer = Files.newBufferedWriter(catalogFile.toPath())) {
            catalog.toXML(writer, true);
        }
    }

    /**
     * A session with one scan that has a DICOM catalog.
     *
     * @param rootPath   The folder the catalog's path is relative to, or null when the path is absolute.
     * @param catalogUri The catalog's path.
     */
    private static XnatImagesessiondataBean session(final String rootPath, final String scanId, final String catalogUri) {
        final XnatResourcecatalogBean catalog = new XnatResourcecatalogBean();
        catalog.setLabel("DICOM");
        catalog.setUri(catalogUri);
        final XnatImagescandataBean scan = new XnatImagescandataBean();
        scan.setId(scanId);
        scan.addFile(catalog);
        final XnatImagesessiondataBean session = new XnatImagesessiondataBean();
        session.setProject(PROJECT);
        session.setPrearchivepath(rootPath);
        session.addScans_scan(scan);
        return session;
    }

    /** A merge of the prearchive session into the archived one. Only its checks are used. */
    private class Merge extends MergeSessionsA<XnatImagesessiondataBean> {
        Merge(final XnatImagesessiondataBean upload, final boolean overwriteFiles) {
            super(MergeSessionsAOverwriteCheckTest.this, _upload, upload, _upload.getPath(), _existing, _archived, _existing.getPath(), true, overwriteFiles, session -> { }, null, null);
        }

        @Override
        public Results<XnatImagesessiondataBean> mergeSessions(final XnatImagesessiondataBean src, final String srcRootPath, final XnatImagesessiondataBean dest, final String destRootPath, final File rootbackup) {
            return new Results<>(src);
        }

        @Override
        public void finalize(final XnatImagesessiondataBean session) {
        }

        @Override
        public String getCacheBKDirName() {
            return "merge";
        }
    }
}
