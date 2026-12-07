package org.nrg.xnat.archive;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Fragments;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomInputStream;
import org.dcm4che3.util.TagUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.rules.TemporaryFolder;
import org.nrg.dcm.io.ResumableDicomInputStream;
import org.nrg.dicom.dicomedit.mizer.DE6Mizer;
import org.nrg.dicom.mizer.objects.AnonymizationResult;
import org.nrg.dicom.mizer.objects.AnonymizationResultSuccess;
import org.nrg.dicom.mizer.objects.DicomObjectFactory;
import org.nrg.dicom.mizer.objects.DicomObjectI;
import org.nrg.dicom.mizer.service.MizerContext;
import org.nrg.dicom.mizer.service.impl.BaseMizerService;
import org.mockito.Mockito;
import org.nrg.xnat.archive.StoredDicomInstanceNotifier.FailureLog;
import org.nrg.xnat.helpers.prearchive.SessionData;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.ProxyFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.zip.GZIPOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * A listener has to see the identifiers an instance arrived with and the ones it was stored under, on each of the
 * three ways the importer stores an instance: read whole with the scripts run in memory, read in part with no script,
 * and read in part with a script then run on the written file. Each case here stores an instance the way the importer
 * does and checks what the listener was given against the file.
 */
public class StoredDicomInstanceNotifierTest {
    private static final File FIXTURE = Paths.get("src", "test", "resources", "dicom", "1.MR.head_DHead.4.1.20061214.091206.156000.1632817982.dcm").toFile();

    /**
     * The last tag of a partial read. The importer reads through the last tag its identifier needs, and takes the
     * Study and Series Instance UIDs from that header itself; the stock identifiers read through Study Comments.
     */
    private static final int ORDINARY_LAST_TAG = Tag.StudyComments;

    private static final String HASHING_SCRIPT = String.join("\n",
            "version \"6.1\"",
            "(0020,000D) := hashUID[(0020,000D)]",
            "(0020,000E) := hashUID[(0020,000E)]");

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private BaseMizerService    mizer;
    private SessionData         session;
    private Map<String, Object> parameters;
    private String              receivedStudyUid;
    private String              receivedSeriesUid;

    @Before
    public void setUp() throws Exception {
        mizer = new BaseMizerService(new ArrayList<>(Collections.singletonList(new DE6Mizer())));
        System.setProperty(ResumableDicomInputStream.SCRATCH_DIR_PROPERTY, folder.newFolder("scratch").getAbsolutePath());
        session = new SessionData();
        session.setProject("PROJ");
        session.setName("SESS");
        parameters = new HashMap<>();
        parameters.put(GradualDicomImporter.RECEIVER_AE_TITLE_PARAM, "RECEIVER");
        final Attributes fixture = readHeader(FIXTURE);
        receivedStudyUid  = fixture.getString(Tag.StudyInstanceUID);
        receivedSeriesUid = fixture.getString(Tag.SeriesInstanceUID);
    }

    @After
    public void tearDown() {
        System.clearProperty(ResumableDicomInputStream.SCRATCH_DIR_PROPERTY);
    }

    @Test
    public void wholeReadWithAScriptRunInMemoryGivesTheReceivedAndTheStoredIdentifiers() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceNotifier notifier = notifier(recorder);
        final File stored = new File(folder.getRoot(), "whole.dcm");
        final List<DicomObjectI> wrappers = new ArrayList<>();
        try (ReceivedDicomObject received = ReceivedDicomObject.read(new FileInputStream(FIXTURE), null, ORDINARY_LAST_TAG, true)) {
            final Attributes dataset = received.getDataset();
            notifier.keepReceived(dataset);
            final DicomObjectI wrapper = new DicomObjectFactory.MizerDicomObject(dataset);
            wrappers.add(wrapper);
            assertSuccess(mizer.anonymize(wrapper, context()));
            received.write(dataset, stored, "test");
            notifier.stored(dataset, true, session, parameters);
        } finally {
            wrappers.forEach(DicomObjectI::releaseScratchFiles);
        }

