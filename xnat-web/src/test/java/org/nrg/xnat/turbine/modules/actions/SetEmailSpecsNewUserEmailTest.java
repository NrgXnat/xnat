/*
 * web: org.nrg.xnat.turbine.modules.actions.SetEmailSpecsNewUserEmailTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine.modules.actions;

import org.apache.commons.configuration.Configuration;
import org.apache.turbine.Turbine;
import org.apache.turbine.util.RunData;
import org.apache.turbine.util.parser.ParameterParser;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.ArcArchivespecification;
import org.nrg.xdat.preferences.NotificationsPreferences;
import org.nrg.xdat.turbine.utils.PopulateItem;
import org.nrg.xdat.turbine.utils.TurbineUtils;
import org.nrg.xft.XFTItem;
import org.nrg.xft.event.EventDetails;
import org.nrg.xnat.turbine.utils.ArcSpecManager;
import org.nrg.xnat.turbine.utils.NewUserEmailSetting;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Saving Set Email Settings sets the preference the mail code reads, from the answer the page submitted.
 */
public class SetEmailSpecsNewUserEmailTest {
    private MockedStatic<Turbine>                        turbine;
    private MockedStatic<PopulateItem>                   populateItem;
    private MockedStatic<TurbineUtils>                   turbineUtils;
    private MockedStatic<ArcSpecManager>                 arcSpecManager;
    private MockedStatic<XDAT>                           xdat;
    private MockedConstruction<ArcArchivespecification>  arcSpecs;
    private NotificationsPreferences                     preferences;

    @Before
    public void setUp() {
        // Turbine actions read Turbine's configuration when they are created.
        turbine = mockStatic(Turbine.class);
        turbine.when(Turbine::getConfiguration).thenReturn(mock(Configuration.class));
        populateItem = mockStatic(PopulateItem.class);
        final PopulateItem populated = mock(PopulateItem.class);
        when(populated.getItem()).thenReturn(mock(XFTItem.class));
        populateItem.when(() -> PopulateItem.Populate(any(RunData.class), anyString(), anyBoolean())).thenReturn(populated);
        turbineUtils = mockStatic(TurbineUtils.class);
        arcSpecManager = mockStatic(ArcSpecManager.class);
        arcSpecs = mockConstruction(ArcArchivespecification.class);
        preferences = mock(NotificationsPreferences.class);
        when(preferences.getCopyAdminOnNewUserEmails()).thenReturn(true);
        xdat = mockStatic(XDAT.class);
        xdat.when(XDAT::getNotificationsPreferences).thenReturn(preferences);
    }

    @After
    public void tearDown() {
        xdat.close();
        arcSpecs.close();
        arcSpecManager.close();
        turbineUtils.close();
        populateItem.close();
        turbine.close();
    }

    @Test
    public void savingNoTurnsTheAdminCopyOff() throws Exception {
        new SetEmailSpecs().doPerform(request("0"), null);

        verifySaved();
        verify(preferences).setCopyAdminOnNewUserEmails(false);
    }

    @Test
    public void savingYesTurnsTheAdminCopyOn() throws Exception {
        when(preferences.getCopyAdminOnNewUserEmails()).thenReturn(false);

        new SetEmailSpecs().doPerform(request("1"), null);

        verifySaved();
        verify(preferences).setCopyAdminOnNewUserEmails(true);
    }

    @Test
    public void savingWithoutAnAnswerLeavesThePreferenceAlone() throws Exception {
        new SetEmailSpecs().doPerform(request(null), null);

        verifySaved();
        verify(preferences, never()).setCopyAdminOnNewUserEmails(anyBoolean());
    }

    @Test
    public void aFailedSaveLeavesThePreferenceAlone() {
        arcSpecManager.when(() -> ArcSpecManager.save(any(ArcArchivespecification.class), any(EventDetails.class))).thenThrow(new IllegalStateException("save failed"));

        assertThrows(IllegalStateException.class, () -> new SetEmailSpecs().doPerform(request("0"), null));

        verify(preferences, never()).setCopyAdminOnNewUserEmails(anyBoolean());
    }

    private void verifySaved() {
        assertEquals(1, arcSpecs.constructed().size());
        arcSpecManager.verify(() -> ArcSpecManager.save(eq(arcSpecs.constructed().get(0)), any()));
    }

    private static RunData request(final String newUserRegistration) {
        final RunData data = mock(RunData.class, RETURNS_DEEP_STUBS);
        final ParameterParser parameters = mock(ParameterParser.class);
        when(parameters.getString(NewUserEmailSetting.FIELD)).thenReturn(newUserRegistration);
        when(data.getParameters()).thenReturn(parameters);
        return data;
    }
}
