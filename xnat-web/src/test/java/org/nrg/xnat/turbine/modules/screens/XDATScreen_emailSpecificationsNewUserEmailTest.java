/*
 * web: org.nrg.xnat.turbine.modules.screens.XDATScreen_emailSpecificationsNewUserEmailTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine.modules.screens;

import org.apache.turbine.util.RunData;
import org.apache.velocity.VelocityContext;
import org.apache.velocity.context.Context;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.ArcArchivespecification;
import org.nrg.xdat.preferences.NotificationsPreferences;
import org.nrg.xnat.turbine.utils.ArcSpecManager;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Set Email Settings shows the preference the mail code reads, without changing the cached archive specification.
 */
public class XDATScreen_emailSpecificationsNewUserEmailTest {
    private MockedStatic<ArcSpecManager> arcSpecManager;
    private MockedStatic<XDAT>           xdat;

    @Before
    public void setUp() {
        arcSpecManager = mockStatic(ArcSpecManager.class);
        xdat = mockStatic(XDAT.class);
    }

    @After
    public void tearDown() {
        xdat.close();
        arcSpecManager.close();
    }

    @Test
    public void showsThePreferenceAndLeavesTheCachedSpecificationAlone() throws Exception {
        final ArcArchivespecification arcSpec = mock(ArcArchivespecification.class);
        arcSpecManager.when(ArcSpecManager::GetInstance).thenReturn(arcSpec);
        preference(false);

        final Context context = render();

        assertSame(arcSpec, context.get("arc"));
        assertEquals(Boolean.FALSE, context.get("copyAdminOnNewUserEmails"));
        verifyNoInteractions(arcSpec);
    }

    @Test
    public void drawsWithoutAnArchiveSpecification() throws Exception {
        arcSpecManager.when(ArcSpecManager::GetInstance).thenReturn(null);
        preference(true);

        final Context context = render();

        assertNull(context.get("arc"));
        assertEquals(Boolean.TRUE, context.get("copyAdminOnNewUserEmails"));
    }

    private void preference(final boolean copyAdmin) {
        final NotificationsPreferences preferences = mock(NotificationsPreferences.class);
        when(preferences.getCopyAdminOnNewUserEmails()).thenReturn(copyAdmin);
        xdat.when(XDAT::getNotificationsPreferences).thenReturn(preferences);
    }

    private static Context render() throws Exception {
        final Context context = new VelocityContext();
        new XDATScreen_emailSpecifications().doBuildTemplate(mock(RunData.class), context);
        return context;
    }
}
