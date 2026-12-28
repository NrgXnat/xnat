/*
 * web: org.nrg.xnat.security.XnatAuthenticationEntryPointTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.security;

import org.junit.Before;
import org.junit.Test;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xnat.utils.InteractiveAgentDetector;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.InsufficientAuthenticationException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The redirect to the login page must not be stored by the browser: WebKit otherwise reuses it when a logged-in user
 * goes back to a page first requested while logged out.
 */
public class XnatAuthenticationEntryPointTest {
    private InteractiveAgentDetector     detector;
    private XnatAuthenticationEntryPoint entryPoint;

    @Before
    public void setUp() {
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.getSiteId()).thenReturn("XNAT");
        detector = mock(InteractiveAgentDetector.class);
        entryPoint = new XnatAuthenticationEntryPoint("/app/template/Login.vm", preferences, detector);
    }

    @Test
    public void redirectToLoginIsNotStored() throws Exception {
        final MockHttpServletResponse response = commence("/");

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl()).endsWith("/app/template/Login.vm");
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(response.getHeader("Pragma")).isEqualTo("no-cache");
        assertThat(response.getHeader("Expires")).isEqualTo("0");
    }

    @Test
    public void unauthorizedDataRequestIsUnchanged() throws Exception {
        when(detector.isDataPath(any())).thenReturn(true);

        final MockHttpServletResponse response = commence("/data/projects");

        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getHeader("WWW-Authenticate")).isNotBlank();
        assertThat(response.getHeader("Cache-Control")).isNull();
    }

    @Test
    public void redirectOfABrowserFromADataPathIsNotStored() throws Exception {
        when(detector.isDataPath(any())).thenReturn(true);
        when(detector.isInteractiveAgent(any())).thenReturn(true);

        final MockHttpServletResponse response = commence("/data/projects");

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
    }

    @Test
    public void redirectOfAnExpiredSessionIsNotStored() throws Exception {
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.getSiteId()).thenReturn("XNAT");
        final MockHttpServletResponse response = new MockHttpServletResponse();

        new XnatRedirectStrategy(preferences, detector).sendRedirect(new MockHttpServletRequest("GET", "/"), response, "/app/template/Login.vm");

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
    }

    private MockHttpServletResponse commence(final String uri) throws Exception {
        final MockHttpServletResponse response = new MockHttpServletResponse();
        entryPoint.commence(new MockHttpServletRequest("GET", uri), response, new InsufficientAuthenticationException("Not logged in"));
        return response;
    }
}
