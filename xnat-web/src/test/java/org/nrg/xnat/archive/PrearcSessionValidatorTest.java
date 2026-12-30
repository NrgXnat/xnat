package org.nrg.xnat.archive;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.nrg.framework.services.SerializerService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.bean.CatCatalogBean;
import org.nrg.xdat.bean.CatDcmentryBean;
import org.nrg.xdat.bean.XnatImagescandataBean;
import org.nrg.xdat.bean.XnatResourcecatalogBean;
import org.nrg.xdat.model.XnatImagescandataI;
import org.nrg.xdat.om.XnatImagesessiondata;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.archive.PrearcSessionValidator.Notice;
import org.nrg.xnat.helpers.merge.MergeSessionsA;
import org.nrg.xnat.utils.ThreadAndProcessFileLock;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.Writer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * What archive validation reports for a new scan whose series the existing session holds under another scan ID.
 */
public class PrearcSessionValidatorTest {
    private static final int MATCHING_FILES            = 14;
    private static final int SAME_NUMBER_DIFFERENT_UID = 17;
    private static final int SAME_UID_DIFFERENT_NUMBER = 18;

    private static final String PROJECT      = "PROJ";
    private static final String SERIES       = "1.2.840.1";
    private static final String OTHER_SERIES = "1.2.840.2";
    private static final String ARCHIVED     = "1.2.840.1.1";
    private static final String NEW          = "1.2.840.1.2";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private static Object savedPreferences;

    private MockedStatic<XDAT> xdat;
    private File               prearchive;
    private File               archive;

