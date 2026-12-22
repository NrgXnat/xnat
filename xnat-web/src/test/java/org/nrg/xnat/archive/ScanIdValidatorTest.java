package org.nrg.xnat.archive;

import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.nrg.action.ClientException;
import org.nrg.framework.status.StatusMessage;
import org.nrg.xdat.bean.CatCatalogBean;
import org.nrg.xdat.bean.CatEntryBean;
import org.nrg.xdat.model.CatEntryI;
import org.nrg.xdat.model.XnatAbstractresourceI;
import org.nrg.xdat.model.XnatImagescandataI;
import org.nrg.xdat.om.XnatImagesessiondata;
import org.nrg.xdat.om.XnatResourcecatalog;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xft.XFTItem;
import org.nrg.xnat.helpers.prearchive.PrearcSession;
import org.nrg.xnat.utils.CatalogUtils;
import org.nrg.xnat.utils.ThreadAndProcessFileLock;
import org.restlet.data.Status;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Scan ID correction when a prearchive session is merged into a session that already holds some of its series.
 *
 * <p>Series A, B, C and D are CT series that all have Series Number 10. A lone series with that number is built as
 * scan "10"; several in one prearchive session are built as "10-CT1", "10-CT2" and so on.</p>
 */
public class ScanIdValidatorTest {
    private static final String PROJECT   = "PROJ";
    private static final String DICOM     = "DICOM";
    private static final String SECONDARY = "secondary";
    private static final String A         = "1.2.840.1";
    private static final String B         = "1.2.840.2";
    private static final String C         = "1.2.840.3";
    private static final String D         = "1.2.840.4";

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private static Object savedPreferences;

    private final List<XnatImagescandataI> existingScans = new ArrayList<>();
    private final List<XnatImagescandataI> incomingScans = new ArrayList<>();

    private File                 prearchive;
    private String               archive;
    private XnatImagesessiondata existing;
    private XnatImagesessiondata incoming;
    private PrearcSession        prearcSession;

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
        prearchive = temporaryFolder.newFolder("prearchive", PROJECT, "20260101_120000000", "SESSION");
        archive    = new File(temporaryFolder.getRoot(), "archive/" + PROJECT + "/arc001/SESSION").getAbsolutePath();

        existing = mock(XnatImagesessiondata.class);
        doReturn(existingScans).when(existing).getScans_scan();

        // The validator rewrites the prearchive session XML after each rename; the item here writes the scans' IDs.
        final XFTItem item = mock(XFTItem.class);
        when(item.clone()).thenReturn(item);
        doAnswer(invocation -> {
            invocation.<Writer>getArgument(0).write(sessionXml());
            return null;
        }).when(item).toXML(any(Writer.class), anyBoolean());
        incoming = mock(XnatImagesessiondata.class);
        doReturn(incomingScans).when(incoming).getScans_scan();
        when(incoming.getPrearchivepath()).thenReturn(prearchive.getAbsolutePath());
        when(incoming.getItem()).thenReturn(item);

