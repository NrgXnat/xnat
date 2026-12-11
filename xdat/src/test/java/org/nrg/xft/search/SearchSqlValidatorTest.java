/*
 * core: org.nrg.xft.search.SearchSqlValidatorTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.search;

import org.junit.Test;
import org.nrg.xdat.exceptions.InvalidSearchException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tests the checks on the parts of a search criterion that go into SQL text without quotes: the comparison operator
 * and numeric values.
 */
public class SearchSqlValidatorTest {
    @Test
    public void aBarePlaceholderTakesANumberOrNull() {
        // XNAT passes the string NULL for a sub-query field that was given no value, and DisplayCriteria already
        // writes it unquoted, so a bare placeholder has to accept it as well as a number.
        assertThat(SearchSqlValidator.substituteValue("user_id=@WHERE", "@WHERE", "42")).isEqualTo("user_id=42");
        assertThat(SearchSqlValidator.substituteValue("user_id=@WHERE", "@WHERE", "NULL")).isEqualTo("user_id=NULL");
        assertThat(SearchSqlValidator.substituteValue("user_id=@WHERE", "@WHERE", " null ")).isEqualTo("user_id=NULL");
    }

    @Test
    public void aBarePlaceholderStillRefusesAnythingElse() {
        for (final String value : new String[]{"1 x", "a", "'1'", "NULL x", ""}) {
            assertThatThrownBy(() -> SearchSqlValidator.substituteValue("user_id=@WHERE", "@WHERE", value))
                    .as("value [%s]", value).isInstanceOf(InvalidSearchException.class);
        }
    }

    @Test
    public void aCriteriaSetJoinsItsClausesWithAndOrOr() {
        // XNAT writes only these two, in either case. A set that leaves the attribute out writes no join at all.
        for (final String join : new String[]{"AND", "OR", "and", "or", " AND ", "", null}) {
            assertThat(SearchSqlValidator.requireJoinType(join)).as("join [%s]", join).isEqualTo(join);
        }
    }

    @Test
    public void aJoinThatIsAnythingElseIsRefused() {
        // The join is written between the clauses of a criteria set, so anything else goes into the SQL as written.
        // A set carries its own, so it arrives with a posted or a stored search.
        for (final String join : new String[]{"AND (1) AND", "AND x AND", "OR x OR", "AND NOT", ") AND (", "&&", "XOR"}) {
            assertThatThrownBy(() -> SearchSqlValidator.requireJoinType(join)).as("join [%s]", join)
                                                                             .isInstanceOf(InvalidSearchException.class);
        }
    }

    @Test
    public void acceptsTheOperatorsTheSearchPagesAndCodeProduce() {
        // Written as XNAT's own JavaScript and Java write them, stray spaces and all.
        for (final String operator : new String[]{"=", "!=", "<", "<=", ">", ">=", "LIKE", " LIKE ", " NOT LIKE ", "IN", " IN ",
                                                  "BETWEEN", "IS", " IS ", "IS NOT", " IS NOT ", "IS NULL", "IS NOT NULL", " = ", ""}) {
            assertThat(SearchSqlValidator.isKnownOperator(operator)).as("operator [%s]", operator).isTrue();
        }
    }

    @Test
    public void acceptsAnOperatorWhateverItsCaseOrSpacing() {
        assertThat(SearchSqlValidator.isKnownOperator("like")).isTrue();
        assertThat(SearchSqlValidator.isKnownOperator("Not   Like")).isTrue();
        assertThat(SearchSqlValidator.isKnownOperator("\tis\nnot  null ")).isTrue();
    }

    @Test
    public void returnsAKnownOperatorExactlyAsWritten() {
        // Rendering code compares against forms such as " IS ", and stored searches are written back out, so the
        // check must not rewrite what it was given.
        assertThat(SearchSqlValidator.requireKnownOperator(" IS ")).isEqualTo(" IS ");
        assertThat(SearchSqlValidator.requireKnownOperator(null)).isNull();
    }

    @Test
    public void refusesAnOperatorThatCarriesSql() {
        for (final String operator : new String[]{
                "= x AND y =",
                "= 1 x",
                "=1;2",
                "IS NOT NULL x",
                "LIKE '%' OR name",
                "IN (1) x",
                "= /**/",
                "||",
                "ISNULL",
                "~"}) {
            assertThat(SearchSqlValidator.isKnownOperator(operator)).as("operator [%s]", operator).isFalse();
            assertThatThrownBy(() -> SearchSqlValidator.requireKnownOperator(operator)).isInstanceOf(InvalidSearchException.class);
        }
    }

