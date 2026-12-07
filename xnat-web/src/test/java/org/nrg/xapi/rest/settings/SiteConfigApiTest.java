package org.nrg.xapi.rest.settings;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xapi.SiteConfigAccessFixture;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xdat.security.services.RoleHolder;
import org.nrg.xdat.security.services.UserManagementServiceI;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.helpers.merge.AnonUtils;
import org.nrg.xnat.services.XnatAppInfo;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;
import static org.nrg.xapi.SiteConfigAccessFixture.ADMIN_PREF;
import static org.nrg.xapi.SiteConfigAccessFixture.AUTHENTICATED_PREF;
import static org.nrg.xapi.SiteConfigAccessFixture.OTHER_ADMIN_PREF;
import static org.nrg.xapi.SiteConfigAccessFixture.PUBLIC_PREF;
import static org.nrg.xdat.security.helpers.Users.AUTHORITIES_ADMIN;

/**
 * Checks which settings GET /xapi/siteConfig returns to a session, and that it asks the role tables once per
 * request however many settings there are.
 */
public class SiteConfigApiTest {
    private final UserI _user = mock(UserI.class);

    private MockedStatic<Roles> _roles;
    private SiteConfigApi       _api;

    @Before
    public void setUp() throws IOException {
        final Map<String, Object> values = new LinkedHashMap<>();
        values.put(PUBLIC_PREF, "a");
        values.put(AUTHENTICATED_PREF, "b");
        values.put(ADMIN_PREF, "c");
        values.put(OTHER_ADMIN_PREF, null);
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.entrySet()).thenReturn(values.entrySet());
        final XnatAppInfo appInfo = mock(XnatAppInfo.class);
        when(appInfo.isInitialized()).thenReturn(true);
        when(_user.getUsername()).thenReturn("someone");

        _roles = mockStatic(Roles.class);
        // The session was opened while the account held Administrator: the token's authority list still says so.
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(_user, "n/a", AUTHORITIES_ADMIN));
        _api = new SiteConfigApi(preferences, mock(UserManagementServiceI.class), mock(RoleHolder.class), appInfo, SiteConfigAccessFixture.create(), mock(NamedParameterJdbcTemplate.class), mock(AnonUtils.class));
    }

    @After
    public void tearDown() {
        SecurityContextHolder.clearContext();
        _roles.close();
    }

    @Test
    public void demotedSessionGetsOnlyAuthenticatedSettingsWithOneRoleLookup() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(false);
        assertThat(_api.getSiteConfigProperties(null)).containsOnlyKeys(PUBLIC_PREF, AUTHENTICATED_PREF);
        _roles.verify(() -> Roles.isSiteAdmin(_user), times(1));
    }

    @Test
    public void administratorGetsEverySettingWithOneRoleLookup() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(true);
        assertThat(_api.getSiteConfigProperties(null)).containsOnlyKeys(PUBLIC_PREF, AUTHENTICATED_PREF, ADMIN_PREF, OTHER_ADMIN_PREF).containsEntry(OTHER_ADMIN_PREF, "");
        _roles.verify(() -> Roles.isSiteAdmin(_user), times(1));
    }
}
