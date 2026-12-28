/*
 * web: org.nrg.xnat.restlet.resources.TestProjectResourceDeleteFailure
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.resources;

import org.junit.Test;
import org.nrg.xft.exception.InvalidPermissionException;
import org.restlet.data.Status;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

/** A refused project delete is a 403 with its reason; any other delete failure stays a 500. */
public class TestProjectResourceDeleteFailure {
    @Test
    public void aRefusalIsForbiddenWithItsReason() {
        // What BaseXnatProjectdata.delete throws when the user may not delete the project or the site prevents data deletion.
        final Status status = ProjectResource.deleteFailureStatus(new InvalidPermissionException("User cannot delete project:P1"));
        assertThat(status.getCode()).isEqualTo(Status.CLIENT_ERROR_FORBIDDEN.getCode());
        assertThat(status.getDescription()).isEqualTo("This user has insufficient privileges for the data type 'User cannot delete project:P1'.");
    }

    @Test
    public void anyOtherFailureIsAServerError() {
        assertThat(ProjectResource.deleteFailureStatus(new SQLException("connection lost"))).isEqualTo(Status.SERVER_ERROR_INTERNAL);
        assertThat(ProjectResource.deleteFailureStatus(new RuntimeException("unexpected"))).isEqualTo(Status.SERVER_ERROR_INTERNAL);
        assertThat(ProjectResource.deleteFailureStatus(new Exception())).isEqualTo(Status.SERVER_ERROR_INTERNAL);
    }

}
