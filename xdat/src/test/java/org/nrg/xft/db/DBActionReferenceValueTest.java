/*
 * core: org.nrg.xft.db.DBActionReferenceValueTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.db;

import org.junit.Test;
import org.nrg.xft.exception.InvalidValueException;
import org.nrg.xft.schema.Wrappers.GenericWrapper.GenericWrapperElement;
import org.nrg.xft.schema.Wrappers.GenericWrapper.GenericWrapperField;

import java.util.ArrayList;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests how a value is formatted for a column that points at another table, and for a column whose type can't be
 * told. A numeric key takes only a number, and the other columns take a number or quoted text.
 */
public class DBActionReferenceValueTest {
    private static final String[] HOSTILE = {
            "1 x",
            "0; 2",
            "(1)",
            "1-",
            "abs(1)"};

    @Test
    public void aNumberForANumericKeyGoesInAsItIs() throws Exception {
        final GenericWrapperField reference = referenceTo(field("integer"));

        assertThat(DBAction.ValueParser("42", reference, false)).isEqualTo("42");
        assertThat(DBAction.ValueParser(42, reference, false)).isEqualTo("42");
        assertThat(DBAction.ValueParser("null", reference, false)).isEqualTo("NULL");
    }

    @Test
    public void sqlForANumericKeyIsRefusedAndNotWritten() {
        final GenericWrapperField reference = referenceTo(field("integer"));

        for (final String value : HOSTILE) {
            for (final boolean allowInvalidValues : new boolean[]{true, false}) {
                assertThatThrownBy(() -> DBAction.ValueParser(value, reference, allowInvalidValues))
                        .as("value [%s]", value)
                        .isInstanceOf(InvalidValueException.class);
            }
        }
    }

    @Test
    public void aValueForATextKeyIsQuoted() throws Exception {
        final GenericWrapperField reference = referenceTo(field("string"));

        assertThat(DBAction.ValueParser("PROJECT_1", reference, false)).isEqualTo("'PROJECT_1'");
        assertThat(DBAction.ValueParser("o'brien", reference, false)).isEqualTo("'o''brien'");
    }

    @Test
    public void aKeyThatCannotBeWorkedOutGetsANumberOrQuotedText() throws Exception {
        final GenericWrapperField reference = mock(GenericWrapperField.class);
        when(reference.isReference()).thenReturn(true);
        when(reference.getReferenceElement()).thenThrow(new IllegalStateException("No such element"));

        assertThat(DBAction.ValueParser("42", reference, false)).isEqualTo("42");
        assertThat(DBAction.ValueParser(42, reference, false)).isEqualTo("42");
        for (final String value : HOSTILE) {
            assertThat(DBAction.ValueParser(value, reference, false)).as("value [%s]", value).isEqualTo("'" + value + "'");
        }
        assertThat(DBAction.ValueParser("o'brien", reference, false)).isEqualTo("'o''brien'");
    }

    @Test
    public void aColumnWithNoTypeGetsANumberOrQuotedText() throws Exception {
        final GenericWrapperField untyped = field("");

        assertThat(DBAction.ValueParser("some text", untyped, false)).isEqualTo("'some text'");
        assertThat(DBAction.ValueParser("NULL", untyped, false)).isEqualTo("NULL");
        assertThat(DBAction.ValueParser(7, untyped, false)).isEqualTo("7");
        // The quotes of the value are doubled.
        assertThat(DBAction.ValueParser("o'brien", untyped, false)).isEqualTo("'o''brien'");
        // Text that reads as a number is still text, and is stored as it is written.
        assertThat(DBAction.ValueParser("007", untyped, false)).isEqualTo("'007'");
        assertThat(DBAction.ValueParser("1e5", untyped, false)).isEqualTo("'1e5'");
        assertThat(DBAction.ValueParser(" 15 ", untyped, false)).isEqualTo("' 15 '");
        assertThat(DBAction.ValueParser(Boolean.TRUE, untyped, false)).isEqualTo("true");
    }

    @Test
    public void theHelperNeverWritesTextWithoutQuotes() {
        assertThat(DBAction.valueOfUnknownType(null)).isEqualTo("NULL");
        assertThat(DBAction.valueOfUnknownType(Boolean.TRUE)).isEqualTo("true");
        assertThat(DBAction.valueOfUnknownType(" 15 ")).isEqualTo("15");
        assertThat(DBAction.valueOfUnknownType(new StringBuilder("1 x"))).isEqualTo("'1 x'");
    }

    private static GenericWrapperField field(final String type) {
        final GenericWrapperField field = mock(GenericWrapperField.class, RETURNS_DEEP_STUBS);
        when(field.isReference()).thenReturn(false);
        when(field.getXMLType().getLocalType()).thenReturn(type);
        when(field.getWrapped().getRule().getBaseType()).thenReturn("xs:" + type);
        return field;
    }

    private static GenericWrapperField referenceTo(final GenericWrapperField key) {
        final GenericWrapperElement foreign = mock(GenericWrapperElement.class);
        when(foreign.getAllPrimaryKeys()).thenReturn(new ArrayList<>(Collections.singletonList(key)));
        final GenericWrapperField reference = mock(GenericWrapperField.class);
        when(reference.isReference()).thenReturn(true);
        try {
            when(reference.getReferenceElement()).thenReturn(foreign);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return reference;
    }
}
