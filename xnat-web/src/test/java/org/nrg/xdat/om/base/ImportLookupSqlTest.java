/*
 * web: org.nrg.xdat.om.base.ImportLookupSqlTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.om.base;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests the two lookups an import runs to turn a subject or session label from the imported document into an ID. The
 * label and the project are bound as parameters, never written into the statement.
 */
public class ImportLookupSqlTest {
    private static final String HOSTILE_PROJECT = "P'x";
    private static final String HOSTILE_LABEL   = "S'x";

    private MockedStatic<XDAT>         _xdat;
    private NamedParameterJdbcTemplate _jdbc;

    @Before
    public void setUp() {
        _jdbc = mock(NamedParameterJdbcTemplate.class);
        when(_jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(String.class))).thenReturn(Collections.<String>emptyList());
        _xdat = mockStatic(XDAT.class);
        _xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(_jdbc);
    }

    @After
    public void tearDown() {
        _xdat.close();
    }

    @Test
    public void theSubjectLookupBindsTheLabelAndTheProject() {
        final BaseXnatImagesessiondata session = mock(BaseXnatImagesessiondata.class, CALLS_REAL_METHODS);
        doReturn(HOSTILE_LABEL).when(session).getSubjectId();
        doReturn(HOSTILE_PROJECT).when(session).getProject();

        assertThat(session.validateSubjectId()).isFalse();

        assertNothingFromTheDocumentIsInTheSql(3);
    }

    @Test
    public void theSessionLookupBindsTheLabelAndTheProject() {
        final BaseXnatImageassessordata assessor = mock(BaseXnatImageassessordata.class, CALLS_REAL_METHODS);
        doReturn(HOSTILE_LABEL).when(assessor).getImagesessionId();
        doReturn(HOSTILE_PROJECT).when(assessor).getProject();

        assertThat(assessor.validateSessionId()).isFalse();

        assertNothingFromTheDocumentIsInTheSql(3);
    }

    @Test
    public void aSubjectFoundByItsLabelBecomesTheSubjectOfTheSession() {
        final BaseXnatImagesessiondata session = mock(BaseXnatImagesessiondata.class, CALLS_REAL_METHODS);
        doReturn("Subject_01").when(session).getSubjectId();
        doReturn("PROJECT").when(session).getProject();
        when(_jdbc.queryForList(eq("SELECT id FROM xnat_subjectdata WHERE label = :name AND project = :project"), any(SqlParameterSource.class), eq(String.class))).thenReturn(Collections.singletonList("XNAT_S00042"));

        assertThat(session.validateSubjectId()).isTrue();

        verify(session).setSubjectId("XNAT_S00042");
    }

    private void assertNothingFromTheDocumentIsInTheSql(final int expectedQueries) {
        final ArgumentCaptor<String>             sql        = ArgumentCaptor.forClass(String.class);
        final ArgumentCaptor<SqlParameterSource> parameters = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(_jdbc, atLeastOnce()).queryForList(sql.capture(), parameters.capture(), eq(String.class));

        final List<String> statements = sql.getAllValues();
        assertThat(statements).hasSize(expectedQueries);
        for (final String statement : statements) {
            assertThat(statement).doesNotContain("'").doesNotContain(HOSTILE_LABEL).contains(":name");
        }
        // The values travel beside the statement, exactly as they were in the document.
        for (final SqlParameterSource source : parameters.getAllValues()) {
            assertThat(source.getValue("name")).isEqualTo(HOSTILE_LABEL);
        }
        assertThat(parameters.getAllValues().get(1).getValue("project")).isEqualTo(HOSTILE_PROJECT);
        assertThat(parameters.getAllValues().get(2).getValue("project")).isEqualTo(HOSTILE_PROJECT);
    }
}
