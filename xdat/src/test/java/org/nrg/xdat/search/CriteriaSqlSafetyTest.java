/*
 * core: org.nrg.xdat.search.CriteriaSqlSafetyTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.search;

import org.junit.Test;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xft.search.SearchCriteria;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests that the two criteria classes refuse an operator or an unquoted value that would be read as SQL. Both are
 * filled from stored-search documents and request parameters.
 */
public class CriteriaSqlSafetyTest {
    private static final String OPERATOR_WITH_SQL = "= 1 x";

    @Test
    public void aDisplayCriterionKeepsAKnownOperatorAsWritten() {
        final DisplayCriteria criteria = new DisplayCriteria();
        criteria.setComparisonType(" NOT LIKE ");
        assertThat(criteria.getComparisonType()).isEqualTo(" NOT LIKE ");
    }

    @Test
    public void aDisplayCriterionRefusesAnOperatorThatCarriesSql() {
        final DisplayCriteria criteria = new DisplayCriteria();
        assertThatThrownBy(() -> criteria.setComparisonType(OPERATOR_WITH_SQL)).isInstanceOf(InvalidSearchException.class);
        assertThat(criteria.getComparisonType()).isEqualTo("=");
    }

    @Test
    public void aSchemaFieldCriterionKeepsAKnownOperatorAsWritten() {
        final SearchCriteria criteria = new SearchCriteria();
        criteria.setComparison_type(">=");
        assertThat(criteria.getComparison_type()).isEqualTo(">=");
    }

    @Test
    public void aSchemaFieldCriterionRefusesAnOperatorThatCarriesSql() {
        final ElementCriteria criteria = new ElementCriteria();
        assertThatThrownBy(() -> criteria.setComparison_type(OPERATOR_WITH_SQL)).isInstanceOf(InvalidSearchException.class);
        assertThat(criteria.getComparison_type()).isEqualTo("=");
    }

    @Test
    public void anUnquotedDisplayValueMayBeANumberABooleanOrNull() throws Exception {
        assertThat(DisplayCriteria.unquotedValue(" 42 ")).isEqualTo("42");
        assertThat(DisplayCriteria.unquotedValue("-0.5")).isEqualTo("-0.5");
        assertThat(DisplayCriteria.unquotedValue("true")).isEqualTo("TRUE");
        assertThat(DisplayCriteria.unquotedValue("null")).isEqualTo("NULL");
    }

    @Test
    public void anUnquotedDisplayValueMayBeATimeThatIsAlreadyQuoted() throws Exception {
        assertThat(DisplayCriteria.unquotedValue("'12:30:00'::TIME")).isEqualTo("'12:30:00'::TIME");
        // castValue looks for the cast in any case, so one written in lower case is accepted too.
        assertThat(DisplayCriteria.unquotedValue("'12:30:00'::time")).isEqualTo("'12:30:00'::time");
        // The quote marks in the value were doubled when it was set, so it is still one string.
        assertThat(DisplayCriteria.unquotedValue("'12:30'' x'::TIME")).isEqualTo("'12:30'' x'::TIME");
    }

    @Test
    public void sqlInAnUnquotedDisplayValueIsRefused() {
        for (final String value : new String[]{
                "999999 x",
                "0 x(1)",
                "1::TIME x",
                "'12:30'::TIME x",
                "'12:30' x '1'::TIME",
                "age",
                "",
                null}) {
            // A refused search answers 422 with the reason, so the refusal is an InvalidSearchException.
            assertThatThrownBy(() -> DisplayCriteria.unquotedValue(value))
                    .as("value [%s]", value)
                    .isInstanceOf(InvalidSearchException.class);
        }
    }
}
