/*
 * core: org.nrg.xdat.turbine.modules.actions.SecureActionCrossSiteTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.turbine.modules.actions;

import org.apache.commons.configuration.Configuration;
import org.apache.turbine.Turbine;
import org.apache.turbine.services.assemblerbroker.TurbineAssemblerBroker;
import org.apache.turbine.util.RunData;
import org.apache.velocity.context.Context;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks that the actions XNAT ships that change something refuse a request a browser sent from another site's page,
 * and run as before for XNAT's own pages and for programs, GET included.
 */
public class SecureActionCrossSiteTest {
    private static final String CHROME = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private MockedStatic<Turbine>                turbine;
    private MockedStatic<TurbineAssemblerBroker> assemblerBroker;

    @Before
    public void setUp() {
        // The action classes read Turbine's configuration and assembler broker when they are created.
        turbine = mockStatic(Turbine.class);
        final Configuration configuration = mock(Configuration.class);
        turbine.when(Turbine::getConfiguration).thenReturn(configuration);
        when(configuration.getBoolean(any(), anyBoolean())).thenReturn(false);
        assemblerBroker = mockStatic(TurbineAssemblerBroker.class);
    }

    @After
    public void tearDown() {
        assemblerBroker.close();
        turbine.close();
    }

    @Test
    public void theActionsThatChangeSomethingAreChecked() {
        assertThat(new DeleteAction().changesData()).isTrue();
        assertThat(new ModifyItem().changesData()).isTrue();
        assertThat(new ModifyUser().changesData()).isTrue();
        // Pages link to these throughout, and they only show something.
        assertThat(new DisplayItemAction().changesData()).isFalse();
        assertThat(new SearchAction().changesData()).isFalse();
    }

    @Test
    public void theActionsThatSendMailRefreshOrSwitchUserAreChecked() {
        // Each of these acts on a GET as well as on a submitted form.
        assertThat(new EmailBundleAction().changesData()).isTrue();
        assertThat(new EmailCustomSearchAction().changesData()).isTrue();
        assertThat(new EmailSearchAction().changesData()).isTrue();
        assertThat(new RefreshAction().changesData()).isTrue();
        assertThat(new XDATSudoLogin().changesData()).isTrue();
    }

    @Test
    public void anActionXnatDoesNotShipIsLeftAsItWasUnlessItAsks() {
        final SecureAction fromAPlugin = new SecureAction() {
            @Override
            public void doPerform(final RunData data, final Context context) {
            }
        };
        assertThat(fromAPlugin.changesData()).isFalse();

        final SecureAction optedIn = new SecureAction() {
            @Override
            protected boolean changesData() {
                return true;
            }

            @Override
            public void doPerform(final RunData data, final Context context) {
            }
        };
        assertThat(optedIn.changesData()).isTrue();
    }

    @Test
    public void anActionThatExtendsAListedActionIsCheckedToo() {
        // A plugin may build its own save on one of XNAT's, under its own name, one or more steps removed.
        assertThat(new PluginItemSave().changesData()).isTrue();
        assertThat(new PluginItemSaveVariant().changesData()).isTrue();
        assertThat(new DeleteAction() { }.changesData()).isTrue();
        // An action that extends one that changes nothing still changes nothing.
        assertThat(new DisplayItemAction() { }.changesData()).isFalse();
    }

    private static class PluginItemSave extends ModifyItem {
    }

    private static class PluginItemSaveVariant extends PluginItemSave {
    }

    @Test
    public void everyListedActionInThisModuleExists() throws Exception {
        // A renamed or deleted class would otherwise drop off the list without anyone noticing.
        for (final String name : SecureAction.CHANGING_ACTIONS) {
            if (name.startsWith("org.nrg.xdat.")) {
                final Class<?> action = Class.forName(name, false, getClass().getClassLoader());
                assertThat(SecureAction.class).as(name).isAssignableFrom(action);
            }
        }
    }

    @Test
    public void aRequestFromAnotherSitesPageIsRefused() {
        final MockHttpServletRequest request = request();
        request.addHeader("Sec-Fetch-Site", "cross-site");
        final RunData                 data     = mock(RunData.class);
        final MockHttpServletResponse response = new MockHttpServletResponse();
        when(data.getRequest()).thenReturn(request);
        when(data.getResponse()).thenReturn(response);

        assertThat(new DeleteAction().refuseFromAnotherSite(data)).isTrue();
        assertThat(response.getStatus()).isEqualTo(403);
        verify(data).setScreenTemplate("Error.vm");
    }

    @Test
    public void aRequestFromXnatsOwnPagesOrAProgramGoesOnForAGetToo() {
        final MockHttpServletRequest ownPage = request();
        ownPage.addHeader("Sec-Fetch-Site", "same-origin");
        final MockHttpServletRequest program = new MockHttpServletRequest("GET", "/app/action/DeleteAction");
        program.addHeader("User-Agent", "curl/8.7.1");

        for (final MockHttpServletRequest request : new MockHttpServletRequest[]{ownPage, program}) {
            final RunData data = mock(RunData.class);
            when(data.getRequest()).thenReturn(request);
            assertThat(new DeleteAction().refuseFromAnotherSite(data)).isFalse();
            verify(data, never()).setScreenTemplate(any());
        }
    }

    private static MockHttpServletRequest request() {
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/app/action/DeleteAction");
        request.setServerName("xnat.example.edu");
        request.addHeader("User-Agent", CHROME);
        return request;
    }
}
