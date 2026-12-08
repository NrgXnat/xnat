/*
 * web: org.nrg.xnat.turbine.utils.ProjectAccessRequestTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine.utils;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.om.base.BaseXnatProjectdata;
import org.nrg.xdat.om.base.auto.AutoXnatProjectdata;
import org.nrg.xdat.security.UserGroupI;
import org.nrg.xdat.security.helpers.Groups;
import org.nrg.xft.event.EventUtils;
import org.nrg.xft.event.persist.PersistentWorkflowI;
import org.nrg.xft.exception.InvalidPermissionException;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.utils.WorkflowUtils;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link ProjectAccessRequest}: which lookups reach the database, which group a request's level can
 * name, and which requests the user they are for can accept.
 */
public class ProjectAccessRequestTest {
    private static final String GUID = "3f2504e0-4f89-41d3-9a0c-0305e82c3301";

    @Test
    public void requestByGuidReturnsNullForNonUuidWithoutQuerying() {
        // A PAR guid is a UUID, so anything else can't match a request. The lookup must not reach the database.
        try (final MockedStatic<XDAT> xdat = mockStatic(XDAT.class)) {
            final UserI user = mock(UserI.class);

            assertThat(ProjectAccessRequest.RequestPARByGUID(null, user)).isNull();
            assertThat(ProjectAccessRequest.RequestPARByGUID("", user)).isNull();
            assertThat(ProjectAccessRequest.RequestPARByGUID("not-a-guid", user)).isNull();
            assertThat(ProjectAccessRequest.RequestPARByGUID(GUID + "x", user)).isNull();
            assertThat(ProjectAccessRequest.RequestPARByGUID(GUID + "'", user)).isNull();

            xdat.verify(XDAT::getNamedParameterJdbcTemplate, never());
        }
    }

    @Test
    public void requestByGuidReturnsNullWhenLookupFailsWithoutUser() {
        // There is no database here, so the lookup fails. XnatAuthenticationFilter passes a null user, and the
        // failure must still come back as null rather than an exception.
        assertThat(ProjectAccessRequest.RequestPARByGUID(GUID, null)).isNull();
    }

    @Test
    public void lookupsByEmailAndProjectFailQuietlyWithoutADatabase() {
        // An address may hold an apostrophe. With no database it still has to come back empty and not throw.
        assertThat(ProjectAccessRequest.RequestPARsByUserEmail("first.o'surname@example.org", null)).isEmpty();
        assertThat(ProjectAccessRequest.RequestPARByUserProject(7, "Study'x", null)).isNull();
        assertThat(ProjectAccessRequest.RequestPARById(null, null)).isNull();
    }

    @Test
    public void aLevelNamesAGroupOnlyAmongTheProjectsOwnGroups() {
        final UserGroupI members = group("Study_member", "Study");
        final UserGroupI custom  = group("Study_readers", "Study");
        try (final MockedStatic<Groups> groups = mockStatic(Groups.class)) {
            groups.when(() -> Groups.getGroup("Study_member")).thenReturn(members);
            groups.when(() -> Groups.getGroup("Study_readers")).thenReturn(custom);

            // The short form the request page sends, the full ID, and a level in capitals.
            assertThat(ProjectAccessRequest.findProjectGroup("Study", "member")).isSameAs(members);
            assertThat(ProjectAccessRequest.findProjectGroup("Study", "Study_member")).isSameAs(members);
            assertThat(ProjectAccessRequest.findProjectGroup("Study", "MEMBER")).isSameAs(members);
            assertThat(ProjectAccessRequest.findProjectGroup("Study", "Study_readers")).isSameAs(custom);

            assertThat(ProjectAccessRequest.findProjectGroup("Study", "no-such-level")).isNull();
            assertThat(ProjectAccessRequest.findProjectGroup("Study", null)).isNull();
            assertThat(ProjectAccessRequest.findProjectGroup(null, "member")).isNull();
        }
    }

    @Test
    public void aLevelCannotNameASiteWideGroup() {
        final UserGroupI siteReaders = group("SITE_READERS", null);
        try (final MockedStatic<Groups> groups = mockStatic(Groups.class)) {
            groups.when(() -> Groups.getGroup("SITE_READERS")).thenReturn(siteReaders);

            assertThat(ProjectAccessRequest.findProjectGroup("Study", "SITE_READERS")).isNull();
            // A group whose ID starts with the project's ID is not the project's unless it is tagged with it.
            assertThat(ProjectAccessRequest.findProjectGroup("SITE", "SITE_READERS")).isNull();
            assertThat(ProjectAccessRequest.findProjectGroup("S", "SITE_READERS")).isNull();
        }
    }

    @Test
    public void aLevelCannotNameAnotherProjectsGroup() {
        final UserGroupI otherOwners = group("Other_owner", "Other");
        try (final MockedStatic<Groups> groups = mockStatic(Groups.class)) {
            groups.when(() -> Groups.getGroup("Other_owner")).thenReturn(otherOwners);

            assertThat(ProjectAccessRequest.findProjectGroup("Study", "Other_owner")).isNull();
            assertThat(ProjectAccessRequest.findProjectGroup("Other", "owner")).isSameAs(otherOwners);
        }
    }

    @Test
    public void anInvitationHasAnAddressAndAGuid() throws Exception {
        assertThat(invitation().isInvitation()).isTrue();
        assertThat(requestByUser().isInvitation()).isFalse();
    }

