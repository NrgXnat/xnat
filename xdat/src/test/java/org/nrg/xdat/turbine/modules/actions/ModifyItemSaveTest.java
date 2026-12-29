/*
 * core: org.nrg.xdat.turbine.modules.actions.ModifyItemSaveTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.turbine.modules.actions;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xft.XFTItem;
import org.nrg.xft.collections.ItemCollection;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.event.XftItemEvent;
import org.nrg.xft.event.persist.PersistentWorkflowI;
import org.nrg.xft.event.persist.PersistentWorkflowUtils;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Saving a new experiment or subject from a form has to trigger a create event, as the REST API does. The cached data
 * type counts depend on it: without the event, users don't see a data type they just created their first item of.
 */
public class ModifyItemSaveTest {
    private MockedStatic<XDAT> xdat;
    private XFTItem            item;
    private ModifyItem         action;
    private PersistentWorkflowI workflow;
    private EventMetaI          event;

    @Before
    public void setUp() {
        xdat = mockStatic(XDAT.class);
        item = mock(XFTItem.class);
        action = mock(ModifyItem.class, CALLS_REAL_METHODS); // the constructor needs a running Turbine
        workflow = mock(PersistentWorkflowI.class);
        event = mock(EventMetaI.class);
    }

    @After
    public void tearDown() {
        xdat.close();
    }

    @Test
    public void onlyAnExperimentOrSubjectThatIsNotStoredIsNew() throws Exception {
        doReturn(false).when(action).isStored(item);
        assertThat(action.isNewExperimentOrSubject(item)).isFalse();

        when(item.instanceOf("xnat:experimentData")).thenReturn(true);
        assertThat(action.isNewExperimentOrSubject(item)).isTrue();

        when(item.instanceOf("xnat:experimentData")).thenReturn(false);
        when(item.instanceOf("xnat:subjectData")).thenReturn(true);
        assertThat(action.isNewExperimentOrSubject(item)).isTrue();

        doReturn(true).when(action).isStored(item);
        assertThat(action.isNewExperimentOrSubject(item)).isFalse();
    }

    @Test
    public void anItemIsNotNewWhenTheLookupFails() throws Exception {
        when(item.instanceOf("xnat:experimentData")).thenReturn(true);
        doThrow(new SQLException("connection lost")).when(action).isStored(item);

        assertThat(action.isNewExperimentOrSubject(item)).isFalse();
    }

    @Test
    public void anItemWithTheUniqueFieldsOfAStoredOneIsStored() throws Exception {
        when(item.hasUniques()).thenReturn(true);
        final ItemCollection matches = mock(ItemCollection.class);
        when(item.getUniqueMatches(false)).thenReturn(matches);
        assertThat(action.isStored(item)).isFalse();

        when(matches.size()).thenReturn(1);
        assertThat(action.isStored(item)).isTrue();
    }

    @Test
    public void aNewItemTriggersCreate() {
        when(item.getPKValueString()).thenReturn("XNAT_E00001");
        action.triggerCreate(item, "XNAT_E00001");
        action.triggerCreate(item, "");
        xdat.verify(() -> XDAT.triggerXftItemEvent(item, XftItemEvent.CREATE), times(2));
    }

    @Test
    public void theEventComesAfterTheSaveAndTheWorkflow() throws Exception {
        try (final MockedStatic<PersistentWorkflowUtils> workflows = mockStatic(PersistentWorkflowUtils.class)) {
            newExperiment();
            assertThat(action.saveAndComplete(item, null, null, null, workflow, event)).isTrue();

            final InOrder order = inOrder(action, PersistentWorkflowUtils.class, XDAT.class);
            order.verify(action).isNewExperimentOrSubject(item);
            order.verify(action).save(item, null, null, event);
            order.verify(workflows, () -> PersistentWorkflowUtils.complete(workflow, event));
            order.verify(xdat, () -> XDAT.triggerXftItemEvent(item, XftItemEvent.CREATE));
        }
    }

    @Test
    public void aFailedEventDoesNotFailTheSave() throws Exception {
        try (final MockedStatic<PersistentWorkflowUtils> workflows = mockStatic(PersistentWorkflowUtils.class)) {
            newExperiment();
            xdat.when(() -> XDAT.triggerXftItemEvent(item, XftItemEvent.CREATE)).thenThrow(new IllegalStateException("no event service"));

            assertThat(action.saveAndComplete(item, null, null, null, workflow, event)).isTrue();

            xdat.verify(() -> XDAT.triggerXftItemEvent(item, XftItemEvent.CREATE));
            workflows.verify(() -> PersistentWorkflowUtils.complete(workflow, event));
            workflows.verify(() -> PersistentWorkflowUtils.fail(any(), any()), never());
            verify(action, never()).handleException(any(), any(), any());
        }
    }

    @Test
    public void aFailedSaveFailsTheWorkflowAndTriggersNothing() throws Exception {
        try (final MockedStatic<PersistentWorkflowUtils> workflows = mockStatic(PersistentWorkflowUtils.class)) {
            newExperiment();
            final SQLException failure = new SQLException("connection lost");
            doThrow(failure).when(action).save(item, null, null, event);

            assertThat(action.saveAndComplete(item, null, null, null, workflow, event)).isFalse();

            workflows.verify(() -> PersistentWorkflowUtils.fail(workflow, event));
            workflows.verify(() -> PersistentWorkflowUtils.complete(any(), any()), never());
            verify(action).handleException(null, item, failure);
            xdat.verify(() -> XDAT.triggerXftItemEvent(any(XFTItem.class), anyString()), never());
        }
    }

    private void newExperiment() throws Exception {
        when(item.instanceOf("xnat:experimentData")).thenReturn(true);
        when(item.getPKValueString()).thenReturn("XNAT_E00001");
        doReturn(false).when(action).isStored(item);
        doNothing().when(action).save(item, null, null, event);
        doNothing().when(action).handleException(any(), any(), any());
    }

    @Test
    public void anItemStoredAsAnotherOneTriggersNothing() {
        when(item.getPKValueString()).thenReturn("XNAT_E00001");
        action.triggerCreate(item, "XNAT_E00002");
        xdat.verify(() -> XDAT.triggerXftItemEvent(any(XFTItem.class), anyString()), never());
    }
}
