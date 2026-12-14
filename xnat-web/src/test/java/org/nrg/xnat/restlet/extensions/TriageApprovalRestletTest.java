/*
 * web: org.nrg.xnat.restlet.extensions.TriageApprovalRestletTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.extensions;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.framework.services.ContextService;
import org.nrg.framework.services.SerializerService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.om.base.BaseXnatProjectdata;
import org.nrg.xdat.security.SecurityValues;
import org.nrg.xdat.security.helpers.Features;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.services.cache.UserDataCache;
import org.nrg.xdat.turbine.utils.AccessLogger;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.services.triage.TriageService;
import org.restlet.Context;
import org.restlet.data.Form;
import org.restlet.data.Method;
import org.restlet.data.Request;
import org.restlet.data.Response;
import org.restlet.data.Status;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.Collection;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Tests that the triage approval checks every move it is asked to make before it makes any. The user has to be able
 * to review the quarantined files of the source's project and to edit the destination, whether the move is given as
 * src and dest or as a parameter named by its source.
 */
public class TriageApprovalRestletTest {
    private static final String SOURCE            = "/services/triage/projects/PROJECT/resources/1700000000000/files";
    private static final String DESTINATION       = "/archive/projects/PROJECT/resources/DICOM/files";
    private static final String OTHER_SOURCE      = "/services/triage/projects/OTHER/resources/1700000000001/files";
    private static final String OTHER_DESTINATION = "/archive/projects/OTHER/resources/DICOM/files";

    private MockedStatic<XDAT>                _xdat;
    private MockedStatic<Users>               _users;
    private MockedStatic<AccessLogger>        _accessLogger;
    private MockedStatic<BaseXnatProjectdata> _projects;
    private MockedStatic<Features>            _features;
    private UserI                             _user;
    private TriageService                     _triage;

    @Before
    public void setUp() throws Exception {
        _user = mock(UserI.class);
        when(_user.getUsername()).thenReturn("reviewer");
        _triage = mock(TriageService.class);

        final ContextService context = mock(ContextService.class);
        when(context.getBean(UserDataCache.class)).thenReturn(mock(UserDataCache.class));
        _xdat = mockStatic(XDAT.class);
        _xdat.when(XDAT::getSerializerService).thenReturn(mock(SerializerService.class));
        _xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(mock(NamedParameterJdbcTemplate.class));
        _xdat.when(XDAT::getContextService).thenReturn(context);
        _xdat.when(XDAT::getUserDetails).thenReturn(_user);
        _users = mockStatic(Users.class);
        _users.when(Users::getGuest).thenReturn(mock(UserI.class));
        _accessLogger = mockStatic(AccessLogger.class);

        // The user reviews the quarantine of PROJECT and edits PROJECT, and may do neither in OTHER.
        final XnatProjectdata project = project("PROJECT", true);
        final XnatProjectdata other   = project("OTHER", false);
        _projects = mockStatic(BaseXnatProjectdata.class);
        _projects.when(() -> BaseXnatProjectdata.getProjectByIDorAlias(eq("PROJECT"), any(), anyBoolean())).thenReturn(project);
        _projects.when(() -> BaseXnatProjectdata.getProjectByIDorAlias(eq("OTHER"), any(), anyBoolean())).thenReturn(other);
        _features = mockStatic(Features.class);
        _features.when(() -> Features.checkFeature(any(UserI.class), anyCollection(), eq("QuarantineReview")))
                 .thenAnswer(invocation -> invocation.<Collection<String>>getArgument(1).contains("PROJECT"));
    }

    @After
    public void tearDown() {
        _features.close();
        _projects.close();
        _accessLogger.close();
        _users.close();
        _xdat.close();
    }

    @Test
    public void aMoveNamedByItsSourceIsRefusedWhenTheSourceCantBeReviewed() throws Exception {
        assertThat(post(OTHER_SOURCE, DESTINATION).getStatus()).isEqualTo(Status.CLIENT_ERROR_FORBIDDEN);
        verifyNoInteractions(_triage);
    }

    @Test
    public void aMoveNamedByItsSourceIsRefusedWhenTheDestinationCantBeEdited() throws Exception {
        assertThat(post(SOURCE, OTHER_DESTINATION).getStatus()).isEqualTo(Status.CLIENT_ERROR_FORBIDDEN);
        verifyNoInteractions(_triage);
    }

    @Test
    public void oneMoveThatIsRefusedStopsEveryMove() throws Exception {
        assertThat(post("src", SOURCE, "dest", DESTINATION, OTHER_SOURCE, DESTINATION).getStatus()).isEqualTo(Status.CLIENT_ERROR_FORBIDDEN);
        verifyNoInteractions(_triage);
    }

    @Test
    public void theSourceAndDestinationGivenAsSrcAndDestAreCheckedToo() throws Exception {
        assertThat(post("src", OTHER_SOURCE, "dest", DESTINATION).getStatus()).isEqualTo(Status.CLIENT_ERROR_FORBIDDEN);
        assertThat(post("src", SOURCE, "dest", OTHER_DESTINATION).getStatus()).isEqualTo(Status.CLIENT_ERROR_FORBIDDEN);
        verifyNoInteractions(_triage);
    }

    @Test
    public void aMoveThatPassesBothChecksIsMade() throws Exception {
        when(_triage.move(any(), any(), any(), any(), any(), any())).thenReturn(Collections.emptyList());

        assertThat(post("src", SOURCE, "dest", DESTINATION).getStatus()).isEqualTo(Status.SUCCESS_CREATED);
        assertThat(post(SOURCE, DESTINATION).getStatus()).isEqualTo(Status.SUCCESS_CREATED);
        verify(_triage, times(2)).move(any(), any(), any(), any(), any(), any());
    }

    private Response post(final String... parameters) throws Exception {
        final Form form = new Form();
        for (int index = 0; index < parameters.length; index += 2) {
            form.add(parameters[index], parameters[index + 1]);
        }
        final Request request = new Request(Method.POST, "http://localhost/data/services/triage/approve");
        request.setEntity(form.getWebRepresentation());
        final Response              response = new Response(request);
        final TriageApprovalRestlet restlet  = new TriageApprovalRestlet(new Context(), request, response);
        restlet.setTriageService(_triage);
        restlet.handlePost();
        return response;
    }

    private XnatProjectdata project(final String id, final boolean allowed) throws Exception {
        final SecurityValues tags = new SecurityValues();
        tags.put("xnat:projectData/ID", id);
        final XnatProjectdata project = mock(XnatProjectdata.class);
        when(project.getId()).thenReturn(id);
        when(project.getSecurityTags()).thenReturn(tags);
        when(project.canEdit(_user)).thenReturn(allowed);
        return project;
    }
}