        assertEquals(1, recorder.calls.size());
        final Call call = recorder.calls.get(0);
        assertTrue(call.scriptApplied);
        assertEquals(receivedStudyUid, call.originalStudyUid);
        assertEquals(receivedSeriesUid, call.originalSeriesUid);
        assertNotEquals(receivedStudyUid, call.anonymizedStudyUid);
        assertNotEquals(receivedSeriesUid, call.anonymizedSeriesUid);
        final Attributes onDisk = readHeader(stored);
        assertEquals("the listener is given the Study Instance UID that was stored", onDisk.getString(Tag.StudyInstanceUID), call.anonymizedStudyUid);
        assertEquals("the listener is given the Series Instance UID that was stored", onDisk.getString(Tag.SeriesInstanceUID), call.anonymizedSeriesUid);
        assertSame(session, call.session);
        assertEquals("RECEIVER", call.parameters.get(GradualDicomImporter.RECEIVER_AE_TITLE_PARAM));
    }

    @Test
    public void partialReadWithNoScriptGivesTheReceivedIdentifiersTwice() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceNotifier notifier = notifier(recorder);
        final File stored = new File(folder.getRoot(), "partial.dcm");
        try (ReceivedDicomObject received = ReceivedDicomObject.read(new FileInputStream(FIXTURE), null, ORDINARY_LAST_TAG, false)) {
            final Attributes dataset = received.getDataset();
            assertFalse(received.isWhole());
            notifier.keepReceived(dataset);
            received.write(dataset, stored, "test");
            notifier.stored(dataset, false, session, parameters);
        }

        assertEquals(1, recorder.calls.size());
        final Call call = recorder.calls.get(0);
        assertFalse(call.scriptApplied);
        assertEquals(receivedStudyUid, call.originalStudyUid);
        assertEquals(receivedSeriesUid, call.originalSeriesUid);
        assertEquals(receivedStudyUid, call.anonymizedStudyUid);
        assertEquals(receivedSeriesUid, call.anonymizedSeriesUid);
    }

    @Test
    public void partialReadWithAScriptRunOnTheFileGivesTheStoredIdentifiersReadBackFromIt() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceNotifier notifier = notifier(recorder);
        final File stored = new File(folder.getRoot(), "fallback.dcm");
        try (ReceivedDicomObject received = ReceivedDicomObject.read(new FileInputStream(FIXTURE), null, ORDINARY_LAST_TAG, false)) {
            final Attributes dataset = received.getDataset();
            notifier.keepReceived(dataset);
            received.write(dataset, stored, "test");
            assertSuccess(mizer.anonymize(stored, context()));
            notifier.readBack(stored);
            notifier.stored(dataset, true, session, parameters);
        }

        assertEquals(1, recorder.calls.size());
        final Call call = recorder.calls.get(0);
        assertTrue(call.scriptApplied);
        assertEquals(receivedStudyUid, call.originalStudyUid);
        assertEquals(receivedSeriesUid, call.originalSeriesUid);
        final Attributes onDisk = readHeader(stored);
        assertNotEquals(receivedStudyUid, onDisk.getString(Tag.StudyInstanceUID));
        assertEquals(onDisk.getString(Tag.StudyInstanceUID), call.anonymizedStudyUid);
        assertEquals(onDisk.getString(Tag.SeriesInstanceUID), call.anonymizedSeriesUid);
        assertNull("the read back stops before the pixel data", call.anonymizedPixelData);
    }

    @Test
    public void whatAProcessorChangesAfterTheReadDoesNotReachTheOriginal() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceNotifier notifier = notifier(recorder);
        try (ReceivedDicomObject received = ReceivedDicomObject.read(new FileInputStream(FIXTURE), null, ORDINARY_LAST_TAG, true)) {
            final Attributes dataset = received.getDataset();
            notifier.keepReceived(dataset);
            // As an archive processor that remaps the study would, before any anonymization script.
            dataset.setString(Tag.StudyInstanceUID, VR.UI, "1.2.3.4");
            received.write(dataset, new File(folder.getRoot(), "remapped.dcm"), "test");
            notifier.stored(dataset, false, session, parameters);
        }

        final Call call = recorder.calls.get(0);
        assertEquals(receivedStudyUid, call.originalStudyUid);
        assertEquals("1.2.3.4", call.anonymizedStudyUid);
        assertFalse(call.scriptApplied);
    }

    @Test
    public void aListenerThatThrowsStopsNeitherTheOthersNorTheImport() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceListener failing = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new IllegalStateException("the listener's own failure");
        };
        storeUnchanged(notifier(failing, recorder), readHeader(FIXTURE));

        assertEquals("the listener after the failing one is still told", 1, recorder.calls.size());
    }

    @Test
    public void anErrorFromAListenerStopsNeitherTheOthersNorTheImport() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceListener failing = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new NoClassDefFoundError("a class the listener needs");
        };
        storeUnchanged(notifier(failing, recorder), readHeader(FIXTURE));

        assertEquals(1, recorder.calls.size());
    }

    @Test
    public void theOriginalLeavesSequencesOutAndTheStoredHeaderKeepsThem() throws Exception {
        final List<Object> seen = new ArrayList<>();
        final StoredDicomInstanceListener listener = (original, anonymized, scriptApplied, sessionData, params) -> {
            seen.add(original.getAttributes().contains(Tag.ReferencedStudySequence));
            seen.add(original.getAttributes().getString(Tag.StudyInstanceUID));
            seen.add(anonymized.getAttributes().getNestedDataset(Tag.ReferencedStudySequence).getString(Tag.ReferencedSOPInstanceUID));
        };
        final StoredDicomInstanceNotifier notifier = notifier(wanting(new int[]{Tag.ReferencedStudySequence, Tag.StudyInstanceUID}, listener));
        final Attributes dataset = readHeader(FIXTURE);
        final Attributes item = new Attributes();
        item.setString(Tag.ReferencedSOPInstanceUID, VR.UI, "1.2.3");
        dataset.newSequence(Tag.ReferencedStudySequence, 1).add(item);
        notifier.keepReceived(dataset);
        // As a script that rewrites the UIDs an instance refers to would, in place.
        dataset.getNestedDataset(Tag.ReferencedStudySequence).setString(Tag.ReferencedSOPInstanceUID, VR.UI, "9.9.9");
        notifier.stored(dataset, true, session, parameters);

        assertEquals(Arrays.asList(false, receivedStudyUid, "9.9.9"), seen);
    }

    @Test
    public void aStackOverflowInAListenerStopsNeitherTheOthersNorTheImport() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceListener overflowing = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new StackOverflowError();
        };
        storeUnchanged(notifier(overflowing, recorder), readHeader(FIXTURE));

        assertEquals(1, recorder.calls.size());
    }

    @Test
    public void anInterruptedListenerEndsTheRoundAndLeavesTheInterruptSet() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceListener interrupted = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new InterruptedException();
        };
        final StoredDicomInstanceNotifier notifier = notifier(interrupted, recorder);
        final Attributes dataset = readHeader(FIXTURE);
        notifier.keepReceived(dataset);
        try {
            notifier.stored(dataset, false, session, parameters);

            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(recorder.calls.isEmpty());
        } finally {
            // Cleared, so the interrupt does not reach the tests that follow on this thread.
            Thread.interrupted();
        }
    }

    @Test
    public void aListenerThatKeepsFailingIsRememberedAcrossInstances() throws Exception {
        final StoredDicomInstanceListener failing = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new IllegalStateException("down");
        };
        final FailureLog failures = new FailureLog();
        for (int instance = 0; instance < 3; instance++) {
            storeUnchanged(notifier(failures, failing), readHeader(FIXTURE));
        }

        assertEquals(Collections.singleton(failing.getClass().getName() + ".instanceStored:" + IllegalStateException.class.getName()), failures.traced());
    }

    @Test
    public void aListenerThatFailsForANewReasonIsRememberedForThatReasonToo() throws Exception {
        final boolean[] first = {true};
        final StoredDicomInstanceListener failing = (original, anonymized, scriptApplied, sessionData, params) -> {
            if (first[0]) {
                first[0] = false;
                throw new IllegalStateException("down");
            }
            throw new UnsupportedOperationException("something else");
        };
        final FailureLog failures = new FailureLog();
        for (int instance = 0; instance < 3; instance++) {
            storeUnchanged(notifier(failures, failing), readHeader(FIXTURE));
        }

        assertEquals(2, failures.traced().size());
    }

    @Test
    public void aListenerThatKeepsFailingLeavesOneStackTraceAndALineForEveryInstance() throws Throwable {
        final StoredDicomInstanceListener failing = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new IllegalStateException("down");
        };
        // One log for the three, each instance with a notifier of its own: what a caller that sets no import scope
        // gives the importer.
        final FailureLog failures = new FailureLog();

        final List<ILoggingEvent> errors = errorsLoggedBy(() -> {
            for (int instance = 0; instance < 3; instance++) {
                storeUnchanged(notifier(failures, failing), readHeader(FIXTURE));
            }
        });

        assertEquals(3, errors.size());
        assertEquals(1, withAStackTrace(errors));
        final String stored = StoredDicomInstanceNotifier.storedAs(new DicomObjectFactory.MizerDicomObject(readHeader(FIXTURE)));
        for (final ILoggingEvent error : errors) {
            assertTrue(error.getFormattedMessage(), error.getFormattedMessage().contains(stored));
        }
        assertTrue(errors.get(2).getFormattedMessage(), errors.get(2).getFormattedMessage().contains("down"));
    }

    @Test
    public void theStackTraceIsLoggedAgainOnceAnHourHasPassed() throws Throwable {
        final StoredDicomInstanceListener failing = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new IllegalStateException("down");
        };
        final long[]     nanos    = {0};
        final FailureLog failures = new FailureLog(() -> nanos[0]);

        final List<ILoggingEvent> errors = errorsLoggedBy(() -> {
            storeUnchanged(notifier(failures, failing), readHeader(FIXTURE));
            nanos[0] = TimeUnit.MINUTES.toNanos(59);
            storeUnchanged(notifier(failures, failing), readHeader(FIXTURE));
            nanos[0] = TimeUnit.MINUTES.toNanos(61);
            storeUnchanged(notifier(failures, failing), readHeader(FIXTURE));
        });

        assertEquals(3, errors.size());
        assertNotNull(errors.get(0).getThrowableProxy());
        assertNull(errors.get(1).getThrowableProxy());
        assertNotNull(errors.get(2).getThrowableProxy());
    }

    @Test
    public void aWrappedFailureWhoseCauseChangesGetsANewStackTraceAndNamesTheCauseInItsLine() throws Throwable {
        final Throwable[] cause = {new IllegalStateException("database down")};
        final StoredDicomInstanceListener failing = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new RuntimeException("could not record", cause[0]);
        };
        final FailureLog failures = new FailureLog();

        final List<ILoggingEvent> errors = errorsLoggedBy(() -> {
            storeUnchanged(notifier(failures, failing), readHeader(FIXTURE));
            storeUnchanged(notifier(failures, failing), readHeader(FIXTURE));
            cause[0] = new IllegalArgumentException("constraint violated");
            storeUnchanged(notifier(failures, failing), readHeader(FIXTURE));
        });

        assertEquals(3, errors.size());
        assertEquals(2, withAStackTrace(errors));
        assertNull(errors.get(1).getThrowableProxy());
        assertTrue(errors.get(1).getFormattedMessage(), errors.get(1).getFormattedMessage().contains("database down"));
        assertNotNull(errors.get(2).getThrowableProxy());
    }

    @Test
    public void aListenerThatCannotSayWhatItWantsLeavesOneStackTraceHoweverOftenItIsAsked() throws Throwable {
        final List<StoredDicomInstanceListener> listeners = Collections.singletonList(wanting(() -> {
            throw new IllegalStateException("not ready");
        }, new Recorder()));
        final FailureLog failures = new FailureLog();

        final List<ILoggingEvent> errors = errorsLoggedBy(() -> {
            for (int asked = 0; asked < 3; asked++) {
                StoredDicomInstanceNotifier.ReceivedTags.of(listeners, failures);
            }
        });

        assertEquals(3, errors.size());
        assertEquals(1, withAStackTrace(errors));
    }

    @Test
    public void aListenerThatFailsAlikeInBothMethodsLeavesAStackTraceForEach() throws Throwable {
        final List<StoredDicomInstanceListener> listeners = Collections.singletonList(new StoredDicomInstanceListener() {
            @Override
            public int[] receivedTags() {
                throw new IllegalStateException("not wired");
            }

            @Override
            public void instanceStored(final DicomObjectI original, final DicomObjectI anonymized, final boolean scriptApplied,
                                           final SessionData sessionData, final Map<String, Object> params) {
                throw new IllegalStateException("not wired");
            }
        });
        final FailureLog failures = new FailureLog();

        final List<ILoggingEvent> errors = errorsLoggedBy(() -> {
            for (int instance = 0; instance < 2; instance++) {
                storeUnchanged(new StoredDicomInstanceNotifier(listeners, failures, StoredDicomInstanceNotifier.ReceivedTags.of(listeners, failures)), readHeader(FIXTURE));
            }
        });

        assertEquals(4, errors.size());
        assertEquals(2, withAStackTrace(errors));
        assertNotNull(errors.get(0).getThrowableProxy());
        assertNotNull(errors.get(1).getThrowableProxy());
    }

    @Test
    public void anExceptionThatCannotBeDescribedIsStillLoggedAndDoesNotEscape() throws Throwable {
        final StoredDicomInstanceListener failing = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new IllegalStateException("down") {
                @Override
                public synchronized Throwable getCause() {
                    throw new UnsupportedOperationException("no cause for you");
                }
            };
        };
        final Recorder recorder = new Recorder();

        final List<ILoggingEvent> errors = errorsLoggedBy(() -> storeUnchanged(notifier(failing, recorder), readHeader(FIXTURE)));

        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getFormattedMessage(), errors.get(0).getFormattedMessage().contains("could not be described"));
        assertEquals(1, recorder.calls.size());
    }

    @Test
    public void aListenerSpringWrappedInAProxyIsNamedByItsOwnClass() {
        final Recorder target = new Recorder();
        final StoredDicomInstanceListener proxy = (StoredDicomInstanceListener) new ProxyFactory(target).getProxy();

        assertNotEquals(Recorder.class, proxy.getClass());
        assertEquals(Recorder.class.getName(), StoredDicomInstanceNotifier.nameOf(proxy));
    }

    @Test
    public void aFailedInstanceWhoseIdentifiersCannotBeReadIsStillLogged() {
        final DicomObjectI unreadable = Mockito.mock(DicomObjectI.class);
        Mockito.when(unreadable.getString(Tag.SeriesInstanceUID)).thenThrow(new IllegalStateException("closed"));

        assertEquals("an instance whose identifiers could not be read", StoredDicomInstanceNotifier.storedAs(unreadable));
    }

    @Test
    public void aFailedInstanceIsNamedByTheIdentifiersItWasStoredUnder() throws Exception {
        final Attributes stored = readHeader(FIXTURE);
        stored.setString(Tag.SeriesInstanceUID, VR.UI, "2.25.1");
        stored.setString(Tag.SOPInstanceUID, VR.UI, "2.25.2");

        assertEquals("series 2.25.1, SOP instance 2.25.2", StoredDicomInstanceNotifier.storedAs(new DicomObjectFactory.MizerDicomObject(stored)));
    }

    @Test
    public void theListenerCannotChangeTheOriginal() throws Exception {
        final StoredDicomInstanceListener meddling = (original, anonymized, scriptApplied, sessionData, params) ->
                assertThrows(UnsupportedOperationException.class, () -> original.getAttributes().setString(Tag.StudyInstanceUID, VR.UI, "1.2.3.4"));
        final Attributes dataset = readHeader(FIXTURE);
        storeUnchanged(notifier(meddling), dataset);

        assertEquals(receivedStudyUid, dataset.getString(Tag.StudyInstanceUID));
    }

    @Test
    public void theListenerCannotChangeTheRequestParameters() throws Exception {
        final StoredDicomInstanceListener meddling = (original, anonymized, scriptApplied, sessionData, params) ->
                assertThrows(UnsupportedOperationException.class, () -> params.put("prevent_anon", "true"));
        storeUnchanged(notifier(meddling), readHeader(FIXTURE));

        assertFalse(parameters.containsKey("prevent_anon"));
    }

    @Test
    public void whatOneListenerTriesToChangeInTheStoredHeaderDoesNotReachTheNext() throws Exception {
        final StoredDicomInstanceListener meddling = (original, anonymized, scriptApplied, sessionData, params) ->
                assertThrows(UnsupportedOperationException.class, () -> anonymized.getAttributes().setString(Tag.StudyInstanceUID, VR.UI, "9.9.9"));
        final Recorder recorder = new Recorder();
        storeUnchanged(notifier(meddling, recorder), readHeader(FIXTURE));

        assertEquals(1, recorder.calls.size());
        assertEquals(receivedStudyUid, recorder.calls.get(0).anonymizedStudyUid);
    }

    @Test
    public void theStoredHeaderReadBackFromTheFileIsReadOnlyToo() throws Exception {
        final List<String> seen = new ArrayList<>();
        final StoredDicomInstanceListener meddling = (original, anonymized, scriptApplied, sessionData, params) -> {
            seen.add(anonymized.getString(Tag.StudyInstanceUID));
            assertThrows(UnsupportedOperationException.class, () -> anonymized.getAttributes().setString(Tag.StudyInstanceUID, VR.UI, "9.9.9"));
            // Inside a sequence item as well.
            assertThrows(UnsupportedOperationException.class, () -> anonymized.getAttributes().getNestedDataset(Tag.DeidentificationMethodCodeSequence).setString(Tag.CodeValue, VR.SH, "0"));
        };
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceNotifier notifier = notifier(meddling, recorder);
        final File stored = new File(folder.getRoot(), "readonly.dcm");
        try (ReceivedDicomObject received = ReceivedDicomObject.read(new FileInputStream(FIXTURE), null, ORDINARY_LAST_TAG, false)) {
            final Attributes dataset = received.getDataset();
            notifier.keepReceived(dataset);
            received.write(dataset, stored, "test");
            assertSuccess(mizer.anonymize(stored, context()));
            notifier.readBack(stored);
            notifier.stored(dataset, true, session, parameters);
        }

        assertEquals(1, seen.size());
        assertEquals(1, recorder.calls.size());
        assertEquals(seen.get(0), recorder.calls.get(0).anonymizedStudyUid);
    }

    @Test
    public void anErrorWhileAFailureIsDescribedIsStillLoggedAndDoesNotEscape() throws Throwable {
        final StoredDicomInstanceListener failing = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new IllegalStateException("down") {
                @Override
                public synchronized Throwable getCause() {
                    throw new AssertionError("no cause for you");
                }
            };
        };
        final Recorder recorder = new Recorder();

        final List<ILoggingEvent> errors = errorsLoggedBy(() -> storeUnchanged(notifier(failing, recorder), readHeader(FIXTURE)));

        assertEquals(1, errors.size());
        assertTrue(errors.get(0).getFormattedMessage(), errors.get(0).getFormattedMessage().contains("could not be described"));
        assertEquals("the listener after the failing one is still told", 1, recorder.calls.size());
    }

    @Test
    public void runningOutOfMemoryWhileAFailureIsDescribedIsNotHidden() throws Exception {
        final StoredDicomInstanceListener failing = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new IllegalStateException("down") {
                @Override
                public synchronized Throwable getCause() {
                    throw new OutOfMemoryError("test");
                }
            };
        };

        assertThrows(OutOfMemoryError.class, () -> storeUnchanged(notifier(failing), readHeader(FIXTURE)));
    }

    @Test
    public void anErrorWhileTheInstanceIsNamedDoesNotEscape() {
        final DicomObjectI unreadable = Mockito.mock(DicomObjectI.class);
        Mockito.when(unreadable.getString(Tag.SeriesInstanceUID)).thenThrow(new AssertionError("closed"));

        assertEquals("an instance whose identifiers could not be read", StoredDicomInstanceNotifier.storedAs(unreadable));
    }

    @Test
    public void bulkDataThatAPartialReadLoadedAsBytesIsLeftOutEvenWhenItIsAskedFor() throws Exception {
        final int overlayData = 0x60023000;
        final int[] bulk = {Tag.RedPaletteColorLookupTableData, overlayData, Tag.EncapsulatedDocument};
        final List<Attributes> seen = new ArrayList<>();
        final StoredDicomInstanceListener record = (original, anonymized, scriptApplied, sessionData, params) -> seen.add(original.getAttributes());
        final Attributes dataset = readHeader(FIXTURE);
        dataset.setBytes(Tag.RedPaletteColorLookupTableData, VR.OW, new byte[4096]);
        dataset.setBytes(overlayData, VR.OB, new byte[512]);
        dataset.setBytes(Tag.EncapsulatedDocument, VR.OB, new byte[512]);
        storeUnchanged(notifier(wanting(new int[]{Tag.StudyInstanceUID, bulk[0], bulk[1], bulk[2], Tag.Rows}, record)), dataset);

        assertEquals(1, seen.size());
        for (final int tag : bulk) {
            assertFalse(TagUtils.toString(tag) + " is bulk data, and is not kept", seen.get(0).contains(tag));
        }
        assertEquals(receivedStudyUid, seen.get(0).getString(Tag.StudyInstanceUID));
        assertTrue("an ordinary binary element is kept", seen.get(0).contains(Tag.Rows));
    }

    @Test
    public void aFailedReadBackTellsNoListenerRatherThanGivingItTheHeaderFromBeforeTheScript() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceNotifier notifier = notifier(recorder);
        final Attributes dataset = readHeader(FIXTURE);
        notifier.keepReceived(dataset);
        notifier.readBack(new File(folder.getRoot(), "not-there.dcm"));
        notifier.stored(dataset, true, session, parameters);

        assertTrue(recorder.calls.isEmpty());
    }

    @Test
    public void aHeaderThatCannotBeCopiedTellsNoListenerAndFailsNothing() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceNotifier notifier = notifier(recorder);
        // No dataset at all: the copy throws.
        notifier.keepReceived(null);
        notifier.readBack(new File(folder.getRoot(), "not-there.dcm"));
        notifier.stored(readHeader(FIXTURE), false, session, parameters);

        assertTrue(recorder.calls.isEmpty());
    }

    @Test
    public void runningOutOfMemoryInAListenerIsNotHidden() throws Exception {
        final StoredDicomInstanceListener exhausted = (original, anonymized, scriptApplied, sessionData, params) -> {
            throw new OutOfMemoryError("test");
        };
        final StoredDicomInstanceNotifier notifier = notifier(exhausted);
        final Attributes dataset = readHeader(FIXTURE);
        notifier.keepReceived(dataset);

        assertThrows(OutOfMemoryError.class, () -> notifier.stored(dataset, false, session, parameters));
    }

    @Test
    public void theOriginalDecodesTextInTheCharacterSetItArrivedIn() throws Exception {
        final List<String> seen = new ArrayList<>();
        final StoredDicomInstanceListener listener = (original, anonymized, scriptApplied, sessionData, params) ->
                seen.add(original.getAttributes().getString(Tag.PatientName));
        final Attributes dataset = readHeader(FIXTURE);
        dataset.setString(Tag.SpecificCharacterSet, VR.CS, "ISO_IR 100");
        // As it arrives off the wire: bytes, which only the character set says how to read.
        dataset.setBytes(Tag.PatientName, VR.PN, "J\u00fcrgen".getBytes(StandardCharsets.ISO_8859_1));
        // The listener asks for the name only: the character set that says how to read it comes with it.
        storeUnchanged(notifier(wanting(new int[]{Tag.PatientName}, listener)), dataset);

        assertEquals(Collections.singletonList("J\u00fcrgen"), seen);
    }

    @Test
    public void aStoredFileThatIsGzippedIsReadBack() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceNotifier notifier = notifier(recorder);
        final File stored = new File(folder.getRoot(), "stored.dcm.gz");
        try (OutputStream out = new GZIPOutputStream(new FileOutputStream(stored))) {
            Files.copy(FIXTURE.toPath(), out);
        }
        final Attributes dataset = readHeader(FIXTURE);
        notifier.keepReceived(dataset);
        notifier.readBack(stored);
        notifier.stored(dataset, true, session, parameters);

        assertEquals(1, recorder.calls.size());
        assertEquals(receivedStudyUid, recorder.calls.get(0).anonymizedStudyUid);
        assertNull(recorder.calls.get(0).anonymizedPixelData);
    }

    @Test
    public void aListenerThatAsksForNothingInParticularIsGivenTheIdentifiersOnly() throws Exception {
        final List<Attributes> seen = new ArrayList<>();
        final StoredDicomInstanceListener listener = (original, anonymized, scriptApplied, sessionData, params) ->
                seen.add(new Attributes(original.getAttributes()));
        final Attributes dataset = readHeader(FIXTURE);
        storeUnchanged(notifier(listener), dataset);

        final Attributes original = seen.get(0);
        assertEquals(receivedStudyUid, original.getString(Tag.StudyInstanceUID));
        assertEquals(receivedSeriesUid, original.getString(Tag.SeriesInstanceUID));
        assertEquals(dataset.getString(Tag.SOPInstanceUID), original.getString(Tag.SOPInstanceUID));
        assertTrue("the fixture has a patient name to leave out", dataset.contains(Tag.PatientName));
        for (final int tag : original.tags()) {
            assertTrue("only the identifiers, and what says how to read them: " + Integer.toHexString(tag),
                       Arrays.asList(Tag.SpecificCharacterSet, Tag.TimezoneOffsetFromUTC, Tag.StudyInstanceUID, Tag.SeriesInstanceUID, Tag.SOPInstanceUID).contains(tag));
        }
    }

    @Test
    public void everyListenerIsGivenWhatAnyOfThemAskedFor() throws Exception {
        final List<Attributes> seen = new ArrayList<>();
        final StoredDicomInstanceListener record = (original, anonymized, scriptApplied, sessionData, params) ->
                seen.add(new Attributes(original.getAttributes()));
        final Attributes dataset = readHeader(FIXTURE);
        storeUnchanged(notifier(wanting(new int[]{Tag.PatientName}, record), wanting(new int[]{Tag.Modality}, record)), dataset);

        assertEquals(2, seen.size());
        for (final Attributes original : seen) {
            assertEquals(dataset.getString(Tag.PatientName), original.getString(Tag.PatientName));
            assertEquals(dataset.getString(Tag.Modality), original.getString(Tag.Modality));
            assertFalse("nobody asked for it", original.contains(Tag.StudyInstanceUID));
        }
    }

    @Test
    public void aListenerThatAnswersNullIsNotTakenToWantEverything() throws Exception {
        final List<Attributes> seen = new ArrayList<>();
        final StoredDicomInstanceListener record = (original, anonymized, scriptApplied, sessionData, params) ->
                seen.add(new Attributes(original.getAttributes()));
        // As a mock of the interface answers, or a listener whose field was never set.
        storeUnchanged(notifier(wanting((int[]) null, record), record), readHeader(FIXTURE));

        assertEquals("both are still told", 2, seen.size());
        assertFalse("and neither is given what nobody asked for", seen.get(0).contains(Tag.PatientName));
        assertEquals("the other's identifiers are kept", receivedStudyUid, seen.get(0).getString(Tag.StudyInstanceUID));
    }

    @Test
    public void aPrivateTagThatIsAskedForIsLeftOut() throws Exception {
        final List<Attributes> seen = new ArrayList<>();
        final StoredDicomInstanceListener record = (original, anonymized, scriptApplied, sessionData, params) ->
                seen.add(new Attributes(original.getAttributes()));
        final Attributes dataset = readHeader(FIXTURE);
        // Which block the creator gets depends on what the instance already holds, so the tags are read back.
        dataset.setString("ACME", 0x00990010, VR.LO, "another vendor's, in the next instance");
        final List<Integer> privateTags = new ArrayList<>();
        for (final int tag : dataset.tags()) {
            if (TagUtils.groupNumber(tag) == 0x0099) {
                privateTags.add(tag);
            }
        }
        assertEquals("the creator and its element", 2, privateTags.size());
        storeUnchanged(notifier(wanting(new int[]{privateTags.get(0), privateTags.get(1), Tag.StudyInstanceUID}, record)), dataset);

        assertFalse(seen.get(0).contains(privateTags.get(0)));
        assertFalse(seen.get(0).contains(privateTags.get(1)));
        assertEquals(receivedStudyUid, seen.get(0).getString(Tag.StudyInstanceUID));
    }

    @Test
    public void nativePixelDataThatIsAskedForIsLeftOut() throws Exception {
        final List<Boolean> seen = new ArrayList<>();
        final StoredDicomInstanceListener record = (original, anonymized, scriptApplied, sessionData, params) ->
                seen.add(original.getAttributes().contains(Tag.PixelData));
        final Attributes dataset = readHeader(FIXTURE);
        dataset.setBytes(Tag.PixelData, VR.OW, new byte[]{1, 2, 3, 4});
        storeUnchanged(notifier(wanting(new int[]{Tag.PixelData}, record)), dataset);

        assertEquals(Collections.singletonList(false), seen);
    }

    @Test
    public void theTimezoneOffsetIsKeptSoDatesReadAsTheyArrived() throws Exception {
        final List<Date> seen = new ArrayList<>();
        final StoredDicomInstanceListener record = (original, anonymized, scriptApplied, sessionData, params) ->
                seen.add(original.getAttributes().getDate(Tag.StudyDateAndTime));
        final Attributes dataset = readHeader(FIXTURE);
        dataset.setString(Tag.TimezoneOffsetFromUTC, VR.SH, "+0900");
        dataset.setString(Tag.StudyDate, VR.DA, "20260101");
        dataset.setString(Tag.StudyTime, VR.TM, "120000");
        storeUnchanged(notifier(wanting(new int[]{Tag.StudyDate, Tag.StudyTime}, record)), dataset);

        assertEquals(Collections.singletonList(dataset.getDate(Tag.StudyDateAndTime)), seen);
    }

    @Test
    public void aListenerThatAsksForNoElementIsStillTold() throws Exception {
        final List<Integer> seen = new ArrayList<>();
        final StoredDicomInstanceListener record = (original, anonymized, scriptApplied, sessionData, params) ->
                seen.add(original.getAttributes().contains(Tag.StudyInstanceUID) ? 1 : 0);
        storeUnchanged(notifier(wanting(new int[0], record)), readHeader(FIXTURE));

        assertEquals(Collections.singletonList(0), seen);
    }

    @Test
    public void whateverAListenerThrowsWhenAskedWhatItWantsStopsNothing() throws Exception {
        final Recorder recorder = new Recorder();
        final StoredDicomInstanceListener failing = wanting(() -> {
            // Not a RuntimeException: an AssertionError here stands for anything, a checked exception included.
            throw new AssertionError("not ready");
        }, (original, anonymized, scriptApplied, sessionData, params) -> { });
        storeUnchanged(notifier(failing, recorder), readHeader(FIXTURE));

        assertEquals(1, recorder.calls.size());
    }

    @Test
    public void encapsulatedPixelDataIsLeftOutEvenWhenItIsAskedFor() throws Exception {
        final List<Boolean> seen = new ArrayList<>();
        final StoredDicomInstanceListener record = (original, anonymized, scriptApplied, sessionData, params) ->
                seen.add(original.getAttributes().contains(Tag.PixelData));
        final StoredDicomInstanceNotifier notifier = notifier(wanting(new int[]{Tag.PixelData}, record));
        final Attributes dataset = readHeader(FIXTURE);
        dataset.newFragments(Tag.PixelData, VR.OB, 2).add(new byte[]{1, 2});
        notifier.keepReceived(dataset);
        // The importer's own list of fragments stays open to it.
        ((Fragments) dataset.getValue(Tag.PixelData)).add(new byte[]{3, 4});
        notifier.stored(dataset, false, session, parameters);

        assertEquals(Collections.singletonList(false), seen);
    }

    @Test
    public void aSequenceThatIsAskedForIsStillLeftOut() throws Exception {
        final List<Attributes> seen = new ArrayList<>();
        final StoredDicomInstanceListener record = (original, anonymized, scriptApplied, sessionData, params) ->
                seen.add(new Attributes(original.getAttributes()));
        final Attributes dataset = readHeader(FIXTURE);
        dataset.newSequence(Tag.ReferencedStudySequence, 1).add(new Attributes());
        assertFalse("the fixture lacks one of the tags asked for", dataset.contains(Tag.ContentCreatorName));
        storeUnchanged(notifier(wanting(new int[]{Tag.ReferencedStudySequence, Tag.StudyInstanceUID, Tag.ContentCreatorName}, record)), dataset);

        assertFalse(seen.get(0).contains(Tag.ReferencedStudySequence));
        assertFalse(seen.get(0).contains(Tag.ContentCreatorName));
        assertEquals(receivedStudyUid, seen.get(0).getString(Tag.StudyInstanceUID));
    }

    @Test
    public void aListenerThatCannotSayWhatItWantsIsStillToldWithWhatTheOthersAskedFor() throws Exception {
        final Recorder recorder = new Recorder();
        final List<Boolean> toldTheFailing = new ArrayList<>();
        final StoredDicomInstanceListener failing = wanting(() -> {
            throw new IllegalStateException("not ready");
        }, (original, anonymized, scriptApplied, sessionData, params) -> toldTheFailing.add(original.getAttributes().contains(Tag.StudyInstanceUID)));
        storeUnchanged(notifier(failing, recorder), readHeader(FIXTURE));

        assertEquals(Collections.singletonList(true), toldTheFailing);
        assertEquals(1, recorder.calls.size());
        assertEquals(receivedStudyUid, recorder.calls.get(0).originalStudyUid);
    }

    @Test
    public void withNoListenerNothingIsCopiedOrReadBack() throws Exception {
        final StoredDicomInstanceNotifier notifier = notifier();
        // A dataset that cannot be copied and a file that cannot be read: either would throw if it were touched.
        notifier.keepReceived(null);
        notifier.readBack(null);
        notifier.stored(null, true, session, parameters);
    }

    @Test
    public void theOriginalIsACopyTheImporterDoesNotShare() throws Exception {
        final List<DicomObjectI> originals = new ArrayList<>();
        final StoredDicomInstanceListener keeper = (original, anonymized, scriptApplied, sessionData, params) -> originals.add(original);
        final Attributes dataset = readHeader(FIXTURE);
        storeUnchanged(notifier(keeper), dataset);

        assertNotSame(dataset, originals.get(0).getAttributes());
    }

    /** A notifier as the importer makes one, with a failure log of its own. */
    private static StoredDicomInstanceNotifier notifier(final StoredDicomInstanceListener... listeners) {
        return notifier(new FailureLog(), listeners);
    }

    private static StoredDicomInstanceNotifier notifier(final FailureLog failures, final StoredDicomInstanceListener... listeners) {
        final List<StoredDicomInstanceListener> list = Arrays.asList(listeners);
        return new StoredDicomInstanceNotifier(list, failures, StoredDicomInstanceNotifier.ReceivedTags.of(list, failures));
    }

    /** What the notifier logged as errors while the action ran. */
    private static List<ILoggingEvent> errorsLoggedBy(final ThrowingRunnable action) throws Throwable {
        final Logger                      logger   = (Logger) LoggerFactory.getLogger(StoredDicomInstanceNotifier.class);
        final ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        final List<ILoggingEvent> errors = new ArrayList<>();
        for (final ILoggingEvent event : appender.list) {
            if (event.getLevel() == Level.ERROR) {
                errors.add(event);
            }
        }
        return errors;
    }

    private static long withAStackTrace(final List<ILoggingEvent> events) {
        return events.stream().filter(event -> event.getThrowableProxy() != null).count();
    }

    /** Keeps the received header and reports it stored as it is, as the importer does when no script runs. */
    private void storeUnchanged(final StoredDicomInstanceNotifier notifier, final Attributes dataset) {
        notifier.keepReceived(dataset);
        notifier.stored(dataset, false, session, parameters);
    }

    private MizerContext context() throws Exception {
        return mizer.createContext("PROJ", "SUBJ", "SESS", 7L, HASHING_SCRIPT, true, false);
    }

    private static void assertSuccess(final AnonymizationResult result) {
        assertTrue(result.getMessage(), result instanceof AnonymizationResultSuccess);
    }

    private static Attributes readHeader(final File file) throws IOException {
        try (DicomInputStream in = new DicomInputStream(file)) {
            return in.readDatasetUntilPixelData();
        }
    }

    /** What one call gave the listener, read during the call: the objects are not to be kept after it. */
    private static final class Call {
        String              originalStudyUid;
        String              originalSeriesUid;
        String              anonymizedStudyUid;
        String              anonymizedSeriesUid;
        Object              anonymizedPixelData;
        boolean             scriptApplied;
        SessionData         session;
        Map<String, Object> parameters;
    }

    /** A listener that asks for the given elements of the received header, and otherwise does what another does. */
    private static StoredDicomInstanceListener wanting(final int[] tags, final StoredDicomInstanceListener delegate) {
        return wanting(() -> tags, delegate);
    }

    /** A listener that answers what it wants with the given supplier, and otherwise does what another does. */
    private static StoredDicomInstanceListener wanting(final Supplier<int[]> tags, final StoredDicomInstanceListener delegate) {
        return new StoredDicomInstanceListener() {
            @Override
            public int[] receivedTags() {
                return tags.get();
            }

            @Override
            public void instanceStored(final DicomObjectI original, final DicomObjectI anonymized, final boolean scriptApplied,
                                           final SessionData sessionData, final Map<String, Object> params) throws Exception {
                delegate.instanceStored(original, anonymized, scriptApplied, sessionData, params);
            }
        };
    }

    private static final class Recorder implements StoredDicomInstanceListener {
        final List<Call> calls = new ArrayList<>();

        @Override
        public void instanceStored(final DicomObjectI original, final DicomObjectI anonymized, final boolean scriptApplied,
                                       final SessionData session, final Map<String, Object> parameters) {
            final Call call = new Call();
            call.originalStudyUid    = original.getString(Tag.StudyInstanceUID);
            call.originalSeriesUid   = original.getString(Tag.SeriesInstanceUID);
            call.anonymizedStudyUid  = anonymized.getString(Tag.StudyInstanceUID);
            call.anonymizedSeriesUid = anonymized.getString(Tag.SeriesInstanceUID);
            call.anonymizedPixelData = anonymized.getAttributes().getValue(Tag.PixelData);
            call.scriptApplied       = scriptApplied;
            call.session             = session;
            call.parameters          = parameters;
            calls.add(call);
        }
    }
}
