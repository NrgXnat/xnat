/*
 * web: org.nrg.xnat.turbine.modules.actions.ProcessAccessRequestEmailTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine.modules.actions;

import org.apache.turbine.util.RunData;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.framework.services.ContextService;
import org.nrg.mail.services.MailService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.om.base.auto.AutoXnatProjectdata;
import org.nrg.xdat.preferences.NotificationsPreferences;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.helpers.Groups;
import org.nrg.xdat.security.helpers.Permissions;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.turbine.utils.TurbineUtils;
import org.nrg.xft.event.persist.PersistentWorkflowI;
import org.nrg.xft.event.persist.PersistentWorkflowUtils;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.turbine.utils.ProjectAccessEmailSetting;
import org.nrg.xnat.turbine.utils.ProjectAccessRequest;
import org.nrg.xnat.utils.WorkflowUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Approving and denying a project access request copy the site administrator only when the setting says so. */
public class ProcessAccessRequestEmailTest {
    private static final String ADMIN = "siteadmin@example.test";
    private static final String OWNER = "owner@example.test";
    private static final String USER  = "user@example.test";

    private final List<MockedStatic<?>> mocks = new ArrayList<>();

    private MockedStatic<ProjectAccessEmailSetting> setting;
    private MailService                             mail;
    private ProcessAccessRequest                    action;
    private RunData                                 data;

    @Before
    public void setUp() throws Exception {
        final UserI owner = mock(UserI.class);
        final UserI user  = mock(UserI.class);
        when(owner.getEmail()).thenReturn(OWNER);
        when(user.getEmail()).thenReturn(USER);
        when(user.getID()).thenReturn(2);

        final XnatProjectdata project = mock(XnatProjectdata.class);
        when(project.getId()).thenReturn("P1");
        when(project.getName()).thenReturn("Project 1");
        when(project.getOwnerEmails()).thenReturn(new ArrayList<>(Collections.singletonList(OWNER)));

        final SiteConfigPreferences siteConfig = mock(SiteConfigPreferences.class);
        when(siteConfig.getAdminEmail()).thenReturn(ADMIN);
        final NotificationsPreferences notifications = mock(NotificationsPreferences.class);
        when(notifications.getSmtpEnabled()).thenReturn(true);
        when(notifications.replaceCommonAnchorTags(any(), any())).thenReturn("PROJECT_NAME");
        mail = mock(MailService.class);
        final MockedStatic<XDAT> xdat = mocked(XDAT.class);
        xdat.when(XDAT::getSiteConfigPreferences).thenReturn(siteConfig);
        xdat.when(XDAT::getNotificationsPreferences).thenReturn(notifications);
        xdat.when(XDAT::getMailService).thenReturn(mail);
        xdat.when(XDAT::getContextService).thenReturn(mock(ContextService.class));

        data = mock(RunData.class);
        final MockedStatic<TurbineUtils> turbine = mocked(TurbineUtils.class);
        turbine.when(() -> TurbineUtils.GetPassedInteger("id", data)).thenReturn(2);
        turbine.when(() -> TurbineUtils.getUser(data)).thenReturn(owner);
        turbine.when(() -> TurbineUtils.GetPassedParameter("project", data)).thenReturn("P1");
        turbine.when(TurbineUtils::GetSystemName).thenReturn("XNAT");
        turbine.when(TurbineUtils::GetFullServerPath).thenReturn("https://xnat.example.test");
        mocked(Users.class).when(() -> Users.getUser(2)).thenReturn(user);
        mocked(AutoXnatProjectdata.class).when(() -> AutoXnatProjectdata.getXnatProjectdatasById(any(), any(), eq(false))).thenReturn(project);
        mocked(PersistentWorkflowUtils.class).when(() -> PersistentWorkflowUtils.getOrCreateWorkflowData(any(), any(), anyString(), anyString(), anyString(), any())).thenReturn(mock(PersistentWorkflowI.class));
        mocked(WorkflowUtils.class);
        mocked(Permissions.class).when(() -> Permissions.canDelete(owner, project)).thenReturn(true);
        mocked(Groups.class).when(() -> Groups.getGroupsForUser(user)).thenReturn(Collections.emptyMap());
        mocked(ProjectAccessRequest.class).when(() -> ProjectAccessRequest.RequestPARByUserProject(any(), any(), any())).thenReturn(mock(ProjectAccessRequest.class));
        setting = mocked(ProjectAccessEmailSetting.class);

        action = mock(ProcessAccessRequest.class, CALLS_REAL_METHODS); // the constructor needs a running Turbine
        doNothing().when(action).redirectToReportScreen(anyString(), any(), any());
    }

    @After
    public void tearDown() {
        Collections.reverse(mocks);
        mocks.forEach(MockedStatic::close);
    }

    @Test
    public void approvalCopiesTheAdminWhenAsked() throws Exception {
        setting.when(ProjectAccessEmailSetting::adminCopies).thenReturn(new String[]{ADMIN});
        action.doApprove(data, null);
        verify(mail).sendHtmlMessage(eq(ADMIN), eq(new String[]{USER}), eq(new String[]{ADMIN}), eq(new String[]{OWNER}), anyString(), anyString());
    }

    @Test
    public void approvalCopiesOnlyTheOwnersOtherwise() throws Exception {
        action.doApprove(data, null);
        verify(mail).sendHtmlMessage(eq(ADMIN), eq(new String[]{USER}), isNull(), eq(new String[]{OWNER}), anyString(), anyString());
    }

    @Test
    public void denialCopiesTheAdminWhenAsked() throws Exception {
        setting.when(ProjectAccessEmailSetting::adminCopy).thenReturn(ADMIN);
        action.doDenial(data, null);
        verify(mail).sendHtmlMessage(eq(ADMIN), eq(USER), eq(OWNER), eq(ADMIN), anyString(), anyString());
    }

    @Test
    public void denialCopiesOnlyTheOwnerOtherwise() throws Exception {
        action.doDenial(data, null);
        verify(mail).sendHtmlMessage(eq(ADMIN), eq(USER), eq(OWNER), isNull(String.class), anyString(), anyString());
    }

    private <T> MockedStatic<T> mocked(final Class<T> type) {
        final MockedStatic<T> mocked = mockStatic(type);
        mocks.add(mocked);
        return mocked;
    }
}
