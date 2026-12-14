/*
 * core: org.nrg.xdat.turbine.utils.TurbineUtilsJsStringTest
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
 * Tests the escaping of a stored value that a page writes into a script block between quotes.
 */
public class TurbineUtilsJsStringTest {
    @Test
    public void ordinaryTextIsLeftAsItIs() {
        assertThat(TurbineUtils.escapeJsString("1 T1 MPRAGE (sag) 1.0mm, iso")).isEqualTo("1 T1 MPRAGE (sag) 1.0mm, iso");
        assertThat(TurbineUtils.escapeJsString("")).isEmpty();
        assertThat(TurbineUtils.escapeJsString("Zürich séquence 脳")).isEqualTo("Zürich séquence 脳");
    }

    @Test
    public void nullStaysNull() {
        // Velocity prints nothing for a null with $!, which is what the templates rely on.
        assertThat(TurbineUtils.escapeJsString(null)).isNull();
    }

    @Test
    public void aValueCannotCloseTheStringItIsWrittenInto() {
        for (final String value : new String[]{
                "T1\"});x();//",
                "T1'});x();//",
                "T1\\",
                "T1\\\"});x();//",
                "T1`${x()}`",
                "T1\nx()",
                "T1\r\nx()",
                "T1 x()",
                "T1 x()"}) {
            final String escaped = TurbineUtils.escapeJsString(value);
            assertThat(escaped).as("value [%s]", value).doesNotContain("\"").doesNotContain("'").doesNotContain("`").doesNotContain("\n").doesNotContain("\r").doesNotContain(" ").doesNotContain(" ");
            // Every backslash left in the result starts one of the escapes written here.
            assertThat(escaped.replaceAll("\\\\u[0-9a-f]{4}", "")).as("value [%s]", value).doesNotContain("\\");
        }
    }

    @Test
    public void aValueCannotEndTheScriptBlockOrStartMarkup() {
        for (final String value : new String[]{
                "</script><tag>x</tag>",
                "<!--<script>",
                "-->",
                "<tag>x</tag>",
                "]]>",
                "&lt;tag&gt;x&lt;/tag&gt;"}) {
            final String escaped = TurbineUtils.escapeJsString(value);
            assertThat(escaped).as("value [%s]", value).doesNotContain("<").doesNotContain(">").doesNotContain("/").doesNotContain("&").doesNotContain("=");
        }
    }

    @Test
    public void theScriptGetsBackTheTextThatWasStored() {
        for (final String value : new String[]{
                "1 T1 MPRAGE",
                "T1\"});x();//",
                "it's a \\ back`slash",
                "</script><tag>x</tag>",
                "line one\nline two\ttabbed",
                "a = b & c"}) {
            assertThat(readAsScriptString(TurbineUtils.escapeJsString(value))).as("value [%s]", value).isEqualTo(value);
        }
    }

    @Test
    public void entitiesFromAFormSaveAreDecodedSoTheScriptGetsWhatWasTyped() {
        // A value typed into a form as  T1 "fast" & <new>  is stored with its entities encoded.
        final String escaped = TurbineUtils.escapeJsString("T1 &quot;fast&quot; &amp; &lt;new&gt;");

        assertThat(escaped).isEqualTo("T1 \\u0022fast\\u0022 \\u0026 \\u003cnew\\u003e");
        assertThat(readAsScriptString(escaped)).isEqualTo("T1 \"fast\" & <new>");
    }

    @Test
    public void anEscapeTypedAsTextStaysText() {
        // The backslash is escaped, so an escape sequence typed into a field reaches the script as the six
        // characters that were typed, and not as the character they would stand for.
        final String typed = "\\" + "u003cimg" + "\\" + "u003e";

        assertThat(TurbineUtils.escapeJsString(typed)).isEqualTo("\\u005cu003cimg\\u005cu003e");
        assertThat(readAsScriptString(TurbineUtils.escapeJsString(typed))).isEqualTo(typed);
    }

    /**
     * Reads the contents of a script string the way a script engine does, for the one kind of escape the method
     * writes. Anything else after a backslash fails the test, because the method must not write it.
     */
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
