/*
 * web: org.nrg.xnat.restlet.resources.TestProjectResourceDeleteFailure
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.resources;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.security.helpers.Permissions;
import org.nrg.xft.event.EventUtils;
import org.nrg.xft.event.persist.PersistentWorkflowI;
import org.nrg.xft.event.persist.PersistentWorkflowUtils;
import org.nrg.xft.exception.InvalidPermissionException;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.utils.WorkflowUtils;
import org.restlet.data.Request;
import org.restlet.data.Response;
import org.restlet.data.Status;
import org.springframework.test.util.ReflectionTestUtils;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** A refused project delete is a 403 with its reason; any other delete failure stays a 500. */
public class TestProjectResourceDeleteFailure {
    @Test
    public void aRefusalIsForbiddenWithItsReason() {
        // What BaseXnatProjectdata.delete throws when the user may not delete the project or the site prevents data deletion.
        final Status status = ProjectResource.deleteFailureStatus(new InvalidPermissionException("User cannot delete project:P1"));
        assertThat(status.getCode()).isEqualTo(Status.CLIENT_ERROR_FORBIDDEN.getCode());
        assertThat(status.getDescription()).isEqualTo(ProjectResource.DELETION_REFUSED_MESSAGE);
    }

    @Test
    public void anyOtherFailureIsAServerError() {
        assertThat(ProjectResource.deleteFailureStatus(new SQLException("connection lost"))).isEqualTo(Status.SERVER_ERROR_INTERNAL);
        assertThat(ProjectResource.deleteFailureStatus(new RuntimeException("unexpected"))).isEqualTo(Status.SERVER_ERROR_INTERNAL);
        assertThat(ProjectResource.deleteFailureStatus(new Exception())).isEqualTo(Status.SERVER_ERROR_INTERNAL);
    }

    @Test
    public void aSiteThatPreventsDeletionRefusesBeforeAWorkflowIsCreated() throws Exception {
        final Response response = delete(true, null);

        assertThat(response.getStatus().getCode()).isEqualTo(403);
        assertThat(response.getStatus().getDescription()).isEqualTo(ProjectResource.DELETION_DISABLED_MESSAGE);
        verify(project, never()).delete(anyBoolean(), any(), any());
        workflows.verifyNoInteractions();
    }

    @Test
    public void aDeleteThatIsRefusedLaterIsForbiddenToo() throws Exception {
        assertThat(delete(false, new InvalidPermissionException("User cannot delete project:P1")).getStatus().getCode()).isEqualTo(403);
        persistentWorkflows.verify(() -> PersistentWorkflowUtils.fail(any(), any()));
    }

    @Test
    public void aDeleteThatFailsIsAServerError() throws Exception {
        assertThat(delete(false, new SQLException("connection lost")).getStatus().getCode()).isEqualTo(500);
        persistentWorkflows.verify(() -> PersistentWorkflowUtils.fail(any(), any()));
    }

    @Test
    public void aDeleteThatSucceedsCompletesItsWorkflow() throws Exception {
        assertThat(delete(false, null).getStatus().isSuccess()).isTrue();
        persistentWorkflows.verify(() -> PersistentWorkflowUtils.complete(any(), any()));
    }

    private final XnatProjectdata project = mock(XnatProjectdata.class);

    private MockedStatic<WorkflowUtils>           workflows;
    private MockedStatic<PersistentWorkflowUtils> persistentWorkflows;

    @Before
    public void setUp() {
        workflows = mockStatic(WorkflowUtils.class);
        persistentWorkflows = mockStatic(PersistentWorkflowUtils.class);
        workflows.when(() -> WorkflowUtils.getOrCreateWorkflowData(any(), any(), anyString(), anyString(), anyString(), any())).thenReturn(mock(PersistentWorkflowI.class));
        workflows.clearInvocations();
    }

    @After
    public void tearDown() {
        persistentWorkflows.close();
        workflows.close();
    }

    private Response delete(final boolean prevented, final Exception failure) throws Exception {
        final UserI user = mock(UserI.class);
        when(user.getUsername()).thenReturn("owner");
        if (failure != null) {
            doThrow(failure).when(project).delete(anyBoolean(), any(), any());
        }
        final Response response = new Response(new Request());
        final ProjectResource resource = mock(ProjectResource.class, CALLS_REAL_METHODS); // the constructor needs a running XNAT
        ReflectionTestUtils.setField(resource, "project", project);
        ReflectionTestUtils.setField(resource, "projectId", "P1");
        doReturn(user).when(resource).getUser();
        doReturn(response).when(resource).getResponse();
        doReturn(1).when(resource).getEventId();
        doReturn(null).when(resource).newEventInstance(any(), any());
        doReturn(false).when(resource).isQueryVariableTrue(anyString());
        try (final MockedStatic<XDAT> xdat = mockStatic(XDAT.class); final MockedStatic<Permissions> permissions = mockStatic(Permissions.class);
             final MockedStatic<EventUtils> events = mockStatic(EventUtils.class)) {
            xdat.when(() -> XDAT.getBoolSiteConfigurationProperty(ProjectResource.PREVENT_DATA_DELETION, false)).thenReturn(prevented);
            permissions.when(() -> Permissions.canDelete(user, project)).thenReturn(true);
            events.when(() -> EventUtils.getDeleteAction(any())).thenReturn("Deleted project");
            resource.handleDelete();
        }
        return response;
    }
}
