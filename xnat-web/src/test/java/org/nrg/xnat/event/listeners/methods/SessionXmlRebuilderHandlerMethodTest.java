/*
 * web: org.nrg.xnat.event.listeners.methods.SessionXmlRebuilderHandlerMethodTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.event.listeners.methods;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.nrg.framework.node.NodeLockService;
import org.nrg.framework.orm.DatabaseHelper;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.user.XnatUserProvider;
import org.nrg.xft.schema.XFTManager;
import org.nrg.xnat.helpers.prearchive.PrearcDatabase;
import org.nrg.xnat.helpers.prearchive.SessionXMLRebuilder;
import org.nrg.xnat.node.services.impl.NodeLockConnectionSettings;
import org.nrg.xnat.node.services.impl.PostgresNodeLockService;
import org.nrg.xnat.services.XnatAppInfo;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class SessionXmlRebuilderHandlerMethodTest {
    private SiteConfigPreferences              preferences;
    private XnatAppInfo                        appInfo;
    private NodeLockService                    nodeLockService;
    private MockedStatic<XFTManager>           xftManager;
    private MockedConstruction<DatabaseHelper> helpers;

    @Before
    public void setUp() {
        preferences = mock(SiteConfigPreferences.class);
        appInfo     = mock(XnatAppInfo.class);
        when(preferences.getSessionXmlRebuilderRepeat()).thenReturn(10000L);
        when(preferences.getSessionXmlRebuilderInterval()).thenReturn(5);
        when(appInfo.isInitialized()).thenReturn(true);
        xftManager = mockStatic(XFTManager.class);
        xftManager.when(XFTManager::isInitialized).thenReturn(true);
        helpers = mockConstruction(DatabaseHelper.class, (helper, context) -> when(helper.tableExists("xdat_search", "prearchive")).thenReturn(true));
        PrearcDatabase.ready = true;
        nodeLockService = mock(NodeLockService.class);
    }

    @After
    public void tearDown() {
        PrearcDatabase.ready = false;
        helpers.close();
        xftManager.close();
    }

    @Test
    public void rebuilderRunsUnderItsRunOnceLockWithTheRepeatAsItsCycle() {
        final SessionXmlRebuilderHandlerMethod handler = handler(nodeLockService);
        handler.getTask().run();
        verify(nodeLockService).runOnce(eq(SessionXMLRebuilder.LOCK), eq(Duration.ofSeconds(10)), any(Runnable.class));

        handler.handlePreference("sessionXmlRebuilderRepeat", "30000");
        handler.getTask().run();
        verify(nodeLockService).runOnce(eq(SessionXMLRebuilder.LOCK), eq(Duration.ofSeconds(30)), any(Runnable.class));
    }

    @Test
    public void rebuilderDoesNotTryForTheLockWhileThePrearchiveIsNotReady() {
        PrearcDatabase.ready = false;
        handler(nodeLockService).getTask().run();
        verify(nodeLockService, never()).runOnce(anyString(), any(Duration.class), any(Runnable.class));
    }

    @Test
    public void aRepeatOfZeroStillRuns() {
        when(preferences.getSessionXmlRebuilderRepeat()).thenReturn(0L);
        final NodeLockConnectionSettings unused   = new NodeLockConnectionSettings("org.postgresql.Driver", "jdbc:postgresql://localhost/unused", "unused", "unused");
        final PostgresNodeLockService    disabled = new PostgresNodeLockService("A", false, () -> true, unused);
        try {
            assertThatCode(() -> handler(disabled).getTask().run()).doesNotThrowAnyException();
        } finally {
            disabled.close();
        }
    }

    private SessionXmlRebuilderHandlerMethod handler(final NodeLockService lockService) {
        return new SessionXmlRebuilderHandlerMethod(preferences, mock(ThreadPoolTaskScheduler.class), lockService, mock(JmsTemplate.class), mock(XnatUserProvider.class), appInfo, mock(JdbcTemplate.class));
    }
}
