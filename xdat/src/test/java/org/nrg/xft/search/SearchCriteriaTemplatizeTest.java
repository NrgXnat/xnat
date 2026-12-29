/*
 * core: org.nrg.xft.search.SearchCriteriaTemplatizeTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Types;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Before;
import org.junit.Test;
import org.nrg.xft.exception.InvalidValueException;

/**
 * {@link SearchCriteria#templatizeQuery(SQLClause.ValueTracker)} turns criterion values into prepared
 * statement parameters. Null tests must stay literal SQL: "col IS ?" is a syntax error in PostgreSQL,
 * which made XFTItem's duplicate lookup fail for any item with a null field.
 */
public class SearchCriteriaTemplatizeTest {
    private static final Pattern VARIABLE = Pattern.compile(Pattern.quote(SQLClause._OPEN) + "\\d+" + Pattern.quote(SQLClause._CLOSE));

    private QueryOrganizerI queryOrganizer;

    @Before
    public void setUp() throws Exception {
        queryOrganizer = mock(QueryOrganizerI.class);
        when(queryOrganizer.translateXMLPath(anyString())).thenAnswer(invocation -> {
            final String xmlPath = invocation.getArgument(0);
            return xmlPath.substring(xmlPath.lastIndexOf('/') + 1);
        });
    }

    @Test
    public void testIsNullLiteralOnStringFieldIsNotParameterized() throws Exception {
        final SQLClause.ValueTracker tracker = new SQLClause.ValueTracker();
        final SQLClause clause = criterion("customwebpage", "string", " IS ", "NULL").templatizeQuery(tracker);

        assertThat(clause.getSQLClause(queryOrganizer)).isEqualTo(" (customwebpage IS NULL OR customwebpage='')");
        assertThat(tracker.getValues()).isEmpty();
    }

    @Test
    public void testIsNullLiteralOnNonStringFieldIsNotParameterized() throws Exception {
        final SQLClause.ValueTracker tracker = new SQLClause.ValueTracker();
        final SQLClause clause = criterion("dependent", "integer", " IS ", "NULL").templatizeQuery(tracker);

        assertThat(clause.getSQLClause(queryOrganizer)).isEqualTo(" (dependent IS NULL) ");
        assertThat(tracker.getValues()).isEmpty();
    }

    @Test
    public void testIsNotNullComparisonWithoutValueIsNotParameterized() throws Exception {
        final SQLClause.ValueTracker tracker = new SQLClause.ValueTracker();
        final SQLClause clause = criterion("dependent", "integer", "IS NOT NULL", null).templatizeQuery(tracker);

        assertThat(clause.getSQLClause(queryOrganizer)).isEqualTo(" NOT(dependent IS NULL) ");
        assertThat(tracker.getValues()).isEmpty();
    }

    @Test
    public void testEveryFormOfANullTestIsRendered() throws Exception {
        for (final String[] form : new String[][]{{"IS", "NOT NULL"}, {"IS NOT", "NULL"}, {" is  not ", " null "}, {"IS NOT NULL", "NULL"}, {"IS", "not  null"}}) {
            assertThat(render("dependent", "integer", form[0], form[1])).as("%s %s", form[0], form[1]).isEqualTo(" NOT(dependent IS NULL) ");
        }
        for (final String[] form : new String[][]{{"IS NULL", null}, {"is", "null"}, {"IS NULL", ""}}) {
            assertThat(render("dependent", "integer", form[0], form[1])).as("%s %s", form[0], form[1]).isEqualTo(" (dependent IS NULL) ");
        }
    }

    @Test
    public void testANullTestNeverKeepsItsValue() throws Exception {
        final SQLClause clause = criterion("dependent", "integer", "IS NULL", "1) OR (1=1").templatizeQuery(new SQLClause.ValueTracker());

        assertThat(clause.getSQLClause(queryOrganizer)).isEqualTo(" (dependent IS NULL) ");
        assertThat(clause.getSQLClause(null)).isEqualTo(" (dependent IS NULL)");
    }

    @Test
    public void testANullDateIsNotParsed() throws Exception {
        final SearchCriteria criterion = criterion("launch_time", "dateTime", " IS ", "NULL");
        final SQLClause.ValueTracker tracker = new SQLClause.ValueTracker();

        assertThat(criterion.templatizeQuery(tracker).getSQLClause(queryOrganizer)).isEqualTo(" (launch_time IS NULL) ");
        assertThat(criterion.getValue()).isEqualTo("NULL");
        assertThat(tracker.getValues()).isEmpty();
    }

