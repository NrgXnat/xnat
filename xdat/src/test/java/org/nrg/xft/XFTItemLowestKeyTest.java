/*
 * core: org.nrg.xft.XFTItemLowestKeyTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft;

import org.junit.Test;
import org.nrg.xft.search.ItemSearch.IdentifierResults;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** When several identical rows match an item, the same one is used every time. */
public class XFTItemLowestKeyTest {
    @Test
    public void numbersAreComparedAsNumbers() {
        assertThat(XFTItem.lowestKey(List.of(key(10), key(9), key(100))).getFirst().value).isEqualTo(9);
    }

    @Test
    public void theOrderOfTheRowsDoesNotMatter() {
        assertThat(XFTItem.lowestKey(List.of(key("b"), key("a"))).getFirst().value).isEqualTo("a");
        assertThat(XFTItem.lowestKey(List.of(key("a"), key("b"))).getFirst().value).isEqualTo("a");
    }

    private static List<IdentifierResults> key(final Object value) {
        return List.of(new IdentifierResults(value, "string"));
    }
}
