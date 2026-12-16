/*
 * core: org.nrg.xft.search.SearchCriteriaRangeAndListTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.search;

import org.junit.Before;
import org.junit.Test;
import org.nrg.xdat.exceptions.InvalidSearchException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests how a schema-field criterion writes a BETWEEN or IN value: each value in it is formatted for the field's type
 * on its own, as a single value is.
 */
public class SearchCriteriaRangeAndListTest {
    private QueryOrganizerI organizer;

    @Before
    public void setUp() throws Exception {
        organizer = mock(QueryOrganizerI.class);
        when(organizer.translateXMLPath(anyString())).thenReturn("field_column");
    }

    @Test
    public void betweenOnANumericFieldTakesTwoNumbers() throws Exception {
        assertThat(clause("integer", "BETWEEN", "1234 AND 5000")).isEqualTo(" (field_column BETWEEN 1234 AND 5000)");
        assertThat(clause("float", "BETWEEN", " 0.5  and  2.5 ")).isEqualTo(" (field_column BETWEEN 0.5 AND 2.5)");
        assertThat(clause("integer", "NOT BETWEEN", "'1234' AND '5000'")).isEqualTo(" (field_column NOT BETWEEN 1234 AND 5000)");
    }

    @Test
    public void inOnANumericFieldTakesAListOfNumbers() throws Exception {
        assertThat(clause("integer", "IN", "(5000, 10000)")).isEqualTo(" (field_column IN (5000, 10000))");
        assertThat(clause("integer", "IN", "5000,10000")).isEqualTo(" (field_column IN (5000, 10000))");
        assertThat(clause("double", "NOT IN", "(1.5)")).isEqualTo(" (field_column NOT IN (1.5))");
    }

    @Test
    public void betweenAndInOnATextFieldQuoteEachValue() throws Exception {
        assertThat(clause("string", "BETWEEN", "a AND m")).isEqualTo(" (field_column BETWEEN 'a' AND 'm')");
        assertThat(clause("string", "IN", "('a', 'b')")).isEqualTo(" (field_column IN ('a', 'b'))");
        // The quote mark inside the value stays inside the string.
        assertThat(clause("string", "IN", "(O'Brien, b)")).isEqualTo(" (field_column IN ('O''Brien', 'b'))");
        assertThat(clause("string", "BETWEEN", "'a' AND 'm'")).isEqualTo(" (field_column BETWEEN 'a' AND 'm')");
    }

    @Test
    public void aQuotedValueInAnInListKeepsItsCommas() throws Exception {
        assertThat(clause("string", "IN", "('Smith, J','Doe')")).isEqualTo(" (field_column IN ('Smith, J', 'Doe'))");
        assertThat(clause("string", "IN", "\"Smith, J\", \"Doe\"")).isEqualTo(" (field_column IN ('Smith, J', 'Doe'))");
        // A doubled quote mark inside a quoted value stands for one.
        assertThat(clause("string", "IN", "('O''Brien', 'b')")).isEqualTo(" (field_column IN ('O''Brien', 'b'))");
        assertThat(clause("string", "IN", "(\"a \"\"b\"\", c\", d)")).isEqualTo(" (field_column IN ('a \"b\", c', 'd'))");
    }

    @Test
    public void aQuotedValueWithoutItsClosingQuoteIsRefused() {
        for (final String value : new String[]{"('a, b)", "(\"a, b)", "('a', 'b)"}) {
            assertThatThrownBy(() -> clause("string", "IN", value)).as(value).isInstanceOf(InvalidSearchException.class);
        }
    }

    @Test
    public void otherComparisonsAreFormattedAsBefore() throws Exception {
        assertThat(clause("integer", "=", "42")).isEqualTo(" (field_column = 42)");
        assertThat(clause("string", "=", "a AND m")).isEqualTo(" (field_column = 'a AND m')");
    }

    @Test
    public void aValueThatIsNotInTheFormIsRefused() {
        for (final String[] criterion : new String[][]{
                {"integer", "BETWEEN", "5000"},
                {"integer", "BETWEEN", "1 AND 2 AND 3"},
                {"integer", "BETWEEN", "1234 AND 5000 x"},
                {"integer", "BETWEEN", " AND 5000"},
                {"integer", "IN", "(5000) x (1)"},
                {"integer", "IN", "(1,,2)"},
                {"integer", "IN", "()"},
                {"float", "IN", "(1.5, abc)"}}) {
            assertThatThrownBy(() -> clause(criterion[0], criterion[1], criterion[2]))
                    .as("%s %s [%s]", criterion[0], criterion[1], criterion[2])
                    .isInstanceOf(InvalidSearchException.class);
        }
    }

    private String clause(final String type, final String comparison, final String value) throws Exception {
        final SearchCriteria criteria = new SearchCriteria();
        criteria.setElementName("xnat:mrSessionData");
        criteria.setField_name("field_column");
        criteria.setCleanedType(type);
        criteria.setComparison_type(comparison);
        criteria.setValue(value);
        return criteria.getSQLClause(organizer);
    }
}
