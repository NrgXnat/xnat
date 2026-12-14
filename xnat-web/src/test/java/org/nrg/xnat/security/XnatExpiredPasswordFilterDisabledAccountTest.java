/*
 * web: org.nrg.xnat.security.XnatExpiredPasswordFilterDisabledAccountTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.security;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xdat.services.AliasTokenService;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.initialization.XnatWebAppInitializer;
import org.nrg.xnat.services.validation.DateValidation;
import org.nrg.xnat.turbine.utils.ArcSpecManager;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

import javax.servlet.FilterChain;
import javax.servlet.ServletContext;
import javax.servlet.SessionCookieConfig;
import javax.servlet.http.HttpServletResponse;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Checks what the filter does with sessions whose account is disabled. A session holds the user as they were when it
 * began, so an account that was enabled then is looked up again while the session is in use, and the session ends once
 * the account has been disabled. An account that was already disabled for inactivity when it logged in is held to the
 * requests of the reactivation flow. Sessions of enabled accounts go through the password check as before.
 */
public class XnatExpiredPasswordFilterDisabledAccountTest {
    private static final String SITE_URL              = "http://localhost";
    private static final String INACTIVE_ACCOUNT_PAGE = SITE_URL + "/app/template/InactiveAccount.vm";
    private static final String CHANGE_PASSWORD_PAGE  = SITE_URL + "/app/template/XDATScreen_UpdateUser.vm";

    private MockedStatic<XDAT>                  _xdat;
    private MockedStatic<XnatWebAppInitializer> _initializer;
    private MockedStatic<ArcSpecManager>        _arcSpecManager;
    private MockedStatic<Roles>                 _roles;
    private SiteConfigPreferences               _preferences;
    private NamedParameterJdbcTemplate          _jdbc;
    private XnatExpiredPasswordFilter           _filter;
    private MockHttpServletRequest              _request;
    private MockHttpServletResponse             _response;
    private FilterChain                         _chain;

    @Before
    public void setUp() {
        _preferences = mock(SiteConfigPreferences.class);
        when(_preferences.getPasswordExpirationType()).thenReturn("Disabled");
        when(_preferences.getSiteUrl()).thenReturn(SITE_URL);
        _jdbc = mock(NamedParameterJdbcTemplate.class);
        _filter = new XnatExpiredPasswordFilter(_preferences, _jdbc, mock(AliasTokenService.class), mock(DateValidation.class));
        // The paths that SecurityConfig gives the filter.
        _filter.setChangePasswordPath("/app/template/XDATScreen_UpdateUser.vm");
        _filter.setChangePasswordDestination("/app/action/ModifyPassword");
        _filter.setLogoutDestination("/app/action/LogoutUser");
        _filter.setLoginPath("/app/template/Login.vm");
        _filter.setLoginDestination("/app/action/XDATLoginUser");
        _filter.setInactiveAccountPath("/app/template/InactiveAccount.vm");
        _filter.setInactiveAccountDestination("/app/action/XnatInactiveAccount");
        _filter.setEmailVerificationPath("/app/template/VerifyEmail.vm");
        _filter.setEmailVerificationDestination("/data/services/sendEmailVerification");

        final ServletContext context = mock(ServletContext.class);
        when(context.getSessionCookieConfig()).thenReturn(mock(SessionCookieConfig.class));
        _initializer = mockStatic(XnatWebAppInitializer.class);
        _initializer.when(XnatWebAppInitializer::getServletContext).thenReturn(context);
        _xdat = mockStatic(XDAT.class);
        _xdat.when(XDAT::getSiteConfigPreferences).thenReturn(_preferences);
        _arcSpecManager = mockStatic(ArcSpecManager.class);
        _arcSpecManager.when(ArcSpecManager::isComplete).thenReturn(true);
        _roles = mockStatic(Roles.class);

        _request = request("GET", "/data", "/projects");
        // The password check has already passed for this session.
        _request.getSession().setAttribute("expired", false);
        _response = new MockHttpServletResponse();
        _chain = mock(FilterChain.class);
    }

