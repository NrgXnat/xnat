/*
 * core: org.nrg.xdat.turbine.utils.AdminUtilsNewUserEmailTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.turbine.utils;

import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.framework.services.ContextService;
import org.nrg.mail.services.MailService;
import org.nrg.prefs.annotations.NrgPreference;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.entities.AliasToken;
import org.nrg.xdat.preferences.NotificationsPreferences;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.services.AliasTokenService;
import org.nrg.xft.security.UserI;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The "New User Registration" question on Administer, Set Email Settings decides whether the site administrator gets a
 * copy of the email verification and Welcome messages sent to a new user. Both were always copied before, and the
 * preference defaults to doing so.
 */
public class AdminUtilsNewUserEmailTest {
    private static final String ADMIN_EMAIL = "siteadmin@example.test";
    private static final String USER_EMAIL  = "newuser@example.test";

    @Test
    public void verificationEmailCopiesTheAdminWhenTheSettingIsOn() throws Exception {
        final MailService mail = sendVerificationEmail(true);
        verify(mail).sendHtmlMessage(eq(ADMIN_EMAIL), eq(new String[]{USER_EMAIL}), eq(new String[]{ADMIN_EMAIL}), isNull(), anyString(), anyString());
    }

    @Test
    public void verificationEmailHasNoCopyWhenTheSettingIsOff() throws Exception {
        final MailService mail = sendVerificationEmail(false);
        verify(mail).sendHtmlMessage(eq(ADMIN_EMAIL), eq(new String[]{USER_EMAIL}), isNull(), isNull(), anyString(), anyString());
    }

    @Test
    public void welcomeEmailCopiesTheAdminWhenTheSettingIsOn() throws Exception {
        final MailService mail = sendWelcomeEmail(true);
        verify(mail).sendHtmlMessage(eq(ADMIN_EMAIL), eq(new String[]{USER_EMAIL}), eq(new String[]{ADMIN_EMAIL}), isNull(), anyString(), anyString());
    }

    @Test
    public void welcomeEmailHasNoCopyWhenTheSettingIsOff() throws Exception {
        final MailService mail = sendWelcomeEmail(false);
        verify(mail).sendHtmlMessage(eq(ADMIN_EMAIL), eq(new String[]{USER_EMAIL}), isNull(), isNull(), anyString(), anyString());
    }

    /** Sites that never answered the question keep the copies they always got. */
    @Test
    public void thePreferenceDefaultsToCopyingTheAdmin() throws Exception {
        final NrgPreference preference = NotificationsPreferences.class.getMethod("getCopyAdminOnNewUserEmails").getAnnotation(NrgPreference.class);
        assertEquals("true", preference.defaultValue());
    }

    private static MailService sendVerificationEmail(final boolean copyAdmin) throws Exception {
        final UserI user = newUser();
        final AliasToken token = mock(AliasToken.class);
        when(token.getAlias()).thenReturn("alias");
        when(token.getSecret()).thenReturn("secret");
        final AliasTokenService tokens = mock(AliasTokenService.class);
        when(tokens.issueTokenForUser("newuser")).thenReturn(token);
        final ContextService context = mock(ContextService.class);
        when(context.getBean(AliasTokenService.class)).thenReturn(tokens);

        final NotificationsPreferences notifications = notifications(copyAdmin);
        when(notifications.getEmailMessageNewUserVerification()).thenReturn("ENABLED_MESSAGE VERIFY_URL FORGOT_LOGIN_URL");

        final MailService mail = mock(MailService.class);
        try (final MockedStatic<XDAT> xdat = mockStatic(XDAT.class);
             final MockedStatic<TurbineUtils> turbine = mockStatic(TurbineUtils.class)) {
            stubXdat(xdat, notifications, mail);
            xdat.when(XDAT::getContextService).thenReturn(context);
            turbine.when(TurbineUtils::GetSystemName).thenReturn("XNAT");
            turbine.when(TurbineUtils::GetFullServerPath).thenReturn("https://xnat.example.test");

            AdminUtils.sendNewUserVerificationEmail(user, true);
        }
        return mail;
    }

    private static MailService sendWelcomeEmail(final boolean copyAdmin) throws Exception {
        final UserI user = newUser();
        final NotificationsPreferences notifications = notifications(copyAdmin);
        when(notifications.getEmailMessageUserRegistration()).thenReturn("Welcome HELP_EMAIL");
        when(notifications.getHelpContactInfo()).thenReturn(ADMIN_EMAIL);
        when(notifications.replaceBackwardsCompatibleEmailInconsistencies(anyString())).thenAnswer(invocation -> invocation.getArgument(0));

        final MailService mail = mock(MailService.class);
        try (final MockedStatic<XDAT> xdat = mockStatic(XDAT.class);
             final MockedStatic<TurbineUtils> turbine = mockStatic(TurbineUtils.class);
             final MockedStatic<Users> users = mockStatic(Users.class)) {
            stubXdat(xdat, notifications, mail);
            turbine.when(TurbineUtils::GetSystemName).thenReturn("XNAT");
            users.when(() -> Users.getUser("newuser")).thenReturn(user);

            AdminUtils.sendNewUserEmailMessage("newuser", USER_EMAIL);
        }
        return mail;
    }

    private static UserI newUser() {
        final UserI user = mock(UserI.class);
        when(user.getLogin()).thenReturn("newuser");
        when(user.getUsername()).thenReturn("newuser");
        when(user.getEmail()).thenReturn(USER_EMAIL);
        return user;
    }

    private static NotificationsPreferences notifications(final boolean copyAdmin) {
        final NotificationsPreferences notifications = mock(NotificationsPreferences.class);
        when(notifications.getSmtpEnabled()).thenReturn(true);
        when(notifications.getCopyAdminOnNewUserEmails()).thenReturn(copyAdmin);
        when(notifications.replaceCommonAnchorTags(anyString(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        return notifications;
    }

    private static void stubXdat(final MockedStatic<XDAT> xdat, final NotificationsPreferences notifications, final MailService mail) {
        final SiteConfigPreferences siteConfig = mock(SiteConfigPreferences.class);
        when(siteConfig.getAdminEmail()).thenReturn(ADMIN_EMAIL);
        xdat.when(XDAT::getNotificationsPreferences).thenReturn(notifications);
        xdat.when(XDAT::getSiteConfigPreferences).thenReturn(siteConfig);
        xdat.when(XDAT::getMailService).thenReturn(mail);
    }
}
