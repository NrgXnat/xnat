package org.nrg.xnat.turbine.modules.screens;

import org.apache.turbine.util.RunData;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.services.ThemeService;
import org.nrg.xdat.turbine.modules.screens.AdminScreen;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

public class XDATScreen_admin_optionsTest {
    /**
     * {@link AdminScreen#isAuthorized(RunData)} is the administrator check; the screen must inherit it and not
     * replace it with a check of its own.
     */
    @Test
    public void screenUsesTheAdministratorCheckOfAdminScreen() {
        final XDATScreen_admin_options screen;
        // The screen's constructor asks XDAT for the theme service, which exists only in a running application.
        try (MockedStatic<XDAT> xdat = mockStatic(XDAT.class)) {
            xdat.when(XDAT::getThemeService).thenReturn(mock(ThemeService.class));
            screen = new XDATScreen_admin_options();
        }
        assertThat(screen).isInstanceOf(AdminScreen.class);
        assertThat(XDATScreen_admin_options.class.getDeclaredMethods()).extracting(Method::getName).doesNotContain("isAuthorized");
    }
}
