package org.nrg.xnat.archive;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.io.DicomInputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.nrg.action.ServerException;
import org.nrg.config.entities.Configuration;
import org.nrg.dcm.io.ResumableDicomInputStream;
import org.nrg.dicom.dicomedit.mizer.DE6Mizer;
import org.nrg.dicom.mizer.objects.DicomObjectI;
import org.nrg.dicom.mizer.service.MizerService;
import org.nrg.dicom.mizer.service.impl.BaseMizerService;
import org.nrg.framework.services.ContextService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.ArcArchivespecification;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.DicomObjectIdentifier;
import org.nrg.xnat.entities.ArchiveProcessorInstance;
import org.nrg.xnat.helpers.merge.AnonUtils;
import org.nrg.xnat.helpers.merge.anonymize.DefaultAnonUtils;
import org.nrg.xnat.helpers.prearchive.PrearcDatabase;
import org.nrg.xnat.helpers.prearchive.PrearcUtils;
import org.nrg.xnat.helpers.prearchive.SessionData;
import org.nrg.xnat.helpers.uri.URIManager;
import org.nrg.xnat.processor.services.ArchiveProcessorInstanceService;
import org.nrg.xnat.processors.ArchiveProcessor;
import org.nrg.xnat.restlet.util.FileWriterWrapperI;
import org.nrg.xnat.services.cache.UserProjectCache;
import org.nrg.xnat.turbine.utils.ArcSpecManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

/**
 * Runs the importer itself, with the prearchive database and the Spring context stood in for, to check when it tells an
 * {@link AnonymizedDicomListener} about an instance and what it gives it on each of the importer's paths.
 */
public class GradualDicomImporterListenerTest {
    private static final File FIXTURE = Paths.get("src", "test", "resources", "dicom", "1.MR.head_DHead.4.1.20061214.091206.156000.1632817982.dcm").toFile();

    private static final String HASHING_SCRIPT = String.join("\n",
            "version \"6.1\"",
            "(0020,000D) := hashUID[(0020,000D)]",
            "(0020,000E) := hashUID[(0020,000E)]");
    private static final String INLINE_SCRIPT = String.join("\n",
            "version \"6.1\"",
            "(0020,000D) := \"1.2.3.4\"");
    private static final String REJECTING_SCRIPT = String.join("\n",
            "version \"6.1\"",
            "reject[]");

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final List<MockedStatic<?>> statics   = new ArrayList<>();
    private final List<Call>            calls     = new ArrayList<>();
    private final List<AnonymizedDicomListener> listeners = new ArrayList<>();

    private ContextService                  contextService;
    private ArchiveProcessorInstanceService processorInstances;
    private AnonUtils                       anonUtils;
    private Configuration                   siteScript;
    private File                            prearchive;
    /** Run when the importer asks for the file's name, which it does with the received instance still open. */
    private Runnable                        whileTheInstanceIsHeld = () -> { };
    private String                          receivedStudyUid;
    private String                          receivedSeriesUid;
    /** What the prearchive's session row says, whatever the request said. Null to take the request's word. */
    private Boolean                         sessionRowPreventsAnon;

