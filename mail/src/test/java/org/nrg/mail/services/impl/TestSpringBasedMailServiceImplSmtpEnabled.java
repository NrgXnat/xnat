/*
 * mail: org.nrg.mail.services.impl.TestSpringBasedMailServiceImplSmtpEnabled
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.mail.services.impl;

import org.junit.Test;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import javax.mail.MessagingException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

public class TestSpringBasedMailServiceImplSmtpEnabled {
    private final JavaMailSender             _sender  = mock(JavaMailSender.class);
    private final SpringBasedMailServiceImpl _service = new SpringBasedMailServiceImpl(_sender);
    private final AtomicBoolean              _enabled = new AtomicBoolean();

    @Test
    public void sendsOnlyWhileTheSupplierSaysSmtpIsEnabled() throws MessagingException {
        _service.setSmtpEnabledSupplier(_enabled::get);

        _service.sendMessage("from@example.test", "to@example.test", "Subject", "Body");
        verify(_sender, never()).send(any(SimpleMailMessage.class));

        _enabled.set(true);
        _service.sendMessage("from@example.test", "to@example.test", "Subject", "Body");
        verify(_sender).send(any(SimpleMailMessage.class));
    }
}
