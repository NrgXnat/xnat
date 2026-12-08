/*
 * core: org.nrg.xdat.turbine.modules.actions.EmailActionRecipientsTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.turbine.modules.actions;

import org.apache.commons.configuration.Configuration;
import org.apache.turbine.Turbine;
import org.apache.turbine.services.assemblerbroker.TurbineAssemblerBroker;
import org.apache.turbine.util.RunData;
import org.apache.turbine.util.parser.ParameterParser;
import org.apache.velocity.context.Context;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.mail.services.MailService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.preferences.NotificationsPreferences;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.helpers.EmailRecipients;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xft.security.UserI;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

import static org.mockito.AdditionalMatchers.aryEq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Checks that the email form actions, which the search and report email pages use too, send only from a user who has
 * logged in and only to the addresses of the site's users, while a site administrator still sends to any number.
 */
public class EmailActionRecipientsTest {
    private static final String      SENDER     = "someone@example.org";
    private static final Set<String> REGISTERED = new HashSet<>(Arrays.asList(SENDER, "another@example.org", "third@example.org"));

    private final Map<String, String> parameters = new HashMap<>();

    private MockedStatic<Turbine>                turbine;
    private MockedStatic<TurbineAssemblerBroker> assemblerBroker;
    private MockedStatic<XDAT>                   xdat;
    private MockedStatic<Users>                  users;
    private MockedStatic<Roles>                  roles;
    private NamedParameterJdbcTemplate           jdbc;
    private UserI                                user;
    private MailService                          mailService;
    private RunData                              data;

    @Before
    public void setUp() {
        // The action classes read Turbine's configuration and assembler broker when they are created.
        turbine = mockStatic(Turbine.class);
        final Configuration configuration = mock(Configuration.class);
        turbine.when(Turbine::getConfiguration).thenReturn(configuration);
        when(configuration.getBoolean(any(), anyBoolean())).thenReturn(false);
        assemblerBroker = mockStatic(TurbineAssemblerBroker.class);

        user = mock(UserI.class);
        when(user.getEmail()).thenReturn(SENDER);
        mailService = mock(MailService.class);
        final NotificationsPreferences notifications = mock(NotificationsPreferences.class);
        when(notifications.getSmtpEnabled()).thenReturn(true);

        xdat = mockStatic(XDAT.class);
        xdat.when(XDAT::getUserDetails).thenReturn(user);
        xdat.when(XDAT::getNotificationsPreferences).thenReturn(notifications);
        xdat.when(XDAT::getSiteConfigPreferences).thenReturn(mock(SiteConfigPreferences.class));
        xdat.when(XDAT::getMailService).thenReturn(mailService);
        // The recipient lookup is a bound query; registered addresses match as typed here.
        jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Boolean.class))).thenAnswer(invocation -> REGISTERED.contains(invocation.<SqlParameterSource>getArgument(1).getValue("address")));
        xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(jdbc);
        users = mockStatic(Users.class);
        users.when(() -> Users.getUsersByEmail(anyString())).thenAnswer(invocation -> REGISTERED.contains(invocation.<String>getArgument(0)) ? Collections.singletonList(mock(UserI.class)) : Collections.emptyList());
        roles = mockStatic(Roles.class);

        final ParameterParser parser = mock(ParameterParser.class);
        when(parser.get(anyString())).thenAnswer(invocation -> parameters.get(invocation.<String>getArgument(0)));
        when(parser.getInt(anyString())).thenAnswer(invocation -> Integer.parseInt(parameters.get(invocation.<String>getArgument(0))));
        data = mock(RunData.class);
        when(data.getParameters()).thenReturn(parser);
        parameters.put("subject", "Results");
        parameters.put("message", "Hello");
    }

    @After
    public void tearDown() {
        roles.close();
        users.close();
        xdat.close();
        assemblerBroker.close();
        turbine.close();
    }

    @Test
    public void aMessageToTheSitesUsersIsSent() throws Exception {
        addRecipient("another@example.org, third@example.org");

        new EmailAction().execute(data, mock(Context.class));

        verify(mailService).sendHtmlMessage(eq(SENDER), aryEq(new String[]{"another@example.org", "third@example.org"}), aryEq(new String[]{SENDER}), any(), eq("Results"), eq("Hello"));
        verify(data).setMessage("Message sent.");
    }

    @Test
    public void anAddressThatIsNotARegisteredUsersIsRefused() throws Exception {
        addRecipient("another@example.org, nobody@example.org");

        new EmailAction().execute(data, mock(Context.class));

        verify(data).setMessage(EmailRecipients.NOT_USERS_ADDRESSES);
        verifyNoInteractions(mailService);
    }

    @Test
    public void tooManyAddressesAreRefused() throws Exception {
        final StringJoiner addresses = new StringJoiner(", ");
        for (int i = 1; i <= EmailRecipients.MAX_RECIPIENTS + 1; i++) {
            addresses.add("user" + i + "@example.org");
        }
        addRecipient(addresses.toString());
        users.when(() -> Users.getUsersByEmail(anyString())).thenReturn(Collections.singletonList(mock(UserI.class)));
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Boolean.class))).thenReturn(true);

        new EmailAction().execute(data, mock(Context.class));

        verify(data).setMessage(EmailRecipients.TOO_MANY_ADDRESSES);
        verifyNoInteractions(mailService);
    }

    @Test
    public void theGuestAccountIsRefused() throws Exception {
        when(user.isGuest()).thenReturn(true);
        addRecipient("another@example.org");

        new EmailAction().execute(data, mock(Context.class));

        verify(data).setMessage(EmailRecipients.LOG_IN);
        verifyNoInteractions(mailService);
    }

    @Test
    public void theReportActionThatTheSearchEmailPagesUseRefusesTheSameWay() throws Exception {
        addRecipient("nobody@example.org");

        new EmailReportAction().execute(data, mock(Context.class));

        verify(data).setMessage(EmailRecipients.NOT_USERS_ADDRESSES);
        verifyNoInteractions(mailService);
    }

    @Test
    public void aSiteAdministratorSendsToAnyNumberOfAddresses() throws Exception {
        // The Send Email page lists every user, and an administrator may check them all.
        roles.when(() -> Roles.isSiteAdmin(user)).thenReturn(true);
        final int count = EmailRecipients.MAX_RECIPIENTS + 5;
        parameters.put("rowcount", Integer.toString(count));
        for (int i = 1; i <= count; i++) {
            parameters.put("to" + i, "on");
            parameters.put("emailid_" + i, "user" + i + "@example.org");
        }

        new EmailAction().execute(data, mock(Context.class));

        verify(mailService).sendHtmlMessage(eq(SENDER), any(String[].class), aryEq(new String[]{SENDER}), any(), eq("Results"), eq("Hello"));
        users.verify(() -> Users.getUsersByEmail(anyString()), never());
        verifyNoInteractions(jdbc);
    }

    /**
     * Fills in the recipient field the way the email pages send it: one row, ticked as a To address.
     */
    private void addRecipient(final String addresses) {
        parameters.put("rowcount", "1");
        parameters.put("to1", "true");
        parameters.put("emailid_1", addresses);
    }
}
