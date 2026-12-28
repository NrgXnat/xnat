/*
 * core: org.nrg.xdat.turbine.modules.screens.LoginCacheHeadersTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.turbine.modules.screens;

import org.apache.turbine.services.velocity.TurbineVelocity;
import org.apache.turbine.util.RunData;
import org.apache.velocity.VelocityContext;
import org.apache.velocity.context.Context;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.turbine.utils.TurbineUtils;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * The login page must not be stored by the browser: WebKit otherwise shows it again when a logged-in user goes back.
 */
public class LoginCacheHeadersTest {
    @Test
    public void loginPageIsNotStored() throws Exception {
        final MockHttpServletResponse response = new MockHttpServletResponse();
        final RunData                 data     = mock(RunData.class);
        when(data.getRequest()).thenReturn(new MockHttpServletRequest());
        when(data.getResponse()).thenReturn(response);

        try (final MockedStatic<TurbineVelocity> velocity = mockStatic(TurbineVelocity.class);
             final MockedStatic<TurbineUtils> ignored = mockStatic(TurbineUtils.class);
             final MockedStatic<SecureScreen> secureScreen = mockStatic(SecureScreen.class)) {
            velocity.when(() -> TurbineVelocity.getContext(data)).thenReturn(new VelocityContext());
            secureScreen.when(() -> SecureScreen.attemptToPreventBrowserCachingOfHTML(response)).thenCallRealMethod();

            new Login() {
                @Override
                protected void doBuildTemplate(final RunData data, final Context context) {
                    // Only the headers matter here.
                }
            }.doBuildTemplate(data);
        }

        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(response.getHeader("Pragma")).isEqualTo("no-cache");
        assertThat(response.getHeader("Expires")).isNotBlank();
    }
}