    @After
    public void tearDown() {
        _roles.close();
        _arcSpecManager.close();
        _xdat.close();
        _initializer.close();
    }

    @Test
    public void aSessionWhoseAccountWasDisabledAfterLoginIsEnded() throws Exception {
        loggedInAs(user("alice", true, false));
        accountIs(0);
        final MockHttpSession session = (MockHttpSession) _request.getSession(false);

        _filter.doFilterInternal(_request, _response, _chain);

        assertThat(_response.getStatus()).isEqualTo(HttpServletResponse.SC_UNAUTHORIZED);
        assertThat(session.isInvalid()).isTrue();
        assertThat(_request.getSession(false)).isNull();
        verify(_chain, never()).doFilter(any(), any());
    }

    @Test
    public void aSessionWhoseAccountIsStillEnabledCarriesOn() throws Exception {
        loggedInAs(user("alice", true, false));
        accountIs(1);

        _filter.doFilterInternal(_request, _response, _chain);

        assertThat(_response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
        verify(_chain).doFilter(_request, _response);
    }

    @Test
    public void theAccountIsLookedUpOncePerIntervalNotOncePerRequest() throws Exception {
        loggedInAs(user("alice", true, false));
        accountIs(1);

        _filter.doFilterInternal(_request, _response, _chain);
        _filter.doFilterInternal(_request, _response, _chain);
        _filter.doFilterInternal(_request, _response, _chain);

        verify(_jdbc, times(1)).queryForList(anyString(), any(SqlParameterSource.class), eq(Integer.class));
        verify(_chain, times(3)).doFilter(_request, _response);
    }

    @Test
    public void aDisabledAnswerIsNotRememberedSoAnAccountEnabledAgainWorksAtOnce() {
        accountIs(0);
        assertThat(_filter.isDisabledNow("alice")).isTrue();
        accountIs(1);
        assertThat(_filter.isDisabledNow("alice")).isFalse();
    }

    @Test
    public void anAccountThatWasAlreadyDisabledAtLoginKeepsTheInactiveAccountFlow() throws Exception {
        // Accounts disabled for inactivity may log in, so that their owners can have them reactivated. The session
        // may make the requests of the reactivation flow, and goes to the inactive account page for anything else.
        // The account isn't looked up again: it was disabled when the session began.
        loggedInAs(user("alice", false, false));

        assertSentToInactiveAccountPage(_request);
        for (final MockHttpServletRequest request : reactivationFlow()) {
            assertPasses(request);
        }

        // The path is compared without the context path.
        final MockHttpServletRequest inContext = request("GET", "/app", "/template/InactiveAccount.vm");
        inContext.setContextPath("/xnat");
        inContext.setRequestURI("/xnat/app/template/InactiveAccount.vm");
        assertPasses(inContext);

        verifyNoInteractions(_jdbc);
    }

    @Test
    public void aSessionThatPassedThePasswordCheckIsStillHeldToTheFlowWhileItsAccountIsDisabled() throws Exception {
        loggedInAs(user("alice", false, false));

        final MockHttpServletRequest checked = request("GET", "/data", "/projects");
        checked.getSession().setAttribute("expired", false);
        assertSentToInactiveAccountPage(checked);

        // Nor does a session that is to change its password get the change password pages.
        final MockHttpServletRequest toChangePassword = request("GET", "/app", "/template/XDATScreen_UpdateUser.vm");
        toChangePassword.getSession().setAttribute("forcePasswordChange", true);
        assertSentToInactiveAccountPage(toChangePassword);
    }

    @Test
    public void theRefererDoesNotWidenWhatADisabledAccountMayRequest() throws Exception {
        loggedInAs(user("alice", false, false));

        for (final String page : Arrays.asList("/app/template/InactiveAccount.vm", "/app/action/XnatInactiveAccount", "/app/template/XDATScreen_UpdateUser.vm",
                                               "/app/action/ModifyPassword", "/app/action/LogoutUser")) {
            final MockHttpServletRequest request = request("GET", "/data", "/projects");
            request.addHeader("Referer", SITE_URL + page);
            assertSentToInactiveAccountPage(request);
        }
    }

    @Test
    public void aPathThatOnlyEndsWithAnAllowedPathIsSentToTheInactiveAccountPage() throws Exception {
        loggedInAs(user("alice", false, false));

        assertSentToInactiveAccountPage(request("GET", "/data", "/projects/app/template/InactiveAccount.vm"));
        assertSentToInactiveAccountPage(request("GET", "/data", "/projects/app/action/XnatInactiveAccount"));
        assertSentToInactiveAccountPage(request("GET", "/data", "/projects/app/template/VerifyEmail.vm"));
        assertSentToInactiveAccountPage(request("POST", "/data", "/projects/data/services/sendEmailVerification"));
        assertSentToInactiveAccountPage(request("GET", "/data", "/projects/app/template/Login.vm"));
        assertSentToInactiveAccountPage(request("GET", "/data", "/projects/app/action/LogoutUser"));
        assertSentToInactiveAccountPage(request("GET", "/xapi", "/projects/xapi/siteConfig/buildInfo"));
        assertSentToInactiveAccountPage(request("GET", "/data", "/projects/scripts/xnat/init.js"));
    }

    @Test
    public void theLoginActionIsNotPartOfTheReactivationFlow() throws Exception {
        // The login page posts to /login, which is handled before the filter. The login action, called without a
        // username and password, does nothing and Turbine then shows the home page.
        loggedInAs(user("alice", false, false));

        assertSentToInactiveAccountPage(request("GET", "/app", "/action/XDATLoginUser"));
    }

    @Test
    public void aTurbineRequestOfADisabledAccountMayNotNameItsScreenOrActionInItsParameters() throws Exception {
        // Turbine takes the template, screen and action from the parameters before the path, and reads the fields of
        // a multipart form itself.
        loggedInAs(user("alice", false, false));

        final MockHttpServletRequest template = request("GET", "/app", "/template/InactiveAccount.vm");
        template.setParameter("template", "Other.vm");
        assertSentToInactiveAccountPage(template);

        final MockHttpServletRequest action = request("POST", "/app", "/template/Login.vm");
        action.setParameter("action", "Other");
        assertSentToInactiveAccountPage(action);

        final MockHttpServletRequest screen = request("GET", "/app", "/template/VerifyEmail.vm");
        screen.setParameter(" Screen ", "Other");
        assertSentToInactiveAccountPage(screen);

        final MockHttpServletRequest multipart = request("POST", "/app", "/template/InactiveAccount.vm");
        multipart.setContentType("multipart/form-data; boundary=part");
        assertSentToInactiveAccountPage(multipart);
    }

    @Test
    public void aDisabledAccountMayOnlyReadTheFilesAndSettingsThePagesLoad() throws Exception {
        // These come from the inactive account page, which a browser names as the referrer.
        loggedInAs(user("alice", false, false));

        assertSentToInactiveAccountPage(fromInactiveAccountPage(request("GET", "/themes/sample/pages/content.jsp", null)));
        assertSentToInactiveAccountPage(fromInactiveAccountPage(request("GET", "/scripts/sample/page.JSPX", null)));
        assertSentToInactiveAccountPage(fromInactiveAccountPage(request("GET", "/page/admin/index.jsp", null)));
        assertSentToInactiveAccountPage(fromInactiveAccountPage(request("GET", "/scriptsother/sample.js", null)));
        assertSentToInactiveAccountPage(fromInactiveAccountPage(request("PUT", "/style/app.css", null)));
        assertSentToInactiveAccountPage(fromInactiveAccountPage(request("POST", "/xapi", "/siteConfig/siteLogoPath")));
        assertSentToInactiveAccountPage(fromInactiveAccountPage(request("GET", "/xapi", "/siteConfig")));
        assertPasses(fromInactiveAccountPage(request("HEAD", "/xapi", "/siteConfig/siteLogoPath")));
        assertPasses(fromInactiveAccountPage(request("GET", "/themes/sample/js/theme.js", null)));
    }

    @Test
    public void anEnabledAccountWhosePasswordIsCurrentCarriesOn() throws Exception {
        loggedInAs(user("alice", true, false));
        accountIs(1);
        passwordsExpire();
        passwordHasExpired(false);
        final MockHttpServletRequest request = request("GET", "/data", "/projects");

        assertPasses(request);
        assertThat(request.getSession().getAttribute("expired")).isEqualTo(false);
    }

    @Test
    public void anEnabledAccountWhosePasswordHasExpiredIsSentToChangeIt() throws Exception {
        loggedInAs(user("alice", true, false));
        accountIs(1);
        passwordsExpire();
        passwordHasExpired(true);
        final MockHttpServletRequest request = request("GET", "/data", "/projects");

        final MockHttpServletResponse response = filter(request);

        assertThat(response.getRedirectedUrl()).isEqualTo(CHANGE_PASSWORD_PAGE);
        verify(_chain, never()).doFilter(request, response);
    }

    @Test
    public void anEnabledAccountWhosePasswordHasExpiredMayChangeIt() throws Exception {
        loggedInAs(user("alice", true, false));
        accountIs(1);
        passwordsExpire();
        passwordHasExpired(true);

        assertPasses(request("GET", "/app", "/template/XDATScreen_UpdateUser.vm"));
        assertPasses(request("POST", "/app", "/action/ModifyPassword"));
        // The change password page's own requests name it as their referrer.
        final MockHttpServletRequest fromChangePasswordPage = request("GET", "/scripts/xnat/init.js", null);
        fromChangePasswordPage.addHeader("Referer", CHANGE_PASSWORD_PAGE);
        assertPasses(fromChangePasswordPage);
    }

    @Test
    public void theGuestIsNotLookedUp() throws Exception {
        loggedInAs(user("guest", true, true));

        _filter.doFilterInternal(_request, _response, _chain);

        verifyNoInteractions(_jdbc);
        verify(_chain).doFilter(_request, _response);
    }

    @Test
    public void anAccountThatIsNotInTheTableIsNotTreatedAsDisabled() {
        when(_jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(Integer.class))).thenReturn(Collections.<Integer>emptyList());
        assertThat(_filter.isDisabledNow("nobody")).isFalse();
        assertThat(XnatExpiredPasswordFilter.isDisabled(null)).isFalse();
        assertThat(XnatExpiredPasswordFilter.isDisabled(Collections.<Integer>singletonList(null))).isFalse();
    }

