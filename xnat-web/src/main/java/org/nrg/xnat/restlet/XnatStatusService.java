/*
 * web: org.nrg.xnat.restlet.XnatStatusService
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet;

import org.apache.commons.lang3.StringUtils;
import org.restlet.data.MediaType;
import org.restlet.data.Reference;
import org.restlet.data.Request;
import org.restlet.data.Response;
import org.restlet.data.Status;
import org.restlet.resource.Representation;
import org.restlet.resource.StringRepresentation;
import org.restlet.service.StatusService;

/**
 * Writes the page that XNAT's REST resources answer with when they set an error status and no body of their own. It
 * is the page Restlet writes, except that the status's description is written as text: Restlet writes it as markup,
 * and a description often quotes what the request sent, such as a search's value or a column's name.
 */
public class XnatStatusService extends StatusService {
    @Override
    public Representation getRepresentation(final Status status, final Request request, final Response response) {
        final StringBuilder page = new StringBuilder("<html>\n<head>\n   <title>Status page</title>\n</head>\n<body>\n<h3>");
        page.append(text(StringUtils.defaultIfBlank(status.getDescription(), NO_DESCRIPTION))).append("</h3>");
        page.append("<p>You can get technical details <a href=\"").append(attribute(status.getUri())).append("\">here</a>.<br>\n");
        if (StringUtils.isNotBlank(getContactEmail())) {
            page.append("For further assistance, you can contact the <a href=\"mailto:").append(attribute(getContactEmail())).append("\">administrator</a>.<br>\n");
        }
        final Reference home = getHomeRef();
        if (home != null) {
            page.append("Please continue your visit at our <a href=\"").append(attribute(home.toString())).append("\">home page</a>.\n");
        }
        page.append("</p>\n</body>\n</html>\n");
        return new StringRepresentation(page, MediaType.TEXT_HTML);
    }

    /**
     * Escapes a value for an element's text. Quotes are left as they are, so the message reads the same to a script
     * that takes it from the page.
     */
    static String text(final String value) {
        return StringUtils.replaceEach(value, new String[]{"&", "<", ">"}, new String[]{"&amp;", "&lt;", "&gt;"});
    }

    static String attribute(final String value) {
        return StringUtils.replaceEach(StringUtils.defaultString(value), new String[]{"&", "<", ">", "\""}, new String[]{"&amp;", "&lt;", "&gt;", "&quot;"});
    }

    private static final String NO_DESCRIPTION = "No description available for this result status";
}
