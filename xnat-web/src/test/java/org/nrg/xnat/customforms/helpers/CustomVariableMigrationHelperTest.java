/*
 * web: org.nrg.xnat.customforms.helpers.CustomVariableMigrationHelperTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.customforms.helpers;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests how the custom-variable migration passes the field-definition ID from the URL to its query. The query uses the
 * ID twice, as text and as a number, and both values are bound rather than written into the statement.
 */
public class CustomVariableMigrationHelperTest {
    @Test
    public void theOneArgumentQueryMethodStaysForCodeBuiltAgainstTheOldRelease() throws Exception {
        // Source that calls doQuery(sql) compiles either way, because the varargs method accepts it, so calling it
        // here would pass whether or not the one-argument method exists. A call site compiled against the earlier
        // release names that signature exactly and finds nothing if only the varargs method is left, so the
        // signature has to be looked up the way the runtime looks it up.
        final java.lang.reflect.Method oneArgument = CustomVariableMigrationHelper.class.getMethod("doQuery", String.class);

        assertThat(oneArgument.isVarArgs()).as("doQuery(String) must be its own method, not the varargs one").isFalse();
        assertThat(oneArgument.getParameterCount()).isEqualTo(1);
    }

    @Test
    public void theOneArgumentQueryRunsWithNoBoundValues() {
        final JdbcTemplate template = mock(JdbcTemplate.class);
        when(template.query(anyString(), any(Object[].class), any(RowMapper.class))).thenReturn(Collections.emptyList());

        new CustomVariableMigrationHelper(template).doQuery("select 1 where a = b");

        final ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        verify(template).query(anyString(), arguments.capture(), any(RowMapper.class));
        assertThat(arguments.getValue()).isEmpty();
    }

    @Test
    public void aNumberIsReadAsANumber() {
        assertThat(CustomVariableMigrationHelper.numericIdOf("42")).isEqualTo(42);
        assertThat(CustomVariableMigrationHelper.numericIdOf(" 7 ")).isEqualTo(7);
    }

    @Test
    public void anythingElseBecomesANumberNoRowHas() {
        for (final String value : new String[]{null, "", "demographics", "1 x", "1; 2", "99999999999999999999"}) {
            assertThat(CustomVariableMigrationHelper.numericIdOf(value)).as("value [%s]", value).isEqualTo(-1);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void theValuesTravelBesideTheStatement() {
        final JdbcTemplate template = mock(JdbcTemplate.class);
        when(template.query(anyString(), any(Object[].class), any(RowMapper.class))).thenReturn(Collections.emptyList());
        final String hostile = "o'brien";

        new CustomVariableMigrationHelper(template).doQuery("select 1 where a = ? or b = ?", hostile, CustomVariableMigrationHelper.numericIdOf(hostile));

        final ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        verify(template).query(anyString(), arguments.capture(), any(RowMapper.class));
        assertThat(arguments.getValue()).containsExactly(hostile, -1);
    }
}