    @Before
    public void setUp() throws Exception {
        System.setProperty(ResumableDicomInputStream.SCRATCH_DIR_PROPERTY, folder.newFolder("scratch").getAbsolutePath());
        prearchive = folder.newFolder("prearchive");
        final Attributes fixture = header(FIXTURE);
        receivedStudyUid  = fixture.getString(Tag.StudyInstanceUID);
        receivedSeriesUid = fixture.getString(Tag.SeriesInstanceUID);
        listeners.add((original, anonymized, scriptApplied, session, parameters) -> calls.add(new Call(original, anonymized, scriptApplied)));

        processorInstances = mock(ArchiveProcessorInstanceService.class);
        contextService     = mock(ContextService.class);
        doReturn(Collections.emptyMap()).when(contextService).getBeansOfType(any());
        Mockito.when(contextService.getBeansOfType(AnonymizedDicomListener.class)).thenAnswer(invocation -> {
            // In registration order, as Spring returns them.
            final Map<String, AnonymizedDicomListener> beans = new LinkedHashMap<>();
            listeners.forEach(listener -> beans.put("listener" + beans.size(), listener));
            return beans;
        });
        doReturn(mock(UserProjectCache.class)).when(contextService).getBean(UserProjectCache.class);
        doReturn(new BaseMizerService(new ArrayList<>(Collections.singletonList(new DE6Mizer())))).when(contextService).getBeanSafely(MizerService.class);
        doReturn(processorInstances).when(contextService).getBeanSafely(ArchiveProcessorInstanceService.class);

        final MockedStatic<XDAT> xdat = open(Mockito.mockStatic(XDAT.class));
        xdat.when(XDAT::getContextService).thenReturn(contextService);
        xdat.when(XDAT::getSiteConfigPreferences).thenReturn(mock(SiteConfigPreferences.class));

        final ArcArchivespecification arcSpec = mock(ArcArchivespecification.class);
        doReturn(prearchive.getAbsolutePath()).when(arcSpec).getGlobalPrearchivePath();
        open(Mockito.mockStatic(ArcSpecManager.class)).when(ArcSpecManager::GetInstance).thenReturn(arcSpec);

        // The session row: the one this instance would create, or one already there with its own prevent-anon flag.
        open(Mockito.mockStatic(PrearcDatabase.class))
                .when(() -> PrearcDatabase.eitherGetOrCreateSession(any(SessionData.class), any(File.class), any()))
                .thenAnswer(invocation -> {
                    final SessionData session = invocation.getArgument(0);
                    final PrearcDatabase.Either<SessionData, SessionData> either = mock(PrearcDatabase.Either.class);
                    if (sessionRowPreventsAnon == null) {
                        doReturn(true).when(either).isLeft();
                        doReturn(session).when(either).getLeft();
                    } else {
                        session.setPreventAnon(sessionRowPreventsAnon);
                        doReturn(false).when(either).isLeft();
                        doReturn(session).when(either).getRight();
                    }
                    return either;
                });

        // Everything real but the file lock, which needs the prearchive's own lock directory.
        open(Mockito.mockStatic(PrearcUtils.class, invocation -> "lockFile".equals(invocation.getMethod().getName())
                                                                 ? mock(PrearcUtils.PrearcFileLock.class)
                                                                 : invocation.callRealMethod()));

        anonUtils  = mock(AnonUtils.class);
        siteScript = mock(Configuration.class);
        doReturn(Configuration.ENABLED_STRING).when(siteScript).getStatus();
        doReturn(7L).when(siteScript).getId();
        doReturn(HASHING_SCRIPT).when(siteScript).getContents();
        final MockedStatic<DefaultAnonUtils> anon = open(Mockito.mockStatic(DefaultAnonUtils.class));
        anon.when(DefaultAnonUtils::getService).thenReturn(anonUtils);
        anon.when(DefaultAnonUtils::getCachedSitewideAnon).thenReturn(siteScript);
    }

    @After
    public void tearDown() {
        statics.forEach(MockedStatic::closeOnDemand);
        System.clearProperty(ResumableDicomInputStream.SCRATCH_DIR_PROPERTY);
    }

    @Test
    public void aSiteScriptRunInMemoryIsReportedWithTheReceivedAndTheStoredIdentifiers() throws Exception {
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();

        assertEquals(1, importer(new HashMap<>()).call().size());

        assertEquals(1, calls.size());
        final Call call = calls.get(0);
        assertTrue(call.scriptApplied);
        assertEquals(receivedStudyUid, call.originalStudyUid);
        assertEquals(receivedSeriesUid, call.originalSeriesUid);
        final Attributes stored = header(storedFile());
        assertNotEquals(receivedStudyUid, stored.getString(Tag.StudyInstanceUID));
        assertEquals(stored.getString(Tag.StudyInstanceUID), call.anonymizedStudyUid);
        assertEquals(stored.getString(Tag.SeriesInstanceUID), call.anonymizedSeriesUid);
    }

