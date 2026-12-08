/*
 * core: org.nrg.xdat.servlet.XDATAjaxServlet
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.servlet;

import lombok.extern.slf4j.Slf4j;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.security.helpers.CrossSiteRequests;
import org.nrg.xdat.turbine.utils.AccessLogger;
import org.nrg.xft.security.UserI;
import org.springframework.http.HttpStatus;

import javax.servlet.ServletConfig;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.regex.Pattern;

/**
 * @author timo
 */
@Slf4j
public final class XDATAjaxServlet extends HttpServlet {

    /**
     * {@inheritDoc}
     */
    @Override
    public void init(final ServletConfig servletConfig) throws ServletException {
        super.init(servletConfig);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void doGet(final HttpServletRequest request, final HttpServletResponse response) {
        doOp(request, response);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void doPost(final HttpServletRequest request, final HttpServletResponse response) {
        doOp(request, response);
    }

    @Override
    protected void doDelete(final HttpServletRequest request, final HttpServletResponse response) {
        doOp(request, response);
    }

    @Override
    protected void doPut(final HttpServletRequest request, final HttpServletResponse response) {
        doOp(request, response);
    }

    private void doOp(final HttpServletRequest request, final HttpServletResponse response) {
        final String   className = request.getParameter("remote-class");
        // A call that a browser sent from another site's page is refused; XNAT's own pages and programs call the
        // handlers as before.
        if (CrossSiteRequests.isFromAnotherSite(request)) {
            log.warn("Refused a call to {} that a browser sent from another site's page", className);
            AccessLogger.LogAjaxServiceAccess(getUsername(), request, FORBIDDEN);
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        // Only a class in the packages that hold XNAT's ajax handlers is loaded.
        if (className == null || !HANDLER_CLASS.matcher(className).matches()) {
            log.warn("Refused a call to {}, which is not in one of the packages that hold XNAT's ajax handlers", className);
            refuseAsBadRequest(request, response);
            return;
        }
        final Class<?> clazz;
        final Object   object;
        try {
            clazz = Class.forName(className);
            object = clazz.newInstance();
        } catch (ClassNotFoundException e) {
            log.error("Couldn't find the {} class", className, e);
            refuseAsBadRequest(request, response);
            return;
        } catch (InstantiationException e) {
            log.error("Couldn't create an instance of the {} class (maybe no default constructor?)", className, e);
            refuseAsBadRequest(request, response);
            return;
        } catch (IllegalAccessException e) {
            log.error("Can't access the default constructor for the {} class", className, e);
            refuseAsBadRequest(request, response);
            return;
        }

        final String methodName = request.getParameter("remote-method");
        try {
            callClassMethod(clazz, object, methodName, request, response, getServletConfig());
        } catch (NoSuchMethodException e) {
            try {
                callClassMethod(clazz, object, methodName, request, response);
            } catch (NoSuchMethodException e2) {
                log.error("Couldn't find the {}.{}(HttpServletRequest, HttpServletResponse, ServletConfig) method", className, methodName, e);
                AccessLogger.LogAjaxServiceAccess(getUsername(), request, BAD_REQUEST);
            }
        }
    }

    private void callClassMethod(final Class<?> clazz, final Object instance, final String methodName, final Object... objects) throws NoSuchMethodException {
        final HttpServletRequest request = (HttpServletRequest) objects[0];
        final Method             method  = clazz.getMethod(methodName, objects.length == 3 ? CLASSES_WITH_CONFIG : CLASSES_WITHOUT_CONFIG);
        try {
            method.invoke(instance, objects);
            AccessLogger.LogAjaxServiceAccess(getUsername(), request);
            return;
        } catch (IllegalArgumentException e) {
            log.error("Illegal arguments specified for the {}.{}({}) method", clazz.getName(), methodName, objects.length == 3 ? CLASS_NAMES_WITH_CONFIG : CLASS_NAMES_WITHOUT_CONFIG, e);
        } catch (InvocationTargetException e) {
            log.error("An error occurred trying to call the {}.{}({}) method", clazz.getName(), methodName, objects.length == 3 ? CLASS_NAMES_WITH_CONFIG : CLASS_NAMES_WITHOUT_CONFIG, e);
        } catch (IllegalAccessException e) {
            log.error("Can't access the {}.{}({}) method", clazz.getName(), methodName, objects.length == 3 ? CLASS_NAMES_WITH_CONFIG : CLASS_NAMES_WITHOUT_CONFIG, e);
        } catch (SecurityException e) {
            log.error("A security exception occurred calling the {}.{}({}) method", clazz.getName(), methodName, objects.length == 3 ? CLASS_NAMES_WITH_CONFIG : CLASS_NAMES_WITHOUT_CONFIG, e);
        }
        AccessLogger.LogAjaxServiceAccess(getUsername(), request, BAD_REQUEST);
    }

    private void refuseAsBadRequest(final HttpServletRequest request, final HttpServletResponse response) {
        AccessLogger.LogAjaxServiceAccess(getUsername(), request, BAD_REQUEST);
        response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
    }

    private String getUsername() {
        final UserI user = XDAT.getUserDetails();
        return user != null ? user.getUsername() : "unknown";
    }

    /**
     * A class directly in org.nrg.xdat.ajax or org.nrg.xnat.ajax, the packages that hold XNAT's ajax handlers.
     */
    private static final Pattern    HANDLER_CLASS              = Pattern.compile("org\\.nrg\\.(xdat|xnat)\\.ajax\\.[A-Za-z0-9_]+");
    private static final Class<?>[] CLASSES_WITH_CONFIG        = new Class[]{HttpServletRequest.class, HttpServletResponse.class, ServletConfig.class};
    private static final Class<?>[] CLASSES_WITHOUT_CONFIG     = new Class[]{HttpServletRequest.class, HttpServletResponse.class};
    private static final String     CLASS_NAMES_WITH_CONFIG    = "HttpServletRequest, HttpServletResponse, ServletConfig";
    private static final String     CLASS_NAMES_WITHOUT_CONFIG = "HttpServletRequest, HttpServletResponse";
    private static final String     BAD_REQUEST                = HttpStatus.BAD_REQUEST.toString();
    private static final String     FORBIDDEN                  = HttpStatus.FORBIDDEN.toString();
}
