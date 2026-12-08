/*
 * web: org.nrg.xnat.helpers.prearchive.DatabaseSessionSqlLiteralTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.helpers.prearchive;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests how the statements on the prearchive table write a text value: every quote in a value is doubled before the
 * value is put between quotes.
 */
public class DatabaseSessionSqlLiteralTest {
    private static final String HOSTILE = "1.2.840'x";

    @Test
    public void anOrdinaryValueIsQuotedAsBefore() {
        assertThat(DatabaseSession.singleQuote("1.2.840.113619.2.55")).isEqualTo("'1.2.840.113619.2.55'");
        assertThat(DatabaseSession.singleQuote("")).isEqualTo("''");
        assertThat(DatabaseSession.singleQuote(42)).isEqualTo("'42'");
        assertThat(DatabaseSession.singleQuote((Object) null)).isEqualTo("null");
    }

    @Test
    public void aQuoteInTheValueCannotEndTheLiteral() {
        assertThat(DatabaseSession.singleQuote(HOSTILE)).isEqualTo("'1.2.840''x'");
        assertThat(DatabaseSession.singleQuote("O'Brien^Pat")).isEqualTo("'O''Brien^Pat'");
        assertThat(DatabaseSession.singleQuote("'")).isEqualTo("''''");
        // A value that already holds a doubled quote is two quotes of text, and each is doubled.
        assertThat(DatabaseSession.singleQuote("a''b")).isEqualTo("'a''''b'");
    }

    @Test
    public void everyQuoteInALiteralIsPaired() {
        for (final String value : new String[]{HOSTILE, "'; x", "''", "'''", "x' -", "\\'x"}) {
            final String literal = DatabaseSession.singleQuote(value);
            assertThat(literal).startsWith("'").endsWith("'");
            // Inside the outer quotes, quotes only ever come two at a time.
            final String inside = literal.substring(1, literal.length() - 1);
            assertThat(inside.replace("''", "")).as("value [%s]", value).doesNotContain("'");
        }
    }

    @Test
    public void theLookupByStudyUidCarriesTheUidAsOneLiteral() {
        assertThat(DatabaseSession.TAG.searchSql(HOSTILE)).endsWith("'1.2.840''x'");
        assertThat(DatabaseSession.TAG.searchSql("1.2.840.113619.2.55")).endsWith("'1.2.840.113619.2.55'");
    }

    @Test
    public void theOtherTextColumnsAreWrittenTheSameWay() {
        for (final DatabaseSession column : new DatabaseSession[]{DatabaseSession.FOLDER_NAME, DatabaseSession.NAME, DatabaseSession.SUBJECT, DatabaseSession.TIMESTAMP}) {
            assertThat(column.searchSql("o'brien")).as(column.name()).endsWith("'o''brien'");
            assertThat(column.updateSql("o'brien")).as(column.name()).endsWith("'o''brien'");
        }
        assertThat(DatabaseSession.PROJECT.searchSql("P'x")).endsWith("'P''x'");
        assertThat(DatabaseSession.singleQuote(new String[]{"a'b", "c"})).containsExactly("'a''b'", "'c'");
    }
}
