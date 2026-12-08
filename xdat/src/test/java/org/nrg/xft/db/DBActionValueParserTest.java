/*
 * core: org.nrg.xft.db.DBActionValueParserTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.db;

import org.junit.Test;
import org.nrg.xft.exception.InvalidValueException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests how {@link DBAction#ValueParser(Object, String, boolean)} formats values that go into SQL text with no
 * quotes around them. Saves and searches both use it. A value of a numeric type has to be a number, and text of a
 * type with no rule of its own is quoted.
 */
public class DBActionValueParserTest {
    private static final String[] NUMERIC_TYPES = {"integer", "int", "long", "float", "double", "decimal", "positiveInteger", "short", "byte", "unsignedShort", "unsignedByte"};

    @Test
    public void aNumberGoesInAsItIs() throws Exception {
        for (final String type : NUMERIC_TYPES) {
            assertThat(DBAction.ValueParser("42", type, true)).as(type).isEqualTo("42");
            assertThat(DBAction.ValueParser(" -7 ", type, true)).as(type).isEqualTo("-7");
            assertThat(DBAction.ValueParser(12, type, true)).as(type).isEqualTo("12");
        }
        assertThat(DBAction.ValueParser("3.14", "float", true)).isEqualTo("3.14");
        assertThat(DBAction.ValueParser(1.5E-10, "double", true)).isEqualTo("1.5E-10");
    }

    @Test
    public void theSpecialNumericValuesStillWork() throws Exception {
        assertThat(DBAction.ValueParser("", "integer", true)).isEqualTo("NULL");
        assertThat(DBAction.ValueParser("null", "integer", true)).isEqualTo("NULL");
        assertThat(DBAction.ValueParser("NaN", "float", true)).isEqualTo("'nan'");
        assertThat(DBAction.ValueParser(Double.NaN, "float", true)).isEqualTo("'nan'");
        assertThat(DBAction.ValueParser("inf", "float", true)).isEqualTo("'Infinity'");
        assertThat(DBAction.ValueParser(Double.POSITIVE_INFINITY, "double", true)).isEqualTo("'Infinity'");
        assertThat(DBAction.ValueParser("-inf", "float", true)).isEqualTo("'-Infinity'");
        assertThat(DBAction.ValueParser(Double.NEGATIVE_INFINITY, "double", true)).isEqualTo("'-Infinity'");
    }

    @Test
    public void sqlInANumericValueIsRefused() {
        for (final String type : NUMERIC_TYPES) {
            for (final String value : new String[]{
                    "999999 x",
                    "0 x(1)",
                    "1;2",
                    "1-",
                    "(1)",
                    "1,2",
                    "abc",
                    "*"}) {
                assertThatThrownBy(() -> DBAction.ValueParser(value, type, true))
                        .as("%s value [%s]", type, value)
                        .isInstanceOf(InvalidValueException.class);
            }
        }
    }

    @Test
    public void textOfATypeWithNoRuleIsQuoted() throws Exception {
        // xs:duration and types from plugin schemas have no rule of their own. Text of such a type is quoted.
        assertThat(DBAction.ValueParser("PT1H30M", "duration", true)).isEqualTo("'PT1H30M'");
        assertThat(DBAction.ValueParser("o'brien", "duration", true)).isEqualTo("'o''brien'");
        assertThat(DBAction.ValueParser("1 x", "someOtherType", true)).isEqualTo("'1 x'");
        assertThat(DBAction.ValueParser("15", "someOtherType", true)).isEqualTo("15");
    }

    @Test
    public void quotedTypesAreUnchanged() throws Exception {
        assertThat(DBAction.ValueParser("o'brien", "string", true)).isEqualTo("'o''brien'");
        assertThat(DBAction.ValueParser("2026-11-24", "date", true)).isEqualTo("'2026-11-24'");
        assertThat(DBAction.ValueParser("true", "boolean", true)).isEqualTo("1");
        assertThat(DBAction.ValueParser("anything else", "boolean", true)).isEqualTo("0");
    }
}
