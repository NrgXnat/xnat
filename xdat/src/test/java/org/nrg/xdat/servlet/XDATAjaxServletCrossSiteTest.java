/*
 * core: org.nrg.xdat.servlet.XDATAjaxServletCrossSiteTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.servlet;

import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.ajax.RecordingHandler;
import org.nrg.xdat.turbine.utils.AccessLogger;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mockStatic;

/**
 * Checks that the ajax servlet won't call a handler for a request a browser sent from another site's page. Calls from
 * XNAT's own pages and from programs go on as before, GET included.
 */
public class XDATAjaxServletCrossSiteTest {
    private static final String CHROME = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    @Before
    public void setUp() {
        RecordingHandler.CALLS.set(0);
    }

    @Test
    public void aCallFromAnotherSitesPageIsRefusedBeforeTheHandlerRuns() {
        final MockHttpServletRequest request = request();
        request.addHeader("Sec-Fetch-Site", "cross-site");

        final MockHttpServletResponse response = call(request);

        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(RecordingHandler.CALLS.get()).isZero();
    }

    @Test
    public void aCallFromXnatsOwnPagesOrAProgramRunsTheHandler() {
        final MockHttpServletRequest ownPage = request();
        ownPage.addHeader("Sec-Fetch-Site", "same-origin");
        call(ownPage);
        assertThat(RecordingHandler.CALLS.get()).isEqualTo(1);

        final MockHttpServletRequest program = new MockHttpServletRequest("GET", "/servlet/AjaxServlet");
        program.addHeader("User-Agent", "curl/8.7.1");
        program.addParameter("remote-class", RecordingHandler.class.getName());
        program.addParameter("remote-method", "execute");
        call(program);
        assertThat(RecordingHandler.CALLS.get()).isEqualTo(2);
    }

    private static MockHttpServletResponse call(final MockHttpServletRequest request) {
        final MockHttpServletResponse response = new MockHttpServletResponse();
        try (final MockedStatic<XDAT> ignoredXdat = mockStatic(XDAT.class);
             final MockedStatic<AccessLogger> ignoredLogger = mockStatic(AccessLogger.class)) {
            new XDATAjaxServlet().doGet(request, response);
        }
        return response;
    }

    private static MockHttpServletRequest request() {
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/servlet/AjaxServlet");
        request.setServerName("xnat.example.edu");
        request.addHeader("User-Agent", CHROME);
        request.addParameter("remote-class", RecordingHandler.class.getName());
        request.addParameter("remote-method", "execute");
        return request;
    }
}
