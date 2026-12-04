package org.nrg.xnat.archive;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.nrg.action.ServerException;
import org.nrg.framework.status.StatusMessage;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.base.BaseElement;
import org.nrg.xdat.om.XnatImagesessiondata;
import org.nrg.xdat.om.XnatSubjectdata;
import org.nrg.xdat.om.base.BaseXnatExperimentdata;
import org.nrg.xdat.om.base.BaseXnatSubjectdata;
import org.nrg.xdat.om.base.auto.AutoXnatSubjectdata;
import org.nrg.xft.XFTItem;
import org.nrg.xft.event.EventDetails;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.event.persist.PersistentWorkflowI;
import org.nrg.xft.event.persist.PersistentWorkflowUtils;
import org.nrg.xft.security.UserI;
import org.nrg.xft.utils.SaveItemHelper;
import org.nrg.xnat.helpers.prearchive.PrearcSession;
import org.nrg.xnat.helpers.xmlpath.XMLPathShortcuts;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.nrg.xft.event.XftItemEventI.CREATE;

/**
 * Archives to the same new subject: one waits while another looks the subject up or creates it, and one that loses
 * the race to create the subject on another node uses the subject that node stored.
 */
public class PrearcSessionArchiverSubjectTest {
    private static final String PROJECT = "PROJ";
    private static final String LABEL   = "SUBJ_01";
    private static final String OURS    = "XNAT01_S00002";
    private static final String THEIRS  = "XNAT02_S00001";
    private static final String OTHER   = "XNAT02_S00002";

    private final UserI      user  = mock(UserI.class);
    private final EventMetaI event = mock(EventMetaI.class);

    private MockedStatic<BaseXnatSubjectdata>   subjects;
    private MockedStatic<AutoXnatSubjectdata>   subjectsById;
    private MockedStatic<SaveItemHelper>        saveItemHelper;
    private MockedStatic<XDAT>                  xdat;
    private MockedConstruction<XnatSubjectdata> newSubjects;

    @Before
    public void setUp() {
        subjects       = mockStatic(BaseXnatSubjectdata.class);
        subjectsById   = mockStatic(AutoXnatSubjectdata.class);
        saveItemHelper = mockStatic(SaveItemHelper.class);
        xdat           = mockStatic(XDAT.class);
        newSubjects    = mockConstruction(XnatSubjectdata.class);
        subjects.when(BaseXnatSubjectdata::CreateNewID).thenReturn(OURS);
    }

    @After
    public void tearDown() {
        newSubjects.closeOnDemand();
        xdat.closeOnDemand();
        saveItemHelper.closeOnDemand();
        subjectsById.closeOnDemand();
        subjects.closeOnDemand();
    }

    @Test
    public void anArchiveWaitingForTheSubjectGoesOnAsSoonAsItIsReleased() throws Exception {
        final XnatSubjectdata  theirs  = subject(THEIRS);
        final CountDownLatch   holding = new CountDownLatch(1);
        final CountDownLatch   release = new CountDownLatch(1);
        final FutureTask<Void> first   = new FutureTask<>(() -> lookUp(() -> {
            holding.countDown();
            release.await(30, SECONDS);
            return theirs;
        }), null);
        start(first);
        try {
            assertTrue(holding.await(10, SECONDS));

            final FutureTask<Void> second       = new FutureTask<>(() -> lookUp(() -> theirs), null);
            final Thread           secondThread = start(second);
            await().atMost(10, SECONDS).until(() -> waitingInArchiver(secondThread));

            release.countDown();
            first.get(10, SECONDS);
            try {
                second.get(2, SECONDS);
            } catch (TimeoutException e) {
                fail("The second archive was still waiting 2 seconds after the first released the subject");
            }
        } finally {
            release.countDown();
        }
    }