    /**
     * Reading a catalog takes a file lock, and the lock keeps its files under the site's cache path. It asks the site
     * preferences for that path once and keeps them. Left to ask, it would go to whatever application context an
     * earlier test in the same JVM left behind, which may be closed by now.
     */
    @BeforeClass
    public static void useATemporaryCachePath() {
        savedPreferences = ReflectionTestUtils.getField(ThreadAndProcessFileLock.class, "PREFERENCES");
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.getCachePath()).thenReturn(System.getProperty("java.io.tmpdir"));
        ReflectionTestUtils.setField(ThreadAndProcessFileLock.class, "PREFERENCES", preferences);
    }

    @AfterClass
    public static void restoreTheCachePath() {
        ReflectionTestUtils.setField(ThreadAndProcessFileLock.class, "PREFERENCES", savedPreferences);
    }

    @Before
    public void setUp() throws Exception {
        // Reading a catalog needs the real serializer; the validator's site settings come from the mock.
        final SerializerService serializer = XDAT.getSerializerService();
        xdat = mockStatic(XDAT.class);
        xdat.when(XDAT::getSerializerService).thenReturn(serializer);

        prearchive = new File(folder.newFolder("prearchive"), "SESSION");
        archive    = new File(folder.newFolder("archive"), "SESSION");
    }

    @After
    public void tearDown() {
        xdat.closeOnDemand();
    }

    @Test
    public void aSeriesHeldUnderAnotherScanIdIsReportedAsOneThatWillBeMerged() {
        final List<Notice> notices = validate(session(scan("10", SERIES)), session(scan("10-CT1", SERIES)));

        assertThat(messages(notices, SAME_UID_DIFFERENT_NUMBER)).singleElement().asString()
                .contains("(10-CT1)").contains("same UID, but a different number").contains("will be merged into it");
        assertThat(messages(notices, MATCHING_FILES)).isEmpty();
    }

    @Test
    public void aScanWithNoUidIsNotReportedAsOneThatWillBeMerged() {
        final List<Notice> notices = validate(session(scan("5", null)), session(scan("3", null)));

        assertThat(messages(notices, SAME_UID_DIFFERENT_NUMBER)).singleElement().asString()
                .contains("(3)").contains("same UID, but a different number").doesNotContain("merged");
    }

    // The archive renames a new scan onto the existing scan that has its UID, so the page compares the two scans' files.

    @Test
    public void aSeriesSentAgainWithAnInstanceItsExistingScanHasIsReportedAsMatchingFiles() throws Exception {
        final List<Notice> notices = validate(session(uploaded("10", SERIES, "sent-again.dcm", ARCHIVED)),
                                              session(archived("10-CT1", SERIES, "archived.dcm", ARCHIVED)));

        assertThat(messages(notices, SAME_UID_DIFFERENT_NUMBER)).hasSize(1);
        assertThat(messages(notices, MATCHING_FILES)).containsExactly(MergeSessionsA.CAT_ENTRY_MATCH);
    }

    @Test
    public void aSeriesSentAgainWithAFileNameItsExistingScanHasIsReportedAsMatchingFiles() throws Exception {
        final List<Notice> notices = validate(session(uploaded("10", SERIES, "archived.dcm", NEW)),
                                              session(archived("10-CT1", SERIES, "archived.dcm", ARCHIVED)));

        assertThat(messages(notices, MATCHING_FILES)).containsExactly(MergeSessionsA.CAT_ENTRY_MATCH);
    }

    @Test
    public void aSeriesSentAgainWithOnlyNewInstancesIsNotReportedAsMatchingFiles() throws Exception {
        final List<Notice> notices = validate(session(uploaded("10", SERIES, "new.dcm", NEW)),
                                              session(archived("10-CT1", SERIES, "archived.dcm", ARCHIVED)));

        assertThat(messages(notices, SAME_UID_DIFFERENT_NUMBER)).hasSize(1);
        assertThat(messages(notices, MATCHING_FILES)).isEmpty();
    }

    @Test
    public void aScanWhoseNumberAnotherSeriesHasIsComparedWithTheScanThatHasItsUid() throws Exception {
        // Existing scan 10 is another series, so the new scan is renamed onto 10-CT1. That worked before as well.
        final List<Notice> notices = validate(session(uploaded("10", SERIES, "sent-again.dcm", ARCHIVED)),
                                              session(archived("10", OTHER_SERIES, "other.dcm", "1.2.840.2.1"),
                                                      archived("10-CT1", SERIES, "archived.dcm", ARCHIVED)));

        assertThat(messages(notices, SAME_NUMBER_DIFFERENT_UID)).hasSize(1);
        assertThat(messages(notices, SAME_UID_DIFFERENT_NUMBER)).isEmpty();
        assertThat(messages(notices, MATCHING_FILES)).containsExactly(MergeSessionsA.CAT_ENTRY_MATCH);
    }

    @Test
    public void matchingFilesAreReportedOnceForSeveralScans() throws Exception {
        final List<Notice> notices = validate(session(uploaded("10", SERIES, "sent-again.dcm", ARCHIVED),
                                                      uploaded("11", OTHER_SERIES, "sent-again.dcm", "1.2.840.2.1")),
                                              session(archived("10-CT1", SERIES, "archived.dcm", ARCHIVED),
                                                      archived("11-CT1", OTHER_SERIES, "archived.dcm", "1.2.840.2.1")));

        assertThat(messages(notices, SAME_UID_DIFFERENT_NUMBER)).hasSize(2);
        assertThat(messages(notices, MATCHING_FILES)).containsExactly(MergeSessionsA.CAT_ENTRY_MATCH);
    }

    /**
     * Validates the new session against the existing one, and returns the notices.
     */
    private static List<Notice> validate(final XnatImagesessiondata src, final XnatImagesessiondata existing) {
        final PrearcSessionValidator validator = new PrearcSessionValidator(src, null, mock(UserI.class), PROJECT, new HashMap<>());
        validator.checkForConflicts(src, null, existing, null);

        @SuppressWarnings("unchecked") final List<Notice> notices = (List<Notice>) ReflectionTestUtils.getField(validator, "notices");
        assertThat(notices).isNotNull();
        return notices;
    }

    private static List<String> messages(final List<Notice> notices, final int code) {
        return notices.stream().filter(notice -> notice.getCode() == code).map(Notice::getMessage).toList();
    }

    private XnatImagesessiondata session(final XnatImagescandataI... scans) {
        final XnatImagesessiondata session = mock(XnatImagesessiondata.class);
        doReturn(Arrays.asList(scans)).when(session).getScans_scan();
        when(session.getProject()).thenReturn(PROJECT);
        when(session.getPrearchivepath()).thenReturn(prearchive.getPath());
        return session;
    }

    /**
     * A scan with no files.
     */
    private static XnatImagescandataI scan(final String id, final String uid) {
        final XnatImagescandataI scan = mock(XnatImagescandataI.class);
        when(scan.getId()).thenReturn(id);
        when(scan.getUid()).thenReturn(uid);
        return scan;
    }

    /**
     * A scan in the prearchive session with one DICOM instance. Its catalog's path is relative to the session folder.
     */
    private XnatImagescandataI uploaded(final String id, final String uid, final String fileName, final String instanceUid) throws Exception {
        final String catalogPath = catalogPath(id);
        instance(new File(prearchive, catalogPath), fileName, instanceUid);
        return scan(id, uid, catalogPath);
    }

    /**
     * A scan in the existing session with one DICOM instance. Its catalog's path is absolute.
     */
    private XnatImagescandataI archived(final String id, final String uid, final String fileName, final String instanceUid) throws Exception {
        final File catalogFile = new File(archive, catalogPath(id));
        instance(catalogFile, fileName, instanceUid);
        return scan(id, uid, catalogFile.getPath());
    }

    private static String catalogPath(final String scanId) {
        return "SCANS/" + scanId + "/DICOM/scan_" + scanId + "_catalog.xml";
    }

    /**
     * Writes a file and, beside it, a catalog that lists it as a DICOM instance.
     */
    private static void instance(final File catalogFile, final String fileName, final String instanceUid) throws Exception {
        Files.createDirectories(catalogFile.getParentFile().toPath());
        Files.write(new File(catalogFile.getParentFile(), fileName).toPath(), new byte[]{1, 2, 3});

        final CatDcmentryBean entry = new CatDcmentryBean();
        entry.setUri(fileName);
        entry.setUid(instanceUid);
        final CatCatalogBean catalog = new CatCatalogBean();
        catalog.addEntries_entry(entry);
        try (final Writer writer = Files.newBufferedWriter(catalogFile.toPath())) {
            catalog.toXML(writer, true);
        }
    }

    private static XnatImagescandataI scan(final String id, final String uid, final String catalogUri) {
        final XnatResourcecatalogBean catalog = new XnatResourcecatalogBean();
        catalog.setLabel("DICOM");
        catalog.setUri(catalogUri);
        final XnatImagescandataBean scan = new XnatImagescandataBean();
        scan.setId(id);
        scan.setUid(uid);
        scan.addFile(catalog);
        return scan;
    }
}
