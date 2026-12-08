/*
 * core: org.nrg.xft.search.SearchCriteriaValueCheckTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.search;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xdat.preferences.NotificationsPreferences;
import org.nrg.xdat.turbine.utils.AdminUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

/**
 * A criterion's value that the value check refuses fails the criterion with an {@link InvalidSearchException}, which
 * the code that builds a search lets through, so the search fails rather than running without the criterion. With
 * email on, the site administrator is told, and nothing in that keeps the value from being refused.
 */
public class SearchCriteriaValueCheckTest {
    private MockedStatic<XDAT>       xdat;
    private NotificationsPreferences notifications;

    @Before
    public void setUp() {
        notifications = mock(NotificationsPreferences.class);
        xdat = mockStatic(XDAT.class);
        xdat.when(XDAT::getNotificationsPreferences).thenReturn(notifications);
    }

    @Test
    public void withEmailOnTheAlertTakesTheValueAsTextAndTheValueIsStillRefused() {
        when(notifications.getSmtpEnabled()).thenReturn(true);
        when(notifications.getEmailMessageUnauthorizedDataAttempt()).thenReturn(TEMPLATE);
        try (final MockedStatic<AdminUtils> admin = mockStatic(AdminUtils.class)) {
            // A backslash or a dollar sign in the value is only text in the alert.
            for (final String value : new String[]{"abc\\", "DELETE $1-x", "DELETE <b>1</b>-x"}) {
                assertThatThrownBy(() -> new SearchCriteria().setValue(value)).as("value [%s]", value).isInstanceOf(InvalidSearchException.class);
            }
            final ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
            admin.verify(() -> AdminUtils.sendAdminEmail(eq("Possible SQL Injection Attempt"), body.capture()), times(3));
            assertThat(body.getAllValues()).containsExactly("<p>Unauthorized access VALUE: abc\\  prevented</p>",
                                                            "<p>Unauthorized access VALUE: DELETE $1-x  prevented</p>",
                                                            "<p>Unauthorized access VALUE: DELETE &lt;b&gt;1&lt;/b&gt;-x  prevented</p>");
        }
    }

    @Test
    public void anAlertThatFailsDoesNotKeepTheValueFromBeingRefused() {
        when(notifications.getSmtpEnabled()).thenReturn(true);
        when(notifications.getEmailMessageUnauthorizedDataAttempt()).thenReturn(TEMPLATE);
        try (final MockedStatic<AdminUtils> admin = mockStatic(AdminUtils.class)) {
            admin.when(() -> AdminUtils.sendAdminEmail(anyString(), anyString())).thenThrow(new IllegalStateException("no mail server"));
            assertThatThrownBy(() -> new SearchCriteria().setValue("abc\\")).isInstanceOf(InvalidSearchException.class);
        }
    }

    // The template a site starts with.
    private static final String TEMPLATE = "<p>Unauthorized access TYPE USER_DETAILS prevented</p>";

    @After
    public void tearDown() {
        xdat.close();
    }

    @Test
    public void aValueTheCheckRefusesFailsTheCriterionAsARefusedSearch() {
        // A label that ends in a backslash, and one with a capitalised SQL word followed by a space and a character other
        // than a letter, digit, space, underscore or dot. A value of only those characters is never refused.
        for (final String value : new String[]{"abc\\", "DELETE ME-1"}) {
            assertThatThrownBy(() -> new SearchCriteria().setValue(value)).as("value [%s]", value)
                                                                           .isInstanceOf(InvalidSearchException.class)
                                                                           .hasMessageStartingWith("Invalid search value");
        }
    }

    @Test
    public void aLongRefusedValueIsShortenedInTheMessage() {
        final String value = "x".repeat(100) + "\\";
        assertThatThrownBy(() -> new SearchCriteria().setValue(value)).isInstanceOf(InvalidSearchException.class)
                                                                       .satisfies(e -> assertThat(e.getMessage()).hasSizeLessThan(70));
    }

    @Test
    public void anOrdinaryValueIsKept() throws Exception {
        final SearchCriteria criteria = new SearchCriteria();
        assertThatCode(() -> criteria.setValue("Subject 1_a.b")).doesNotThrowAnyException();
        assertThat(criteria.getValue()).isEqualTo("Subject 1_a.b");
        assertThatCode(() -> new SearchCriteria().setValue("DELETE ME")).doesNotThrowAnyException();
    }
}