        prearcSession = mock(PrearcSession.class);
        when(prearcSession.getProject()).thenReturn(PROJECT);
        when(prearcSession.getSessionDir()).thenReturn(prearchive);
    }

    // A series sent again on its own: its UID matches an existing scan, but no existing scan has its ID.

    @Test
    public void aSeriesSentAloneIsRenamedOntoTheSuffixedScanThatHoldsIt() throws Exception {
        archived("10-CT1", A);
        archived("10-CT2", B);
        final XnatImagescandataI scan = uploaded("10", A);

        final ScanIdValidator validator = validator(true, false);

        assertThat(validator.needsScanIdCorrection()).isTrue();
        assertThat(validator.call()).isTrue();
        assertHolds(scan, "10-CT1", A, DICOM, "SCANS/10-CT1/DICOM/scan_10-CT1_catalog.xml");
    }

    @Test
    public void aSeriesSentAloneIsRenamedTheSameWayWhenAnotherSeriesHoldsTheBareNumber() throws Exception {
        archived("10", C);
        archived("10-CT1", A);
        archived("10-CT2", B);
        final XnatImagescandataI scan = uploaded("10", A);

        final ScanIdValidator validator = validator(true, false);

        assertThat(validator.call()).isTrue();
        assertHolds(scan, "10-CT1", A, DICOM, "SCANS/10-CT1/DICOM/scan_10-CT1_catalog.xml");
    }

    @Test
    public void seriesSentTogetherAreMatchedToAScanHeldUnderTheBareNumber() throws Exception {
        archived("10", A);
        final XnatImagescandataI scanA = uploaded("10-CT1", A);
        final XnatImagescandataI scanB = uploaded("10-CT2", B);

        final ScanIdValidator validator = validator(true, false);

        assertThat(validator.call()).isTrue();
        assertHolds(scanA, "10", A, DICOM, "SCANS/10/DICOM/scan_10_catalog.xml");
        assertHolds(scanB, "10-CT2", B, DICOM, "SCANS/10-CT2/DICOM/scan_10-CT2_catalog.xml");
    }

    @Test
    public void withOverrideTheSeriesIsRenamedOntoItsExistingScanInsteadOfAddedAsADuplicate() throws Exception {
        archived("10-CT1", A);
        archived("10-CT2", B);
        final XnatImagescandataI scan = uploaded("10", A);

        final ScanIdValidator validator = validator(true, true);

        assertThat(validator.needsScanIdCorrection()).isTrue();
        assertThat(validator.call()).isTrue();
        assertHolds(scan, "10-CT1", A, DICOM, "SCANS/10-CT1/DICOM/scan_10-CT1_catalog.xml");
    }

    @Test
    public void aUidMatchUnderAnotherIdIsRefusedWhenMergingIsNotAllowed() throws Exception {
        archived("10-CT1", A);
        archived("10-CT2", B);
        uploaded("10", A);

        final ClientException refused = catchThrowableOfType(() -> validator(false, false), ClientException.class);

        assertThat(refused).isNotNull();
        assertThat(refused.getStatus()).isEqualTo(Status.CLIENT_ERROR_CONFLICT);
        assertThat(refused).hasMessageContaining("same UID, but a different number (10-CT1)");
    }

    @Test
    public void aScanWithNoUidIsStillRefusedWhenAnExistingScanWithAnotherIdHasNoUid() throws Exception {
        // Unchanged: validation takes two missing UIDs for a UID match under another ID, and refuses it.
        archived("3", null);
        uploaded("5", null);

        final ClientException refused = catchThrowableOfType(() -> validator(true, false), ClientException.class);

        assertThat(refused).isNotNull();
        assertThat(refused.getStatus()).isEqualTo(Status.CLIENT_ERROR_CONFLICT);
        assertThat(refused).hasMessageContaining("same UID, but a different number (3)");
    }

    @Test
    public void withOverrideAScanWithNoUidIsNotMarkedForRenamingOntoAnExistingScanWithNoUid() throws Exception {
        archived("3", null);
        uploaded("5", null);

        assertThat(validator(true, true).needsScanIdCorrection()).isFalse();
    }

    @Test
    public void aScanWithNoUidIsNotRenamedOntoAnotherScanWithNoUid() throws Exception {
        archived("3", null);
        archived("5", null);
        archived("10-CT1", A);
        final XnatImagescandataI noUid = uploaded("5", null);
        final XnatImagescandataI scanA = uploaded("10", A);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(noUid, "5", null, DICOM, "SCANS/5/DICOM/scan_5_catalog.xml");
        assertHolds(scanA, "10-CT1", A, DICOM, "SCANS/10-CT1/DICOM/scan_10-CT1_catalog.xml");
    }

    @Test
    public void aScanWithNoUidWhoseIdBelongsToAnotherSeriesGetsANewId() throws Exception {
        archived("3", null);
        archived("7", A);
        final XnatImagescandataI noUid = uploaded("7", null);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(noUid, "7-CT1", null, DICOM, "SCANS/7-CT1/DICOM/scan_7-CT1_catalog.xml");
    }

    @Test
    public void aScanWithAUidStaysOnAnExistingScanWithItsIdAndNoUidWhenAnotherScanIsRenamed() throws Exception {
        // Sent alone, scan 10 needs no correction and merges into the existing scan 10. It does the same here.
        archived("10", null);
        archived("11-CT1", A);
        final XnatImagescandataI scan10 = uploaded("10", B);
        final XnatImagescandataI scan11 = uploaded("11", A);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(scan10, "10", B, DICOM, "SCANS/10/DICOM/scan_10_catalog.xml");
        assertHolds(scan11, "11-CT1", A, DICOM, "SCANS/11-CT1/DICOM/scan_11-CT1_catalog.xml");
    }

    @Test
    public void aScanThatMatchesByIdAndUidNeedsNoCorrection() throws Exception {
        archived("10-CT1", A);
        archived("10-CT2", B);
        final XnatImagescandataI scan = uploaded("10-CT1", A);
        final Map<String, String> before = prearchiveFiles();

        final ScanIdValidator validator = validator(true, false);

        assertThat(validator.needsScanIdCorrection()).isFalse();
        assertThat(validator.call()).isFalse();
        assertThat(scan.getId()).isEqualTo("10-CT1");
        assertThat(prearchiveFiles()).isEqualTo(before);
    }

    // A scan with more than one resource keeps a catalog for each.

    @Test
    public void aRenameForAnIdConflictKeepsACatalogForEachResource() throws Exception {
        archived("10", A);
        final XnatImagescandataI scan = uploaded("10", B, DICOM, SECONDARY);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(scan, "10-CT1", B, DICOM, "SCANS/10-CT1/DICOM/scan_10-CT1_catalog.xml");
        assertHolds(scan, "10-CT1", B, SECONDARY, "SCANS/10-CT1/secondary/scan_10-CT1_secondary_catalog.xml");
    }

    @Test
    public void aRenameForAUidMatchPutsEachResourceWhereTheExistingScanKeepsThatResource() throws Exception {
        archived("10", C);
        archived("10-CT1", A,
                 catalog(SECONDARY, archive + "/SCANS/10-CT1/secondary/scan_10-CT1_secondary_catalog.xml"),
                 catalog(DICOM, archive + "/SCANS/10-CT1/DICOM/scan_10-CT1_catalog.xml"));
        final XnatImagescandataI scan = uploaded("10", A, DICOM, SECONDARY);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(scan, "10-CT1", A, DICOM, "SCANS/10-CT1/DICOM/scan_10-CT1_catalog.xml");
        assertHolds(scan, "10-CT1", A, SECONDARY, "SCANS/10-CT1/secondary/scan_10-CT1_secondary_catalog.xml");
    }

    @Test
    public void aResourceTheExistingScanDoesNotHaveUsesTheStandardLayout() throws Exception {
        archived("10", C);
        archived("10-CT1", A, catalog(DICOM, archive + "/SCANS/10-CT1/DICOM/older_name_catalog.xml"));
        final XnatImagescandataI scan = uploaded("10", A, DICOM, SECONDARY);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(scan, "10-CT1", A, DICOM, "SCANS/10-CT1/DICOM/older_name_catalog.xml");
        assertHolds(scan, "10-CT1", A, SECONDARY, "SCANS/10-CT1/secondary/scan_10-CT1_secondary_catalog.xml");
    }

    @Test
    public void aRenameForAUidMatchUsesTheExistingCatalogsOwnName() throws Exception {
        archived("10", C);
        archived("10-CT1", A, catalog(DICOM, archive + "/SCANS/10-CT1/DICOM/older_name_catalog.xml"));
        final XnatImagescandataI scan = uploaded("10", A);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(scan, "10-CT1", A, DICOM, "SCANS/10-CT1/DICOM/older_name_catalog.xml");
    }

    @Test
    public void aUidMatchWithAScanThatHasNoResourcesUsesTheStandardLayout() throws Exception {
        archived("10", C);
        archived("10-CT1", A, new XnatAbstractresourceI[0]);
        final XnatImagescandataI scan = uploaded("10", A);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(scan, "10-CT1", A, DICOM, "SCANS/10-CT1/DICOM/scan_10-CT1_catalog.xml");
    }

    @Test
    public void aUidMatchWithAScanWhoseResourceIsNotACatalogUsesTheStandardLayout() throws Exception {
        final XnatAbstractresourceI notACatalog = mock(XnatAbstractresourceI.class);
        when(notACatalog.getLabel()).thenReturn(DICOM);
        archived("10", C);
        archived("10-CT1", A, notACatalog);
        final XnatImagescandataI scan = uploaded("10", A);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(scan, "10-CT1", A, DICOM, "SCANS/10-CT1/DICOM/scan_10-CT1_catalog.xml");
    }

    @Test
    public void aUidMatchWithACatalogOutsideAScansFolderIsRefused() throws Exception {
        // In the standard layout the merge would write one catalog for both scans there and leave the existing files
        // in no catalog.
        archived("10-CT1", A, catalog(DICOM, "/data/elsewhere/series-a/catalog.xml"));
        archived("11", B);
        final XnatImagescandataI scanA = uploaded("10", A);
        final XnatImagescandataI scanC = uploaded("11", C);
        final Map<String, String> before = prearchiveFiles();

        final ClientException refused = catchThrowableOfType(validator(true, false)::call, ClientException.class);

        assertThat(refused).isNotNull();
        assertThat(refused.getStatus()).isEqualTo(Status.CLIENT_ERROR_CONFLICT);
        assertThat(refused).hasMessageContaining("existing scan 10-CT1").hasMessageContaining("DICOM catalog is not in a SCANS folder");
        // Scan 11 is first in the list of renames, and is not renamed either.
        assertThat(scanA.getId()).isEqualTo("10");
        assertThat(scanC.getId()).isEqualTo("11");
        assertThat(prearchiveFiles()).isEqualTo(before);
    }

    // A scan that is renamed because its ID is taken gets an ID that no other incoming scan has.

    @Test
    public void twoNewSeriesSentTogetherGetIdsThatNoOtherIncomingScanHas() throws Exception {
        archived("10", A);
        archived("10-CT1", B);
        final XnatImagescandataI scanC = uploaded("10-CT1", C);
        final XnatImagescandataI scanD = uploaded("10-CT2", D);

        assertThat(validator(true, false).call()).isTrue();

        // 10-CT2 is the first ID that no existing scan has, but scan D has it and keeps it.
        assertHolds(scanC, "10-CT3", C, DICOM, "SCANS/10-CT3/DICOM/scan_10-CT3_catalog.xml");
        assertHolds(scanD, "10-CT2", D, DICOM, "SCANS/10-CT2/DICOM/scan_10-CT2_catalog.xml");
    }

    @Test
    public void aNewIdIsNotOneThatALaterRenameFrees() throws Exception {
        // Scan 11-CT1 is renamed to 20, but only after scan 11 has been given its new ID.
        archived("11", A);
        archived("20", B);
        final XnatImagescandataI scanC = uploaded("11", C);
        final XnatImagescandataI scanB = uploaded("11-CT1", B);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(scanC, "11-CT2", C, DICOM, "SCANS/11-CT2/DICOM/scan_11-CT2_catalog.xml");
        assertHolds(scanB, "20", B, DICOM, "SCANS/20/DICOM/scan_20_catalog.xml");
    }

    // A rename onto an ID that another incoming scan still has would replace that scan's catalog.

    @Test
    public void aSubsetSentAgainIsRefusedWhenARenameWouldTakeAnotherIncomingScansId() throws Exception {
        archived("10-CT1", A);
        archived("10-CT2", B);
        archived("10-CT3", C);
        final XnatImagescandataI scanB = uploaded("10-CT1", B);
        final XnatImagescandataI scanC = uploaded("10-CT2", C);
        final Map<String, String> before = prearchiveFiles();

        final ClientException refused = refusedRename(validator(true, false));

        assertThat(refused).hasMessageContaining("10-CT1").hasMessageContaining("10-CT2");
        assertThat(scanB.getId()).isEqualTo("10-CT1");
        assertThat(scanC.getId()).isEqualTo("10-CT2");
        assertThat(prearchiveFiles()).isEqualTo(before);
    }

    @Test
    public void aFullSetSentInAnotherOrderIsRefusedWhenARenameWouldTakeAnotherIncomingScansId() throws Exception {
        archived("10", A);
        archived("10-CT1", B);
        archived("10-CT2", C);
        uploaded("10-CT1", C);
        uploaded("10-CT2", A);
        uploaded("10-CT3", B);
        final Map<String, String> before = prearchiveFiles();

        // With override this reached the renames before this check existed; without it, it does now.
        refusedRename(validator(true, true));
        refusedRename(validator(true, false));

        assertThat(prearchiveFiles()).isEqualTo(before);
    }

    @Test
    public void twoScansOfOneSeriesAreRefusedWhenBothWouldBeRenamedOntoItsExistingScan() throws Exception {
        // One series whose files carry two Series Numbers is built as two scans with one UID.
        archived("10-CT1", A);
        archived("10-CT2", B);
        final XnatImagescandataI first  = uploaded("10", A);
        final XnatImagescandataI second = uploaded("11", A);
        final Map<String, String> before = prearchiveFiles();

        final ClientException refused = refusedRename(validator(true, false));

        assertThat(refused).hasMessageContaining("11").hasMessageContaining("10-CT1");
        assertThat(first.getId()).isEqualTo("10");
        assertThat(second.getId()).isEqualTo("11");
        assertThat(prearchiveFiles()).isEqualTo(before);
    }

    @Test
    public void aRenameIntoTheFolderOfAnotherIncomingScanIsRefused() throws Exception {
        // Existing scan 20 keeps its files in the folder named for another ID, as a scan whose ID was edited does.
        archived("20", A, catalog(DICOM, archive + "/SCANS/10/DICOM/scan_10_catalog.xml"));
        final XnatImagescandataI scanB = uploaded("10", B);
        final XnatImagescandataI scanA = uploaded("11", A);
        final Map<String, String> before = prearchiveFiles();

        final ClientException refused = refusedRename(validator(true, false));

        assertThat(refused).hasMessageContaining("Scan 11 would be renamed to 20").hasMessageContaining("(10)");
        assertThat(scanB.getId()).isEqualTo("10");
        assertThat(scanA.getId()).isEqualTo("11");
        assertThat(prearchiveFiles()).isEqualTo(before);
    }

    @Test
    public void aRenameIntoAFolderNamedForAnotherIdIsAppliedWhenNoIncomingScanIsThere() throws Exception {
        archived("20", A, catalog(DICOM, archive + "/SCANS/10/DICOM/scan_10_catalog.xml"));
        final XnatImagescandataI scanA = uploaded("11", A);
        final XnatImagescandataI scanB = uploaded("12", B);

        assertThat(validator(true, false).call()).isTrue();

        assertHolds(scanA, "20", A, DICOM, "SCANS/10/DICOM/scan_10_catalog.xml");
        assertHolds(scanB, "12", B, DICOM, "SCANS/12/DICOM/scan_12_catalog.xml");
    }

    @Test
    public void renamesThatFreeEachIdBeforeItIsTakenAreApplied() throws Exception {
        archived("10", A);
        archived("10-CT1", B);
        archived("10-CT2", C);
        final XnatImagescandataI scanB = uploaded("10-CT1", B);
        final XnatImagescandataI scanA = uploaded("10-CT2", A);
        final XnatImagescandataI scanC = uploaded("10-CT3", C);

        assertThat(validator(true, true).call()).isTrue();

        assertHolds(scanB, "10-CT1", B, DICOM, "SCANS/10-CT1/DICOM/scan_10-CT1_catalog.xml");
        assertHolds(scanA, "10", A, DICOM, "SCANS/10/DICOM/scan_10_catalog.xml");
        assertHolds(scanC, "10-CT2", C, DICOM, "SCANS/10-CT2/DICOM/scan_10-CT2_catalog.xml");
    }

    private ScanIdValidator validator(final boolean allowSessionMerge, final boolean overrideExceptions) throws ClientException {
        return new ScanIdValidator(StatusMessage.DO_NOT_TRACK, existing, incoming, prearcSession, allowSessionMerge, overrideExceptions);
    }

    private static ClientException refusedRename(final ScanIdValidator validator) {
        final ClientException refused = catchThrowableOfType(validator::call, ClientException.class);
        assertThat(refused).as("the rename is refused").isNotNull();
        assertThat(refused.getStatus()).isEqualTo(Status.CLIENT_ERROR_CONFLICT);
        assertThat(refused).hasMessageContaining("another scan");
        return refused;
    }

    /**
     * Adds a scan to the existing session, with a DICOM catalog in the archive's standard layout.
     */
    private void archived(final String id, final String uid) {
        archived(id, uid, catalog(DICOM, archive + "/SCANS/" + id + "/DICOM/" + catalogName(id, DICOM)));
    }

    private void archived(final String id, final String uid, final XnatAbstractresourceI... resources) {
        existingScans.add(scan(id, uid, Arrays.asList(resources)));
    }

    /**
     * Adds a scan to the prearchive session and writes its files: two files and a catalog for each resource, laid
     * out as a session build leaves them, and the session XML. The files are named for the series and resource they
     * belong to.
     */
    private XnatImagescandataI uploaded(final String id, final String uid, final String... labels) throws IOException {
        final List<XnatAbstractresourceI> resources = new ArrayList<>();
        for (final String label : labels.length == 0 ? new String[]{DICOM} : labels) {
            final String folder = "SCANS/" + id + "/" + label;
            Files.createDirectories(new File(prearchive, folder).toPath());

            final CatCatalogBean catalog = new CatCatalogBean();
            for (final String name : fileNames(uid, label)) {
                Files.writeString(new File(prearchive, folder + "/" + name).toPath(), name);
                final CatEntryBean entry = new CatEntryBean();
                entry.setUri(name);
                catalog.addEntries_entry(entry);
            }

            final String catalogPath = folder + "/" + catalogName(id, label);
            try (final Writer writer = Files.newBufferedWriter(new File(prearchive, catalogPath).toPath())) {
                catalog.toXML(writer, true);
            }
            resources.add(catalog(label, catalogPath));
        }

        final XnatImagescandataI scan = scan(id, uid, resources);
        incomingScans.add(scan);
        Files.writeString(sessionXmlFile().toPath(), sessionXml());
        return scan;
    }

    private static XnatImagescandataI scan(final String id, final String uid, final List<XnatAbstractresourceI> resources) {
        final AtomicReference<String> currentId = new AtomicReference<>(id);
        final XnatImagescandataI      scan      = mock(XnatImagescandataI.class);
        when(scan.getId()).thenAnswer(invocation -> currentId.get());
        doAnswer(invocation -> {
            currentId.set(invocation.getArgument(0));
            return null;
        }).when(scan).setId(anyString());
        when(scan.getUid()).thenReturn(uid);
        when(scan.getXSIType()).thenReturn("xnat:ctScanData");
        doReturn(resources).when(scan).getFile();
        return scan;
    }

    private static XnatResourcecatalog catalog(final String label, final String uri) {
        final AtomicReference<String> currentUri = new AtomicReference<>(uri);
        final XnatResourcecatalog     catalog    = mock(XnatResourcecatalog.class);
        when(catalog.getLabel()).thenReturn(label);
        when(catalog.getUri()).thenAnswer(invocation -> currentUri.get());
        doAnswer(invocation -> {
            currentUri.set(invocation.getArgument(0));
            return null;
        }).when(catalog).setUri(anyString());
        return catalog;
    }

    private static String catalogName(final String id, final String label) {
        return DICOM.equals(label) ? "scan_" + id + "_catalog.xml" : "scan_" + id + "_" + label + "_catalog.xml";
    }

    private static List<String> fileNames(final String uid, final String label) {
        return Arrays.asList(uid + "." + label + ".1.dcm", uid + "." + label + ".2.dcm");
    }

    /**
     * Asserts that the scan has the ID, and that its resource's catalog is at the path in the prearchive session,
     * lists that series' files for the resource and has them beside it.
     */
    private void assertHolds(final XnatImagescandataI scan, final String id, final String uid, final String label, final String catalogPath) {
        assertThat(scan.getId()).isEqualTo(id);

        final List<XnatAbstractresourceI> resources = scan.getFile();
        final XnatAbstractresourceI resource = resources.stream().filter(candidate -> label.equals(candidate.getLabel())).findFirst().orElseThrow();
        assertThat(((XnatResourcecatalog) resource).getUri()).isEqualTo(catalogPath);

        final File catalogFile = new File(prearchive, catalogPath);
        assertThat(catalogFile).exists();
        final CatCatalogBean catalog = CatalogUtils.getCatalog(catalogFile, PROJECT);
        assertThat(catalog).isNotNull();
        final List<String> listed = catalog.getEntries_entry().stream().map(CatEntryI::getUri).toList();
        assertThat(listed).containsExactlyInAnyOrderElementsOf(fileNames(uid, label));
        for (final String name : fileNames(uid, label)) {
            assertThat(new File(catalogFile.getParentFile(), name)).exists();
        }
    }

    /**
     * The prearchive session's XML, which is beside the session folder.
     */
    private File sessionXmlFile() {
        return new File(prearchive.getPath() + ".xml");
    }

    /**
     * What the mocked session writes for its XML: the IDs its scans have at the time.
     */
    private String sessionXml() {
        return incomingScans.stream().map(XnatImagescandataI::getId).collect(Collectors.joining(",", "scans:", ""));
    }

    /**
     * Every file of the prearchive session with its content, to show that nothing was moved or rewritten: the files
     * in the session folder, and the session XML beside it.
     */
    private Map<String, String> prearchiveFiles() throws IOException {
        final Map<String, String> files = new TreeMap<>();
        final Path                root  = prearchive.getParentFile().toPath();
        try (final Stream<Path> paths = Files.walk(root)) {
            for (final Path path : paths.filter(Files::isRegularFile).toList()) {
                files.put(root.relativize(path).toString(), Files.readString(path));
            }
        }
        return files;
    }
}
