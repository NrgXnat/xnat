/*
 * web: org.nrg.xnat.restlet.resources.ShareExperimentToProjectTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.resources;

import org.junit.Test;
import org.nrg.action.ClientException;
import org.nrg.xdat.om.XnatExperimentdataShare;
import org.nrg.xdat.om.XnatImagesessiondata;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xft.security.UserI;
import org.restlet.data.Status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Tests the step the share requests take to share an experiment into another project with a label. A session's scans
 * are shared before the experiment's own share is saved, so a label that save would refuse is refused first.
 */
public class ShareExperimentToProjectTest {
    @Test
    public void aRefusedLabelIsRefusedBeforeAnyScanIsShared() {
        final SecureResource          resource = mock(SecureResource.class, CALLS_REAL_METHODS);
        final XnatProjectdata         project  = mock(XnatProjectdata.class);
        final XnatImagesessiondata    session  = mock(XnatImagesessiondata.class);
        final XnatExperimentdataShare share    = mock(XnatExperimentdataShare.class);
        when(project.getId()).thenReturn("Study");

        final Throwable thrown = catchThrowable(() -> resource.shareExperimentToProject(mock(UserI.class), project, session, share, "O'Brien", true));

        verify(session, never()).getScans_scan();
        verifyNoInteractions(share);
        assertThat(thrown).isInstanceOfSatisfying(ClientException.class, refused -> assertThat(refused.getStatus()).isEqualTo(Status.CLIENT_ERROR_BAD_REQUEST));
    }
}