    @Test
    public void aNewSubjectStoredAsAnotherNodesSubjectIsReplacedByThatSubject() throws Exception {
        // XFT stores a subject whose project and label are already taken as an update of the subject that has them, so
        // the new ID is never stored and the save reports no error.
        givenAnotherNodeCreatesTheSubjectFirst();
        final XnatImagesessiondata src = mock(XnatImagesessiondata.class);

        archiver(src).fixSubject(event, true);

        verify(src).setSubjectId(THEIRS);
        verify(src, never()).setSubjectId(OURS);
        xdat.verify(() -> XDAT.triggerXftItemEvent(any(BaseElement.class), eq(CREATE)), never());
    }

    @Test
    public void aNewSubjectRejectedBecauseAnotherNodeStoredItIsReplacedByThatSubject() throws Exception {
        givenAnotherNodeCreatesTheSubjectFirst();
        givenTheSaveFails();
        final XnatImagesessiondata src = mock(XnatImagesessiondata.class);

        archiver(src).fixSubject(event, true);

        verify(src).setSubjectId(THEIRS);
        xdat.verify(() -> XDAT.triggerXftItemEvent(any(BaseElement.class), eq(CREATE)), never());
    }

    @Test
    public void aLosingArchiveUsesTheSubjectWithItsExactLabel() throws Exception {
        // Labels that differ only in case are different subjects, and the case-insensitive lookup can return either.
        givenAnotherNodeCreatesTheSubjectFirst();
        final XnatSubjectdata other = subject(OTHER);
        subjects.when(() -> BaseXnatSubjectdata.GetSubjectByProjectIdentifierCaseInsensitive(eq(PROJECT), eq(LABEL), any(), anyBoolean())).thenReturn(null, other);
        final XnatImagesessiondata src = mock(XnatImagesessiondata.class);

        archiver(src).fixSubject(event, true);

        verify(src).setSubjectId(THEIRS);
        verify(src, never()).setSubjectId(OTHER);
    }

    @Test
    public void anArchiveInterruptedWhileWaitingForTheSubjectEnds() throws Exception {
        final XnatSubjectdata theirs  = subject(THEIRS);
        final CountDownLatch  holding = new CountDownLatch(1);
        final CountDownLatch  release = new CountDownLatch(1);
        start(new FutureTask<>(() -> lookUp(() -> {
            holding.countDown();
            release.await(30, SECONDS);
            return theirs;
        }), null));
        try {
            assertTrue(holding.await(10, SECONDS));
            final FutureTask<Exception> archive       = new FutureTask<>(this::archive);
            final Thread                archiveThread = start(archive);
            await().atMost(10, SECONDS).until(() -> waitingInArchiver(archiveThread));

            archiveThread.interrupt();
            try {
                final Exception failure = archive.get(2, SECONDS);
                assertThat(failure, instanceOf(ServerException.class));
                assertThat(failure.getMessage(), startsWith("Interrupted while waiting"));
            } catch (TimeoutException e) {
                fail("The interrupted archive was still running 2 seconds later");
            }
        } finally {
            release.countDown();
        }
    }

    @Test
    public void aSubjectThatCantBeSavedStillFailsTheArchive() {
        givenTheSaveFails();

        assertThrows(ServerException.class, () -> archiver(mock(XnatImagesessiondata.class)).fixSubject(event, true));
    }

    @Test
    public void aNewSubjectThatIsStoredKeepsItsIdAndFiresOneCreateEvent() throws Exception {
        final XnatSubjectdata ours = subject(OURS);
        subjectsById.when(() -> AutoXnatSubjectdata.getXnatSubjectdatasById(eq(OURS), any(), anyBoolean())).thenReturn(ours);
        final XnatImagesessiondata src = mock(XnatImagesessiondata.class);

        archiver(src).fixSubject(event, true);

        verify(src).setSubjectId(OURS);
        xdat.verify(() -> XDAT.triggerXftItemEvent(any(BaseElement.class), eq(CREATE)), times(1));
    }