    @Test
    public void testBooleanIsBoundAsTheIntegerItIsStoredAs() throws Exception {
        final Object[][] cases = {{"true", 1}, {"TRUE", 1}, {"1", 1}, {"false", 0}, {"0", 0}};
        for (final Object[] each : cases) {
            final SQLClause.ValueTracker tracker = new SQLClause.ValueTracker();
            criterion("dependent", "boolean", "=", (String) each[0]).templatizeQuery(tracker);

            assertThat(tracker.getValues()).hasSize(1);
            final SQLClause.ParamValue parameter = tracker.getValues().values().iterator().next();
            assertThat(parameter.getValue()).isEqualTo(each[1]);
            assertThat(parameter.getType()).isEqualTo(Types.INTEGER);
        }
    }

    @Test
    public void testQuotesInAParameterAreNotDoubled() throws Exception {
        final SQLClause.ValueTracker tracker = new SQLClause.ValueTracker();
        criterion("description", "string", "=", "the subject's scan").templatizeQuery(tracker);

        assertThat(tracker.getValues().values().iterator().next().getValue()).isEqualTo("the subject's scan");
    }

    @Test
    public void testIsNotWithNotNullIsRefused() throws Exception {
        final SQLClause.ValueTracker tracker = new SQLClause.ValueTracker();
        for (final String[] form : new String[][]{{"IS NOT", "NOT NULL"}, {" is  not ", " not  null "}}) {
            final SearchCriteria criterion = criterion("customwebpage", "string", form[0], form[1]);
            assertThatThrownBy(() -> criterion.templatizeQuery(tracker)).isInstanceOf(InvalidValueException.class).hasMessageContaining("IS NOT");
        }
        assertThat(tracker.getValues()).isEmpty();
    }

    @Test
    public void testEqualsIsStillParameterized() throws Exception {
        final SQLClause.ValueTracker tracker = new SQLClause.ValueTracker();
        final SQLClause clause = criterion("name", "string", "=", "DicomToNifti").templatizeQuery(tracker);

        assertThat(clause.getSQLClause(queryOrganizer)).isEqualTo(" (name = " + SQLClause._OPEN + "0" + SQLClause._CLOSE + ")");
        assertThat(tracker.getValues()).hasSize(1);
        assertThat(tracker.getValues().get(SQLClause._OPEN + "0" + SQLClause._CLOSE).getValue()).isEqualTo("DicomToNifti");
    }

    @Test
    public void testMixedCollectionParameterizesOnlyValuesInOrder() throws Exception {
        final CriteriaCollection collection = new CriteriaCollection("AND");
        collection.add(criterion("stepid", "string", "=", "step1"));
        collection.add(criterion("dependent", "integer", " IS ", "NULL"));
        collection.add(criterion("name", "string", "=", "DicomToNifti"));
        collection.add(criterion("customwebpage", "string", " IS ", "NULL"));

        final SQLClause.ValueTracker tracker = new SQLClause.ValueTracker();
        final String sql = collection.templatizeQuery(tracker).getSQLClause(queryOrganizer);

        assertThat(sql).doesNotContainPattern("(?i)\\bIS\\s+" + Pattern.quote(SQLClause._OPEN));
        assertThat(sql).contains("dependent IS NULL").contains("customwebpage IS NULL");

        final Matcher matcher = VARIABLE.matcher(sql);
        final StringBuilder values = new StringBuilder();
        while (matcher.find()) {
            values.append(tracker.getValues().get(matcher.group()).getValue()).append(';');
        }
        assertThat(values.toString()).isEqualTo("step1;DicomToNifti;");
        assertThat(tracker.getValues()).hasSize(2);
    }

    private String render(final String field, final String type, final String comparison, final Object value) throws Exception {
        final SQLClause.ValueTracker tracker = new SQLClause.ValueTracker();
        final String sql = criterion(field, type, comparison, value).templatizeQuery(tracker).getSQLClause(queryOrganizer);
        assertThat(tracker.getValues()).isEmpty();
        return sql;
    }

    private static SearchCriteria criterion(final String field, final String type, final String comparison, final Object value) throws Exception {
        final SearchCriteria criteria = new SearchCriteria();
        criteria.setElementName("arc:pipelineData");
        criteria.setField_name(field);
        criteria.setCleanedType(type);
        criteria.setComparison_type(comparison);
        criteria.setValue(value);
        criteria.setOverrideFormatting(true);
        return criteria;
    }
}
