/*
 * core: org.nrg.xdat.turbine.utils.TurbineUtilsMarkupEscapersTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.turbine.utils;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the two escapers for markup that Java code puts together: one for a stored value that goes into the markup
 * as text, one for finished markup that a page then writes into a script string.
 */
public class TurbineUtilsMarkupEscapersTest {
    @Test
    public void aStoredValueBecomesTextInMarkup() {
        assertThat(TurbineUtils.escapeHtmlText("NIFTI: 12 MB in 5 files")).isEqualTo("NIFTI: 12 MB in 5 files");
        assertThat(TurbineUtils.escapeHtmlText("<tag>x</tag>")).isEqualTo("&lt;tag&gt;x&lt;/tag&gt;");
        assertThat(TurbineUtils.escapeHtmlText("x\" title=\"x")).isEqualTo("x&quot; title=&quot;x");
        assertThat(TurbineUtils.escapeHtmlText("it's")).isEqualTo("it&#39;s");
        assertThat(TurbineUtils.escapeHtmlText(null)).isEmpty();
    }

    @Test
    public void aValueSavedFromAFormShowsAsItWasTyped() {
        // A form save stores  T1 & T2  as  T1 &amp; T2. Escaping that again as it is would show the entity.
        assertThat(TurbineUtils.escapeHtmlText("T1 &amp; T2")).isEqualTo("T1 &amp; T2");
        assertThat(TurbineUtils.escapeHtmlText("T1 & T2")).isEqualTo("T1 &amp; T2");
        // Markup stored as entities stays text.
        assertThat(TurbineUtils.escapeHtmlText("&lt;b&gt;bold&lt;/b&gt;")).isEqualTo("&lt;b&gt;bold&lt;/b&gt;");
    }

    @Test
    public void finishedMarkupKeepsItsEntitiesInAScriptString() {
        final String markup = "<span class=\"tip_text\">" + TurbineUtils.escapeHtmlText("<tag>x</tag>") + "</span>";

        final String escaped = TurbineUtils.escapeMarkupForJsString(markup);

        // Nothing that could end the string or the script block is left as itself.
        assertThat(escaped).doesNotContain("<").doesNotContain(">").doesNotContain("\"").doesNotContain("'").doesNotContain("/");
        // The script gets the markup back exactly, entities included, so the label is still text when it reaches the page.
        assertThat(readAsScriptString(escaped)).isEqualTo(markup).contains("&lt;tag&gt;x&lt;/tag&gt;");
    }

    @Test
    public void theValueEscaperWouldUndoTheMarkupsEscaping() {
        // This is why finished markup has an escaper of its own: the one for values decodes entities first.
        final String markup = TurbineUtils.escapeHtmlText("<tag>x</tag>");

        assertThat(readAsScriptString(TurbineUtils.escapeJsString(markup))).isEqualTo("<tag>x</tag>");
        assertThat(readAsScriptString(TurbineUtils.escapeMarkupForJsString(markup))).isEqualTo("&lt;tag&gt;x&lt;/tag&gt;");
        assertThat(TurbineUtils.escapeMarkupForJsString(null)).isNull();
    }

    private static String readAsScriptString(final String contents) {
        final StringBuilder text = new StringBuilder();
        for (int index = 0; index < contents.length(); index++) {
            final char character = contents.charAt(index);
            if (character != '\\') {
                text.append(character);
                continue;
            }
            assertThat(contents.charAt(index + 1)).isEqualTo('u');
            text.append((char) Integer.parseInt(contents.substring(index + 2, index + 6), 16));
            index += 5;
        }
        return text.toString();
    }
}