    @Test
    public void aSaveThatStoresNothingFailsTheArchiveWhenNoSubjectHasTheLabel() {
        // The save reports no error, but neither the new ID nor any subject with the label is stored.
        final XnatImagesessiondata src = mock(XnatImagesessiondata.class);

        assertThrows(ServerException.class, () -> archiver(src).fixSubject(event, true));
        verify(src, never()).setSubjectId(any());
        xdat.verify(() -> XDAT.triggerXftItemEvent(any(BaseElement.class), eq(CREATE)), never());
    }

    @Test
    public void aSaveThatStoresNothingFailsTheArchiveWhenOnlyItsOwnIdHasTheLabel() {
        final XnatSubjectdata ours = subject(OURS);
        subjects.when(() -> BaseXnatSubjectdata.GetSubjectByProjectIdentifier(eq(PROJECT), eq(LABEL), any(), anyBoolean())).thenReturn(ours);
        final XnatImagesessiondata src = mock(XnatImagesessiondata.class);

        assertThrows(ServerException.class, () -> archiver(src).fixSubject(event, true));
        verify(src, never()).setSubjectId(any());
        xdat.verify(() -> XDAT.triggerXftItemEvent(any(BaseElement.class), eq(CREATE)), never());
    }

    @Test
    public void anArchiveInterruptedDuringTheRetryDelayEndsWithoutRetrying() throws Exception {
        final AtomicInteger         saves         = new AtomicInteger();
        final FutureTask<Exception> archive       = new FutureTask<>(() -> archive(saves));
        final Thread                archiveThread = start(archive);
        await().atMost(10, SECONDS).until(() -> sleepingInCall(archiveThread));

        archiveThread.interrupt();
        try {
            final Exception failure = archive.get(2, SECONDS);
            assertThat(failure, instanceOf(ServerException.class));
            assertThat(failure.getMessage(), startsWith("Unable to save new subject"));
        } catch (TimeoutException e) {
            fail("The interrupted archive was still running 2 seconds later");
        }
        assertEquals("The interrupted archive saved the subject again", 1, saves.get());
    }

    private void givenAnotherNodeCreatesTheSubjectFirst() {
        final XnatSubjectdata theirs = subject(THEIRS);
        subjects.when(() -> BaseXnatSubjectdata.GetSubjectByProjectIdentifierCaseInsensitive(eq(PROJECT), eq(LABEL), any(), anyBoolean())).thenReturn(null, theirs);
        subjects.when(() -> BaseXnatSubjectdata.GetSubjectByProjectIdentifier(eq(PROJECT), eq(LABEL), any(), anyBoolean())).thenReturn(theirs);
    }

    private void givenTheSaveFails() {
        saveItemHelper.when(() -> SaveItemHelper.authorizedSave(any(), any(), anyBoolean(), anyBoolean(), any(EventMetaI.class)))
                      .thenThrow(new SQLException("duplicate key value violates unique constraint"));
    }

