package org.nrg.xapi.authorization;

import org.aspectj.lang.JoinPoint;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xapi.SiteConfigAccessFixture;
import org.nrg.xdat.security.helpers.AccessLevel;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xft.security.UserI;

import java.io.IOException;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;
import static org.nrg.xapi.SiteConfigAccessFixture.ADMIN_PREF;
import static org.nrg.xapi.SiteConfigAccessFixture.AUTHENTICATED_PREF;
import static org.nrg.xapi.SiteConfigAccessFixture.OTHER_ADMIN_PREF;
import static org.nrg.xapi.SiteConfigAccessFixture.PUBLIC_PREF;

public class SiteConfigPreferenceXapiAuthorizationTest {
    private final UserI _user = mock(UserI.class);

    private MockedStatic<Roles>                   _roles;
    private SiteConfigPreferenceXapiAuthorization _authorization;

    @Before
    public void setUp() throws IOException {
        _roles = mockStatic(Roles.class);
        _authorization = new SiteConfigPreferenceXapiAuthorization(SiteConfigAccessFixture.create());
    }

    @After
    public void tearDown() {
        _roles.close();
    }

    private boolean check(final Object... args) {
        final JoinPoint joinPoint = mock(JoinPoint.class);
        when(joinPoint.getArgs()).thenReturn(args);
        return _authorization.checkImpl(AccessLevel.Authorizer, joinPoint, _user, null);
    }

    @Test
    public void refusesAnythingButOneParameter() {
        assertThat(check()).isFalse();
        assertThat(check(PUBLIC_PREF, PUBLIC_PREF)).isFalse();
    }

    @Test
    public void listIsCheckedWithOneRoleLookup() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(false);
        assertThat(check(Arrays.asList(PUBLIC_PREF, AUTHENTICATED_PREF))).isTrue();
        assertThat(check(Arrays.asList(PUBLIC_PREF, AUTHENTICATED_PREF, ADMIN_PREF))).isFalse();
        _roles.verify(() -> Roles.isSiteAdmin(_user), times(2));
    }

    @Test
    public void adminOnlyPreferenceFollowsTheRoleTables() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(false);
        assertThat(check(ADMIN_PREF)).isFalse();
        assertThat(check(AUTHENTICATED_PREF)).isTrue();
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(true);
        assertThat(check(ADMIN_PREF)).isTrue();
        assertThat(check(Arrays.asList(ADMIN_PREF, OTHER_ADMIN_PREF))).isTrue();
    }

    @Test
    public void nonStringParameterIsCheckedByItsText() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(false);
        assertThat(check(new StringBuilder(AUTHENTICATED_PREF))).isTrue();
        assertThat(check(new StringBuilder(ADMIN_PREF))).isFalse();
    }
}
