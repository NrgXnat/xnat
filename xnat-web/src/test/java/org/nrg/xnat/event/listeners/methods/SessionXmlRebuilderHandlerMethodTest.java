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
import org.nrg.xnat.helpers.prearchive.SessionXMLRebuilder;
import org.nrg.xnat.services.XnatAppInfo;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class SessionXmlRebuilderHandlerMethodTest {
    private NodeLockService                    nodeLockService;
    private SessionXmlRebuilderHandlerMethod   handler;
    private MockedStatic<XFTManager>           xftManager;
    private MockedConstruction<DatabaseHelper> helpers;

    @Before
    public void setUp() {
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        final XnatAppInfo           appInfo     = mock(XnatAppInfo.class);
        when(preferences.getSessionXmlRebuilderRepeat()).thenReturn(10000L);
        when(preferences.getSessionXmlRebuilderInterval()).thenReturn(5);
        when(appInfo.isInitialized()).thenReturn(true);
        xftManager = mockStatic(XFTManager.class);
        xftManager.when(XFTManager::isInitialized).thenReturn(true);
        helpers = mockConstruction(DatabaseHelper.class, (helper, context) -> when(helper.tableExists("xdat_search", "prearchive")).thenReturn(true));

        nodeLockService = mock(NodeLockService.class);
        handler         = new SessionXmlRebuilderHandlerMethod(preferences, mock(ThreadPoolTaskScheduler.class), nodeLockService, mock(JmsTemplate.class), mock(XnatUserProvider.class), appInfo, mock(JdbcTemplate.class));
    }

    @After
    public void tearDown() {
        helpers.close();
        xftManager.close();
    }

    @Test
    public void rebuilderRunsUnderItsRunOnceLockWithTheRepeatAsItsCycle() {
        handler.getTask().run();
        verify(nodeLockService).runOnce(eq(SessionXMLRebuilder.LOCK), eq(Duration.ofSeconds(10)), any(Runnable.class));

        handler.handlePreference("sessionXmlRebuilderRepeat", "30000");
        handler.getTask().run();
        verify(nodeLockService).runOnce(eq(SessionXMLRebuilder.LOCK), eq(Duration.ofSeconds(30)), any(Runnable.class));
    }
}
