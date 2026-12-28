/*
 * web: org.nrg.xnat.turbine.utils.ProjectAccessEmailSettingTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine.utils;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.ArcArchivespecification;
import org.nrg.xdat.preferences.SiteConfigPreferences;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * The "Project Access Requests" answer on Set Email Settings decides whether the site administrator is copied on project
 * access approvals and denials as well as on requests and invitations.
 */
public class ProjectAccessEmailSettingTest {
    private static final String ADMIN_EMAIL = "siteadmin@example.test";

    private MockedStatic<ArcSpecManager> arcSpecManager;
    private MockedStatic<XDAT>           xdat;

    @Before
    public void setUp() {
        arcSpecManager = mockStatic(ArcSpecManager.class);
        xdat = mockStatic(XDAT.class);
        final SiteConfigPreferences siteConfig = mock(SiteConfigPreferences.class);
        when(siteConfig.getAdminEmail()).thenReturn(ADMIN_EMAIL);
        xdat.when(XDAT::getSiteConfigPreferences).thenReturn(siteConfig);
    }

    @After
    public void tearDown() {
        xdat.close();
        arcSpecManager.close();
    }

    @Test
    public void yesCopiesTheAdmin() {
        answer(true);
        assertTrue(ProjectAccessEmailSetting.copyAdmin());
        assertEquals(ADMIN_EMAIL, ProjectAccessEmailSetting.adminCopy());
        assertArrayEquals(new String[]{ADMIN_EMAIL}, ProjectAccessEmailSetting.adminCopies());
    }

    @Test
    public void noCopiesNobody() {
        answer(false);
        assertFalse(ProjectAccessEmailSetting.copyAdmin());
        assertNull(ProjectAccessEmailSetting.adminCopy());
        assertNull(ProjectAccessEmailSetting.adminCopies());
    }

    /** No saved answer means the schema default, which is yes. */
    @Test
    public void noSavedAnswerCopiesTheAdmin() {
        answer(null);
        assertTrue(ProjectAccessEmailSetting.copyAdmin());
        assertEquals(ADMIN_EMAIL, ProjectAccessEmailSetting.adminCopy());
    }

    @Test
    public void noArchiveSpecificationCopiesTheAdmin() {
        arcSpecManager.when(ArcSpecManager::GetInstance).thenReturn(null);
        assertTrue(ProjectAccessEmailSetting.copyAdmin());
        assertArrayEquals(new String[]{ADMIN_EMAIL}, ProjectAccessEmailSetting.adminCopies());
    }

    private void answer(final Boolean projectAccess) {
        final ArcArchivespecification arcSpec = mock(ArcArchivespecification.class);
        when(arcSpec.getEmailspecifications_projectAccess()).thenReturn(projectAccess);
        arcSpecManager.when(ArcSpecManager::GetInstance).thenReturn(arcSpec);
    }
}
