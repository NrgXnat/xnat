/*
 * web: org.nrg.xnat.turbine.utils.PageEmailSettingTest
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
 * The "Page/Search Emails" answer on Set Email Settings was saved where the mail code never looked, so answering No
 * still copied the site administrator.
 */
public class PageEmailSettingTest {
    @Test
    public void readsTheAnswerTheWayThePageSendsIt() {
        assertEquals(Boolean.TRUE, PageEmailSetting.submitted("1"));
        assertEquals(Boolean.FALSE, PageEmailSetting.submitted("0"));
        assertEquals(Boolean.TRUE, PageEmailSetting.submitted("true"));
        assertEquals(Boolean.FALSE, PageEmailSetting.submitted(" FALSE "));
        assertNull(PageEmailSetting.submitted(null));
        assertNull(PageEmailSetting.submitted(""));
        assertNull(PageEmailSetting.submitted("maybe"));
    }

    @Test
    public void noSetsThePreferenceOff() {
        final NotificationsPreferences preferences = preferences(true);
        PageEmailSetting.apply(false, preferences);
        verify(preferences).setCopyAdminOnPageEmails(false);
    }

    @Test
    public void yesSetsThePreferenceOn() {
        final NotificationsPreferences preferences = preferences(false);
        PageEmailSetting.apply(true, preferences);
        verify(preferences).setCopyAdminOnPageEmails(true);
    }

    @Test
    public void noAnswerOrTheSameAnswerLeavesThePreferenceAlone() {
        final NotificationsPreferences preferences = preferences(true);
        PageEmailSetting.apply(null, preferences);
        PageEmailSetting.apply(true, preferences);
        PageEmailSetting.apply(false, null);
        verify(preferences, never()).setCopyAdminOnPageEmails(anyBoolean());
    }

    @Test
    public void thePageShowsThePreference() {
        assertTrue(PageEmailSetting.shown(preferences(true)));
        assertFalse(PageEmailSetting.shown(preferences(false)));
        assertTrue("with no preferences yet, the page shows the default", PageEmailSetting.shown(null));
    }

    private static NotificationsPreferences preferences(final boolean copyAdmin) {
        final NotificationsPreferences preferences = mock(NotificationsPreferences.class);
        when(preferences.getCopyAdminOnPageEmails()).thenReturn(copyAdmin);
        return preferences;
    }
}