    @Test
    public void theListenersAreToldOnceTheImporterHasLetGoOfWhatItHeldForTheInstance() throws Exception {
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        final File scratch = new File(System.getProperty(ResumableDicomInputStream.SCRATCH_DIR_PROPERTY));
        final List<Integer> spooledWhenTold = new ArrayList<>();
        listeners.add((original, anonymized, scriptApplied, session, parameters) -> spooledWhenTold.add(spooled(scratch)));
        // The namer is asked while the importer still holds the instance, which shows the read does spool.
        final List<Integer> spooledWhileHeld = new ArrayList<>();
        whileTheInstanceIsHeld = () -> spooledWhileHeld.add(spooled(scratch));

        importer(new HashMap<>()).call();

        assertEquals("the pixel data is spooled while the instance is imported", Collections.singletonList(1), spooledWhileHeld);
        assertEquals("and gone by the time the listeners run", Collections.singletonList(0), spooledWhenTold);
    }

    @Test
    public void withASiteScriptAndAnInlineScriptTheListenerIsCalledOnceWithTheResultOfBoth() throws Exception {
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put(GradualDicomImporter.ANON_SCRIPT_PARAM, INLINE_SCRIPT);

        importer(parameters).call();

        assertEquals(1, calls.size());
        final Call call = calls.get(0);
        assertTrue(call.scriptApplied);
        assertEquals(receivedStudyUid, call.originalStudyUid);
        assertEquals("the inline script runs last", "1.2.3.4", call.anonymizedStudyUid);
        assertNotEquals("the site script ran too", receivedSeriesUid, call.anonymizedSeriesUid);
        assertEquals(header(storedFile()).getString(Tag.SeriesInstanceUID), call.anonymizedSeriesUid);
    }

    @Test
    public void anInlineScriptOnItsOwnIsReportedAsAnonymized() throws Exception {
        doReturn(false).when(anonUtils).isSiteWideScriptEnabled();
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put(GradualDicomImporter.ANON_SCRIPT_PARAM, INLINE_SCRIPT);

        importer(parameters).call();

        assertEquals(1, calls.size());
        final Call call = calls.get(0);
        assertTrue(call.scriptApplied);
        assertEquals(receivedStudyUid, call.originalStudyUid);
        assertEquals("1.2.3.4", call.anonymizedStudyUid);
        assertEquals("the site script did not run", receivedSeriesUid, call.anonymizedSeriesUid);
    }

    @Test
    public void aSiteScriptThatIsSwitchedOnButDisabledInItsConfigurationIsReportedAsNotAnonymized() throws Exception {
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        doReturn(Configuration.DISABLED_STRING).when(siteScript).getStatus();

        importer(new HashMap<>()).call();

        assertEquals(1, calls.size());
        assertFalse(calls.get(0).scriptApplied);
        assertEquals(receivedStudyUid, calls.get(0).anonymizedStudyUid);
        assertEquals(receivedStudyUid, header(storedFile()).getString(Tag.StudyInstanceUID));
    }

    @Test
    public void anErrorFromAListenerDoesNotFailTheImport() throws Exception {
        // As a plugin's listener that cannot load one of its classes would throw.
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        listeners.add(0, (original, anonymized, scriptApplied, session, parameters) -> {
            throw new NoClassDefFoundError("a class the listener needs");
        });

        assertEquals(1, importer(new HashMap<>()).call().size());

        assertEquals("the other listener is still told", 1, calls.size());
        assertEquals(1, storedFiles().size());
    }

    @Test
    public void aFailedLookupOfTheListenersDoesNotFailTheImport() throws Exception {
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        Mockito.when(contextService.getBeansOfType(AnonymizedDicomListener.class)).thenThrow(new IllegalStateException("a listener bean that cannot be created"));

        assertEquals(1, importer(new HashMap<>()).call().size());

        assertTrue(calls.isEmpty());
        assertEquals(1, storedFiles().size());
    }

