package org.nrg.xapi.pages;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.servlet.HandlerMapping;

import javax.servlet.http.HttpServletRequest;

@Slf4j
public abstract class AbstractXapiPageController {
    protected String getWildCardPath(final HttpServletRequest request) {
        final String path             = (String) request.getAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE);
        final String bestMatchPattern = (String) request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);

        log.info("Trying to get a match for the wild-card path '{}' with the pattern '{}'", path, bestMatchPattern);
        return _pathMatcher.extractPathWithinPattern(bestMatchPattern, path);
    }

    /**
     * Tests whether a path taken from a request can be used as the name of a page under <b>/page/</b>.
     *
     * <p>The name is returned to Spring as a view name, so it may hold only what a page name under <b>/page/</b>
     * holds: no colon, no <b>..</b>, no backslash, no percent sign and no control character. The path has already
     * been decoded, so a question mark, number sign or semicolon in it would start a query string, a fragment or path
     * parameters on the page it names, and those are refused too.</p>
     *
     * @param name The path that follows <b>/view/</b> in the request.
     *
     * @return <b>true</b> if the name can only be a page, <b>false</b> otherwise.
     */
    static boolean isPageName(final String name) {
        if (StringUtils.isBlank(name) || name.startsWith("/") || name.contains("..")) {
            return false;
        }
        for (int index = 0; index < name.length(); index++) {
            final char character = name.charAt(index);
            if (NOT_IN_A_PAGE_NAME.indexOf(character) >= 0 || Character.isISOControl(character)) {
                return false;
            }
        }
        return true;
    }

    private static final String NOT_IN_A_PAGE_NAME = ":\\%?#;";

    final AntPathMatcher _pathMatcher = new AntPathMatcher();
}