    @Test
    public void recognisesNumbers() {
        for (final String number : new String[]{"0", "42", "-7", "+7", "3.14", ".5", "5.", "1e5", "1.5E-10", " 12 ", "007"}) {
            assertThat(SearchSqlValidator.isNumericLiteral(number)).as("number [%s]", number).isTrue();
        }
        assertThat(SearchSqlValidator.requireNumericLiteral(" 12 ")).isEqualTo("12");
    }

    @Test
    public void refusesAnythingElseWhereANumberIsNeeded() {
        for (final String value : new String[]{
                "999999 x",
                "0 x(1)",
                "1;2",
                "1-",
                "1/**/",
                "(1)",
                "1,2",
                "0x1F",
                "1e",
                "abc",
                "*",
                "",
                "   ",
                null}) {
            assertThat(SearchSqlValidator.isNumericLiteral(value)).as("value [%s]", value).isFalse();
            assertThatThrownBy(() -> SearchSqlValidator.requireNumericLiteral(value)).isInstanceOf(InvalidSearchException.class);
        }
    }

    @Test
    public void recognisesNullTests() {
        // The forms the search page and XdatCriteria produce.
        assertThat(SearchSqlValidator.isNullTest(" IS ", " NULL")).isTrue();
        assertThat(SearchSqlValidator.isNullTest(" IS ", " NOT NULL")).isTrue();
        assertThat(SearchSqlValidator.isNullTest(" IS NOT ", " NULL")).isTrue();
        assertThat(SearchSqlValidator.isNullTest("IS NULL", null)).isTrue();
        assertThat(SearchSqlValidator.isNullTest("is not null", "")).isTrue();

        assertThat(SearchSqlValidator.isNullTest("=", "NULL")).isFalse();
        assertThat(SearchSqlValidator.isNullTest(" IS ", "NULL x")).isFalse();
        assertThat(SearchSqlValidator.isNullTest(" IS ", "(1) IS NULL")).isFalse();
    }

    @Test
    public void anUnformattedNullTestKeepsItsValueAsWritten() {
        assertThat(SearchSqlValidator.plainValueOfUnformattedCriterion(" IS ", " NULL")).isNull();
        assertThat(SearchSqlValidator.plainValueOfUnformattedCriterion(" IS NOT ", " NULL")).isNull();
    }

    @Test
    public void anUnformattedNumberOrQuotedStringBecomesAnOrdinaryValue() {
        assertThat(SearchSqlValidator.plainValueOfUnformattedCriterion("=", " 42 ")).isEqualTo("42");
        assertThat(SearchSqlValidator.plainValueOfUnformattedCriterion("=", "'CONTROL'")).isEqualTo("CONTROL");
        assertThat(SearchSqlValidator.plainValueOfUnformattedCriterion("LIKE", "'%abc%'")).isEqualTo("%abc%");
        // A quote mark doubled inside the literal is one quote mark in the value.
        assertThat(SearchSqlValidator.plainValueOfUnformattedCriterion("=", "'it''s'")).isEqualTo("it's");
        assertThat(SearchSqlValidator.plainValueOfUnformattedCriterion("=", "'O''Brien'")).isEqualTo("O'Brien");
    }

    @Test
    public void anyOtherUnformattedValueIsRefused() {
        for (final String value : new String[]{
                "1 x",
                "'a' x 'b'",
                "(1)",
                "NOW() - INTERVAL '30 days'",
                "name",
                null}) {
            assertThatThrownBy(() -> SearchSqlValidator.plainValueOfUnformattedCriterion("=", value))
                    .as("value [%s]", value)
                    .isInstanceOf(InvalidSearchException.class);
        }
    }

    @Test
    public void aValueInsideAStringHasItsQuotesDoubled() {
        final String subquery = "SELECT id FROM xnat_subjectData WHERE project='@WHERE' OR label LIKE LOWER('%@WHERE%')";

        assertThat(SearchSqlValidator.substituteValue(subquery, "@WHERE", "Study_01"))
                .isEqualTo("SELECT id FROM xnat_subjectData WHERE project='Study_01' OR label LIKE LOWER('%Study_01%')");

        // A value with quote marks in it stays inside the string.
        assertThat(SearchSqlValidator.substituteValue(subquery, "@WHERE", "o'brien"))
                .isEqualTo("SELECT id FROM xnat_subjectData WHERE project='o''brien' OR label LIKE LOWER('%o''brien%')");
    }

