/*
 * web: org.nrg.xdat.om.base.SubjectLabelLookupTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.om.base;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.XnatSubjectdata;
import org.nrg.xdat.om.base.auto.AutoXnatSubjectdata;
import org.nrg.xft.security.UserI;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests the lookup of a subject by its label in a project, ignoring case. The label is the primary label or the label
 * the subject has in a project it is shared into. The project and the label are bound, and when labels that differ
 * only in case both match, the first is used.
 */
public class SubjectLabelLookupTest {
    @Test
    public void theProjectAndTheLabelAreBoundInLowerCase() {
        final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(String.class))).thenReturn(Collections.emptyList());
        try (final MockedStatic<XDAT> xdat = mockStatic(XDAT.class)) {
            xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(jdbc);

            assertThat(BaseXnatSubjectdata.GetSubjectByProjectIdentifierCaseInsensitive("Study'X", "O'Brien_01", null, false)).isNull();
        }

        // Both tables are searched, the primary labels first.
        final ArgumentCaptor<String>             sql        = ArgumentCaptor.forClass(String.class);
        final ArgumentCaptor<SqlParameterSource> parameters = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc, times(2)).queryForList(sql.capture(), parameters.capture(), eq(String.class));
        assertThat(sql.getAllValues().get(0)).contains("xnat_subjectdata");
        assertThat(sql.getAllValues().get(1)).contains("xnat_projectParticipant");
        for (final String statement : sql.getAllValues()) {
            assertThat(statement).doesNotContain("'").contains("LOWER(project) = :project").contains("LOWER(label) = :label");
        }
        for (final SqlParameterSource source : parameters.getAllValues()) {
            assertThat(source.getValue("project")).isEqualTo("study'x");
            assertThat(source.getValue("label")).isEqualTo("o'brien_01");
        }
    }

    @Test
    public void theFirstSubjectIsUsedWhenLabelsDifferOnlyInCase() {
        final NamedParameterJdbcTemplate jdbc    = mock(NamedParameterJdbcTemplate.class);
        final XnatSubjectdata            subject = mock(XnatSubjectdata.class);
        final UserI                      user    = mock(UserI.class);
        when(jdbc.queryForList(contains("xnat_subjectdata"), any(SqlParameterSource.class), eq(String.class))).thenReturn(Arrays.asList("XNAT_S00001", "XNAT_S00002"));
        try (final MockedStatic<XDAT> xdat = mockStatic(XDAT.class);
             final MockedStatic<AutoXnatSubjectdata> subjects = mockStatic(AutoXnatSubjectdata.class)) {
            xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(jdbc);
            subjects.when(() -> AutoXnatSubjectdata.getXnatSubjectdatasById("XNAT_S00001", user, true)).thenReturn(subject);

            assertThat(BaseXnatSubjectdata.GetSubjectByProjectIdentifierCaseInsensitive("Study", "Subject_01", user, true)).isSameAs(subject);
        }
        verify(jdbc, times(1)).queryForList(anyString(), any(SqlParameterSource.class), eq(String.class));
    }

    @Test
    public void aLabelInAProjectTheSubjectIsSharedIntoIsFoundToo() {
        final NamedParameterJdbcTemplate jdbc    = mock(NamedParameterJdbcTemplate.class);
        final XnatSubjectdata            subject = mock(XnatSubjectdata.class);
        when(jdbc.queryForList(contains("xnat_subjectdata"), any(SqlParameterSource.class), eq(String.class))).thenReturn(Collections.emptyList());
        when(jdbc.queryForList(contains("xnat_projectParticipant"), any(SqlParameterSource.class), eq(String.class))).thenReturn(Collections.singletonList("XNAT_S00003"));
        try (final MockedStatic<XDAT> xdat = mockStatic(XDAT.class);
             final MockedStatic<AutoXnatSubjectdata> subjects = mockStatic(AutoXnatSubjectdata.class)) {
            xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(jdbc);
            subjects.when(() -> AutoXnatSubjectdata.getXnatSubjectdatasById("XNAT_S00003", null, false)).thenReturn(subject);

            assertThat(BaseXnatSubjectdata.GetSubjectByProjectIdentifierCaseInsensitive("Study", "visit 2 (repeat)", null, false)).isSameAs(subject);
        }
    }
}
