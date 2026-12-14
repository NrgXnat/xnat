/*
 * core: org.nrg.xft.search.CriteriaCollectionJoinTest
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests that a criteria set's join reaches the SQL only as AND or OR. The join is written between the set's
 * clauses, so a set carrying its own join - which is how a posted or a stored search arrives - would otherwise put
 * that text into the query as written.
 */
public class CriteriaCollectionJoinTest {
    @Test
    public void aCollectionJoinsItsClausesWithTheJoinItWasGiven() throws Exception {
        assertThat(clause("AND")).contains(" AND ");
        assertThat(clause("OR")).contains(" OR ");
    }

    @Test
    public void aCollectionRefusesAJoinThatIsNotAndOrOr() {
        for (final String join : new String[]{"AND (1) AND", "AND x AND", ") AND (", "OR x OR"}) {
            assertThatThrownBy(() -> new CriteriaCollection(join)).as("join [%s]", join)
                                                                  .isInstanceOf(InvalidSearchException.class);
        }
    }

    @Test
    public void setJoinTypeIsCheckedToo() {
        final CriteriaCollection collection = new CriteriaCollection("AND");
        assertThatThrownBy(() -> collection.setJoinType("AND x AND")).isInstanceOf(InvalidSearchException.class);
    }

    /** The SQL a two-criterion collection writes, so the join between them is visible. */
    private String clause(final String join) throws Exception {
        final QueryOrganizerI organizer = mock(QueryOrganizerI.class);
        when(organizer.translateXMLPath(anyString())).thenReturn("field_column");

        final CriteriaCollection collection = new CriteriaCollection(join);
        collection.add(criterion("a"));
        collection.add(criterion("b"));
        return collection.getSQLClause(organizer);
    }

    private SearchCriteria criterion(final String value) throws Exception {
        final SearchCriteria criteria = new SearchCriteria();
        criteria.setElementName("xnat:mrSessionData");
        criteria.setField_name("field_column");
        criteria.setCleanedType("string");
        criteria.setComparison_type("=");
        criteria.setValue(value);
        return criteria;
    }
}
