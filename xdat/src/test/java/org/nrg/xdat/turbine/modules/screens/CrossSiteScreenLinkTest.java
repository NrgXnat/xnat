/*
 * core: org.nrg.xdat.turbine.modules.screens.CrossSiteScreenLinkTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.turbine.modules.screens;

import org.apache.commons.configuration.Configuration;
import org.apache.turbine.Turbine;
import org.apache.turbine.services.assemblerbroker.TurbineAssemblerBroker;
import org.apache.turbine.util.RunData;
import org.apache.velocity.context.Context;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.turbine.modules.actions.ActivateAction;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks that the two screens that change something as soon as their link is followed won't act for a request a
 * browser sent from another site's page.
 */
public class CrossSiteScreenLinkTest {
    private static final String CHROME = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    @Test
    public void aLinkFollowedFromAnotherSitesPageChangesNothing() throws Exception {
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/app/action/DisplayItemAction");
        request.setServerName("xnat.example.edu");
        request.addHeader("User-Agent", CHROME);
        request.addHeader("Sec-Fetch-Site", "cross-site");
        request.addParameter("search_value", "someone");
        final RunData data    = mock(RunData.class);
        final Context context = mock(Context.class);
        when(data.getRequest()).thenReturn(request);

        // The screens look services up through XDAT when they are created; another test may have left XDAT holding a
        // context that doesn't have them.
        try (final MockedStatic<XDAT> ignoredXdat = mockStatic(XDAT.class);
             final MockedStatic<Turbine> turbine = mockStatic(Turbine.class);
             final MockedStatic<TurbineAssemblerBroker> ignored = mockStatic(TurbineAssemblerBroker.class);
             final MockedStatic<Users> users = mockStatic(Users.class);
             final MockedStatic<ActivateAction> activate = mockStatic(ActivateAction.class)) {
            final Configuration configuration = mock(Configuration.class);
            turbine.when(Turbine::getConfiguration).thenReturn(configuration);
            when(configuration.getBoolean(any(), anyBoolean())).thenReturn(false);

            final XDATScreen_enable_xdat_user enable = spy(new XDATScreen_enable_xdat_user());
            doNothing().when(enable).doRedirect(any(), anyString());
            enable.doBuildTemplate(data, context);
            users.verifyNoInteractions();
            verify(enable).doRedirect(data, "Error.vm");

            final XDATScreen_activate activateScreen = spy(new XDATScreen_activate());
            doNothing().when(activateScreen).doRedirect(any(), anyString());
            activateScreen.doBuildTemplate(data, context);
            activate.verifyNoInteractions();
            verify(activateScreen).doRedirect(data, "Error.vm");
        }
    }
}
