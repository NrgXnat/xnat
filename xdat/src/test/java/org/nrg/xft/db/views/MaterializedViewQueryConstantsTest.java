/*
 * core: org.nrg.xft.db.views.MaterializedViewQueryConstantsTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.db.views;

import org.junit.Test;
import org.nrg.xft.db.views.service.MaterializedViewManager;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that the query constants a plugin may use keep the text they had, alongside the bound queries XNAT runs.
 *
 * <p>These constants are public. A plugin built against an earlier release carries its own copy of the text, because
 * the compiler writes the value of a constant into the code that reads it, so changing the value here only reaches a
 * plugin when it is rebuilt. One rebuilt against a value holding <b>?</b> would fill it in the way it always has and
 * send a question mark to the database, so the old text stays under its old name and the bound queries have names of
 * their own.</p>
 */
@SuppressWarnings("deprecation")
public class MaterializedViewQueryConstantsTest {
    @Test
    public void theOldConstantsStillHoldTheTextAPluginFillsIn() {
        assertThat(MaterializedViewManager.QUERY_GET_USER_VIEWS).contains("username = '%s'");
        assertThat(MaterializedViewManager.QUERY_GET_USER_VIEWS_BY_ID).contains("search_id = '%s'").contains("username='%s'");
        assertThat(MaterializedViewManager.QUERY_GET_MATERIALIZED_VIEW).contains("table_name = '%s'");
    }

    @Test
    public void theQueriesXnatRunsBindTheirValues() {
        assertThat(MaterializedViewManager.QUERY_GET_USER_VIEWS_BOUND).contains("username = ?").doesNotContain("%s");
        assertThat(MaterializedViewManager.QUERY_GET_USER_VIEWS_BY_ID_BOUND).contains("search_id = ?").contains("username = ?").doesNotContain("%s");
        assertThat(MaterializedViewManager.QUERY_GET_MATERIALIZED_VIEW_BOUND).contains("table_name = ?").doesNotContain("%s");
    }
}
