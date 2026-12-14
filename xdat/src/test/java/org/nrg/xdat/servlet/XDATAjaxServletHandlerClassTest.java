/*
 * core: org.nrg.xdat.servlet.XDATAjaxServletHandlerClassTest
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
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

/**
 * Checks that the ajax servlet only loads a class from the packages that hold XNAT's ajax handlers, and answers 400
 * for any other class, or for none, without loading it.
 */
public class XDATAjaxServletHandlerClassTest {
    private static final AtomicBoolean OUTSIDE_LOADED = new AtomicBoolean();

    @Before
    public void setUp() {
        RecordingHandler.CALLS.set(0);
    }

    @Test
    public void aHandlerInXnatsPackagesIsCalled() {
        assertThat(call(RecordingHandler.class.getName(), false).getStatus()).isEqualTo(200);
        assertThat(RecordingHandler.CALLS.get()).isEqualTo(1);
    }

    @Test
    public void aClassOutsideThosePackagesIsRefusedWithoutBeingLoaded() {
        for (final String className : new String[]{"java.lang.Object", "java.util.ArrayList", Outside.class.getName()}) {
            assertThat(call(className, true).getStatus()).as(className).isEqualTo(400);
        }
        // Naming Outside above doesn't initialize it; loading it by name would have.
        assertThat(OUTSIDE_LOADED).isFalse();
        assertThat(RecordingHandler.CALLS.get()).isZero();
    }

    @Test
    public void aHandlerThatDoesNotExistIsRefused() {
        assertThat(call("org.nrg.xdat.ajax.NoSuchHandler", true).getStatus()).isEqualTo(400);
    }

    @Test
    public void aCallThatNamesNoClassIsRefused() {
        for (final String className : new String[]{null, "", "   "}) {
            assertThat(call(className, true).getStatus()).as("[%s]", className).isEqualTo(400);
        }
    }

    /**
     * Calls the servlet and checks whether it recorded the call as a bad request.
     */
    private static MockHttpServletResponse call(final String className, final boolean badRequest) {
        final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/servlet/AjaxServlet");
        request.addHeader("User-Agent", "curl/8.7.1");
        if (className != null) {
            request.addParameter("remote-class", className);
        }
        request.addParameter("remote-method", "execute");
        final MockHttpServletResponse response = new MockHttpServletResponse();
        try (final MockedStatic<XDAT> ignoredXdat = mockStatic(XDAT.class);
             final MockedStatic<AccessLogger> logger = mockStatic(AccessLogger.class)) {
            new XDATAjaxServlet().doPost(request, response);
            logger.verify(() -> AccessLogger.LogAjaxServiceAccess(anyString(), eq(request), eq(HttpStatus.BAD_REQUEST.toString())), badRequest ? times(1) : never());
        }
        return response;
    }

    /**
     * A class with a handler method, outside the packages the servlet calls.
     */
    public static class Outside {
        static {
            OUTSIDE_LOADED.set(true);
        }

        public void execute(final HttpServletRequest request, final HttpServletResponse response) {
            RecordingHandler.CALLS.incrementAndGet();
        }
    }
}
