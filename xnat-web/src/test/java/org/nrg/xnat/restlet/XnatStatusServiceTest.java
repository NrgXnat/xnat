/*
 * web: org.nrg.xnat.restlet.XnatStatusServiceTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet;

import org.junit.Test;
import org.restlet.Context;
import org.restlet.data.MediaType;
import org.restlet.data.Request;
import org.restlet.data.Response;
import org.restlet.data.Status;
import org.restlet.resource.Representation;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The page a REST resource answers with when it sets an error status and no body writes the status's description as
 * text, so a description that quotes the request can't add markup to the page.
 */
public class XnatStatusServiceTest {
    @Test
    public void theDescriptionIsWrittenAsText() throws Exception {
        final String page = page(new Status(Status.CLIENT_ERROR_UNPROCESSABLE_ENTITY, "The comparison \"<i>near</i>\" & others are not ones a search can use."));

        assertThat(page).contains("<h3>The comparison \"&lt;i&gt;near&lt;/i&gt;\" &amp; others are not ones a search can use.</h3>")
                        .doesNotContain("<i>");
    }

    @Test
    public void thePageIsTheOneRestletWrites() throws Exception {
        final Representation representation = representation(new Status(Status.CLIENT_ERROR_NOT_FOUND, "Unable to find the specified subject."));

        assertThat(representation.getMediaType()).isEqualTo(MediaType.TEXT_HTML);
        assertThat(representation.getText()).isEqualTo("<html>\n<head>\n   <title>Status page</title>\n</head>\n<body>\n"
                                                       + "<h3>Unable to find the specified subject.</h3>"
                                                       + "<p>You can get technical details <a href=\"" + Status.CLIENT_ERROR_NOT_FOUND.getUri() + "\">here</a>.<br>\n"
                                                       + "Please continue your visit at our <a href=\"/\">home page</a>.\n"
                                                       + "</p>\n</body>\n</html>\n");
    }

    @Test
    public void aStatusWithoutADescriptionSaysSo() throws Exception {
        assertThat(page(new Status(599))).contains("<h3>No description available for this result status</h3>");
    }

    @Test
    public void xnatsRestApplicationUsesIt() {
        assertThat(new XNATApplication(new Context()).getStatusService()).isInstanceOf(XnatStatusService.class);
    }

    private static String page(final Status status) throws IOException {
        return representation(status).getText();
    }

    private static Representation representation(final Status status) {
        return new XnatStatusService().getRepresentation(status, new Request(), new Response(new Request()));
    }
}
