/*
 * web: org.nrg.xnat.turbine.utils.NewUserEmailSettingTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine.utils;

import org.junit.Test;
import org.nrg.xdat.preferences.NotificationsPreferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The "New User Registration" answer on Set Email Settings was saved where the mail code never looked, so answering No
 * still copied the site administrator.
 */
public class NewUserEmailSettingTest {
    @Test
    public void readsTheAnswerTheWayThePageSendsIt() {
        assertEquals(Boolean.TRUE, NewUserEmailSetting.submitted("1"));
        assertEquals(Boolean.FALSE, NewUserEmailSetting.submitted("0"));
        assertEquals(Boolean.TRUE, NewUserEmailSetting.submitted("true"));
        assertEquals(Boolean.FALSE, NewUserEmailSetting.submitted(" FALSE "));
        assertNull(NewUserEmailSetting.submitted(null));
        assertNull(NewUserEmailSetting.submitted(""));
        assertNull(NewUserEmailSetting.submitted("maybe"));
    }

    @Test
    public void noSetsThePreferenceOff() {
        final NotificationsPreferences preferences = preferences(true);
        NewUserEmailSetting.apply(false, preferences);
        verify(preferences).setCopyAdminOnNewUserEmails(false);
    }

    @Test
    public void yesSetsThePreferenceOn() {
        final NotificationsPreferences preferences = preferences(false);
        NewUserEmailSetting.apply(true, preferences);
        verify(preferences).setCopyAdminOnNewUserEmails(true);
    }

    @Test
    public void noAnswerOrTheSameAnswerLeavesThePreferenceAlone() {
        final NotificationsPreferences preferences = preferences(true);
        NewUserEmailSetting.apply(null, preferences);
        NewUserEmailSetting.apply(true, preferences);
        NewUserEmailSetting.apply(false, null);
        verify(preferences, never()).setCopyAdminOnNewUserEmails(anyBoolean());
    }

    @Test
    public void thePageShowsThePreference() {
        assertTrue(NewUserEmailSetting.shown(preferences(true)));
        assertFalse(NewUserEmailSetting.shown(preferences(false)));
        assertTrue("with no preferences yet, the page shows the default", NewUserEmailSetting.shown(null));
    }

    private static NotificationsPreferences preferences(final boolean copyAdmin) {
        final NotificationsPreferences preferences = mock(NotificationsPreferences.class);
        when(preferences.getCopyAdminOnNewUserEmails()).thenReturn(copyAdmin);
        return preferences;
    }
}
