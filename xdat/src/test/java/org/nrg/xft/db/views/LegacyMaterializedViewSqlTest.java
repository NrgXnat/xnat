/*
 * core: org.nrg.xft.db.views.LegacyMaterializedViewSqlTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.db.views;

import org.junit.Test;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xft.security.UserI;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

/**
 * Tests the parts of a cached search's SQL that come from a request: the sort column and direction, the column whose
 * values are listed, and filter values. A sort direction has to be ASC or DESC, a column has to be one the view has,
 * and a filter value stays inside its quotes.
 */
public class LegacyMaterializedViewSqlTest {
    @Test
    public void theSortDirectionIsAscOrDesc() {
        assertThat(LegacyMaterializedViewImpl.requireSortOrder("asc")).isEqualTo("ASC");
        assertThat(LegacyMaterializedViewImpl.requireSortOrder(" DESC ")).isEqualTo("DESC");
        assertThat(LegacyMaterializedViewImpl.requireSortOrder("")).isEmpty();
        assertThat(LegacyMaterializedViewImpl.requireSortOrder(null)).isEmpty();
    }

    @Test
    public void anyOtherSortDirectionIsRefused() {
        for (final String sortOrder : new String[]{
                "label DESC",
                "ASC, label",
                "DESC;2",
                "ASC-",
                "NULLS FIRST",
                "x"}) {
            assertThatThrownBy(() -> LegacyMaterializedViewImpl.requireSortOrder(sortOrder))
                    .as("sort order [%s]", sortOrder)
                    .isInstanceOf(InvalidSearchException.class);
        }
    }

    @Test
    public void aColumnHasToBeOneTheViewHas() throws Exception {
        final LegacyMaterializedViewImpl view = spy(new LegacyMaterializedViewImpl(mock(UserI.class)));
        doReturn(Arrays.asList("subject_label", "age", "key")).when(view).getColumnNames();

        assertThat(view.requireColumn("subject_label")).isEqualTo("subject_label");
        // Column names are matched without regard to case, as the query lower-cases them.
        assertThat(view.requireColumn("Subject_Label")).isEqualTo("subject_label");

        for (final String column : new String[]{
                "age, key",
                "(1)",
                "subject_label desc, key",
                "no_such_column",
                "",
                null}) {
            assertThatThrownBy(() -> view.requireColumn(column)).as("column [%s]", column).isInstanceOf(InvalidSearchException.class);
        }
    }

    @Test
    public void aSortMayNameSeveralColumnsSeparatedByCommas() throws Exception {
        final LegacyMaterializedViewImpl view = spy(new LegacyMaterializedViewImpl(mock(UserI.class)));
        doReturn(Arrays.asList("subject_label", "date", "key")).when(view).getColumnNames();

        assertThat(view.orderBy("subject_label")).isEqualTo(" ORDER BY subject_label , key");
        assertThat(view.orderBy("subject_label DESC")).isEqualTo(" ORDER BY subject_label DESC, key");
        // The direction applies to the last column, as the clause was written before each column was checked.
        assertThat(view.orderBy("subject_label,date ASC")).isEqualTo(" ORDER BY subject_label, date ASC, key");
        assertThat(view.orderBy("Date,Subject_Label")).isEqualTo(" ORDER BY date, subject_label , key");

        for (final String sortBy : new String[]{
                "subject_label,no_such_column ASC",
                "subject_label,,date",
                ",date",
                "subject_label,",
                "subject_label, date",
                "subject_label,date sideways"}) {
            assertThatThrownBy(() -> view.orderBy(sortBy)).as("sort [%s]", sortBy).isInstanceOf(InvalidSearchException.class);
        }
    }

    @Test
    public void aLongColumnNameIsFoundByItsAliasWhicheverServerBuiltTheView() throws Exception {
        // A name over 63 characters has an alias worked out from the name, so this server finds the column of a view
        // that another server built, or that was built before a restart, without having made the alias itself.
        final LegacyMaterializedViewImpl view = spy(new LegacyMaterializedViewImpl(mock(UserI.class)));
        doReturn(Arrays.asList("subject_label", "df_alias_39c5fe29520e605c5c66f49e156e7497", "key")).when(view).getColumnNames();
        final String longName = "XNAT_QCMANUALASSESSORDATA_FIELD_MAP_XNAT_QCMANUALASSESSORDATA_FIELD_MAP_myvariablename";

        assertThat(view.requireColumn(longName)).isEqualTo("df_alias_39c5fe29520e605c5c66f49e156e7497");
        assertThat(view.requireColumn(longName.toLowerCase())).isEqualTo("df_alias_39c5fe29520e605c5c66f49e156e7497");
        // A long name the view has no column for is refused.
        assertThatThrownBy(() -> view.requireColumn("x".repeat(80) + "_never_seen_before")).isInstanceOf(InvalidSearchException.class);
    }

    @Test
    public void filterValuesStayInsideTheirQuotes() {
        assertThat(LegacyMaterializedViewImpl.buildComparison("project", "Study_01")).contains("project IN ('Study_01')");

        final String withQuote = LegacyMaterializedViewImpl.buildComparison("project", "o'brien");
        assertThat(withQuote).contains("'o''brien'").doesNotContain("'o'brien'");

        // A value the caller wrapped in quotes is cleaned between them: a lone quote mark inside is doubled, so
        // the value cannot end the string early.
        final String quoted = LegacyMaterializedViewImpl.buildComparison("project", "'a') x ('b'");
        assertThat(quoted).contains("project IN ('a'') x (''b')");
    }

    @Test
    public void rangeAndComparisonFilterValuesAreCleanedToo() {
        assertThat(LegacyMaterializedViewImpl.buildComparison("age", ">=5'x")).contains("age >= '5''x'");
        assertThat(LegacyMaterializedViewImpl.buildComparison("age", "1-2'x")).contains("BETWEEN '1' AND '2''x'");
    }
}