    @Test
    public void anInstanceStoredWithNoScriptIsReportedAsNotAnonymized() throws Exception {
        doReturn(false).when(anonUtils).isSiteWideScriptEnabled();

        importer(new HashMap<>()).call();

        assertEquals(1, calls.size());
        final Call call = calls.get(0);
        assertFalse(call.scriptApplied);
        assertEquals(receivedStudyUid, call.originalStudyUid);
        assertEquals(receivedStudyUid, call.anonymizedStudyUid);
        assertEquals(receivedSeriesUid, call.anonymizedSeriesUid);
        assertEquals(receivedStudyUid, header(storedFile()).getString(Tag.StudyInstanceUID));
    }

    @Test
    public void aScriptThatHadToRunOnTheWrittenFileIsReportedWithTheIdentifiersReadBackFromIt() throws Exception {
        // The request says the uploader anonymized the instance, so only the header is read; the session it joins
        // says otherwise, so the site script runs on the file after all.
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        sessionRowPreventsAnon = false;
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put(URIManager.PREVENT_ANON, "true");

        importer(parameters).call();

        assertEquals(1, calls.size());
        final Call call = calls.get(0);
        assertTrue(call.scriptApplied);
        assertEquals(receivedStudyUid, call.originalStudyUid);
        assertEquals(receivedSeriesUid, call.originalSeriesUid);
        final Attributes stored = header(storedFile());
        assertNotEquals(receivedStudyUid, stored.getString(Tag.StudyInstanceUID));
        assertEquals(stored.getString(Tag.StudyInstanceUID), call.anonymizedStudyUid);
        assertEquals(stored.getString(Tag.SeriesInstanceUID), call.anonymizedSeriesUid);
    }

    @Test
    public void aWholeReadThatTurnsOutToNeedNoScriptIsReportedAsNotAnonymized() throws Exception {
        // The site script is on and the request does not opt out, so the whole instance is read; the session it joins
        // was anonymized by its uploader, so no script runs.
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        sessionRowPreventsAnon = true;

        importer(new HashMap<>()).call();

        assertEquals(1, calls.size());
        assertFalse(calls.get(0).scriptApplied);
        assertEquals(receivedStudyUid, calls.get(0).anonymizedStudyUid);
    }

    @Test
    public void anInstanceAScriptRejectsIsNotReported() throws Exception {
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        doReturn(REJECTING_SCRIPT).when(siteScript).getContents();

        assertTrue(importer(new HashMap<>()).call().isEmpty());

        assertTrue(calls.isEmpty());
        assertTrue("nothing is stored", storedFiles().isEmpty());
    }

    @Test
    public void anInstanceAScriptRejectsOnTheWrittenFileIsNotReported() throws Exception {
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        doReturn(REJECTING_SCRIPT).when(siteScript).getContents();
        sessionRowPreventsAnon = false;
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put(URIManager.PREVENT_ANON, "true");

        assertTrue(importer(parameters).call().isEmpty());

        assertTrue(calls.isEmpty());
        assertTrue("nothing is stored", storedFiles().isEmpty());
    }

    @Test
    public void anInstanceAProcessorRejectsIsNotReported() throws Exception {
        doReturn(false).when(anonUtils).isSiteWideScriptEnabled();
        final ArchiveProcessor rejecting = mock(ArchiveProcessor.class);
        doReturn(true).when(rejecting).accept(any(), any(), any(), any(), any());
        doReturn(false).when(rejecting).process(any(), any(), any(), any(), any());
        doReturn(Collections.singletonMap("rejecting", rejecting)).when(contextService).getBeansOfType(ArchiveProcessor.class);
        final ArchiveProcessorInstance instance = mock(ArchiveProcessorInstance.class);
        doReturn(rejecting.getClass().getName()).when(instance).getProcessorClass();
        doReturn(Collections.singletonList(instance)).when(processorInstances)
                .getAllEnabledSiteProcessorsInOrderForLocation(GradualDicomImporter.NAME_OF_LOCATION_AT_BEGINNING_AFTER_DICOM_OBJECT_IS_READ);
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put(GradualDicomImporter.CUSTOM_PROC_PARAM, "true");

        assertTrue(importer(parameters).call().isEmpty());

        assertTrue(calls.isEmpty());
    }

