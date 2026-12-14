/*
 * web: org.nrg.xapi.pages.PageControllerTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xapi.pages;

import org.junit.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests that {@link PageController} only ever returns the name of a page. It returns the rest of the request path as
 * a Spring view name, so the name may hold only what a page name under <b>/page/</b> holds: no colon, no <b>..</b>,
 * no backslash, no percent sign and no control character. Anything that is not a plain page name gets a 404.
 */
public class PageControllerTest {
    private final PageController controller = new PageController();

    @Test
    public void aPageNameIsReturnedAsTheView() {
        // The names the page framework asks for: scripts/xnat/app/customPage.js loads <page>/content.jsp and .html.
        for (final String page : new String[]{"blank/content.jsp", "admin/info/content.jsp", "my-custom_page/content.html", "project.settings/content.jsp", "a b/content.jsp"}) {
            assertThat(controller.getDisplayView(request(page))).isEqualTo(page);
        }
    }

    @Test
    public void aForwardIsRefused() {
        for (final String path : new String[]{"forward:/x", "forward:/z", "FORWARD:/x", "forward:/y"}) {
            assertNotFound(path);
        }
    }

    @Test
    public void aRedirectIsRefused() {
        for (final String path : new String[]{"redirect:https:/other.example/x", "redirect:/app/template/Login.vm", "Redirect://other.example"}) {
            assertNotFound(path);
        }
    }

    @Test
    public void aNameThatLeavesThePageFolderIsRefused() {
        for (final String path : new String[]{"../x", "admin/../../x", "..", "a/..", "..\\x", "admin\\info"}) {
            assertNotFound(path);
        }
    }

    @Test
    public void aNameThatIsStillEncodedIsRefused() {
        // A path reaches the controller already decoded, so a percent sign has no place in a page name.
        for (final String path : new String[]{"forward%3a/x", "%2e%2e/x", "admin%2finfo"}) {
            assertNotFound(path);
        }
    }

    @Test
    public void aNameThatWouldCarryAQueryStringOrFragmentIsRefused() {
        // %3F, %23 and %3B arrive decoded, and would add a query string, a fragment or path parameters to the page.
        for (final String path : new String[]{"blank/content.jsp?x=y", "blank?x", "blank#x", "blank;x=y"}) {
            assertNotFound(path);
        }
    }

    @Test
    public void anEmptyOrOddNameIsRefused() {
        for (final String path : new String[]{"", "   ", "admin\r\nx", "page\u0000.jsp"}) {
            assertNotFound(path);
        }
    }

    @Test
    public void aDoubledSlashCannotMakeTheNameAbsolute() {
        // Spring drops the empty path segment, so the name stays relative and resolves under /page/ like any other.
        assertThat(controller.getDisplayView(request("/outside/file.txt"))).isEqualTo("outside/file.txt");
    }

    @Test
    public void theNameCheckAgreesWithTheController() {
        assertThat(AbstractXapiPageController.isPageName("admin/info/content.jsp")).isTrue();
        assertThat(AbstractXapiPageController.isPageName("forward:/x")).isFalse();
        assertThat(AbstractXapiPageController.isPageName(null)).isFalse();
    }

    private void assertNotFound(final String path) {
        assertThatThrownBy(() -> controller.getDisplayView(request(path)))
                .as("path [%s]", path)
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    private static MockHttpServletRequest request(final String page) {
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/pages/view/" + page);
        request.setAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE, "/view/" + page);
        request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/view/**");
        return request;
    }
}
