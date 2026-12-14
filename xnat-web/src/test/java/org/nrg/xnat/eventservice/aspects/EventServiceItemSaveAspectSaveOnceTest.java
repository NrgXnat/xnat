package org.nrg.xnat.eventservice.aspects;

import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.Before;
import org.junit.Test;
import org.nrg.xdat.model.XnatSubjectassessordataI;
import org.nrg.xdat.model.XnatSubjectdataI;
import org.nrg.xdat.om.XnatMrsessiondata;
import org.nrg.xdat.om.XnatSubjectdata;
import org.nrg.xft.ItemI;
import org.nrg.xft.XFTItem;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.eventservice.events.EventServiceEvent;
import org.nrg.xnat.eventservice.events.SubjectEvent;
import org.nrg.xnat.eventservice.services.EventService;
import org.nrg.xnat.eventservice.services.EventServiceComponentManager;
import org.nrg.xnat.eventservice.services.EventServicePrefsBean;
import org.nrg.xnat.eventservice.services.XnatObjectIntrospectionService;

import java.sql.SQLException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The aspect runs the save it wraps exactly once, whatever the save returns and whether the save or the event
 * handling around it fails.
 */
public class EventServiceItemSaveAspectSaveOnceTest {
    private final EventService                   eventService  = mock(EventService.class);
    private final XnatObjectIntrospectionService introspection = mock(XnatObjectIntrospectionService.class);
    private final UserI                          user          = mock(UserI.class);
    private final XFTItem                        xftItem       = mock(XFTItem.class);
    private final ProceedingJoinPoint            joinPoint     = mock(ProceedingJoinPoint.class);

    private EventServiceItemSaveAspect aspect;

    @Before
    public void setUp() {
        final EventServicePrefsBean prefs = mock(EventServicePrefsBean.class);
        when(prefs.getEnabled()).thenReturn(true);
        when(eventService.getPrefs()).thenReturn(prefs);
        when(user.getLogin()).thenReturn("admin");
        when(xftItem.getPKValueString()).thenReturn("XNAT01_S00001");
        aspect = new EventServiceItemSaveAspect(eventService, introspection, mock(EventServiceComponentManager.class));
    }

    @Test
    public void aSaveThatFailsRunsOnceAndItsFailureIsThrown() throws Throwable {
        final SQLException failure = new SQLException("duplicate key value violates unique constraint");
        when(joinPoint.proceed()).thenThrow(failure);

        assertSame(failure, assertThrows(SQLException.class, () -> aspect.processItemSaveTrigger(joinPoint, newSubject(), user, mock(EventMetaI.class))));
        verify(joinPoint).proceed();
    }

    @Test
    public void aSaveWhoseCreateEventFailsRunsOnceAndReturnsItsResult() throws Throwable {
        when(joinPoint.proceed()).thenReturn(true);
        doThrow(new IllegalStateException("event bus down")).when(eventService).triggerEvent(any(EventServiceEvent.class));

        assertEquals(true, aspect.processItemSaveTrigger(joinPoint, newSubject(), user, mock(EventMetaI.class)));
        verify(joinPoint).proceed();
    }

    @Test
    public void aSaveWithoutAResultWhoseCreateEventFailsRunsOnce() throws Throwable {
        // SaveItemHelper has a void save, so the save can return null.
        doThrow(new IllegalStateException("event bus down")).when(eventService).triggerEvent(any(EventServiceEvent.class));

        aspect.processItemSaveTrigger(joinPoint, newSubject(), user, mock(EventMetaI.class));
        verify(joinPoint).proceed();
    }

    @Test
    public void aSubjectSaveWithoutAResultRunsOnceAndReportsTheCreate() throws Throwable {
        aspect.processItemSaveTrigger(joinPoint, newSubject(), user, mock(EventMetaI.class));

        verify(joinPoint).proceed();
        verify(eventService).triggerEvent(any(SubjectEvent.class));
    }

    @Test
    public void aSessionSaveWithoutAResultRunsOnce() throws Throwable {
        final XnatMrsessiondata session = mock(XnatMrsessiondata.class);
        when(session.getItem()).thenReturn(xftItem);
        when(introspection.storedInDatabase(any(XnatSubjectassessordataI.class))).thenReturn(false);

        aspect.processItemSaveTrigger(joinPoint, session, user, mock(EventMetaI.class));
        verify(joinPoint).proceed();
    }

    @Test
    public void aSaveRunsOnceWhenEventHandlingFailsBeforeIt() throws Throwable {
        when(joinPoint.proceed()).thenReturn(true);
        final ItemI subject = newSubject();
        when(introspection.storedInDatabase(any(XnatSubjectdataI.class))).thenThrow(new IllegalStateException("database unavailable"));

        assertEquals(true, aspect.processItemSaveTrigger(joinPoint, subject, user, mock(EventMetaI.class)));
        verify(joinPoint).proceed();
    }

    private ItemI newSubject() {
        final XnatSubjectdata subject = mock(XnatSubjectdata.class);
        when(subject.getItem()).thenReturn(xftItem);
        when(introspection.storedInDatabase(any(XnatSubjectdataI.class))).thenReturn(false);
        return subject;
    }
}
