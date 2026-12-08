/*
 * web: org.nrg.xnat.restlet.extensions.WorkflowsRestletQueryTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.extensions;

import org.junit.Test;

import java.sql.Types;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the two pieces that keep request values out of the SQL the workflows listing builds. The <b>param_*</b> names
 * and values are bound, and each name in the <b>columns</b> list must be a plain identifier, since it becomes a column
 * alias.
 */
public class WorkflowsRestletQueryTest {
    @Test
    public void aBoundValueNeverBecomesPartOfTheSql() {
        final String quoted = "o'brien";

        final WorkflowsRestlet.Query query = new WorkflowsRestlet.Query();
        query.append("select w.id from wrk_workflowdata w where xp.name=").bind("subject").append(" and xp.parameter=").bind(quoted);

        assertThat(query.toString()).isEqualTo("select w.id from wrk_workflowdata w where xp.name=? and xp.parameter=?");
        assertThat(query.getValues()).hasSize(2);
        assertThat(query.getValues().get(0).getValue()).isEqualTo("subject");
        assertThat(query.getValues().get(1).getValue()).isEqualTo(quoted);
        assertThat(query.getValues().get(1).getType()).isEqualTo(Types.VARCHAR);
    }

    @Test
    public void valuesAreBoundInTheOrderTheyAppear() {
        final WorkflowsRestlet.Query query = new WorkflowsRestlet.Query();
        query.append("a=").bind("1").append(" and b in (").bind("2").append(", ").bind("3").append(")");

        assertThat(query.toString()).isEqualTo("a=? and b in (?, ?)");
        assertThat(query.getValues()).extracting(value -> value.getValue()).containsExactly("1", "2", "3");
    }

    @Test
    public void aColumnNameIsAPlainIdentifier() {
        for (final String name : new String[]{"subject", "scan_ids", "_private", "Param1", "a"}) {
            assertThat(WorkflowsRestlet.isColumnName(name)).as(name).isTrue();
        }
    }

    @Test
    public void anythingElseIsNotAColumnName() {
        for (final String name : new String[]{
                "x, y z",
                "x from wrk_workflowdata",
                "a b",
                "a-b",
                "1abc",
                "a.b",
                "\"quoted\"",
                "a'b",
                "",
                null,
                "a234567890123456789012345678901234567890123456789012345678901234"}) {
            assertThat(WorkflowsRestlet.isColumnName(name)).as("name [%s]", name).isFalse();
        }
    }
}
