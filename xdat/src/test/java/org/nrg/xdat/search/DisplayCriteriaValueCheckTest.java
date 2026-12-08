/*
 * core: org.nrg.xdat.search.DisplayCriteriaValueCheckTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.search;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xdat.preferences.NotificationsPreferences;
import org.nrg.xdat.turbine.utils.AdminUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

/**
 * A display field's value that the value check refuses fails as a refused search, as a schema field's does, so a
 * posted or stored search with one answers 422 with the reason.
 */
public class DisplayCriteriaValueCheckTest {
    private MockedStatic<XDAT>       xdat;
    private NotificationsPreferences notifications;

    @Before
    public void setUp() {
        notifications = mock(NotificationsPreferences.class);
        xdat = mockStatic(XDAT.class);
        xdat.when(XDAT::getNotificationsPreferences).thenReturn(notifications);
    }

    @After
    public void tearDown() {
        xdat.close();
    }

    @Test
    public void aDisplayFieldValueTheCheckRefusesFailsAsARefusedSearch() {
        for (final String value : new String[]{"DELETE ME-1", "abc\\"}) {
            assertThatThrownBy(() -> criteria().setValue(value, true)).as("value [%s]", value)
                                                                       .isInstanceOf(InvalidSearchException.class)
                                                                       .hasMessageStartingWith("Invalid search value");
        }
    }

    @Test
    public void withEmailOnTheValueIsRefusedWhateverItHolds() {
        when(notifications.getSmtpEnabled()).thenReturn(true);
        when(notifications.getEmailMessageUnauthorizedDataAttempt()).thenReturn("<p>Unauthorized access TYPE USER_DETAILS prevented</p>");
        try (final MockedStatic<AdminUtils> admin = mockStatic(AdminUtils.class)) {
            for (final String value : new String[]{"DELETE $1-x", "abc\\"}) {
                assertThatThrownBy(() -> criteria().setValue(value, true)).as("value [%s]", value).isInstanceOf(InvalidSearchException.class);
            }
            admin.verify(() -> AdminUtils.sendAdminEmail(eq("Possible SQL Injection Attempt"), anyString()), times(2));
        }
    }

    @Test
    public void anOrdinaryValueOrOneNotCheckedIsKept() throws Exception {
        final DisplayCriteria ordinary = criteria();
        ordinary.setValue("Subject 1", true);
        assertThat(ordinary.getValue()).isEqualTo("Subject 1");

        final DisplayCriteria notChecked = criteria();
        notChecked.setValue("DELETE ME-1", false);
        assertThat(notChecked.getValue()).isEqualTo("DELETE ME-1");
    }

    private static DisplayCriteria criteria() {
        final DisplayCriteria criteria = new DisplayCriteria();
        criteria.setComparisonType("=");
        return criteria;
    }
}
