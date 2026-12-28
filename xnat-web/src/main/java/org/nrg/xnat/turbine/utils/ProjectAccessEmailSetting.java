/*
 * web: org.nrg.xnat.turbine.utils.ProjectAccessEmailSetting
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine.utils;

import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.ArcArchivespecification;

/**
 * The "Project Access Requests" question on Administer, Set Email Settings: whether the site administrator gets a copy
 * of project access requests and approvals. It is saved as
 * {@code arc:ArchiveSpecification/emailSpecifications/project_access}, which defaults to true.
 *
 * Every project access email uses this class. The access request ({@code RequestAccess}) and the invitation
 * ({@code ProjectAccessRequest}) already followed the setting. The approval and denial ({@code ProcessAccessRequest}) and the approval sent when a user is added to a project
 * ({@code ManageProjectAccess}, {@code ProjectMemberResource}) copied the administrator regardless.
 */
public final class ProjectAccessEmailSetting {
    private ProjectAccessEmailSetting() {
    }

    /**
     * Whether to copy the site administrator on project access emails.
     *
     * @return The saved answer, or true (its default) when there is no archive specification or no saved answer.
     */
    public static boolean copyAdmin() {
        final ArcArchivespecification arcSpec = ArcSpecManager.GetInstance();
        final Boolean projectAccess = arcSpec == null ? null : arcSpec.getEmailspecifications_projectAccess();
        return projectAccess == null || projectAccess;
    }

    /**
     * The site administrator's address when the administrator is to be copied, otherwise null.
     *
     * @return The address or null.
     */
    public static String adminCopy() {
        return copyAdmin() ? XDAT.getSiteConfigPreferences().getAdminEmail() : null;
    }

    /**
     * The site administrator's address as a recipient list when the administrator is to be copied, otherwise null.
     *
     * @return A one-element array or null.
     */
    public static String[] adminCopies() {
        final String admin = adminCopy();
        return admin == null ? null : new String[]{admin};
    }
}
