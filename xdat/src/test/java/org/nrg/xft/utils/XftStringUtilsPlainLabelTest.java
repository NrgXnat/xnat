/*
 * core: org.nrg.xft.utils.XftStringUtilsPlainLabelTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.utils;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the rule for a label that is not held to the rule for an ID, such as the label an item has in a project it is
 * shared into. Such a label is looked up in queries and shown on pages.
 */
public class XftStringUtilsPlainLabelTest {
    @Test
    public void theLabelsSitesHaveAreAccepted() {
        for (final String label : new String[]{null, "", "Subject_01", "MR-2026-11-24", "Visit 2 (repeat)", "scan.v2", "A&amp;B", "Zürich_01", "50%", "a/b", "#3"}) {
            assertThat(XftStringUtils.isPlainLabel(label)).as("label [%s]", label).isTrue();
        }
    }

    @Test
    public void aLabelThatCouldEndAQuotedValueOrBeginMarkupIsRefused() {
        for (final String label : new String[]{
                "o'brien",
                "x\" title=\"x",
                "<tag>x</tag>",
                "a<b",
                "a>b",
                "\\u003ctag\\u003e",
                "trailing\\",
                "line\nbreak",
                "tab\there",
                "nul\u0000byte",
                "del\u007f"}) {
            assertThat(XftStringUtils.isPlainLabel(label)).as("label [%s]", label).isFalse();
        }
    }

    @Test
    public void theRuleForAnIdIsStricterAndUnchanged() {
        assertThat(XftStringUtils.isValidId("Subject_01")).isTrue();
        assertThat(XftStringUtils.isValidId("Visit 2")).isFalse();
        assertThat(XftStringUtils.isPlainLabel("Visit 2")).isTrue();
    }
}
