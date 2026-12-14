/*
 * core: org.nrg.xdat.security.helpers.CrossSiteRequestsTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.security.helpers;

import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks how a request from another site's page is told apart from one from XNAT's own pages or from a program.
 */
public class CrossSiteRequestsTest {
    private static final String SITE_URL = "https://xnat.example.edu";
    private static final String CHROME   = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    @Test
    public void theBrowsersOwnWordDecides() {
        assertThat(fromAnotherSite(request("Sec-Fetch-Site", "same-origin"))).isFalse();
        assertThat(fromAnotherSite(request("Sec-Fetch-Site", "none"))).isFalse();
        assertThat(fromAnotherSite(request("Sec-Fetch-Site", "cross-site"))).isTrue();
        // Another host under the same domain is another site.
        assertThat(fromAnotherSite(request("Sec-Fetch-Site", "same-site"))).isTrue();
        // What the page put in the other headers doesn't count once the browser has said where it came from.
        final MockHttpServletRequest crossSite = request("Sec-Fetch-Site", "cross-site");
        crossSite.addHeader("Referer", SITE_URL + "/app/template/Index.vm");
        assertThat(fromAnotherSite(crossSite)).isTrue();
    }

    @Test
    public void withoutItTheOriginOrTheReferrerHasToNameXnat() {
        assertThat(fromAnotherSite(request("Origin", "https://xnat.example.edu"))).isFalse();
        assertThat(fromAnotherSite(request("Origin", "https://other.example"))).isTrue();
        assertThat(fromAnotherSite(request("Origin", "null"))).isTrue();
        assertThat(fromAnotherSite(request("Referer", "https://xnat.example.edu/app/action/DisplayItemAction"))).isFalse();
        assertThat(fromAnotherSite(request("Referer", "https://other.example/page.html"))).isTrue();
        assertThat(fromAnotherSite(request("Referer", "https://xnat.example.edu.other.example/page.html"))).isTrue();
    }

    @Test
    public void behindAProxyTheSiteUrlNamesXnat() {
        // The proxy sends the request on with its own host name; the page was XNAT's public one.
        final MockHttpServletRequest proxied = request("Origin", "https://xnat.example.edu");
        proxied.setServerName("xnat-web");
        assertThat(fromAnotherSite(proxied)).isFalse();
        // Scheme and port can change at the proxy too.
        assertThat(fromAnotherSite(request("Referer", "http://xnat.example.edu:8080/app/template/Index.vm"))).isFalse();
    }

    @Test
    public void aBrowserThatSaysNothingCountsAsAnotherSiteAndAProgramDoesNot() {
        // A page can tell the browser to leave the referrer out, so silence from a browser isn't trusted.
        final MockHttpServletRequest browser = new MockHttpServletRequest("GET", "/app/action/DeleteAction");
        browser.setServerName("xnat.example.edu");
        browser.addHeader("User-Agent", CHROME);
        assertThat(fromAnotherSite(browser)).isTrue();

        for (final String program : new String[]{"curl/8.7.1", "python-requests/2.32.3", "XNATDesktopClient/1.3.4", "Java/21.0.5", ""}) {
            final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/app/action/DeleteAction");
            request.setServerName("xnat.example.edu");
            request.addHeader("User-Agent", program);
            assertThat(fromAnotherSite(request)).as(program).isFalse();
        }
    }

    private static boolean fromAnotherSite(final MockHttpServletRequest request) {
        return CrossSiteRequests.isFromAnotherSite(request, SITE_URL);
    }

    private static MockHttpServletRequest request(final String header, final String value) {
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/app/action/DeleteAction");
        request.setServerName("xnat.example.edu");
        request.addHeader("User-Agent", CHROME);
        request.addHeader(header, value);
        return request;
    }
}
