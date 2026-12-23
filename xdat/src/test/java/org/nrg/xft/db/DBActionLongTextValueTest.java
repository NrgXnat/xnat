/*
 * core: org.nrg.xft.db.DBActionLongTextValueTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.db;

import org.junit.Test;
import org.nrg.xft.schema.Wrappers.GenericWrapper.GenericWrapperField;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * How {@link DBAction#ValueParser(Object, GenericWrapperField, boolean)} formats a value for a long-text (LONGVARCHAR)
 * column, such as an experiment's custom field. A form sends NULL for an optional field left blank or emptied, and
 * that has to clear the column, as it does for string, number and date columns, not be stored as the text "NULL".
 */
public class DBActionLongTextValueTest {
    private final GenericWrapperField longText = field("LONGVARCHAR");

    @Test
    public void nullClearsTheColumn() throws Exception {
        assertThat(DBAction.ValueParser("NULL", longText, false)).isEqualTo("NULL");
        assertThat(DBAction.ValueParser("null", longText, false)).isEqualTo("NULL");
        assertThat(DBAction.ValueParser(new StringBuilder("null"), longText, false)).isEqualTo("NULL");
        assertThat(DBAction.ValueParser(null, longText, false)).isEqualTo("NULL");
    }

    @Test
    public void nullClearsAStringColumnToo() throws Exception {
        // The behaviour long text now shares.
        assertThat(DBAction.ValueParser("NULL", field("string"), false)).isEqualTo("NULL");
    }

    @Test
    public void textIsQuoted() throws Exception {
        assertThat(DBAction.ValueParser("LOT-42", longText, false)).isEqualTo("'LOT-42'");
        assertThat(DBAction.ValueParser("", longText, false)).isEqualTo("''");
    }

    @Test
    public void textThatOnlyContainsNullIsKept() throws Exception {
        assertThat(DBAction.ValueParser("NULL result", longText, false)).isEqualTo("'NULL result'");
        assertThat(DBAction.ValueParser(" NULL", longText, false)).isEqualTo("' NULL'");
        assertThat(DBAction.ValueParser("NULLS", longText, false)).isEqualTo("'NULLS'");
    }

    @Test
    public void quotesAreDoubled() throws Exception {
        assertThat(DBAction.ValueParser("o'brien", longText, false)).isEqualTo("'o''brien'");
        assertThat(DBAction.ValueParser("x'); DROP TABLE y; --", longText, false)).isEqualTo("'x''); DROP TABLE y; --'");
    }

    @Test
    public void anyValueIsWrittenAsText() throws Exception {
        assertThat(DBAction.ValueParser(42, longText, false)).isEqualTo("'42'");
        assertThat(DBAction.ValueParser(new StringBuilder("LOT-42"), longText, false)).isEqualTo("'LOT-42'");
    }

    private static GenericWrapperField field(final String type) {
        final GenericWrapperField field = mock(GenericWrapperField.class, RETURNS_DEEP_STUBS);
        when(field.isReference()).thenReturn(false);
        when(field.getXMLType().getLocalType()).thenReturn(type);
        when(field.getWrapped().getRule().getBaseType()).thenReturn("xs:" + type);
        return field;
    }
}
