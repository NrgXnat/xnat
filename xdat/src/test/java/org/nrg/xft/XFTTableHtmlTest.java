/*
 * core: org.nrg.xft.XFTTableHtmlTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft;

import org.junit.Test;

import java.io.StringWriter;
import java.util.Collections;
import java.util.Hashtable;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how a table is written as HTML for a REST listing asked for with <b>format=html</b>. The cells hold data such
 * as a scan type or a file name, and the data is written as text.
 */
public class XFTTableHtmlTest {
    private static final String HOSTILE = "<tag>x</tag>";

    @Test
    public void aCellIsWrittenAsText() throws Exception {
        final String html = html(true, new String[]{"ID", "type"}, new Object[]{"7", HOSTILE}, new Hashtable<String, Map<String, String>>());

        assertThat(html).doesNotContain("<tag>").contains("<td>&lt;tag&gt;x&lt;/tag&gt;</td>").contains("<td>7</td>");
    }

    @Test
    public void aColumnNameIsWrittenAsText() throws Exception {
        final String html = html(true, new String[]{"ID", HOSTILE}, new Object[]{"7", "T1"}, new Hashtable<String, Map<String, String>>());

        assertThat(html).doesNotContain("<tag>").contains("<th>&lt;tag&gt;x&lt;/tag&gt;</th>");
    }

    @Test
    public void aLinkedCellCannotLeaveItsLink() throws Exception {
        final Map<String, Map<String, String>> properties = new Hashtable<>();
        properties.put("URI", Collections.singletonMap("serverRoot", "/xnat"));

        final String html = html(true, new String[]{"URI"}, new Object[]{"/data/x' title='x"}, properties);

        assertThat(html).contains("<a href='/xnat/data/x&#39; title=&#39;x'>").doesNotContain("x' title");
    }

    @Test
    public void ordinaryValuesLookAsTheyDid() throws Exception {
        final String html = html(true, new String[]{"ID", "type"}, new Object[]{"7", "T1 MPRAGE (sag) 1.0mm"}, new Hashtable<String, Map<String, String>>());

        assertThat(html).contains("<th>ID</th><th>type</th>").contains("<td>7</td><td>T1 MPRAGE (sag) 1.0mm</td>");
    }

    @Test
    public void aValueSavedFromAFormStillShowsAsItWasTyped() throws Exception {
        assertThat(html(true, new String[]{"note"}, new Object[]{"T1 &amp; T2"}, null)).contains("<td>T1 &amp; T2</td>");
        assertThat(html(true, new String[]{"note"}, new Object[]{"T1 & T2"}, null)).contains("<td>T1 &amp; T2</td>");
    }

    @Test
    public void cellsThatBringTheirOwnMarkupAreLeftAsTheyAre() throws Exception {
        // A search result is rendered into cells before it gets here, links and all.
        final String cell = "<td><a href=\"/data/experiments/XNAT_E00001\">MR_01</a></td>";

        assertThat(html(false, new String[]{"<th>Label</th>"}, new Object[]{cell}, null)).contains(cell).contains("<th>Label</th>");
    }

    private static String html(final boolean writeCells, final String[] columns, final Object[] row, final Map<String, Map<String, String>> properties) throws Exception {
        final XFTTable table = new XFTTable();
        table.initTable(columns);
        table.insertRow(row);
        final StringWriter writer = new StringWriter();
        table.toHTML(writeCells, writer, properties);
        return writer.toString();
    }
}
