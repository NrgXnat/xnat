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
import org.nrg.xdat.om.base.BaseXnatSubjectdata;
import org.nrg.xdat.om.base.auto.AutoXnatSubjectdata;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.security.UserI;
import org.nrg.xft.utils.SaveItemHelper;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeoutException;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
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
    public void aSubjectThatCantBeSavedStillFailsTheArchive() {
        givenTheSaveFails();

        assertThrows(ServerException.class, () -> archiver(mock(XnatImagesessiondata.class)).fixSubject(event, true));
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

    private static Thread start(final Runnable task) {
        final Thread thread = new Thread(task);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static boolean waitingInArchiver(final Thread thread) {
        final Thread.State state = thread.getState();
        return (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING)
               && Arrays.stream(thread.getStackTrace()).anyMatch(frame -> frame.getClassName().equals(PrearcSessionArchiver.class.getName()));
    }

    private PrearcSessionArchiver archiver(final XnatImagesessiondata src) {
        final Map<String, Object> params = new HashMap<>();
        params.put(PrearcSessionArchiver.PARAM_SUBJECT, LABEL);
        return new PrearcSessionArchiver(StatusMessage.DO_NOT_TRACK, src, null, user, PROJECT, params, false, false, false, false);
    }

    private static XnatSubjectdata subject(final String id) {
        final XnatSubjectdata subject = mock(XnatSubjectdata.class);
        when(subject.getId()).thenReturn(id);
        return subject;
    }
}
