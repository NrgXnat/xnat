package org.nrg.xnat.eventservice.aspects;

import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.Before;
import org.junit.Test;
import org.nrg.xdat.model.XnatImageassessordataI;
import org.nrg.xdat.model.XnatImagescandataI;
import org.nrg.xdat.model.XnatSubjectassessordataI;
import org.nrg.xdat.model.XnatSubjectdataI;
import org.nrg.xdat.om.XnatMrsessiondata;
import org.nrg.xdat.om.XnatSubjectdata;
import org.nrg.xft.ItemI;
import org.nrg.xft.XFTItem;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.eventservice.events.EventServiceEvent;
import org.nrg.xnat.eventservice.events.ImageAssessorEvent;
import org.nrg.xnat.eventservice.events.ScanEvent;
import org.nrg.xnat.eventservice.events.SessionEvent;
import org.nrg.xnat.eventservice.events.SubjectAssessorEvent;
import org.nrg.xnat.eventservice.events.SubjectEvent;
import org.nrg.xnat.eventservice.services.EventService;
import org.nrg.xnat.eventservice.services.EventServiceComponentManager;
import org.nrg.xnat.eventservice.services.EventServicePrefsBean;
import org.nrg.xnat.eventservice.services.XnatObjectIntrospectionService;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * XFT stores a new item that matches a stored row on its unique fields, such as project and label, as an update of
 * that row and gives the item that row's key. Such a save doesn't create the item, so it mustn't report a create for
 * it, but it can add children to the stored row, so their creates are still reported.
 */
public class EventServiceItemSaveAspectCreateTest {
    private static final String NEW_KEY    = "XNAT02_S00007";
    private static final String STORED_KEY = "XNAT01_S00003";

    private final EventService                   eventService  = mock(EventService.class);
    private final XnatObjectIntrospectionService introspection = mock(XnatObjectIntrospectionService.class);
    private final EventServiceComponentManager   components    = mock(EventServiceComponentManager.class);
    private final UserI                          user          = mock(UserI.class);
    private final XFTItem                        xftItem       = mock(XFTItem.class);
    private final AtomicReference<String>        key           = new AtomicReference<>(NEW_KEY);

    private EventServiceItemSaveAspect aspect;

    @Before
    public void setUp() {
        final EventServicePrefsBean prefs = mock(EventServicePrefsBean.class);
        when(prefs.getEnabled()).thenReturn(true);
        when(eventService.getPrefs()).thenReturn(prefs);
        when(user.getLogin()).thenReturn("admin");
        when(xftItem.getPKValueString()).thenAnswer(invocation -> key.get());
        aspect = new EventServiceItemSaveAspect(eventService, introspection, components);
    }

    @Test
    public void aNewSubjectSavedAsAStoredSubjectIsNotReportedAsCreated() throws Throwable {
        assertEquals(Collections.emptyList(), save(newSubject(), true));
    }

    @Test
    public void aNewSubjectIsReportedAsCreated() throws Throwable {
        assertEquals(List.of(SubjectEvent.class.getSimpleName()), save(newSubject(), false));
    }

    @Test
    public void aNewSessionSavedAsAStoredSessionIsNotReportedAsCreated() throws Throwable {
        assertEquals(Collections.emptyList(), save(newSession(), true));
    }

    @Test
    public void aNewSessionIsReportedAsCreated() throws Throwable {
        assertEquals(List.of(SessionEvent.class.getSimpleName(), SubjectAssessorEvent.class.getSimpleName()), save(newSession(), false));
    }

    @Test
    public void aNewSessionSavedAsAStoredSessionStillReportsItsScans() throws Throwable {
        final ItemI session = newSession();
        doReturn(List.of(mock(XnatImagescandataI.class))).when((XnatMrsessiondata) session).getScans_scan();

        assertEquals(List.of(ScanEvent.class.getSimpleName()), save(session, true));
    }

    @Test
    public void aNewSubjectSavedAsAStoredSubjectStillReportsItsExperiments() throws Throwable {
        final ItemI subject = newSubject();
        doReturn(List.of(mock(XnatSubjectassessordataI.class))).when((XnatSubjectdata) subject).getExperiments_experiment();

        assertEquals(List.of(SubjectAssessorEvent.class.getSimpleName()), save(subject, true));
    }

    @Test
    public void aNewSubjectReportsTheSessionsItCarries() throws Throwable {
        final ItemI             subject = newSubject();
        final XnatMrsessiondata session = mock(XnatMrsessiondata.class);
        doReturn(List.of(mock(XnatImagescandataI.class))).when(session).getScans_scan();
        doReturn(List.of(session)).when((XnatSubjectdata) subject).getExperiments_experiment();

        assertEquals(List.of(SubjectEvent.class.getSimpleName(), SubjectAssessorEvent.class.getSimpleName(), SessionEvent.class.getSimpleName(), ScanEvent.class.getSimpleName()), save(subject, false));
    }

    @Test
    public void aNewImageAssessorSavedAsAStoredAssessorIsNotReportedAsCreated() throws Throwable {
        assertEquals(Collections.emptyList(), save(newImageAssessor(), true));
    }

    @Test
    public void aNewImageAssessorIsReportedAsCreated() throws Throwable {
        assertEquals(List.of(ImageAssessorEvent.class.getSimpleName()), save(newImageAssessor(), false));
    }

    /**
     * Runs the aspect around a save that either inserts the item or, like XFT for a unique-field match, stores it as
     * an update of another row, and returns the names of the events it triggered.
     */
    private List<String> save(final ItemI item, final boolean storedAsAnotherItem) throws Throwable {
        final ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        when(joinPoint.proceed()).thenAnswer(invocation -> {
            if (storedAsAnotherItem) {
                key.set(STORED_KEY);
            }
            return true;
        });
        aspect.processItemSaveTrigger(joinPoint, item, user, mock(EventMetaI.class));
        verify(joinPoint).proceed();
        return mockingDetails(eventService).getInvocations().stream()
                                           .filter(invocation -> invocation.getMethod().getName().equals("triggerEvent"))
                                           .map(invocation -> invocation.getArgument(0, EventServiceEvent.class).getClass().getSimpleName())
                                           .toList();
    }

    private ItemI newSubject() {
        final XnatSubjectdata subject = mock(XnatSubjectdata.class);
        when(subject.getItem()).thenReturn(xftItem);
        when(introspection.storedInDatabase(any(XnatSubjectdataI.class))).thenReturn(false);
        return subject;
    }

    private ItemI newSession() {
        final XnatMrsessiondata session = mock(XnatMrsessiondata.class);
        when(session.getItem()).thenReturn(xftItem);
        when(introspection.storedInDatabase(any(XnatSubjectassessordataI.class))).thenReturn(false);
        return session;
    }

    private ItemI newImageAssessor() throws Exception {
        when(xftItem.getItem()).thenReturn(xftItem);
        when(xftItem.getXSIType()).thenReturn("xnat:qcAssessmentData");
        when(xftItem.getStringProperty(anyString())).thenReturn(null);
        when(xftItem.getStringProperty("imageSession_ID")).thenReturn("XNAT01_E00001");
        when(components.getXsiTypes(XnatImageassessordataI.class)).thenReturn(List.of("xnat:qcAssessmentData"));
        when(introspection.storedInDatabase(any(XnatImageassessordataI.class))).thenReturn(false);
        return xftItem;
    }
}