    @Test
    public void aRequestAUserFiledCannotBeAcceptedByThatUser() throws Exception {
        // A request that is not an invitation can't be accepted by the user it is for. Nothing may be saved or
        // looked up before the refusal.
        final ProjectAccessRequest request = requestByUser();
        final UserI                user    = mock(UserI.class);
        when(user.getID()).thenReturn(7);

        try (final MockedStatic<XDAT> xdat = mockStatic(XDAT.class)) {
            assertThatThrownBy(() -> request.process(user, true, EventUtils.TYPE.WEB_SERVICE, "", ""))
                    .isInstanceOf(InvalidPermissionException.class);

            xdat.verify(XDAT::getNamedParameterJdbcTemplate, never());
        }
        assertThat(request.getApproved()).isNull();
        assertThat(request.getApprovalDate()).isNull();
    }

    @Test
    public void anAccountWithAnotherAddressAcceptsOnlyTheInvitationItWasGiven() throws Exception {
        // Someone may accept an invitation, through its link, with an account that has another of their addresses.
        // The invitation is then set to the account's address. Other open invitations to the invited address are
        // not looked up: they are left for an account that has that address.
        final NamedParameterJdbcTemplate jdbc = acceptInvitationAs("another.address@example.org");

        final ArgumentCaptor<MapSqlParameterSource> saved = ArgumentCaptor.forClass(MapSqlParameterSource.class);
        verify(jdbc).update(startsWith("UPDATE xs_par_table"), saved.capture());
        assertThat(saved.getValue().getValue("email")).isEqualTo("another.address@example.org");
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    public void anAccountWithTheInvitedAddressAlsoProcessesTheOtherOpenInvitations() throws Exception {
        // The address is compared ignoring case, as it is when the invitation is accepted through /data/pars.
        final NamedParameterJdbcTemplate jdbc = acceptInvitationAs("Invited@Example.org");

        final ArgumentCaptor<SqlParameterSource> lookedUp = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc).query(contains("approval_date IS NULL"), lookedUp.capture(), ArgumentMatchers.<RowMapper<ProjectAccessRequest>>any());
        assertThat(lookedUp.getValue().getValue("email")).isEqualTo("invited@example.org");
    }

    /**
     * Accepts {@link #invitation()} as an account with the given address, with the project, its groups, the workflow
     * and the database mocked.
     *
     * @param email The account's address.
     *
     * @return The mocked database, to check what was saved and looked up.
     */
    private static NamedParameterJdbcTemplate acceptInvitationAs(final String email) throws Exception {
        final ProjectAccessRequest invitation = invitation();
        final UserI                user       = mock(UserI.class);
        when(user.getID()).thenReturn(7);
        when(user.getUsername()).thenReturn("a.user");
        when(user.getEmail()).thenReturn(email);

        final UserGroupI                 members = group("Study_member", "Study");
        final XnatProjectdata            project = mock(XnatProjectdata.class);
        final NamedParameterJdbcTemplate jdbc    = mock(NamedParameterJdbcTemplate.class);
        when(project.getId()).thenReturn("Study");
        when(project.getDisplayName()).thenReturn("Study");

        try (final MockedStatic<XDAT> xdat = mockStatic(XDAT.class);
             final MockedStatic<Groups> groups = mockStatic(Groups.class);
             final MockedStatic<AutoXnatProjectdata> projects = mockStatic(AutoXnatProjectdata.class);
             final MockedStatic<BaseXnatProjectdata> projectGroups = mockStatic(BaseXnatProjectdata.class);
             final MockedStatic<WorkflowUtils> workflows = mockStatic(WorkflowUtils.class)) {
            xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(jdbc);
            groups.when(() -> Groups.getGroup("Study_member")).thenReturn(members);
            groups.when(() -> Groups.addUserToGroup(eq("Study_member"), eq(user), eq(user), any())).thenReturn(members);
            projects.when(() -> AutoXnatProjectdata.getXnatProjectdatasById("Study", null, false)).thenReturn(project);
            projectGroups.when(() -> BaseXnatProjectdata.isGroupOfProject(members, "Study")).thenReturn(true);
            projectGroups.when(() -> BaseXnatProjectdata.getProjectByIDorAlias("Study", user, false)).thenReturn(project);
            workflows.when(() -> WorkflowUtils.getOrCreateWorkflowData(any(), eq(user), anyString(), anyString(), anyString(), any())).thenReturn(mock(PersistentWorkflowI.class));

            assertThat(invitation.process(user, true, EventUtils.TYPE.WEB_FORM, "", "")).containsExactly("Study");

            groups.verify(() -> Groups.addUserToGroup(eq("Study_member"), eq(user), eq(user), any()));
        }
        assertThat(invitation.getApproved()).isTrue();
        return jdbc;
    }

    // The columns are those of QUERY_GET_PAR_WHERE: par_id, proj_id, level, create_date, user_id, approval_date,
    // approved, approver_id, user_string, email, guid.
    private static ProjectAccessRequest invitation() throws Exception {
        return new ProjectAccessRequest(new Object[]{12, "Study", "Study_member", new Date(), null, null, null, 3, null, "invited@example.org", GUID});
    }

    private static ProjectAccessRequest requestByUser() throws Exception {
        return new ProjectAccessRequest(new Object[]{13, "Study", "member", new Date(), 7, null, null, null, "A User(a.user@example.org)", null, null});
    }

    private static UserGroupI group(final String id, final String tag) {
        final UserGroupI group = mock(UserGroupI.class);
        when(group.getId()).thenReturn(id);
        when(group.getTag()).thenReturn(tag);
        return group;
    }
}
