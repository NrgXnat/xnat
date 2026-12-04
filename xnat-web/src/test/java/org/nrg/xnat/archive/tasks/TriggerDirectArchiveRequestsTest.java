/*
 * web: org.nrg.xnat.archive.tasks.TriggerDirectArchiveRequestsTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.archive.tasks;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.nrg.framework.node.NodeLockService;
import org.nrg.framework.orm.DatabaseHelper;
import org.nrg.xft.schema.XFTManager;
import org.nrg.xnat.archive.services.DirectArchiveSessionService;
import org.nrg.xnat.services.XnatAppInfo;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class TriggerDirectArchiveRequestsTest {
    private static final Duration CYCLE = Duration.ofSeconds(10);

    private NodeLockService                    nodeLockService;
    private DirectArchiveSessionService        directArchiveSessionService;
    private XnatAppInfo                        appInfo;
    private MockedStatic<XFTManager>           xftManager;
    private MockedConstruction<DatabaseHelper> helpers;

    @Before
    public void setUp() {
        nodeLockService             = mock(NodeLockService.class);
        directArchiveSessionService = mock(DirectArchiveSessionService.class);
        appInfo                     = mock(XnatAppInfo.class);
        xftManager                  = mockStatic(XFTManager.class);
        helpers                     = mockConstruction(DatabaseHelper.class, (helper, context) -> when(helper.tableExists("xdat_search", "prearchive")).thenReturn(true));
        when(appInfo.isInitialized()).thenReturn(true);
        xftManager.when(XFTManager::isInitialized).thenReturn(true);
    }

    @After
    public void tearDown() {
        helpers.close();
        xftManager.close();
    }

    @Test
    public void triggersUnderItsRunOnceLockWhenThisNodeTakesTheCycle() {
        when(nodeLockService.runOnce(anyString(), any(Duration.class), any(Runnable.class))).thenAnswer(invocation -> {
            invocation.getArgument(2, Runnable.class).run();
            return true;
        });

        task().run();

        verify(nodeLockService).runOnce(eq(TriggerDirectArchiveRequests.LOCK), eq(CYCLE), any(Runnable.class));
        verify(directArchiveSessionService).triggerArchive();
    }

    @Test
    public void doesNotTriggerWhenAnotherNodeHasTheCycle() {
        when(nodeLockService.runOnce(anyString(), any(Duration.class), any(Runnable.class))).thenReturn(false);

        task().run();

        verify(directArchiveSessionService, never()).triggerArchive();
    }

    @Test
    public void completesThisNodesMergeWorkflowsWhenAnotherNodeHasTheCycle() {
        when(nodeLockService.runOnce(anyString(), any(Duration.class), any(Runnable.class))).thenReturn(false);

        task().run();

        verify(directArchiveSessionService).completePendingMergeWorkflows();
    }

    @Test
    public void completesThisNodesMergeWorkflowsWhenTheTriggerFails() {
        when(nodeLockService.runOnce(anyString(), any(Duration.class), any(Runnable.class))).thenAnswer(invocation -> {
            invocation.getArgument(2, Runnable.class).run();
            return true;
        });
        doThrow(new IllegalStateException("trigger failed")).when(directArchiveSessionService).triggerArchive();

        assertThatThrownBy(() -> task().run()).hasMessage("trigger failed");

        verify(directArchiveSessionService).completePendingMergeWorkflows();
    }

    @Test
    public void doesNotTryForTheLockUntilXnatIsInitialized() {
        when(appInfo.isInitialized()).thenReturn(false);

        task().run();

        verify(nodeLockService, never()).runOnce(anyString(), any(Duration.class), any(Runnable.class));
        verify(directArchiveSessionService, never()).triggerArchive();
    }

    private TriggerDirectArchiveRequests task() {
        return new TriggerDirectArchiveRequests(directArchiveSessionService, nodeLockService, appInfo, mock(JdbcTemplate.class), CYCLE);
    }
}