    @Test
    public void aFailedLookupDoesNotLogEverybodyOut() throws Exception {
        loggedInAs(user("alice", true, false));
        when(_jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(Integer.class))).thenThrow(new DataAccessResourceFailureException("The database is down"));

        _filter.doFilterInternal(_request, _response, _chain);

        assertThat(_response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
        verify(_chain).doFilter(_request, _response);
    }

    @Test
    public void aRequestWhoseUserCannotBeWorkedOutGoesOnAsBefore() throws Exception {
        // The lookup of the guest user fails while the site is starting up. The check on disabled accounts is extra,
        // so it must not turn that into an error of its own.
        _xdat.when(XDAT::getUserDetails).thenThrow(new IllegalStateException("The guest user is not there yet"));

        _filter.doFilterInternal(_request, _response, _chain);

        verifyNoInteractions(_jdbc);
        assertThat(_response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
        verify(_chain).doFilter(_request, _response);
    }

    /**
     * The requests of the reactivation flow: its pages, actions and service, and what its pages load.
     */
    private static List<MockHttpServletRequest> reactivationFlow() {
        final MockHttpServletRequest sendEmail = request("POST", "/data", "/services/sendEmailVerification");
        sendEmail.setParameter("email", "alice@example.org");
        final MockHttpServletRequest verifyEmail = request("GET", "/app", "/template/VerifyEmail.vm");
        verifyEmail.setParameter("a", "alias");
        verifyEmail.setParameter("s", "secret");
        return Arrays.asList(request("GET", "/app", "/template/InactiveAccount.vm"),
                             request("POST", "/app", "/action/XnatInactiveAccount"),
                             sendEmail,
                             verifyEmail,
                             request("GET", "/app", "/template/Login.vm"),
                             request("GET", "/app", "/action/LogoutUser"),
                             request("GET", "/scripts/xnat/init.js", null),
                             request("GET", "/style/app.css", null),
                             request("GET", "/images/logo.png", null),
                             request("GET", "/themes/sample/css/theme.css", null),
                             request("GET", "/page/admin/style.css", null),
                             request("GET", "/favicon.ico", null),
                             request("GET", "/xapi", "/siteConfig/buildInfo"),
                             request("GET", "/xapi", "/siteConfig/siteLogoPath"));
    }

    /**
     * Makes a request as the servlet container dispatches it, in the root context.
     */
    private static MockHttpServletRequest request(final String method, final String servletPath, final String pathInfo) {
        final MockHttpServletRequest request = new MockHttpServletRequest(method, pathInfo == null ? servletPath : servletPath + pathInfo);
        request.setServletPath(servletPath);
        request.setPathInfo(pathInfo);
        return request;
    }

    private static MockHttpServletRequest fromInactiveAccountPage(final MockHttpServletRequest request) {
        request.addHeader("Referer", INACTIVE_ACCOUNT_PAGE);
        return request;
    }

    private MockHttpServletResponse filter(final MockHttpServletRequest request) throws Exception {
        final MockHttpServletResponse response = new MockHttpServletResponse();
        _filter.doFilterInternal(request, response, _chain);
        return response;
    }

    private void assertPasses(final MockHttpServletRequest request) throws Exception {
        final MockHttpServletResponse response = filter(request);
        assertThat(response.getRedirectedUrl()).as("%s %s", request.getMethod(), request.getRequestURI()).isNull();
        verify(_chain).doFilter(request, response);
    }

    private void assertSentToInactiveAccountPage(final MockHttpServletRequest request) throws Exception {
        final MockHttpServletResponse response = filter(request);
        assertThat(response.getRedirectedUrl()).as("%s %s", request.getMethod(), request.getRequestURI()).isEqualTo(INACTIVE_ACCOUNT_PAGE);
        verify(_chain, never()).doFilter(request, response);
    }

    private void loggedInAs(final UserI user) {
        _xdat.when(XDAT::getUserDetails).thenReturn(user);
    }

    private void accountIs(final int enabled) {
        when(_jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(Integer.class))).thenReturn(Arrays.asList(enabled));
    }

    private void passwordsExpire() {
        when(_preferences.getPasswordExpirationType()).thenReturn("Interval");
        when(_preferences.getPasswordExpirationInterval()).thenReturn("365 days");
        _filter.refreshFromSiteConfig();
    }

    private void passwordHasExpired(final boolean expired) {
        when(_jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Boolean.class))).thenReturn(expired);
    }

    private static UserI user(final String username, final boolean enabledAtLogin, final boolean guest) {
        final UserI user = mock(UserI.class);
        when(user.getUsername()).thenReturn(username);
        when(user.isEnabled()).thenReturn(enabledAtLogin);
        when(user.isGuest()).thenReturn(guest);
        return user;
    }
}
