/*
 * core: org.nrg.xdat.turbine.modules.actions.ModifyUserRequestMethodTest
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
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.turbine.utils.TurbineUtils;
import org.nrg.xft.security.UserI;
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
 * Tests that the two actions that save a user account from request parameters only run from a submitted form.
 */
public class ModifyUserRequestMethodTest {
    private final Context context = mock(Context.class);

    @Test
    public void modifyUserRefusesAGetBeforeReadingAnyParameter() throws Exception {
        try (final Fixture fixture = new Fixture("GET"); final MockedStatic<Users> users = mockStatic(Users.class); final MockedStatic<TurbineUtils> turbine = mockStatic(TurbineUtils.class)) {
            new ModifyUser().doPerform(fixture.data, context);

            // Nothing was built from the request and nothing was saved.
            users.verifyNoInteractions();
            turbine.verify(() -> TurbineUtils.GetDataParameterHash(any()), never());
            assertThat(fixture.response.getStatus()).isEqualTo(405);
            verify(fixture.data).setScreenTemplate("Error.vm");
        }
    }

    @Test
    public void modifyUserRefusesAPostFromAUserWhoIsNotAnAdministrator() throws Exception {
        final UserI user = mock(UserI.class);
        try (final Fixture fixture = new Fixture("POST");
             final MockedStatic<Users> users = mockStatic(Users.class);
             final MockedStatic<XDAT> xdat = mockStatic(XDAT.class);
             final MockedStatic<Roles> roles = mockStatic(Roles.class)) {
            xdat.when(XDAT::getUserDetails).thenReturn(user);
            roles.when(() -> Roles.isSiteAdmin(user)).thenReturn(false);

            new ModifyUser().doPerform(fixture.data, context);

            // Nothing was built from the request and nothing was saved.
            users.verifyNoInteractions();
            assertThat(fixture.response.getStatus()).isEqualTo(403);
        }
    }

    @Test
    public void modifyUserGroupsRefusesAGet() throws Exception {
        try (final Fixture fixture = new Fixture("GET"); final MockedStatic<Users> users = mockStatic(Users.class)) {
            new ModifyUserGroups().doPerform(fixture.data, context);

            // Nothing was built from the request and nothing was saved.
            users.verifyNoInteractions();
            assertThat(fixture.response.getStatus()).isEqualTo(405);
        }
    }

    @Test
    public void aPostIsRecognisedWhateverItsCase() {
        assertThat(SecureAction.isPost(new MockHttpServletRequest("POST", "/app/action/ModifyUser"))).isTrue();
        assertThat(SecureAction.isPost(new MockHttpServletRequest("post", "/app/action/ModifyUser"))).isTrue();
        for (final String method : new String[]{"GET", "HEAD", "PUT", "DELETE", "OPTIONS"}) {
            assertThat(SecureAction.isPost(new MockHttpServletRequest(method, "/app/action/ModifyUser"))).as(method).isFalse();
        }
    }

    /**
     * A request with the given method. Turbine's configuration and assembler broker are mocked, because the action
     * classes read both when they are created.
     */
    private static final class Fixture implements AutoCloseable {
        private final MockedStatic<Turbine>                turbine;
        private final MockedStatic<TurbineAssemblerBroker> assemblerBroker;

        private final RunData                 data     = mock(RunData.class);
        private final MockHttpServletResponse response = new MockHttpServletResponse();

        Fixture(final String method) {
            turbine = mockStatic(Turbine.class);
            final Configuration configuration = mock(Configuration.class);
            turbine.when(Turbine::getConfiguration).thenReturn(configuration);
            when(configuration.getBoolean(any(), anyBoolean())).thenReturn(false);
            assemblerBroker = mockStatic(TurbineAssemblerBroker.class);

            when(data.getRequest()).thenReturn(new MockHttpServletRequest(method, "/app/action/ModifyUser"));
            when(data.getResponse()).thenReturn(response);
        }

        @Override
        public void close() {
            assemblerBroker.close();
            turbine.close();
        }
    }
}
