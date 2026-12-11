/*
 * core: org.nrg.xdat.security.helpers.CrossSiteRequests
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.security.helpers;

import eu.bitwalker.useragentutils.Browser;
import eu.bitwalker.useragentutils.BrowserType;
import org.apache.commons.lang3.StringUtils;
import org.nrg.xdat.XDAT;

import javax.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * Tells a request that a browser sent from another site's page apart from one sent from XNAT's own pages or by a
 * program.
 *
 * <p>The check works the same for every request method, and it asks the browser where the request came from, so
 * programs and scripts that call XNAT directly go on working as they do today:</p>
 *
 * <ul>
 *     <li>{@code Sec-Fetch-Site}, which current browsers send and which a page can neither set nor change.
 *     {@code same-origin} is one of XNAT's own pages; {@code none} is a request the user started, such as an address
 *     typed in, a bookmark, or a link opened from another program. Anything else, {@code same-site} included, is
 *     another site.</li>
 *     <li>Without it, {@code Origin} and then {@code Referer}: the request is XNAT's own if the host named there is
 *     XNAT's.</li>
 *     <li>With none of the three, a browser counts as another site, because a page can tell the browser to leave the
 *     referrer out. A program that is not a browser sends none of them, and no other site can make it send anything,
 *     so it goes on as before.</li>
 * </ul>
 *
 * <p>Only the host is compared, not the scheme or the port, because a proxy in front of XNAT can change those. XNAT's
 * host is the one the request was sent to, or the one in the site URL.</p>
 */
public final class CrossSiteRequests {
    private CrossSiteRequests() {
    }

    /**
     * Tells whether a browser sent this request from a page on another site.
     *
     * @param request The request.
     *
     * @return <b>true</b> if the request came from another site's page, <b>false</b> if it came from XNAT's own pages,
     *         was started by the user, or was sent by a program.
     */
    public static boolean isFromAnotherSite(final HttpServletRequest request) {
        return isFromAnotherSite(request, siteUrl());
    }

    static boolean isFromAnotherSite(final HttpServletRequest request, final String siteUrl) {
        final String fetchSite = request.getHeader("Sec-Fetch-Site");
        if (StringUtils.isNotBlank(fetchSite)) {
            return !StringUtils.equalsAnyIgnoreCase(fetchSite.trim(), "same-origin", "none");
        }
        final String origin = request.getHeader("Origin");
        if (StringUtils.isNotBlank(origin)) {
            return !isThisSite(origin, request, siteUrl);
        }
        final String referer = request.getHeader("Referer");
        if (StringUtils.isNotBlank(referer)) {
            return !isThisSite(referer, request, siteUrl);
        }
        return isBrowser(request.getHeader("User-Agent"));
    }

    /**
     * Tells whether a user agent is a web browser, by the same rule as the CSRF token check uses: no user agent, the
     * XNAT desktop client and Java clients are programs.
     *
     * @param userAgent The User-Agent header. May be null.
     *
     * @return <b>true</b> for a desktop or mobile web browser.
     */
    static boolean isBrowser(final String userAgent) {
        if (StringUtils.isBlank(userAgent) || StringUtils.contains(userAgent, "XNATDesktopClient") || userAgent.toUpperCase(Locale.ROOT).contains("JAVA")) {
            return false;
        }
        final BrowserType type = Browser.parseUserAgentString(userAgent).getBrowserType();
        return type == BrowserType.WEB_BROWSER || type == BrowserType.MOBILE_BROWSER;
    }

    private static boolean isThisSite(final String url, final HttpServletRequest request, final String siteUrl) {
        final String host = hostOf(url);
        return host != null && (host.equalsIgnoreCase(StringUtils.defaultString(request.getServerName())) || host.equalsIgnoreCase(StringUtils.defaultString(hostOf(siteUrl))));
    }

    private static String hostOf(final String url) {
        // An opaque origin is sent as "null": a sandboxed frame, a data: URL, a page that was redirected across sites.
        if (StringUtils.isBlank(url) || StringUtils.equals("null", url.trim())) {
            return null;
        }
        try {
            return StringUtils.trimToNull(new URI(url.trim()).getHost());
        } catch (URISyntaxException | IllegalArgumentException e) {
            return null;
        }
    }

    private static String siteUrl() {
        try {
            return XDAT.getSiteConfigPreferences().getSiteUrl();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
