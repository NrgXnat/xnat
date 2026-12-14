/*
 * core: org.nrg.xdat.ajax.EmailCustomSearchTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.ajax;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.nrg.mail.services.MailService;
import org.nrg.xdat.XDAT;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.nrg.xdat.preferences.NotificationsPreferences;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.helpers.EmailRecipients;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.turbine.utils.TurbineUtils;
import org.nrg.xft.db.PoolDBUtils;
import org.nrg.xft.security.UserI;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.StringJoiner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Checks that a search is mailed only by a user who has logged in, only to the addresses of the site's users, and with
 * the sender's message as text.
 */
public class EmailCustomSearchTest {
    private static final String      SENDER     = "someone@example.org";
    private static final Set<String> REGISTERED = new HashSet<>(Arrays.asList(SENDER, "another@example.org", "third@example.org", "fourth@example.org"));

    private MockedStatic<XDAT>         xdat;
    private NamedParameterJdbcTemplate jdbc;
    private MockedStatic<Users>        users;
    private MockedStatic<Roles>        roles;
    private MockedStatic<PoolDBUtils>  poolDBUtils;
    private MockedStatic<TurbineUtils> turbineUtils;
    private UserI                      user;
    private MailService                mailService;

    @Before
    public void setUp() throws Exception {
        user = mock(UserI.class);
        when(user.getUsername()).thenReturn("someone");
        when(user.getLastname()).thenReturn("Someone");
        when(user.getEmail()).thenReturn(SENDER);
        mailService = mock(MailService.class);

        final NotificationsPreferences notifications = mock(NotificationsPreferences.class);
        when(notifications.getSmtpEnabled()).thenReturn(true);
        when(notifications.getEmailMessageDataAlertCustom()).thenReturn("<p>Please follow REQUEST_LINK.</p><p>SENDER_MESSAGE</p>");
        when(notifications.replaceCommonAnchorTags(anyString(), any())).thenAnswer(invocation -> invocation.getArgument(0));

        xdat = mockStatic(XDAT.class);
        xdat.when(XDAT::getNotificationsPreferences).thenReturn(notifications);
        xdat.when(XDAT::getSiteConfigPreferences).thenReturn(mock(SiteConfigPreferences.class));
        xdat.when(XDAT::getUserDetails).thenReturn(user);
        xdat.when(XDAT::getMailService).thenReturn(mailService);
        // The recipient lookup is a bound query; registered addresses match as typed here.
        jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Boolean.class))).thenAnswer(invocation -> REGISTERED.contains(invocation.<SqlParameterSource>getArgument(1).getValue("address")));
        xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(jdbc);
        users = mockStatic(Users.class);
        users.when(() -> Users.getUsersByEmail(anyString())).thenAnswer(invocation -> REGISTERED.contains(invocation.<String>getArgument(0)) ? Collections.singletonList(mock(UserI.class)) : Collections.emptyList());
        roles = mockStatic(Roles.class);
        poolDBUtils = mockStatic(PoolDBUtils.class);
        poolDBUtils.when(() -> PoolDBUtils.LogCustomSearch(any(), any(), any())).thenReturn(1);
        turbineUtils = mockStatic(TurbineUtils.class);
        turbineUtils.when(TurbineUtils::GetFullServerPath).thenReturn("https://xnat.example.org");
        final TurbineUtils formatter = mock(TurbineUtils.class);
        when(formatter.formatDateTime(any())).thenReturn("today");
        turbineUtils.when(TurbineUtils::GetInstance).thenReturn(formatter);
    }

    @After
    public void tearDown() {
        turbineUtils.close();
        poolDBUtils.close();
        roles.close();
        users.close();
        xdat.close();
    }

    @Test
    public void theMessageGoesToTheToAddressesAloneWithTheSendersMessageAsText() throws Exception {
        final MockHttpServletRequest request = request("another@example.org, third@example.org");
        // XNAT's pages send none of these, and they are not used.
        request.addParameter("ccAddress", "fourth@example.org");
        request.addParameter("bccAddress", "fourth@example.org");
        request.addParameter("htmlmessage", "<p>Other text</p>");
        request.addParameter("message", "Compare T1 & T2 in <tag>x</tag>, $1 each, C:\\data");

        final MockHttpServletResponse response = send(request);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).contains("Message sent.");
        final ArgumentCaptor<String[]> tos  = ArgumentCaptor.forClass(String[].class);
        final ArgumentCaptor<String>   body = ArgumentCaptor.forClass(String.class);
        verify(mailService).sendHtmlMessage(eq(SENDER), tos.capture(), isNull(), isNull(), eq("Results"), body.capture());
        assertThat(tos.getValue()).containsExactly("another@example.org", "third@example.org");
        assertThat(body.getValue()).contains("<p>Compare T1 &amp; T2 in &lt;tag&gt;x&lt;/tag&gt;, $1 each, C:\\data</p>")
                                   .contains("https://xnat.example.org/app/action/DisplaySearchAction/search_id/1")
                                   .doesNotContain("Other text");
    }

    @Test
    public void theGuestAccountIsRefused() throws Exception {
        when(user.isGuest()).thenReturn(true);

        final MockHttpServletResponse response = send(request("another@example.org"));

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains(EmailRecipients.LOG_IN);
        assertNothingSent();
    }

    @Test
    public void anAddressThatIsNotARegisteredUsersIsRefused() throws Exception {
        final MockHttpServletResponse response = send(request("another@example.org, nobody@example.org"));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains(EmailRecipients.NOT_USERS_ADDRESSES);
        assertNothingSent();
    }

    @Test
    public void tooManyAddressesAreRefused() throws Exception {
        final StringJoiner addresses = new StringJoiner(", ");
        for (int i = 1; i <= EmailRecipients.MAX_RECIPIENTS + 1; i++) {
            addresses.add("user" + i + "@example.org");
        }
        users.when(() -> Users.getUsersByEmail(anyString())).thenReturn(Collections.singletonList(mock(UserI.class)));
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Boolean.class))).thenReturn(true);

        final MockHttpServletResponse response = send(request(addresses.toString()));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains(EmailRecipients.TOO_MANY_ADDRESSES);
        assertNothingSent();
    }

    @Test
    public void aMessageWithNoRecipientIsRefused() throws Exception {
        final MockHttpServletResponse response = send(request(""));

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentAsString()).contains("at least one recipient");
        assertNothingSent();
    }

    private void assertNothingSent() {
        verifyNoInteractions(mailService);
        poolDBUtils.verify(() -> PoolDBUtils.LogCustomSearch(any(), any(), any()), never());
    }

    private static MockHttpServletRequest request(final String toAddress) {
        final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/servlet/AjaxServlet");
        request.addParameter("toAddress", toAddress);
        request.addParameter("subject", "Results");
        request.addParameter("search_xml", "<xdat:search/>");
        return request;
    }

    private static MockHttpServletResponse send(final MockHttpServletRequest request) throws Exception {
        final MockHttpServletResponse response = new MockHttpServletResponse();
        new EmailCustomSearch().send(request, response, null);
        return response;
    }
}
