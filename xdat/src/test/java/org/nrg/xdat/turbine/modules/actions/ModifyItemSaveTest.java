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
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xft.XFTItem;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.event.XftItemEvent;
import org.nrg.xft.utils.SaveItemHelper;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

/**
 * Saving a new experiment or subject from a form has to trigger a create event, as the REST API does. The cached data
 * type counts depend on it: without the event, users don't see a data type they just created their first item of.
 */
public class ModifyItemSaveTest {
    private MockedStatic<XDAT>           xdat;
    private MockedStatic<SaveItemHelper> saveItemHelper;
    private XFTItem                      item;
    private ModifyItem                   action;

    @Before
    public void setUp() {
        xdat = mockStatic(XDAT.class);
        saveItemHelper = mockStatic(SaveItemHelper.class);
        item = mock(XFTItem.class);
        action = mock(ModifyItem.class, CALLS_REAL_METHODS); // the constructor needs a running Turbine
    }

    @After
    public void tearDown() {
        saveItemHelper.close();
        xdat.close();
    }

    @Test
    public void newExperimentTriggersCreate() throws Exception {
        when(item.instanceOf("xnat:experimentData")).thenReturn(true);
        save(true);
        verifyCreateEvents(1);
    }

    @Test
    public void newSubjectTriggersCreate() throws Exception {
        when(item.instanceOf("xnat:subjectData")).thenReturn(true);
        save(true);
        verifyCreateEvents(1);
    }

    @Test
    public void editedExperimentTriggersNothing() throws Exception {
        when(item.instanceOf("xnat:experimentData")).thenReturn(true);
        final XFTItem stored = mock(XFTItem.class);
        when(item.getCurrentDBVersion()).thenReturn(stored);
        save(true);
        verifyCreateEvents(0);
    }

    @Test
    public void unsavedExperimentTriggersNothing() throws Exception {
        when(item.instanceOf("xnat:experimentData")).thenReturn(true);
        save(false);
        verifyCreateEvents(0);
    }

    @Test
    public void failedSaveTriggersNothing() throws Exception {
        when(item.instanceOf("xnat:experimentData")).thenReturn(true);
        saveItemHelper.when(() -> SaveItemHelper.unauthorizedSave(eq(item), any(), anyBoolean(), anyBoolean(), any(EventMetaI.class))).thenThrow(new IllegalStateException("not saved"));
        assertThatThrownBy(() -> action.save(item, null, null, mock(EventMetaI.class))).isInstanceOf(IllegalStateException.class);
        verifyCreateEvents(0);
    }

    @Test
    public void otherNewItemTriggersNothing() throws Exception {
        save(true);
        verifyCreateEvents(0);
    }

    private void save(final boolean saved) throws Exception {
        saveItemHelper.when(() -> SaveItemHelper.unauthorizedSave(eq(item), any(), anyBoolean(), anyBoolean(), any(EventMetaI.class))).thenReturn(saved);
        action.save(item, null, null, mock(EventMetaI.class));
    }

    private void verifyCreateEvents(final int expected) {
        if (expected == 0) {
            xdat.verify(() -> XDAT.triggerXftItemEvent(any(XFTItem.class), anyString()), never());
        } else {
            xdat.verify(() -> XDAT.triggerXftItemEvent(item, XftItemEvent.CREATE));
        }
    }
}
