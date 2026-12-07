package org.nrg.xnat.turbine.templates;

import org.apache.velocity.VelocityContext;
import org.apache.velocity.app.VelocityEngine;
import org.apache.velocity.runtime.RuntimeConstants;
import org.apache.velocity.runtime.log.NullLogChute;
import org.junit.Before;
import org.junit.Test;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.XDATUser;
import org.nrg.xdat.turbine.utils.TurbineUtils;

import java.io.File;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Renders the Velocity template {@code topBar/Administer.vm} and its menu items with the application's own macro library
 * {@code TurbineMacros.vm}, so the macro {@code addGlobalCustomScreens} includes each item with {@code #parse} as it does
 * in XNAT. {@link TurbineUtils} is a mock: {@code getTemplates} lists the item files on disk, as XNAT does from the web
 * application folder, and {@code isSiteAdmin} stands in for the role tables. {@code $user.isSiteAdmin()} on the
 * {@link XDATUser} mock stands in for the roles cached on the user object at sign-in.
 */
public class AdministerMenuTemplateTest {
    private static final String SCREENS = "src/main/webapp/xnat-templates";
    private static final String MACROS  = "src/main/webapp/xdat-templates";
    private static final String FOLDER  = "topBar/Administer";

    /** One link per menu item that is shown only to site administrators. */
    private static final List<String> ADMIN_LINKS = Arrays.asList("Page.vm?view=admin\"", "view=admin/users", "XDATScreen_groups.vm",
                                                                  "XDATScreen_dataTypes.vm", "XDATScreen_email.vm", "view=admin/event-service",
                                                                  "view=admin/tasks", "Scripts.vm", "view=admin/stored-searches",
                                                                  "XDATScreen_admin_options.vm", "ManageFeatures.vm");

    private final TurbineUtils          _turbineUtils = mock(TurbineUtils.class);
    private final XDATUser              _user         = mock(XDATUser.class);
    private final SiteConfigPreferences _siteConfig   = mock(SiteConfigPreferences.class);

    private VelocityEngine _engine;

    /** Stands in for the Turbine link tool that the Manage Features item calls. */
    public static class LinkTool {
        public String setPage(final String page) {
            return "/app/template/" + page;
        }
    }

    @Before
    public void setUp() {
        _engine = new VelocityEngine();
        _engine.setProperty(RuntimeConstants.RUNTIME_LOG_LOGSYSTEM_CLASS, NullLogChute.class.getName());
        _engine.setProperty(RuntimeConstants.FILE_RESOURCE_LOADER_PATH, SCREENS + "," + MACROS);
        _engine.setProperty(RuntimeConstants.VM_LIBRARY, "macros/TurbineMacros.vm");
        _engine.init();

        final File[] items = Objects.requireNonNull(new File(SCREENS, "screens/" + FOLDER).listFiles((dir, name) -> name.endsWith(".vm")));
        when(_turbineUtils.getTemplates(FOLDER)).thenReturn(Arrays.stream(items).map(item -> {
            final Properties properties = new Properties();
            properties.setProperty("path", FOLDER + "/" + item.getName());
            return properties;
        }).collect(Collectors.toList()));
        when(_user.getUsername()).thenReturn("menu-user");
        when(_siteConfig.getBooleanValue("uiShowAdminManageSiteFeatures")).thenReturn(true);
    }

    private String render() {
        final VelocityContext context = new VelocityContext();
        context.put("turbineUtils", _turbineUtils);
        context.put("user", _user);
        context.put("siteConfig", _siteConfig);
        context.put("link", new LinkTool());
        context.put("SITE_ROOT", "");
        final StringWriter writer = new StringWriter();
        _engine.mergeTemplate("screens/topBar/Administer.vm", "UTF-8", context, writer);
        return writer.toString();
    }

    @Test
    public void sessionWhoseAccountLostAdministratorSeesNoAdminItems() {
        when(_user.isSiteAdmin()).thenReturn(true);
        when(_turbineUtils.isSiteAdmin(_user)).thenReturn(false);
        final String menu = render();
        ADMIN_LINKS.forEach(link -> assertThat(menu).doesNotContain(link));
        assertThat(menu).contains("view=admin/plugins");
    }

    @Test
    public void sessionWhoseAccountGainedAdministratorSeesEveryAdminItem() {
        when(_user.isSiteAdmin()).thenReturn(false);
        when(_turbineUtils.isSiteAdmin(_user)).thenReturn(true);
        final String menu = render();
        ADMIN_LINKS.forEach(link -> assertThat(menu).contains(link));
    }

    @Test
    public void roleTablesAreCheckedOncePerRenderAndCachedRolesNever() {
        when(_turbineUtils.isSiteAdmin(_user)).thenReturn(true);
        render();
        verify(_turbineUtils, times(1)).isSiteAdmin(any());
        verify(_user, never()).isSiteAdmin();
    }

    @Test
    public void itemSettingsStillApplyForAnAdministrator() {
        when(_turbineUtils.isSiteAdmin(_user)).thenReturn(true);
        when(_siteConfig.getBooleanValue("uiHideAdministerAutomation")).thenReturn(true);
        when(_siteConfig.getBooleanValue("uiShowAdminManageSiteFeatures")).thenReturn(false);
        final String menu = render();
        assertThat(menu).doesNotContain("Scripts.vm").doesNotContain("ManageFeatures.vm").contains("view=admin/users");
    }
}
