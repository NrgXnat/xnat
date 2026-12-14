package org.nrg.xapi.pages;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.server.ResponseStatusException;

import javax.servlet.http.HttpServletRequest;

@Controller
@RequestMapping("/view")
@Slf4j
public class PageController extends AbstractXapiPageController {
    @RequestMapping("/**")
    public String getDisplayView(final HttpServletRequest request) {
        log.info("Got a request for {}", request.getContextPath());
        final String page = getWildCardPath(request);
        if (!isPageName(page)) {
            // The path is not logged: it is whatever the caller sent.
            log.warn("Refused a request for a view whose name can't be a page, from {}", request.getRemoteAddr());
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return page;
    }
}
