package org.nrg.xnat.event.listeners.methods;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.security.XnatLogoutSuccessHandler;
import org.nrg.xnat.services.XnatAppInfo;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.FilterInvocation;
import org.springframework.security.web.access.expression.WebExpressionVoter;
import org.springframework.security.web.access.intercept.FilterSecurityInterceptor;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.nrg.xdat.security.helpers.Users.AUTHORITIES_ADMIN;
import static org.nrg.xdat.security.helpers.Users.AUTHORITIES_ANONYMOUS;
import static org.nrg.xdat.security.helpers.Users.AUTHORITIES_USER;
import static org.springframework.security.access.AccessDecisionVoter.ACCESS_DENIED;
import static org.springframework.security.access.AccessDecisionVoter.ACCESS_GRANTED;

/**
 * Builds the URL rules the way the application does and evaluates them with Spring Security's own
 * {@link WebExpressionVoter}, the voter the security filter chain uses. The role tables are stood in for by a mock
 * of {@link Roles}; the authority list on each token is the one copied at sign-in.
 */
public class UpdateSecurityFilterHandlerMethodTest {
    private static final String ADMIN_URL = "/monitoring";

    private final WebExpressionVoter _voter = new WebExpressionVoter();
    private final UserI              _user  = mock(UserI.class);

    private MockedStatic<Roles>               _roles;
    private UpdateSecurityFilterHandlerMethod _handler;
    private FilterSecurityInterceptor         _interceptor;

    @Before
    public void setUp() {
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.getRequireLogin()).thenReturn(true);
        final XnatAppInfo appInfo = mock(XnatAppInfo.class);
        when(appInfo.getOpenUrls()).thenReturn(Collections.singletonList("/login"));
        when(appInfo.getAdminUrls()).thenReturn(Arrays.asList(ADMIN_URL, "/setup/"));

        _roles = mockStatic(Roles.class);
        _interceptor = new FilterSecurityInterceptor();
        _handler = new UpdateSecurityFilterHandlerMethod(preferences, appInfo, mock(XnatLogoutSuccessHandler.class));
        _handler.postProcessAfterInitialization(_interceptor, "filterSecurityInterceptor");
    }

    @After
    public void tearDown() {
        _roles.close();
    }

    private int vote(final Authentication authentication, final String path) {
        final FilterInvocation invocation = new FilterInvocation(path, "GET");
        return _voter.vote(authentication, invocation, _interceptor.getSecurityMetadataSource().getAttributes(invocation));
    }

    @Test
    public void adminUrlRefusesSessionWhoseAccountLostAdministrator() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(false);
        final Authentication signedInAsAdmin = new UsernamePasswordAuthenticationToken(_user, "n/a", AUTHORITIES_ADMIN);
        assertThat(vote(signedInAsAdmin, ADMIN_URL)).isEqualTo(ACCESS_DENIED);
        assertThat(vote(signedInAsAdmin, "/monitoring/sub")).isEqualTo(ACCESS_DENIED);
        assertThat(vote(signedInAsAdmin, "/setup/")).isEqualTo(ACCESS_DENIED);
    }

    @Test
    public void adminUrlAllowsSessionWhoseAccountGainedAdministrator() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(true);
        assertThat(vote(new UsernamePasswordAuthenticationToken(_user, "n/a", AUTHORITIES_USER), ADMIN_URL)).isEqualTo(ACCESS_GRANTED);
    }

    @Test
    public void adminUrlRefusesAnonymousTokenWithoutRoleLookup() {
        assertThat(vote(new AnonymousAuthenticationToken("key", "guest", AUTHORITIES_ANONYMOUS), ADMIN_URL)).isEqualTo(ACCESS_DENIED);
        _roles.verify(() -> Roles.isSiteAdmin(any(UserI.class)), never());
        _roles.verify(() -> Roles.isSiteAdmin(anyString()), never());
    }

    @Test
    public void adminUrlRefusesGuestUserObjectWithoutRoleLookup() {
        when(_user.isGuest()).thenReturn(true);
        assertThat(vote(new UsernamePasswordAuthenticationToken(_user, "n/a", AUTHORITIES_ADMIN), ADMIN_URL)).isEqualTo(ACCESS_DENIED);
        _roles.verify(() -> Roles.isSiteAdmin(any(UserI.class)), never());
    }

    @Test
    public void adminUrlFailsClosedWhenRoleLookupFails() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenThrow(new IllegalStateException("database unavailable"));
        assertThatThrownBy(() -> vote(new UsernamePasswordAuthenticationToken(_user, "n/a", AUTHORITIES_ADMIN), ADMIN_URL)).isInstanceOf(IllegalStateException.class).hasMessage("database unavailable");
    }

    @Test
    public void otherUrlsKeepTheirRulesAndMakeNoRoleLookup() {
        assertThat(vote(new UsernamePasswordAuthenticationToken(_user, "n/a", AUTHORITIES_USER), "/data/projects")).isEqualTo(ACCESS_GRANTED);
        assertThat(vote(new AnonymousAuthenticationToken("key", "guest", AUTHORITIES_ANONYMOUS), "/data/projects")).isEqualTo(ACCESS_DENIED);
        assertThat(vote(new AnonymousAuthenticationToken("key", "guest", AUTHORITIES_ANONYMOUS), "/login")).isEqualTo(ACCESS_GRANTED);
        _roles.verify(() -> Roles.isSiteAdmin(any(UserI.class)), never());
    }

    @Test
    public void adminRuleSurvivesRebuildOnRequireLoginChange() {
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(false);
        _handler.handlePreferenceImpl("requireLogin", "false");
        final Authentication signedInAsAdmin = new UsernamePasswordAuthenticationToken(_user, "n/a", AUTHORITIES_ADMIN);
        assertThat(vote(signedInAsAdmin, ADMIN_URL)).isEqualTo(ACCESS_DENIED);
        _roles.when(() -> Roles.isSiteAdmin(_user)).thenReturn(true);
        assertThat(vote(signedInAsAdmin, ADMIN_URL)).isEqualTo(ACCESS_GRANTED);
    }
}