    @Test
    public void aBarePlaceholderTakesOnlyANumber() {
        final String subquery = "SELECT tag FROM xdat_userGroup grp WHERE map.groups_groupid_xdat_user_xdat_user_id=@WHERE";

        assertThat(SearchSqlValidator.substituteValue(subquery, "@WHERE", "17"))
                .isEqualTo("SELECT tag FROM xdat_userGroup grp WHERE map.groups_groupid_xdat_user_xdat_user_id=17");

        assertThatThrownBy(() -> SearchSqlValidator.substituteValue(subquery, "@WHERE", "17 x"))
                .isInstanceOf(InvalidSearchException.class);
        assertThatThrownBy(() -> SearchSqlValidator.substituteValue(subquery, "@WHERE", "(1)"))
                .isInstanceOf(InvalidSearchException.class);
    }

    @Test
    public void eachPlaceholderIsTreatedByWhereItSits() {
        // A quoted placeholder followed by a bare one: the quote marks around the first must not make the second
        // look as if it were inside a string, even after a value with a quote mark has gone into the first.
        final String subquery = "SELECT x FROM t WHERE a='@WHERE0' AND b=@WHERE1";

        final String first = SearchSqlValidator.substituteValue(subquery, "@WHERE0", "o'brien");
        assertThat(first).isEqualTo("SELECT x FROM t WHERE a='o''brien' AND b=@WHERE1");
        assertThat(SearchSqlValidator.substituteValue(first, "@WHERE1", "5")).isEqualTo("SELECT x FROM t WHERE a='o''brien' AND b=5");
        assertThatThrownBy(() -> SearchSqlValidator.substituteValue(first, "@WHERE1", "5 x")).isInstanceOf(InvalidSearchException.class);
    }

    @Test
    public void aTemplateWithoutThePlaceholderIsLeftAlone() {
        assertThat(SearchSqlValidator.substituteValue("SELECT 1", "@WHERE", "anything")).isEqualTo("SELECT 1");
        assertThat(SearchSqlValidator.substituteValue(null, "@WHERE", "anything")).isNull();
    }

    @Test
    public void anIdListAlreadyInTheQuotedFormIsKept() {
        // The form XNAT writes and stores, and the same literal with its items written bare.
        for (final String values : new String[]{"'{\"XNAT_E00001\",\"XNAT_E00002\"}'", "'{\"one value\"}'", "'{}'", "'{XNAT_E00001, XNAT_E00002}'"}) {
            assertThat(SearchSqlValidator.inClauseValues(values)).as("values [%s]", values).isEqualTo(values);
        }
    }

    @Test
    public void aPlainIdListIsWrittenInTheQuotedForm() {
        assertThat(SearchSqlValidator.inClauseValues("John,Jane")).isEqualTo("'{\"John\",\"Jane\"}'");
        assertThat(SearchSqlValidator.inClauseValues(" a , b\r\nc d ")).isEqualTo("'{\"a\",\"b\",\"c\",\"d\"}'");
        assertThat(SearchSqlValidator.inClauseValues("'a','b'")).isEqualTo("'{\"a\",\"b\"}'");
        assertThat(SearchSqlValidator.inClauseValues("")).isEqualTo("'{}'");
        assertThat(SearchSqlValidator.inClauseValues(null)).isEqualTo("'{}'");
    }

    @Test
    public void anythingElseInAnIdListEndsUpInsideTheQuotedLiteral() {
        for (final String values : new String[]{
                "x(1)::y",
                "'{\"a\"}') x (1",
                "'{\"a\"}') x (",
                "a\\",
                "'{\"a\\\"}'",
                "5000, 10000"}) {
            final String result = SearchSqlValidator.inClauseValues(values);
            // A single quoted literal: quotes only at the two ends, no backslash, and each item between double quotes.
            assertThat(result).as("values [%s]", values).matches("'\\{(\"[^\"'\\\\]*\"(,\"[^\"'\\\\]*\")*)?}'");
        }
    }
}