    @Test
    public void aScriptThatFailsIsNotReported() throws Exception {
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        doReturn("version \"6.1\"\n(0020,000D := ((( not a script").when(siteScript).getContents();

        assertThrows(ServerException.class, () -> importer(new HashMap<>()).call());

        assertTrue(calls.isEmpty());
    }

    @Test
    public void aListenerThatThrowsDoesNotFailTheImport() throws Exception {
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        listeners.add(0, (original, anonymized, scriptApplied, session, parameters) -> {
            throw new IllegalStateException("the listener's own failure");
        });

        assertEquals(1, importer(new HashMap<>()).call().size());

        assertEquals("the other listener is still told", 1, calls.size());
        assertEquals(1, storedFiles().size());
    }

    @Test
    public void withNoListenerTheInstanceIsStoredAsBefore() throws Exception {
        doReturn(true).when(anonUtils).isSiteWideScriptEnabled();
        listeners.clear();

        assertEquals(1, importer(new HashMap<>()).call().size());

        assertNotEquals(receivedStudyUid, header(storedFile()).getString(Tag.StudyInstanceUID));
    }

    private GradualDicomImporter importer(final Map<String, Object> parameters) throws Exception {
        final FileWriterWrapperI upload = mock(FileWriterWrapperI.class);
        doReturn("instance.dcm").when(upload).getName();
        doReturn(new FileInputStream(FIXTURE)).when(upload).getInputStream();
        final UserI user = mock(UserI.class);
        doReturn("uploader").when(user).getLogin();

        @SuppressWarnings("unchecked")
        final DicomObjectIdentifier<XnatProjectdata> identifier = mock(DicomObjectIdentifier.class);
        doReturn(new TreeSet<>(Collections.singleton(Tag.StudyComments))).when(identifier).getTags();
        doReturn("SESS").when(identifier).getSessionLabel(any());
        doReturn("SUBJ").when(identifier).getSubjectLabel(any());

        final GradualDicomImporter importer = new GradualDicomImporter(null, user, upload, parameters);
        importer.setIdentifier(identifier);
        importer.setNamer(attributes -> {
            whileTheInstanceIsHeld.run();
            return "instance.dcm";
        });
        return importer;
    }

    /** How many spool files there are under the scratch directory, which keeps them in a directory of its own. */
    private static int spooled(final File scratch) {
        try (Stream<Path> paths = Files.walk(scratch.toPath())) {
            return (int) paths.filter(Files::isRegularFile).count();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private File storedFile() throws IOException {
        final List<File> stored = storedFiles();
        assertEquals("one instance is stored", 1, stored.size());
        return stored.get(0);
    }

    private List<File> storedFiles() throws IOException {
        try (Stream<Path> paths = Files.walk(prearchive.toPath())) {
            return paths.filter(Files::isRegularFile).map(Path::toFile).collect(Collectors.toList());
        }
    }

    private <T> MockedStatic<T> open(final MockedStatic<T> mocked) {
        statics.add(mocked);
        return mocked;
    }

    private static Attributes header(final File file) throws IOException {
        try (DicomInputStream in = new DicomInputStream(file)) {
            return in.readDatasetUntilPixelData();
        }
    }

    /** What one call gave the listener, read during the call: the objects are not to be kept after it. */
    private static final class Call {
        final String  originalStudyUid;
        final String  originalSeriesUid;
        final String  anonymizedStudyUid;
        final String  anonymizedSeriesUid;
        final boolean scriptApplied;

        Call(final DicomObjectI original, final DicomObjectI anonymized, final boolean scriptApplied) {
            this.originalStudyUid    = original.getString(Tag.StudyInstanceUID);
            this.originalSeriesUid   = original.getString(Tag.SeriesInstanceUID);
            this.anonymizedStudyUid  = anonymized.getString(Tag.StudyInstanceUID);
            this.anonymizedSeriesUid = anonymized.getString(Tag.SeriesInstanceUID);
            this.scriptApplied       = scriptApplied;
        }
    }
}
