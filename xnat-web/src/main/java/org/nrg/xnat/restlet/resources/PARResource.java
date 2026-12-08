/*
 * web: org.nrg.xnat.restlet.resources.PARResource
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.resources;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xft.XFTTable;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.turbine.utils.ProjectAccessRequest;
import org.restlet.Context;
import org.restlet.data.Request;
import org.restlet.data.Response;
import org.restlet.data.Status;
import org.restlet.resource.Representation;
import org.restlet.resource.Variant;

import java.util.Hashtable;
import java.util.Objects;

/**
 * @author timo
 */
@Slf4j
public class PARResource extends SecureResource {
    public PARResource(Context context, Request request, Response response) throws Exception {
        super(context, request, response);
        final UserI user   = getUser();
        String      par_id = (String) getParameter(request, "PAR_ID");
        par = ProjectAccessRequest.RequestPARByGUID(par_id, user);
        if (par == null) {
            par = ProjectAccessRequest.RequestPARById(Integer.parseInt(par_id), user);
        }
        if (par != null) {
            getVariants().addAll(STANDARD_VARIANTS);
            final String projectId = par.getProjectId();
            if (StringUtils.isBlank(projectId)) {
                if (!Roles.isSiteAdmin(user)) {
                    response.setStatus(Status.CLIENT_ERROR_FORBIDDEN, "Only site admins can view this type of PAR.");
                    if (log.isWarnEnabled()) {
                        log.warn("Attempt by user " + user.getLogin() + " to access PAR " + par.getRequestId());
                    }
                }
            } else {
                XnatProjectdata project = XnatProjectdata.getXnatProjectdatasById(projectId, null, false);
                if (project == null) {
                    response.setStatus(Status.CLIENT_ERROR_NOT_FOUND, "The project associated with the project access request appears to be gone.");
                    log.error("Found the PAR " + par.getRequestId() + " which is missing associated project " + par.getProjectId());
                } else {
                    if (!Roles.isSiteAdmin(user) && !project.canEdit(user) && !isParUser()) {
                        response.setStatus(Status.CLIENT_ERROR_FORBIDDEN, "You don't have the appropriate permissions to view this PAR (must be admin or have edit permissions on the associated project).");
                        if (log.isWarnEnabled()) {
                            log.warn("Attempt by user " + user.getLogin() + " to access PAR " + par.getRequestId() + " associated with project " + par.getProjectId());
                        }
                    }
                }
            }
        } else {
            getResponse().setStatus(Status.CLIENT_ERROR_NOT_FOUND);
        }
    }

    public boolean allowPut() {
        return true;
    }

    @Override
    public void handlePut() {
        if (par != null) {
            if (par.getApproved() != null || par.getApprovalDate() != null) {
                getResponse().setStatus(Status.CLIENT_ERROR_CONFLICT, "This project invitation has already been accepted.");
                return;
            } else {
                try {
                    final UserI user = getUser();
                    // Accepting or declining here acts for the caller: accepting adds the caller to the project's
                    // group. So the request has to be an invitation, and it has to be addressed to the caller.
                    // A user who asked for access themselves can see their request, but approving it belongs to
                    // the project's owners.
                    if (!par.isInvitation() || !StringUtils.equalsIgnoreCase(par.getEmail(), user.getEmail())) {
                        getResponse().setStatus(Status.CLIENT_ERROR_FORBIDDEN, "Only the person an invitation was sent to can accept or decline it.");
                        log.warn("User " + user.getLogin() + " tried to accept or decline PAR " + par.getRequestId() + ", which is not an invitation addressed to them.");
                        return;
                    }
                    if (getQueryVariable("accept") != null) {
                        par.process(user, true, getEventType(), getReason(), getComment());
                    } else if (getQueryVariable("decline") != null) {
                        par.process(user, false, getEventType(), getReason(), getComment());
                    }
                } catch (Exception e) {
                    log.error("Error trying to process PAR " + par.getRequestId(), e);
                }
            }
            returnDefaultRepresentation();
        } else {
            getResponse().setStatus(Status.CLIENT_ERROR_NOT_FOUND);
        }

    }

    @Override
    public Representation represent(Variant variant) {
        XFTTable table = new XFTTable();
        table.initTable(new String[]{"id", "proj_id", "create_date", "level"});
        Hashtable<String, Object> params = new Hashtable<>();
        try {
            final UserI user = getUser();
            for (final ProjectAccessRequest par : ProjectAccessRequest.RequestPARsByUserEmail(user.getEmail(), user)) {
                final Object[] row = new Object[4];
                row[0] = par.getRequestId();
                row[1] = par.getProjectId();
                row[2] = par.getCreateDate();
                row[3] = par.getLevel();
                table.rows().add(row);
            }

        } catch (Exception e) {
            log.error("Error retrieving PAR " + par.getRequestId(), e);
        }

        return representTable(table, overrideVariant(variant), params);
    }

    private boolean isParUser() {
        final UserI user = getUser();
        return Objects.equals(par.getUserId(), user.getID()) || (par.getUserId() == null && StringUtils.equalsIgnoreCase(par.getEmail(), user.getEmail()));
    }

    private ProjectAccessRequest par;
}
