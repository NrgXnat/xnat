/*
 * core: org.nrg.xdat.turbine.modules.actions.SearchAInvalidSearchMessageTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.turbine.modules.actions;

import org.junit.Test;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xft.search.SearchSqlValidator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * Checks the message a search page shows when a search is refused. The refusal quotes part of the search, and the
 * error page writes the message out as markup, so the quoted part is escaped.
 */
public class SearchAInvalidSearchMessageTest {
    @Test
    public void theQuotedPartOfTheSearchIsShownAsText() {
        final InvalidSearchException refusal = catchThrowableOfType(() -> SearchSqlValidator.requireKnownOperator("<tag>x</tag>"), InvalidSearchException.class);
        assertThat(refusal).isNotNull();

        final String message = SearchA.invalidSearchMessage(refusal);

        assertThat(message).startsWith("You specified an invalid search condition: ").doesNotContain("<").doesNotContain(">").contains("&lt;tag&gt;x&lt;/tag&gt;");
    }

    @Test
    public void anOrdinaryReasonReadsAsBefore() {
        assertThat(SearchA.invalidSearchMessage(new InvalidSearchException("The sort order must be ASC or DESC."))).isEqualTo("You specified an invalid search condition: The sort order must be ASC or DESC.");
    }
}
