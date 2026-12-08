/*
 * core: org.nrg.xdat.ajax.RecordingHandler
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.ajax;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An ajax handler for the servlet tests that counts its calls. It sits in one of the packages the servlet calls.
 */
public class RecordingHandler {
    public static final AtomicInteger CALLS = new AtomicInteger();

    public void execute(final HttpServletRequest request, final HttpServletResponse response) {
        CALLS.incrementAndGet();
    }
}
