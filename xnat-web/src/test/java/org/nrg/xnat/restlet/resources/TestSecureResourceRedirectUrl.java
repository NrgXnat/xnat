/*
 * web: org.nrg.xnat.restlet.resources.TestSecureResourceRedirectUrl
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.resources;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The Location header of a 301 must be absolute and include the webapp context path. */
public class TestSecureResourceRedirectUrl {
    private static final String URI = "/data/prearchive/projects/PROJ/20261216_120000000/SESSION";

    @Test
    public void rootContext() {
        assertThat(SecureResource.buildRedirectUrl("https://xnat.example.org", "", URI)).isEqualTo("https://xnat.example.org" + URI);
        assertThat(SecureResource.buildRedirectUrl("https://xnat.example.org", null, URI)).isEqualTo("https://xnat.example.org" + URI);
    }

    @Test
    public void nonRootContext() {
        assertThat(SecureResource.buildRedirectUrl("http://localhost:8080", "/xnat", URI)).isEqualTo("http://localhost:8080/xnat" + URI);
    }

    @Test
    public void noDoubledOrMissingSlashes() {
        assertThat(SecureResource.buildRedirectUrl("https://xnat.example.org/", "/xnat/", URI)).isEqualTo("https://xnat.example.org/xnat" + URI);
        assertThat(SecureResource.buildRedirectUrl("https://xnat.example.org", "/xnat", URI.substring(1))).isEqualTo("https://xnat.example.org/xnat" + URI);
    }
}