    // Static mocks only apply on the thread that opens them.
    private void lookUp(final Callable<XnatSubjectdata> lookup) {
        try (final MockedStatic<BaseXnatSubjectdata> threadSubjects = mockStatic(BaseXnatSubjectdata.class)) {
            threadSubjects.when(() -> BaseXnatSubjectdata.GetSubjectByProjectIdentifierCaseInsensitive(eq(PROJECT), eq(LABEL), any(), anyBoolean())).thenAnswer(invocation -> lookup.call());
            archiver(mock(XnatImagesessiondata.class)).fixSubject(event, true);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // Runs the whole archive up to the subject, with what comes before it mocked.
    private Exception archive() {
        return archive(null);
    }

    // With saves, the subject is new and every save of it fails, counted in saves.
    private Exception archive(final AtomicInteger saves) {
        try (final MockedStatic<BaseXnatSubjectdata> threadSubjects = mockStatic(BaseXnatSubjectdata.class);
             final MockedStatic<SaveItemHelper> threadSaves = mockStatic(SaveItemHelper.class);
             final MockedConstruction<XnatSubjectdata> threadNewSubjects = mockConstruction(XnatSubjectdata.class);
             final MockedStatic<XMLPathShortcuts> shortcuts = mockStatic(XMLPathShortcuts.class);
             final MockedStatic<BaseElement> elements = mockStatic(BaseElement.class);
             final MockedStatic<BaseXnatExperimentdata> experiments = mockStatic(BaseXnatExperimentdata.class);
             final MockedStatic<PersistentWorkflowUtils> workflows = mockStatic(PersistentWorkflowUtils.class)) {
            final XnatImagesessiondata src    = mock(XnatImagesessiondata.class);
            final XnatSubjectdata      theirs = subject(THEIRS);
            when(src.getLabel()).thenReturn("SESS_01");
            if (saves == null) {
                threadSubjects.when(() -> BaseXnatSubjectdata.GetSubjectByProjectIdentifierCaseInsensitive(eq(PROJECT), eq(LABEL), any(), anyBoolean())).thenReturn(theirs);
            } else {
                threadSubjects.when(BaseXnatSubjectdata::CreateNewID).thenReturn(OURS);
                threadSaves.when(() -> SaveItemHelper.authorizedSave(any(), any(), anyBoolean(), anyBoolean(), nullable(EventMetaI.class))).thenAnswer(invocation -> {
                    saves.incrementAndGet();
                    throw new SQLException("duplicate key value violates unique constraint");
                });
            }
            shortcuts.when(() -> XMLPathShortcuts.identifyUsableFields(any(), any(), anyBoolean())).thenReturn(new HashMap<>());
            elements.when(() -> BaseElement.GetGeneratedItem(any())).thenReturn(src);
            experiments.when(() -> BaseXnatExperimentdata.cleanValue(any())).thenCallRealMethod();
            experiments.when(BaseXnatExperimentdata::CreateNewID).thenReturn("XNAT01_E00001");
            workflows.when(() -> PersistentWorkflowUtils.buildOpenWorkflow(any(UserI.class), nullable(XFTItem.class), any(EventDetails.class))).thenReturn(mock(PersistentWorkflowI.class));
            final PrearcSession session = mock(PrearcSession.class);
            when(session.getUrl()).thenReturn("/prearchive/projects/" + PROJECT + "/20261201_000000/SESS_01");
            final Map<String, Object> params = params();
            params.put(PrearcSessionArchiver.PARAM_SESSION, "SESS_01");
            new PrearcSessionArchiver(StatusMessage.DO_NOT_TRACK, src, session, user, PROJECT, params, false, false, false, false).call();
            return null;
        } catch (Exception e) {
            return e;
        }
    }

    private static Thread start(final Runnable task) {
        final Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static boolean waitingInArchiver(final Thread thread) {
        final Thread.State state = thread.getState();
        return (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING)
               && Arrays.stream(thread.getStackTrace()).anyMatch(frame -> frame.getMethodName().equals("getOrCreateSubject"));
    }

    private static boolean sleepingInCall(final Thread thread) {
        final StackTraceElement[] frames = thread.getStackTrace();
        return thread.getState() == Thread.State.TIMED_WAITING
               && Arrays.stream(frames).anyMatch(frame -> frame.getClassName().equals(Thread.class.getName()) && frame.getMethodName().startsWith("sleep"))
               && Arrays.stream(frames).anyMatch(frame -> frame.getClassName().equals(PrearcSessionArchiver.class.getName()) && frame.getMethodName().equals("call"));
    }

    private PrearcSessionArchiver archiver(final XnatImagesessiondata src) {
        return new PrearcSessionArchiver(StatusMessage.DO_NOT_TRACK, src, null, user, PROJECT, params(), false, false, false, false);
    }

    private static Map<String, Object> params() {
        final Map<String, Object> params = new HashMap<>();
        params.put(PrearcSessionArchiver.PARAM_SUBJECT, LABEL);
        return params;
    }

    private static XnatSubjectdata subject(final String id) {
        final XnatSubjectdata subject = mock(XnatSubjectdata.class);
        when(subject.getId()).thenReturn(id);
        return subject;
    }
}
