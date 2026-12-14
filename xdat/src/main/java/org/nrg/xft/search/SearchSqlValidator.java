/*
 * core: org.nrg.xft.search.SearchSqlValidator
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.search;

import org.apache.commons.lang3.StringUtils;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xft.utils.XftStringUtils;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks the parts of a search criterion that go into SQL text without quotes around them: the comparison operator,
 * and the value when the field is numeric.
 *
 * <p>XFT builds search SQL as text. A quoted value is safe once its quotes are doubled, but an operator and an
 * unquoted value are read by the database as SQL, so each has to be one of a known set of harmless forms. A criterion
 * can come from a stored-search document or request parameters, so neither can be trusted to be what the search page
 * would have sent.</p>
 */
public final class SearchSqlValidator {
    private SearchSqlValidator() {
    }

    /**
     * The comparison operators a criterion may use, upper case with single spaces. The first rows are the ones XNAT's
     * own pages and code produce. The last row holds standard relatives that a hand-written stored search might use.
     * The empty operator is used by code that puts a whole test such as {@code IS NULL} in the value.
     */
    private static final Set<String> OPERATORS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "", "=", "!=", "<", "<=", ">", ">=",
            "LIKE", "NOT LIKE", "IN", "BETWEEN",
            "IS", "IS NOT", "IS NULL", "IS NOT NULL",
            "<>", "ILIKE", "NOT ILIKE", "NOT IN", "NOT BETWEEN", "IS DISTINCT FROM", "IS NOT DISTINCT FROM")));

    private static final Set<String> NULL_TEST_OPERATORS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "IS", "IS NOT", "IS NULL", "IS NOT NULL")));

    private static final Set<String> NULL_TEST_VALUES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "", "NULL", "NOT NULL")));

    /**
     * The ways a criteria set may join its clauses. The set's method goes into the SQL between them, so it is read
     * as SQL and has to be one of these. The empty join is allowed because a set with one criterion never writes
     * one, and a stored search may leave the attribute out.
     */
    private static final Set<String> JOIN_TYPES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "", "AND", "OR")));

    private static final Pattern WHITESPACE      = Pattern.compile("\\s+");
    private static final Pattern NUMERIC_LITERAL = Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");
    private static final Pattern QUOTED_LITERAL  = Pattern.compile("'(?:[^']|'')*'");

    /**
     * Puts an operator in the form the list of known operators uses: trimmed, upper case, with each run of white
     * space reduced to one space. Stored searches hold operators such as {@code " IS "} and {@code "like"}.
     *
     * @param operator The operator as written.
     *
     * @return The operator in standard form. A null operator becomes the empty string.
     */
    public static String normalizeOperator(final String operator) {
        return operator == null ? "" : WHITESPACE.matcher(operator.trim()).replaceAll(" ").toUpperCase(Locale.ROOT);
    }

    /**
     * Tests whether an operator is one a criterion may use.
     *
     * @param operator The operator as written.
     *
     * @return <b>true</b> if the operator is known, <b>false</b> otherwise.
     */
    public static boolean isKnownOperator(final String operator) {
        return OPERATORS.contains(normalizeOperator(operator));
    }

    /**
     * Returns the operator unchanged if it is one a criterion may use.
     *
     * @param operator The operator as written.
     *
     * @return The operator, exactly as it was passed.
     *
     * @throws InvalidSearchException When the operator is not known.
     */
    public static String requireKnownOperator(final String operator) {
        if (!isKnownOperator(operator)) {
            throw new InvalidSearchException("The comparison \"" + StringUtils.abbreviate(operator, 40) + "\" is not one a search can use.");
        }
        return operator;
    }

    /**
     * Returns the join unchanged if a criteria set may use it to join its clauses.
     *
     * @param join The join as written.
     *
     * @return The join, exactly as it was passed.
     *
     * @throws InvalidSearchException When the join is neither AND nor OR.
     */
    public static String requireJoinType(final String join) {
        if (!JOIN_TYPES.contains(normalizeOperator(join))) {
            throw new InvalidSearchException("The join \"" + StringUtils.abbreviate(join, 40) + "\" is not one a search can use.");
        }
        return join;
    }

    /**
     * Tests whether an operator and value together are a test for null, such as {@code IS} with {@code NULL} or
     * {@code IS NOT NULL} with no value. These are the only criteria XNAT itself stores with their value marked to go
     * into the SQL as written.
     *
     * @param operator The operator as written.
     * @param value    The value as written.
     *
     * @return <b>true</b> if the pair is a null test, <b>false</b> otherwise.
     */
    public static boolean isNullTest(final String operator, final String value) {
        return NULL_TEST_OPERATORS.contains(normalizeOperator(operator)) && NULL_TEST_VALUES.contains(normalizeOperator(value));
    }

    /**
     * Tests whether a value is a plain number: optional sign, digits with an optional decimal point, optional
     * exponent. White space around it is allowed.
     *
     * @param value The value to test.
     *
     * @return <b>true</b> if the value is a number, <b>false</b> otherwise.
     */
    public static boolean isNumericLiteral(final String value) {
        return value != null && NUMERIC_LITERAL.matcher(value.trim()).matches();
    }

    /**
     * Returns the value, trimmed, if it is a plain number.
     *
     * @param value The value to test.
     *
     * @return The trimmed value.
     *
     * @throws InvalidSearchException When the value is not a number.
     */
    public static String requireNumericLiteral(final String value) {
        if (!isNumericLiteral(value)) {
            throw new InvalidSearchException("The value \"" + StringUtils.abbreviate(value, 40) + "\" is not a number.");
        }
        return value.trim();
    }

    /**
     * Puts a value into a SQL template wherever a placeholder appears, in the form each place needs.
     *
     * <p>The display documents hold sub-queries with a placeholder for a value from the search, most often inside
     * a quoted string ({@code project='@WHERE'}, {@code LIKE '%@WHERE%'}) and in two cases bare
     * ({@code user_id=@WHERE}). Inside a string the value has its quote marks doubled, so it stays one string. Bare,
     * it must be a number. Which case applies is read from the template: a placeholder with an odd number of quote
     * marks before it is inside a string.</p>
     *
     * @param template    The SQL with placeholders in it. This comes from a display document, not from a request.
     * @param placeholder The placeholder to replace.
     * @param value       The value from the search.
     *
     * @return The SQL with every occurrence of the placeholder replaced.
     *
     * @throws InvalidSearchException When a bare placeholder is given a value that is not a number.
     */
    public static String substituteValue(final String template, final String placeholder, final String value) {
        if (StringUtils.isEmpty(template) || StringUtils.isEmpty(placeholder)) {
            return template;
        }
        final StringBuilder sql        = new StringBuilder(template.length() + 32);
        boolean             inString   = false;
        int                 copiedUpTo = 0;
        int                 found;
        while ((found = template.indexOf(placeholder, copiedUpTo)) != -1) {
            for (int index = copiedUpTo; index < found; index++) {
                if (template.charAt(index) == '\'') {
                    inString = !inString;
                }
            }
            sql.append(template, copiedUpTo, found);
            sql.append(inString ? XftStringUtils.CleanForSQLValue(StringUtils.defaultString(value)) : bareValue(value));
            copiedUpTo = found + placeholder.length();
        }
        return sql.append(template, copiedUpTo, template.length()).toString();
    }

    /**
     * The value for a placeholder that sits outside any quotes, where it is read as SQL rather than as text.
     *
     * <p>A number stands for itself. So does {@code NULL}: XNAT passes it for a sub-query field that was given no
     * value, and {@link org.nrg.xdat.search.DisplayCriteria} already writes it unquoted for the same reason.
     * Anything else would go into the statement as written, so it is refused.</p>
     *
     * @param value The value from the search.
     *
     * @return The value to write, which is a number or {@code NULL}.
     *
     * @throws InvalidSearchException When the value is neither.
     */
    private static String bareValue(final String value) {
        return "NULL".equalsIgnoreCase(StringUtils.trimToEmpty(value)) ? "NULL" : requireNumericLiteral(value);
    }

    /**
     * Works out what to do with a stored-search criterion whose value is marked to go into the SQL as written.
     *
     * <p>Only a null test keeps that treatment. A number or a simple quoted string means the same thing either way,
     * so it is handed back as an ordinary value, without its quotes, for the usual formatting. Anything else is
     * refused: it would be run as SQL, and it can't be run as an ordinary value without changing what it means.</p>
     *
     * @param operator The operator as written.
     * @param value    The value as written.
     *
     * @return The value to use, or null if the criterion is a null test and its value should be left as written.
     *
     * @throws InvalidSearchException When the value is neither a null test, a number nor a simple quoted string.
     */
    public static String plainValueOfUnformattedCriterion(final String operator, final String value) {
        if (isNullTest(operator, value)) {
            return null;
        }
        final String trimmed = StringUtils.trimToEmpty(value);
        if (isNumericLiteral(trimmed)) {
            return trimmed;
        }
        if (QUOTED_LITERAL.matcher(trimmed).matches()) {
            // A quote mark doubled inside the literal is one quote mark in the value. The ordinary formatting
            // doubles it again.
            return StringUtils.replace(trimmed.substring(1, trimmed.length() - 1), "''", "'");
        }
        throw new InvalidSearchException("This search has a criterion whose value is marked to be used as SQL. Only tests for null can be stored that way.");
    }

    /**
     * Returns the values of an ID list in the form the search query uses: a quoted array literal such as
     * {@code '{"a","b"}'}. A value already in that form, as XNAT writes and stores it, is used as it is, and so is
     * one whose items are written without double quotes. Anything else is read as a list of values separated by commas,
     * line breaks or spaces, and written in that form.
     *
     * @param values The values as given.
     *
     * @return The quoted array literal.
     */
    public static String inClauseValues(final String values) {
        final String trimmed = StringUtils.trimToEmpty(values);
        return IN_CLAUSE_VALUES.matcher(trimmed).matches() ? trimmed : toInClauseValues(trimmed);
    }

    /**
     * Writes a list of values separated by commas, line breaks or spaces as a quoted array literal. Quote marks and
     * backslashes are dropped from the values, so the literal holds only plain text.
     *
     * @param values The values as given.
     *
     * @return The quoted array literal.
     */
    public static String toInClauseValues(final String values) {
        String list = StringUtils.defaultString(values);
        list = StringUtils.replace(list, "\r\n,", ",");
        list = StringUtils.replace(list, ",\r\n", ",");
        list = StringUtils.replaceChars(list, "\"'\\", "");
        list = StringUtils.replace(list, "\r\n", ",");

        final StringBuilder items = new StringBuilder();
        for (final String item : XftStringUtils.CommaDelimitedStringToArrayList(list)) {
            for (final String part : XftStringUtils.DelimitedStringToArrayList(item.trim(), " ")) {
                if (StringUtils.isNotBlank(part)) {
                    items.append(items.length() == 0 ? "" : ",").append('"').append(part.trim()).append('"');
                }
            }
        }
        return "'{" + items + "}'";
    }

    private static final String  IN_CLAUSE_ITEM   = "(?:\"[^\"'\\\\]*\"|[^\"'\\\\,{}\\s]+)";
    private static final Pattern IN_CLAUSE_VALUES = Pattern.compile("'\\{\\s*(?:" + IN_CLAUSE_ITEM + "\\s*(?:,\\s*" + IN_CLAUSE_ITEM + "\\s*)*)?}'");
}
