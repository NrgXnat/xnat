/*
 * web: org.nrg.xnat.event.listeners.methods.SmtpHandlerMethodTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.event.listeners.methods;

import org.junit.Test;
import org.nrg.mail.services.impl.SpringBasedMailServiceImpl;
import org.nrg.xdat.preferences.NotificationsPreferences;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class SmtpHandlerMethodTest {
    private final JavaMailSenderImpl         _sender      = new JavaMailSenderImpl();
    private final SpringBasedMailServiceImpl _mailService = new SpringBasedMailServiceImpl(_sender);
    private final NotificationsPreferences   _preferences = mock(NotificationsPreferences.class);

    @Test
    public void theMailServiceIsOffWhileSmtpIsDisabled() {
        when(_preferences.getSmtpEnabled()).thenReturn(false);

        new SmtpHandlerMethod(_mailService, _preferences);

        assertThat(_mailService.getSmtpEnabled()).isFalse();
    }

    @Test
    public void theMailServiceFollowsAChangeSavedOnAnotherNode() {
        when(_preferences.getSmtpEnabled()).thenReturn(false);
        new SmtpHandlerMethod(_mailService, _preferences);

        when(_preferences.getSmtpEnabled()).thenReturn(true);

        assertThat(_mailService.getSmtpEnabled()).isTrue();
    }

    @Test
    public void aChangeEventLeavesSmtpEnabledToThePreferences() {
        when(_preferences.getSmtpEnabled()).thenReturn(false);
        final SmtpHandlerMethod handler = new SmtpHandlerMethod(_mailService, _preferences);

        handler.handlePreference("smtpEnabled", "true");

        assertThat(_mailService.getSmtpEnabled()).isFalse();
        assertThat(_sender.getJavaMailProperties()).doesNotContainKey("smtpEnabled");
    }
}
