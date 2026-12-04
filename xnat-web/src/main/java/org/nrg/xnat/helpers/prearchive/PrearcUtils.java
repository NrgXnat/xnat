/*
 * web: org.nrg.xnat.helpers.prearchive.PrearcUtils
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.helpers.prearchive;

import static org.nrg.xdat.preferences.HandlePetMr.SEPARATE_PET_MR;
import static org.nrg.xft.utils.predicates.ProjectAccessPredicate.UNASSIGNED;
import static org.nrg.xnat.turbine.utils.XNATUtils.setArcProjectPaths;

import com.google.common.util.concurrent.Striped;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.filefilter.DirectoryFileFilter;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.RegExUtils;
import org.apache.commons.lang3.StringUtils;
import org.nrg.config.exceptions.ConfigServiceException;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.io.DicomInputStream;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.entities.StudyRouting;
import org.nrg.xdat.model.ArcProjectI;
import org.nrg.xdat.model.XnatAbstractresourceI;
import org.nrg.xdat.model.XnatImagescandataI;
import org.nrg.xdat.om.*;
import org.nrg.xdat.preferences.HandlePetMr;
import org.nrg.xdat.services.StudyRoutingService;
import org.nrg.xdat.security.helpers.Groups;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xdat.security.helpers.UserHelper;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.security.services.UserHelperServiceI;
import org.nrg.xdat.security.user.XnatUserProvider;
import org.nrg.xft.XFTTable;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.exception.InvalidPermissionException;
import org.nrg.xft.security.UserI;
import org.nrg.xft.utils.DateUtils;
import org.nrg.xnat.archive.Operation;
import org.nrg.xnat.archive.XNATSessionBuilder;
import org.nrg.xnat.helpers.prearchive.PrearcTableBuilder.Session;
import org.nrg.xnat.helpers.uri.URIManager;
import org.nrg.xnat.helpers.uri.UriParserUtils;
import org.nrg.xnat.restlet.util.RequestUtil;
import org.nrg.xnat.services.messaging.prearchive.PrearchiveOperationRequest;
import org.nrg.xnat.turbine.utils.ArcSpecManager;
import org.nrg.xnat.utils.CatalogUtils;
import org.restlet.resource.ResourceException;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.io.File;
import java.io.FileFilter;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.MalformedURLException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.Charset;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.DateFormat;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.locks.Lock;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@SuppressWarnings("ResultOfMethodCallIgnored")
@Slf4j
public class PrearcUtils {
    public static final String APPEND                = "append";
    public static final String DELETE                = "delete";
    public static final String PREARCHIVE_PATH       = HandlePetMr.PREARCHIVE_PATH;
    public static final String PREARC_TIMESTAMP      = "PREARC_TIMESTAMP";
    public static final String PREARC_SESSION_FOLDER = "PREARC_SESSION_FOLDER";
    public static final String PREFIX_QUEUED         = "QUEUED_";
    public static final String PREFIX_PENDING        = "_";
    public static final String PARAM_SOURCE          = HandlePetMr.PARAM_SOURCE;
    public static final String PARAM_TIMEZONE        = "TIMEZONE";
    public static final String PARAM_PROTOCOL        = "protocol";
    public static final String PARAM_VISIT           = "visit";
    public static final String PARAM_SUBJECT_ID      = "subject_ID";
    public static final String PARAM_LABEL           = "label";
    public static final String PARAM_PROJECT         = "project";

    public enum PrearcStatus {
        ARCHIVING,
        BUILDING(true),
        CONFLICT(true),
        DELETING,
        ERROR(true),
        MOVING,
        READY(true),
        RECEIVING(true),
        RECEIVING_INTERRUPT(true),

        QUEUED_ARCHIVING,
        QUEUED_BUILDING(true),
        QUEUED_DELETING,
        QUEUED_MOVING,

        _ARCHIVING,
        _BUILDING(true),
        _CONFLICT(true),
        _DELETING,
        _MOVING,
        _RECEIVING(true),
        _RECEIVING_INTERRUPT(true);

        public static boolean potentiallyReady(PrearcStatus status) {
            return (status == null || status.equals(READY));
        }

        public boolean isInterruptable() {
            return _interruptable;
        }

        PrearcStatus() {
            this(true);
        }

        PrearcStatus(final boolean interruptable) {
            _interruptable = interruptable;
        }

        private final boolean _interruptable;
    }

    public static final Map<PrearcStatus, PrearcStatus> inProcessStatusMap = createInProcessMap();

    public static Map<PrearcStatus, PrearcStatus> createInProcessMap() {
        return Arrays.stream(PrearcStatus.values())
                     .filter(status -> status != PrearcStatus.READY && status != PrearcStatus.ERROR && !StringUtils.startsWithAny(status.toString(), "_", PREFIX_QUEUED))
                     .collect(Collectors.toMap(Function.identity(), status -> PrearcStatus.valueOf(PREFIX_PENDING + status.name())));
    }

    @SuppressWarnings("unchecked")
    public static List<String> getProjects(final UserI user, String requestedProject) {
        final List<String> projects = new ArrayList<>();
        if (requestedProject != null) {
            if (requestedProject.contains(",")) {
                String[] projectIds = StringUtils.split(requestedProject, ',');
                for (final String projectId : projectIds) {
                    String cleanProject = cleanProject(projectId);
                    if (cleanProject != null || Roles.isSiteAdmin(user)) {
                        projects.add(cleanProject);
                    }
                }
            } else {
                String cleanProject = cleanProject(requestedProject);
                if (cleanProject != null || Roles.isSiteAdmin(user)) {
                    projects.add(cleanProject);
                }
            }
        } else {
            final UserHelperServiceI userHelperService = UserHelper.getUserHelperService(user);
            for (final List<String> row : userHelperService.getQueryResults("xnat:projectData/ID", "xnat:projectData")) {
                final String id = row.getFirst();
                if (projects.contains(id)) {
                    continue;
                }
                try {
                    if (canModify(user, id)) {
                        projects.add(id);
                    }
                } catch (Exception e) {
                    log.error("Exception caught testing prearchive access", e);
                }
            }
            // if the user is an admin also add unassigned projects
            if (Roles.isSiteAdmin(user)) {
                projects.add(null);
            }
        }
        return projects;
    }

    private static String cleanProject(final String p) {
        if (UNASSIGNED.equals(p)) {
            return null;
        } else {
            return p;
        }
    }

    public static boolean canModify(final UserI user, final String projectId) throws Exception {
        final UserHelperServiceI userHelperService = UserHelper.getUserHelperService(user);
        return Roles.isSiteAdmin(user) || projectId != null && userHelperService.hasEditAccessToSessionDataByTag(projectId);
    }

    /**
     * Retrieves the File reference to the prearchive root directory for the
     * named project.
     * <p/>
     * 4/30/12- removed requirement that user object be not null.  null users are allowed here for administrative code that happens outside the permissions structure (like logging).
     * 4/30/12- refactored to prevent unnecessary database queries
     *
     * @param username Name of the user getting the directory.
     * @param project  Project abbreviation or alias
     *
     * @return prearchive root directory
     *
     * @throws ResourceException if the named project does not exist, or if the user does not
     *                           have create permission for it, or if the prearchive directory
     *                           does not exist.
     */
    @SuppressWarnings("unused")
    public static File getPrearcDir(final String username, final String project, final boolean allowUnassigned) throws Exception {
        return getPrearcDir(StringUtils.isNotBlank(username) ? Users.getUser(username) : null, project, allowUnassigned);
    }

    /**
     * Retrieves the File reference to the prearchive root directory for the
     * named project.
     * <p/>
     * 4/30/12- removed requirement that user object be not null.  null users are allowed here for administrative code that happens outside the permissions structure (like logging).
     * 4/30/12- refactored to prevent unnecessary database queries
     *
     * @param user    The user getting the directory.
     * @param project Project abbreviation or alias
     *
     * @return prearchive root directory
     *
     * @throws InvalidPermissionException if the user may not edit the project's prearchive (or, for unassigned
     *                                    sessions, is neither allowed unassigned access nor an all-data admin).
     * @throws Exception                  if the named project does not exist or the prearchive directory can't be resolved.
     */
    public static File getPrearcDir(final UserI user, final String project, final boolean allowUnassigned) throws Exception {
        return getPrearcDir(user, project, allowUnassigned, false);
    }

    /**
     * Retrieves the prearchive root directory for the named project for read-only use. Unlike
     * {@link #getPrearcDir(UserI, String, boolean)}, this only requires that the user can read
     * the project's prearchive, which all-data-access users can even without edit access.
     *
     * @param user    The user getting the directory.
     * @param project Project abbreviation or alias, or null/UNASSIGNED for unassigned sessions.
     *
     * @return prearchive root directory
     *
     * @throws InvalidPermissionException if the user may not read the project's prearchive.
     * @throws Exception                  if the named project does not exist or the prearchive directory can't be resolved.
     */
    public static File getPrearcDirForRead(final UserI user, final String project) throws Exception {
        return getPrearcDir(user, project, false, true);
    }

    /**
     * Checks whether the user may work with the prearchive of the given project. Editing always requires edit access
     * to the project's session data (or all-data-admin for unassigned sessions). Reading is additionally open to
     * all-data-access users, so that a read-only reviewer can look at every session the prearchive lists (XNAT-8806).
     * A null user is allowed through for administrative code that runs outside the permissions structure.
     *
     * @param user            The user to check, or null for administrative code.
     * @param project         Project ID or alias, or null/UNASSIGNED for unassigned sessions.
     * @param allowUnassigned Whether unassigned sessions are open to the user regardless of role.
     * @param readOnly        Whether the user only needs to read the prearchive.
     *
     * @throws InvalidPermissionException if the user may not access the prearchive as requested.
     * @throws Exception                  if the user's project access can't be determined.
     */
    static void checkPrearcAccess(@Nullable final UserI user, @Nullable final String project, final boolean allowUnassigned, final boolean readOnly) throws Exception {
        if (user == null) {
            return;
        }
        final String  action                    = readOnly ? "read" : "edit";
        final boolean readableViaAllDataAccess  = readOnly && Groups.hasAllDataAccess(user);
        if (project == null || project.equals(UNASSIGNED)) {
            if (allowUnassigned || readableViaAllDataAccess || Groups.hasAllDataAdmin(user)) {
                return;
            }
            throw new InvalidPermissionException(user.getUsername(), action, XnatProjectdata.SCHEMA_ELEMENT_NAME, UNASSIGNED);
        }
        if (readableViaAllDataAccess || UserHelper.getUserHelperService(user).hasEditAccessToSessionDataByTag(project)) {
            return;
        }
        throw new InvalidPermissionException(user.getUsername(), action, XnatProjectdata.SCHEMA_ELEMENT_NAME, project);
    }

    /**
     * Tells whether the user may modify (archive, move, delete, rebuild) sessions in the prearchive of the given
     * project. This is the same decision {@link #getPrearcDir(UserI, String, boolean)} enforces, exposed as a
     * boolean so that pages can hide actions the user could not perform anyway (XNAT-8806).
     *
     * @param user    The user to check.
     * @param project Project ID or alias, or null/UNASSIGNED for unassigned sessions.
     *
     * @return true if the user may modify the project's prearchive sessions, false otherwise or if access can't be determined.
     */
    public static boolean canModifyPrearchive(final UserI user, @Nullable final String project) {
        try {
            checkPrearcAccess(user, project, false, false);
            return true;
        } catch (InvalidPermissionException e) {
            return false;
        } catch (Exception e) {
            log.warn("Unable to determine whether user {} can modify the prearchive for project {}, assuming not", user == null ? null : user.getUsername(), project, e);
            return false;
        }
    }

    private static File getPrearcDir(final UserI user, final String project, final boolean allowUnassigned, final boolean readOnly) throws Exception {
        String prearcPath;
        String prearcRootPref = XDAT.getSiteConfigPreferences().getPrearchivePath();
        if (project == null || project.equals(UNASSIGNED)) {
            checkPrearcAccess(user, project, allowUnassigned, readOnly);
            prearcPath = prearcRootPref;
        } else {
            //Refactored to remove unnecessary database hits.  It only needs to hit the xnat_projectdata table if the query is using a project alias rather than a project id.  TO
            ArcProject p = ArcSpecManager.GetInstance().getProjectArc(project);
            if (p != null) {
                checkPrearcAccess(user, project, allowUnassigned, readOnly);
                final String arcSpecPathForProject = ArcSpecManager.GetInstance().getPrearchivePathForProject(project);
                final String newPathForProject     = RegExUtils.replaceFirst(arcSpecPathForProject, "^/data/xnat/prearchive/", "");
                if (!StringUtils.equals(arcSpecPathForProject, newPathForProject)) {
                    prearcPath = Path.of(prearcRootPref, newPathForProject).toString();
                } else {
                    prearcPath = arcSpecPathForProject;
                }
                final Optional<ArcProjectI> optional = ArcSpecManager.GetInstance().getProjects_project().stream().filter(arcProject -> StringUtils.equals(project, arcProject.getId())).findFirst();
                if (optional.isPresent()) {
                    setArcProjectPaths(optional.get(), XDAT.getSiteConfigPreferences());
                }
            } else {
                //check to see if it used a project alias
                XnatProjectdata proj = XnatProjectdata.getProjectByIDorAlias(project, user, false);
                if (proj != null) {
                    checkPrearcAccess(user, project, allowUnassigned, readOnly);
                    String arcSpecPathForProject = proj.getPrearchivePath();
                    String newPathForProject     = arcSpecPathForProject.replaceFirst("^/data/xnat/prearchive/", "");
                    if (!StringUtils.equals(arcSpecPathForProject, newPathForProject)) {
                        prearcPath = Path.of(prearcRootPref, newPathForProject).toString();
                    } else {
                        prearcPath = arcSpecPathForProject;
                    }
                    proj.setProperty("arc:project/paths/prearchivePath", Path.of(ArcSpecManager.GetInstance().getGlobalPrearchivePath(), proj.getId()).toString());
                } else {
                    throw new IOException("No project named " + project);
                }
            }

            if (null == prearcPath) {
                final String message = "Unable to retrieve prearchive path for project " + project;
                log.error(message);
                throw new Exception(message);
            }
        }
        final File prearc = new File(prearcPath);
        if (prearc.exists() && !prearc.isDirectory()) {
            final String message = "Prearchive directory is invalid for project " + project;
            log.error(message);
            throw new Exception(message);
        }
        return prearc;
    }

    /**
     * Checks that the user has permissions on the project. If getPrearcDir goes through without
     * exceptions the user is valid.
     *
     * @param user    The user to test.
     * @param project If the project is null, it is the unassigned project
     *                project abbreviation or alias
     *
     * @return true if the user has permissions to access the project, false otherwise
     *
     * @throws Exception   When something goes wrong.
     * @throws IOException When an error occurs reading or writing data.
     */
    @SuppressWarnings("unused")
    public static boolean validUser(final UserI user, final String project, final boolean allowUnassigned) throws Exception {
        boolean valid = true;
        try {
            if (null == project) {
                PrearcUtils.getPrearcDir(user, UNASSIGNED, allowUnassigned);
            } else {
                PrearcUtils.getPrearcDir(user, project, allowUnassigned);
            }
        } catch (InvalidPermissionException e) {
            valid = false;
        }
        return valid;
    }

    /**
     * A list of all projects in the prearchive.
     *
     * @return a list of project names
     */
    @SuppressWarnings("unused")
    public static String[] allPrearchiveProjects() {
        File d = new File(ArcSpecManager.GetInstance(false).getGlobalPrearchivePath());
        return d.list(DirectoryFileFilter.INSTANCE);
    }

    private static final Pattern TSDIR_SECONDS_PATTERN = Pattern.compile("[0-9]{8}_[0-9]{6}");
    private static final String  TSDIR_SECONDS_FORMAT  = "yyyyMMdd_HHmmss";

    private static final Pattern TSDIR_MILLISECONDS_PATTERN = Pattern.compile("[0-9]{8}_[0-9]{9}");
    private static final String  TSDIR_MILLISECONDS_FORMAT  = "yyyyMMdd_HHmmssSSS";

    public static final FileFilter isTimestampDirectory = f -> f.isDirectory() && (TSDIR_SECONDS_PATTERN.matcher(f.getName()).matches() || TSDIR_MILLISECONDS_PATTERN.matcher(f.getName()).matches());

    public static Date parseTimestampDirectory(final String stamp) throws ParseException {
        final DateFormat format;
        if (stamp.length() == 18) {
            format = new SimpleDateFormat(TSDIR_MILLISECONDS_FORMAT);
        } else {
            format = new SimpleDateFormat(TSDIR_SECONDS_FORMAT);
        }

        return format.parse(stamp);
    }

    public static final FileFilter isDirectory = File::isDirectory;

    /**
     * Creates a formatted timestamp using the {@link #TSDIR_MILLISECONDS_FORMAT} specification
     * and the U.S. locale.
     *
     * @return The formatted timestamp
     */
    public static String makeTimestamp() {
        final SimpleDateFormat formatter = new SimpleDateFormat(TSDIR_MILLISECONDS_FORMAT, Locale.US);
        return formatter.format(new Date());
    }

    /**
     * Checks for obvious problems with a session XML: existence, permissions.
     *
     * @param sessionXML The XML defining the session
     *
     * @return The {@link PrearcStatus} for the session.
     */
    public static PrearcStatus checkSessionStatus(final File sessionXML) {
        if (!sessionXML.exists()) {
            return PrearcStatus.RECEIVING;
        }
        if (!sessionXML.isFile()) {
            log.error("{} exists, but is not a file. ", sessionXML);
            return PrearcStatus.ERROR;
        }
        if (!sessionXML.canRead()) {
            log.error("cannot read {}.", sessionXML);
            return PrearcStatus.ERROR;
        }
        if (sessionXML.length() == 0) {
            log.error("{} is empty.", sessionXML);
            return PrearcStatus.ERROR;
        }
        return null;
    }

    public static java.util.Date timestamp2Date(java.sql.Timestamp t) {
        return new java.util.Date(t.getTime());
    }

    /**
     * Create a blank session that will be used to populate a row in the prearchive table that will
     * be filled later.
     * <p/>
     * No attempt is made to create the necessary folder structure in the prearchive directory on the
     * filesystem.
     * <p/>
     * The essential fields are set:
     * - folderName
     * - project
     * - url
     * - tag (the Study Instance UID)
     *
     * @param project      The project for the session data object.
     * @param sessionLabel The label for the session data object.
     * @param tag          The tag for the session data object.
     *
     * @return A new blank session data object.
     */
    @SuppressWarnings("unused")
    public static SessionData blankSession(String project, String sessionLabel, String tag) throws IOException {
        if (sessionLabel == null || tag == null) {
            throw new IOException("Cannot create a SessionData object with a session label or study instance uid");
        }

        final File root;
        if (null == project) {
            root = new File(ArcSpecManager.GetInstance().getGlobalPrearchivePath());
        } else {
            //root = new File(project.getPrearchivePath());
            root = new File(ArcSpecManager.GetInstance().getGlobalPrearchivePath() + "/" + project);
        }
        // doesn't currently exist only used to get pathname to create the URL
        final File tsdir;
        tsdir = new File(root, PrearcUtils.makeTimestamp());

        SessionData sess = new SessionData();
        sess.setFolderName(sessionLabel);
        sess.setName(sessionLabel);
        sess.setTimestamp(tsdir.getName());
        sess.setProject(project);
        sess.setUrl((new File(tsdir, sessionLabel)).getAbsolutePath());
        sess.setTag(tag);
        return sess;
    }

    @SuppressWarnings("unused")
    public static void deleteProject(String project) throws Exception {
        final List<SessionData> sessions = PrearcDatabase.getSessionsInProject(project);
        for (final SessionData session : sessions) {
            PrearcDatabase.deleteSession(session.getFolderName(), session.getTimestamp(), session.getProject());
        }
    }

    public static File getPrearcSessionDir(final UserI user, final String project, final String timestamp, final String session, final boolean allowUnassigned) throws Exception {
        requireSessionCoordinates(user, timestamp, session);
        return sessionDir(getPrearcDir(user, project, allowUnassigned), timestamp, session);
    }

    /**
     * Retrieves the directory of a prearchive session for read-only use. See {@link #getPrearcDirForRead(UserI, String)}
     * for the access rules applied.
     *
     * @param user      The user getting the directory.
     * @param project   Project abbreviation or alias, or null/UNASSIGNED for unassigned sessions.
     * @param timestamp The session's timestamp folder.
     * @param session   The session's folder name.
     *
     * @return The session directory.
     *
     * @throws InvalidPermissionException if the user may not read the project's prearchive.
     * @throws Exception                  if the named project does not exist or the prearchive directory can't be resolved.
     */
    public static File getPrearcSessionDirForRead(final UserI user, final String project, final String timestamp, final String session) throws Exception {
        requireSessionCoordinates(user, timestamp, session);
        return sessionDir(getPrearcDirForRead(user, project), timestamp, session);
    }

    private static void requireSessionCoordinates(final UserI user, final String timestamp, final String session) {
        if (user == null || timestamp == null || session == null) {
            throw new IllegalArgumentException("Invalid prearchive session: user %s; timestamp %s; session %s".formatted(
                    user, timestamp, session));
        }
    }

    private static File sessionDir(final File prearcDir, final String timestamp, final String session) {
        return new File(new File(prearcDir, timestamp), session);
    }

    public static final FileFilter isSessionGeneratedFileFilter = new FileFilter() {
        private final Pattern conversionLogPattern = Pattern.compile("(\\w*)toxnat\\.log");
        private final Pattern scanCatalogPattern = Pattern.compile("scan_(\\d*)_catalog.xml");

        public boolean accept(final File f) {
            return scanCatalogPattern.matcher(f.getName()).matches()
                   || conversionLogPattern.matcher(f.getName()).matches();
        }
    };

    /**
     * Read session metadata from XML file and update prearchive session status accordingly. If a prearchive session
     * for the provided triple (project, timestamp, session) already exists, ensure its config is applied to the
     * metadata read from XML
     *
     * @param user the user
     * @param project the project for identifying the prearchive session
     * @param timestamp the timestamp for identifying the prearchive session
     * @param session the session (foldername) for identifying the prearchive session
     * @param allowUnassigned if project can be unassigned
     *
     * @throws Exception if an error occurs (will also attempt to set prearchive session status to ERROR before throwing)
     */
    public static void resetStatus(final UserI user, final String project, final String timestamp, final String session, final boolean allowUnassigned) throws Exception {
        resetStatus(user, project, timestamp, session, null, allowUnassigned);
    }

    /**
     * Read session metadata from XML file and update prearchive session status accordingly. If a prearchive session
     * for the provided triple (project, timestamp, session) already exists, ensure its config is applied to the
     * metadata read from XML
     *
     * @param user the user
     * @param project the project for identifying the prearchive session
     * @param timestamp the timestamp for identifying the prearchive session
     * @param session the session (foldername) for identifying the prearchive session
     * @param uID the study instance UID. If provided, this will override what is read from the XML.
     * @param allowUnassigned if project can be unassigned
     *
     * @throws Exception if an error occurs (will also attempt to set prearchive session status to ERROR before throwing)
     */
    public static void resetStatus(final UserI user, final String project, final String timestamp, final String session, @Nullable final String uID, final boolean allowUnassigned) throws Exception {
        final SessionData updatedSession;
        try {
            updatedSession = makeSessionFromXml(user, project, timestamp, session, uID, allowUnassigned);
        } catch (Exception e) {
            log.error("Error reading xml for session {} {} {}", project, timestamp, session, e);
            log(project, timestamp, session, e);
            PrearcDatabase.setStatus(session, timestamp, project, PrearcStatus.ERROR);
            throw e;
        }

        updateNewSessionMetadataWithExistingObject(updatedSession, project, timestamp, session);

        try {
            PrearcDatabase.addOrUpdateSession(updatedSession);
        } catch (Exception e) {
            log.error("Error updating prearchive session {} {} {}", project, timestamp, session, e);
            log(project, timestamp, session, e);
            PrearcDatabase.setStatus(session, timestamp, project, PrearcStatus.ERROR);
            throw e;
        }
    }

    public static void addSession(final UserI user, final String project, final String timestamp, final String session, final boolean allowUnassigned) throws Exception {
        addSession(user, project, timestamp, session, null, allowUnassigned);
    }

    public static void addSession(final UserI user, final String project, final String timestamp, final String session, final String uID, final boolean allowUnassigned) throws Exception {
        final SessionData sessionData = makeSessionFromXml(user, project, timestamp, session, uID, allowUnassigned);
        PrearcDatabase.addSession(sessionData);
    }

    public static SessionData makeSessionFromXml(final UserI user, final String project, final String timestamp, final String session, final String uID, final boolean allowUnassigned) throws Exception {
        final Session     s  = PrearcTableBuilder.buildSessionObject(PrearcUtils.getPrearcSessionDir(user, project, timestamp, session, allowUnassigned), timestamp, project);
        final SessionData sd = s.getSessionData(PrearcDatabase.projectPath(project));
        if (s.getSessionXML() != null) {
            sd.setUrl((new File(s.getSessionXML().getParentFile(), s.getFolderName()).getAbsolutePath()));
        }
        if (StringUtils.isNotEmpty(uID)) {
            sd.setTag(uID);
        }
        return sd;
    }

    public static String makeUri(final String urlBase, final String timestamp, final String folderName) {
        return StringUtils.join(urlBase, "/", timestamp, "/", folderName);
    }

    public static Map<String, Object> parseURI(final String uri) throws MalformedURLException {
        //noinspection ConstantConditions
        return UriParserUtils.parseURI(uri).getProps();
    }

    public static String buildURI(final String project, final String timestamp, final String folderName) {
        return StringUtils.join("/prearchive/projects/", (project == null) ? UNASSIGNED : project, "/", timestamp, "/", folderName);
    }

    public static XFTTable convertArrayLtoTable(ArrayList<ArrayList<Object>> rows) {
        XFTTable table = new XFTTable();
        table.initTable(PrearcDatabase.getCols());
        for (final ArrayList<Object> row : rows) {
            table.insertRow(row.toArray());
        }
        return table;
    }

    public static String identifyProject(final Map<String, Object> params) throws MalformedURLException {
        if (params.containsKey(URIManager.PROJECT_ID)) {
            return (String) params.get(URIManager.PROJECT_ID);
        } else if (params.containsKey(RequestUtil.DEST)) {
            return (String) (parseURI((String) params.get(RequestUtil.DEST))).get(URIManager.PROJECT_ID);
        }
        return null;
    }

    public static final String TEMP_UNPACK = "temp-unpack";

    public static boolean isUnassigned(final SessionData sd) {
        return StringUtils.isEmpty(sd.getProject()) || sd.getProject().equals(UNASSIGNED);
    }

    /*******************
     * The prearchive logging code begins here.
     * <p/>
     * In the future, we might want to move this to a database table.  However, the current prearchive table doesn't have a primary key column (really?).
     * So, there would be no way to reliably join from the logs table to the prearchive table.  Also, this would make more sense to do as part of a image session logging framework
     * which would capture a lot more than just prearchive logs, but requires more requirements gathering.
     * <p/>
     * As such, this is more of a stub implementation, that should probably change when the above problems are dealt with.  It will facilitate the current requirement, which
     * is just that we can show the last exception via REST.
     */

    private static File getLogDir(final String project, final String timestamp, final String session) throws Exception {
        if (timestamp == null || session == null) {
            throw new IllegalArgumentException("Invalid prearchive session: timestamp %s; session %s".formatted(
                    timestamp, session));
        }
        final XnatUserProvider provider         = XDAT.getContextService().getBeanSafely("receivedFileUserProvider", XnatUserProvider.class);
        final UserI            receivedFileUser = provider != null ? provider.get() : Users.getUser(XDAT.getSiteConfigurationProperty("receivedFileUser"));
        return new File(new File(new File(getPrearcDir(receivedFileUser, project, true), timestamp), session), "logs");
    }

    /**
     * Logs a message for a particular prearchive session.  The log entry will be placed in a log file named with the current timestamp in a logs subdirectory.
     *
     * @param data    The session data object associated with the message.
     * @param message The message to be logged.
     */
    public static void log(final SessionData data, final Throwable message) {
        PrearcUtils.log(data.getProject(), data.getTimestamp(), data.getName(), message);
    }

    /**
     * Logs a message for a particular prearchive session.  The log entry will be placed in a log file named with the current timestamp in a logs subdirectory.
     *
     * @param data    The session data object associated with the message.
     * @param message The message to be logged.
     */
    public static void log(final SessionData data, final String message) {
        PrearcUtils.log(data.getProject(), data.getTimestamp(), data.getName(), message);
    }

    /**
     * Logs a message for a particular prearchive session.  The log entry will be placed in a log file named with the current timestamp in a logs subdirectory.
     *
     * @param project   The prearchive session's associated project.
     * @param timestamp The prearchive session's timestamp.
     * @param session   The prearchive session's ID.
     * @param message   The message to be logged.
     */
    public static void log(final String project, final String timestamp, final String session, final Throwable message) {
        log(project, timestamp, session, message.getMessage());
    }

    /**
     * Logs a message for a particular prearchive session.  The log entry will be placed in a log file named with the current timestamp in a logs subdirectory.
     *
     * @param project   The prearchive session's associated project.
     * @param timestamp The prearchive session's timestamp.
     * @param session   The prearchive session's ID.
     * @param message   The message to be logged.
     */
    public static void log(final String project, final String timestamp, final String session, final String message) {
        try {
            File logs = getLogDir(project, timestamp, session);
            if (!logs.exists()) {
                logs.mkdirs();
            }
            //noinspection deprecation
            FileUtils.writeStringToFile(new File(logs, Calendar.getInstance().getTimeInMillis() + ".log"), message);
        } catch (Exception e) {
            log.error("", e);
        }
    }

    /**
     * Logs a message for a particular prearchive session.  The log entry will be placed in a log file named with the current timestamp in a logs subdirectory.
     *
     * @param path    The path to the prearchive session.
     * @param message The message to be logged.
     */
    public static void log(final File path, final Throwable message) {
        try {
            File logs = new File(path, "logs");
            if (!logs.exists()) {
                logs.mkdirs();
            }
            //noinspection deprecation
            FileUtils.writeStringToFile(new File(logs, Calendar.getInstance().getTimeInMillis() + ".log"), message.getMessage());
        } catch (Exception e) {
            log.error("", e);
        }
    }

    /**
     * Get all of the log files for this prearchived session.  Returns an empty list when none are present.
     *
     * @param project   The project to check for log files.
     * @param timestamp The timestamp to check for log files.
     * @param session   The prearchive session's ID.
     *
     * @return A collection of file objects referencing any located log files.
     */
    public static Collection<File> getLogs(final String project, final String timestamp, final String session) {
        final Collection<File> logs = new ArrayList<>();
        try {
            final File logDir = getLogDir(project, timestamp, session);
            if (logDir.exists()) {
                final File[] files = logDir.listFiles();
                if (files != null) {
                    logs.addAll(Arrays.asList(files));
                }
            }
        } catch (Exception e) {
            log.error("", e);
            return null;
        }
        return logs;
    }


    /**
     * Get all of the log IDs for this prearchived session.  Returns an empty list when none are present.
     *
     * @param project   The project to check for log files.
     * @param timestamp The timestamp to check for log files.
     * @param session   The prearchive session's ID.
     *
     * @return A collection of file objects referencing any located log files.
     */
    public static Collection<String> getLogIds(final String project, final String timestamp, final String session) {
        final Collection<String> logs  = new ArrayList<>();
        final Collection<File>   found = PrearcUtils.getLogs(project, timestamp, session);
        if (found != null && found.size() > 0) {
            try {
                for (File f : found) {
                    logs.add(f.getName().substring(0, f.getName().indexOf(".log")));//strip off the .log so it would be seamless to not use physical log files here.
                }
            } catch (Exception e) {
                log.error("", e);
                return null;
            }
        }
        return logs;
    }

    /**
     * Return the log entry for the specified ID (timestamp).  Returns null when it isn't found.
     *
     * @param project   The project to check for log files.
     * @param timestamp The timestamp to check for log files.
     * @param session   The prearchive session's ID.
     * @param logId     The ID of the desired log entry.
     *
     * @return The log entry if found, null otherwise.
     */
    public static String getLog(final String project, final String timestamp, final String session, final String logId) {
        try {
            final File logDir = getLogDir(project, timestamp, session);
            if (logDir.exists()) {
                final File log = new File(logDir, logId + ".log");//the .log is hidden from log users to conceal implementation details
                if (log.exists()) {
                    //noinspection deprecation
                    return DateUtils.format(new Date(log.lastModified()), "MM/dd/yyyy HH:mm:ss") + ":" + FileUtils.readFileToString(log);
                }
            }
        } catch (Exception e) {
            log.error("", e);
            return null;
        }
        return null;
    }

    /**
     * Return the last log entry for this prearchived session.  When none are present, null is returned.
     *
     * @param project   The project to check for log files.
     * @param timestamp The timestamp to check for log files.
     * @param session   The prearchive session's ID.
     *
     * @return The last log entry for the indicated log, null if not found.
     */
    public static String getLastLog(final String project, final String timestamp, final String session) {
        try {
            final File logDir = getLogDir(project, timestamp, session);
            if (logDir.exists()) {
                final File[] files = logDir.listFiles();
                if (files != null && files.length > 0) {
                    final File lastFile = Arrays.stream(files).max(Comparator.comparingLong(File::lastModified)).orElse(null);
                    return FileUtils.readFileToString(lastFile, Charset.defaultCharset());
                }
            }
        } catch (Exception e) {
            log.error("", e);
        }
        return null;
    }

    /**
     * Is the session currently receiving files?
     * <p/>
     * It reviews the file locks that are currently open for this session.
     *
     * @param session The session to test for receiving.
     *
     * @return True if the session still appears to be receiving new files, false otherwise.
     */
    public static boolean isSessionReceiving(final SessionDataTriple session) {
        // Not acquiring the Striped session lock here because:
        // - Checking for presence of lockfiles doesn't need to be synchronized with creating more lockfiles,
        // - This check happens before the session would be sent to building (where lockFolder would be deleted)
        // - If this were to run concurrently with lockFolder being deleted, that'd cause an exception, we'd
        //   conservatively return true, and we'd come back to try this method again next iteration
        final File lockFolder = getLockFolderForSession(session);
        try (Stream<Path> entries = Files.list(lockFolder.toPath())) {
            return entries.findFirst().isPresent();
        } catch (NoSuchFileException e) {
            return false;  // Directory doesn't exist
        } catch (Exception e) {
            log.warn("Encountered issue checking for lockfiles that indicate a session is receiving for {}: {}. " +
                    "Returning 'true' to be conservative.", session, lockFolder, e);
            return true;
        }
    }

    public static void buildSession(SessionData sd) throws PrearcDatabase.SyncFailedException {
        buildSession(sd, new File(sd.getUrl()), sd.getName(), sd.getTimestamp(), sd.getProject(), sd.getVisit(),
                     sd.getProtocol(), sd.getTimeZone(), sd.getSource());
    }

    public static void buildSession(final SessionData sd, final File sessionDir, final String session, final String timestamp,
                                    final String project, final String visit, final String protocol,
                                    final String timezone, final String source) throws PrearcDatabase.SyncFailedException {
        buildSession(sd, sessionDir, session, timestamp, project, sd.getSubject(), visit, protocol, timezone, source);
    }

    public static void buildSession(final SessionData sd, final File sessionDir, final String session, @SuppressWarnings("unused") final String timestamp,
                                    final String project, final String subject, final String visit, final String protocol,
                                    final String timezone, final String source) throws PrearcDatabase.SyncFailedException {
        final Map<String, String> params = new LinkedHashMap<>();
        if (StringUtils.isNotBlank(project) && !StringUtils.equals(UNASSIGNED, project)) {
            params.put(PARAM_PROJECT, project);
            params.put(SEPARATE_PET_MR, HandlePetMr.getSeparatePetMr(project).value());
        } else {
            params.put(SEPARATE_PET_MR, HandlePetMr.getSeparatePetMr().value());
        }
        params.put(PARAM_LABEL, StringUtils.defaultIfBlank(sd.getName(), session));
        if (StringUtils.isNotBlank(subject)) {
            params.put(PARAM_SUBJECT_ID, subject);
        }
        if (StringUtils.isNotBlank(visit)) {
            params.put(PARAM_VISIT, visit);
        }
        if (StringUtils.isNotBlank(protocol)) {
            params.put(PARAM_PROTOCOL, protocol);
        }
        if (StringUtils.isNotBlank(timezone)) {
            params.put(PARAM_TIMEZONE, timezone);
        }
        if (StringUtils.isNotBlank(source)) {
            params.put(PARAM_SOURCE, source);
        }

        // Apply study routing overrides to build params — needed here for paths that
        // build XML without going through PrearcTableBuilder#getSessionData (e.g., direct archive);
        // see applyStudyRoutingOverrides.
        // While we could use applyStudyRoutingOverrides to sd here, this feels safer, as subject can be passed in
        // differently from various methods.
        applyStudyRoutingToParams(sd, sessionDir, params);

        PrearcUtils.cleanLockDirs(sd.getSessionDataTriple());

        try {
            final File sessionXmlFile = new File(sessionDir.getPath() + ".xml");
            log.info("Attempting to build prearchive session in folder '{}' into the session XML file '{}'",
                     sessionDir.getPath(), sessionXmlFile.getPath());

            final Boolean success = new XNATSessionBuilder(sessionDir, sessionXmlFile, true, params).call();
            if (BooleanUtils.isNotTrue(success)) {
                throw new PrearcDatabase.SyncFailedException("Error building session");
            }
        } catch (PrearcDatabase.SyncFailedException e) {
            throw e;
        } catch (Throwable t) {
            throw new PrearcDatabase.SyncFailedException("Error building session", t);
        }
    }

    /**
     * Checks study routing for subject/label overrides and applies them to the session data.
     * Uses the study instance UID from {@link SessionData#getTag()}.
     */
    public static void applyStudyRoutingOverrides(final SessionData sd) {
        try {
            final StudyRouting routing = getStudyRouting(sd.getTag());
            if (routing == null) {
                return;
            }

            if (StringUtils.isNotBlank(routing.getSubjectId())) {
                log.debug("Study routing subject override for UID {}: '{}' -> '{}'",
                          sd.getTag(), sd.getSubject(), routing.getSubjectId());
                sd.setSubject(routing.getSubjectId());
            }
            if (StringUtils.isNotBlank(routing.getLabel())) {
                log.debug("Study routing label override for UID {}: '{}' -> '{}'",
                          sd.getTag(), sd.getName(), routing.getLabel());
                sd.setName(routing.getLabel());
            }
        } catch (Exception e) {
            log.warn("Error checking study routing; proceeding without routing overrides.", e);
        }
    }

    /**
     * Checks study routing for subject/label overrides and applies them to the build params.
     * Gets the study instance UID from {@link SessionData#getTag()} if available, or reads
     * it from a DICOM file in the session directory as a fallback.
     */
    private static void applyStudyRoutingToParams(final SessionData sd, final File sessionDir,
                                                  final Map<String, String> params) {
        try {
            final String studyInstanceUid = getStudyInstanceUid(sd, sessionDir);
            final StudyRouting routing = getStudyRouting(studyInstanceUid);
            if (routing == null) {
                return;
            }

            if (StringUtils.isNotBlank(routing.getSubjectId())) {
                log.debug("Study routing subject override for UID {}: '{}' -> '{}'",
                          studyInstanceUid, params.get(PARAM_SUBJECT_ID), routing.getSubjectId());
                params.put(PARAM_SUBJECT_ID, routing.getSubjectId());
            }
            if (StringUtils.isNotBlank(routing.getLabel())) {
                log.debug("Study routing label override for UID {}: '{}' -> '{}'",
                          studyInstanceUid, params.get(PARAM_LABEL), routing.getLabel());
                params.put(PARAM_LABEL, routing.getLabel());
            }
        } catch (Exception e) {
            log.warn("Error checking study routing during session build; proceeding without routing overrides.", e);
        }
    }

    /**
     * Looks up the {@link StudyRouting} for the given study instance UID.
     *
     * @return the routing, or {@code null} if the UID is blank, the service is unavailable, or no routing exists
     */
    @Nullable
    private static StudyRouting getStudyRouting(final String studyInstanceUid) {
        if (StringUtils.isBlank(studyInstanceUid)) {
            return null;
        }
        final StudyRoutingService routingService = XDAT.getContextService().getBean(StudyRoutingService.class);
        if (routingService == null) {
            return null;
        }
        return routingService.getStudyRouting(studyInstanceUid);
    }

    /**
     * Gets the study instance UID, first from {@link SessionData#getTag()}, then by reading
     * the first DICOM file found in the session directory as a fallback.
     */
    private static String getStudyInstanceUid(final SessionData sd, final File sessionDir) {
        if (StringUtils.isNotBlank(sd.getTag())) {
            return sd.getTag();
        }
        // Fallback: read from the first DICOM file in the session directory
        final File[] scanDirs = sessionDir.listFiles(File::isDirectory);
        if (scanDirs == null) {
            return null;
        }
        for (final File scanDir : scanDirs) {
            try (final DirectoryStream<Path> stream = Files.newDirectoryStream(scanDir.toPath())) {
                for (final Path path : stream) {
                    if (Files.isRegularFile(path) && !path.toString().endsWith(".xml")) {
                        try (final DicomInputStream dis = new DicomInputStream(path.toFile())) {
                            final Attributes attrs = dis.readDataset(Tag.StudyInstanceUID + 1);
                            final String uid = attrs.getString(Tag.StudyInstanceUID);
                            if (StringUtils.isNotBlank(uid)) {
                                return uid;
                            }
                        }
                        break;
                    }
                }
            } catch (Exception e) {
                // Not a DICOM file or couldn't read, try next scan dir
            }
        }
        return null;
    }

    public static void setupScans(final XnatImagesessiondata session, final String root) {
        final String fixedRootPath = fixRootPath(root);
        for (XnatImagescandataI scan : session.getScans_scan()) {
            for (final XnatAbstractresourceI resource : scan.getFile()) {
                updateResourceWithArchivePathAndPopulateStats((XnatAbstractresource) resource, fixedRootPath, true);
            }
        }
        for (final XnatAbstractresourceI resource : session.getResources_resource()) {
            updateResourceWithArchivePathAndPopulateStats((XnatAbstractresource) resource, fixedRootPath, false);
        }
    }

    public static void cleanupScans(final XnatImagesessiondata session, final String rootPath, final EventMetaI c) {
        final String          fixedRootPath = fixRootPath(rootPath);
        final XnatProjectdata project       = session.getProjectData();
        final boolean         checksums     = getChecksumConfiguration(project);

        Stream.concat(session.getScans_scan()
                .stream()
                .map(XnatImagescandataI::getFile).flatMap(Collection::stream), session.getResources_resource().stream())
               .filter(XnatResourcecatalog.class::isInstance)
               .map(XnatResourcecatalog.class::cast)
               .forEach(catalog -> {
                   try {
                       // read, formalize and write under one exclusive lock rather than a read lock then a write lock
                       CatalogUtils.updateCatalog(fixedRootPath, catalog, project.getId(), checksums,
                               catalogData -> CatalogUtils.formalizeCatalog(catalogData.catBean, catalogData.catPath, catalogData.project, c.getUser(), c, checksums, false));
                   } catch (Exception e) {
                       log.error("An error occurred trying to write catalog data for {}", catalog.getUri(), e);
                   }
               });
    }

    private static void updateResourceWithArchivePathAndPopulateStats(XnatAbstractresource resource, String root, boolean setContentToRawIfMissing) {
        resource.prependPathsWith(root);
        if (setContentToRawIfMissing && StringUtils.isBlank(resource.getContent())) {
            ((XnatResource) resource).setContent("RAW");
        }
        if (resource instanceof XnatResourcecatalog resourcecatalog) {
            resourcecatalog.clearFiles();
        }
        CatalogUtils.populateStats(resource, root);
    }

    private static void updateNewSessionMetadataWithExistingObject(final SessionData updatedSession,
                                                                   final String project,
                                                                   final String timestamp,
                                                                   final String session) {
        final SessionData currentSession;
        try {
            currentSession = PrearcDatabase.getSession(session, timestamp, project);

            // If tag (study instance uid) is not set, this session doesn't exist: Don't attempt to persist its config.
            if (currentSession == null || StringUtils.isBlank(currentSession.getTag())) {
                return;
            }

            // Ensure study instance uid is set
            if (StringUtils.isBlank(updatedSession.getTag())) {
                updatedSession.setTag(currentSession.getTag());
            }

            // Update config fields to match existing session
            populatePrearchiveSessionConfigFields(updatedSession, currentSession);
        } catch (Exception e) {
            log.error("Error updating session {} with data from existing prearchive row", updatedSession, e);
        }
    }

    private static void populatePrearchiveSessionConfigFields(final SessionData newSession,
                                                              final SessionData existingSession) {
        newSession.setAutoArchive(existingSession.getAutoArchive());
        newSession.setPreventAnon(existingSession.getPreventAnon());
        newSession.setSource(existingSession.getSource());
        newSession.setPreventAutoCommit(existingSession.getPreventAutoCommit());
    }

    private static final int NUM_LOCKS = 128;

    @SuppressWarnings("UnstableApiUsage")
    // Striped is marked as @Beta in our guava version, but not in current version
    private static final Striped<Lock> lockFileSyncLock = Striped.lazyWeakLock(NUM_LOCKS);

    /**
     * Get the directory into which we'll store a temporary lockfile to ensure concurrent DICOM sends don't write to
     * the same file in the prearchive
     * @param session the prearchive session identifier (triple)
     * @return the lock file directory
     */
    public static File getLockFolderForSession(final SessionDataTriple session) {
        return org.nrg.xnat.utils.FileUtils.buildCacheSubDir("prearc_locks", session.getProject(),
                session.getTimestamp() + session.getFolderName());
    }

    /**
     * This method will attempt to create a lock for the referenced file, and return a PrearcFileLock for managing the lock.
     * <p/>
     * If the file is already locked, it will throw a SessionFileLockException.
     * <p/>
     * The file locking for prearchive file manipulation is performed on a shadow copy of the actual file.
     * The file receipt process includes a write, copy to anon, delete, and copy back.  File locks are lost
     * as soon as their associated streams are closed.  So to do file locking on the actual file, we'd have to
     * refactor the code considerably so that a single stream (or more likely RandomAccessFile) could be used and
     * kept open through all of those processes.  For the time being, we'll create a shadow (empty) file in the cache space
     * to lock instead.  This has the added convenience of making it really easy for other processes to review the contents of
     * a cache dir to see if any locks are currently open (see isSessionReceiving()).
     * <p/>
     * ATTENTION: You must call the .release() method on the returned object to unlock the file.
     *
     * @param session  The session to be locked.
     * @param filename The filename to be locked.
     *
     * @return PrearcFileLock
     *
     * @throws SessionFileLockException When an attempt is made to access a locked file.
     * @throws IOException              When an error occurs reading or writing data.
     */
    public static PrearcFileLock lockFile(final SessionDataTriple session, final String filename) throws SessionFileLockException, IOException {
        //putting these in a subdirectory of the cache space
        //this will allow other features to see if there are any locks in this session.
        final File lockFolder = getLockFolderForSession(session);

        if (!lockFolder.exists()) {
            lockFolder.mkdirs();
        }

        final File             lockFile = new File(lockFolder, filename);
        final FileLock         lock;
        final FileOutputStream stream;
        final FileChannel      channel;

        // Acquire lock on the lock file, which is used to prevent concurrent DICOM sends from attempting to write
        // to the same file.
        final Lock lockfileLock = obtainAndLockStripedLockForPrearchiveSession(session);
        try {
            //the lock will be lost if this stream is closed.
            stream = new FileOutputStream(lockFile);
            channel = stream.getChannel();

            try {
                lock = channel.tryLock();
                if (lock == null) {
                    stream.close();
                    throw new SessionFileLockException(session, filename);
                }
            } catch (OverlappingFileLockException e) {
                stream.close();
                throw new SessionFileLockException(session, filename, e);
            }
        } finally {
            releaseStripedLockForPrearchiveSession(session, lockfileLock);
        }

        return new PrearcFileLock(lockFile, lock, stream);
    }

    /**
     * Delete the empty directories that are generated by the prearc import processes
     * Update XNAT-8361: leave project directories in place because locking to delete these causes a performance bottleneck
     *
     * @param session The session to be cleaned.
     */
    public static void cleanLockDirs(final SessionDataTriple session) {
        final File lockFolder = getLockFolderForSession(session);

        // Acquire lock to prevent #lockFile(SessionDataTriple, String) method from attempting to write to this directory
        // while we're in the middle of clearing it
        final Lock lockfileLock = obtainAndLockStripedLockForPrearchiveSession(session);
        try {
            deleteDirectoryIfEmpty(lockFolder);
        } finally {
            releaseStripedLockForPrearchiveSession(session, lockfileLock);
        }
    }

    private static boolean deleteDirectoryIfEmpty(final File directory) {
        try {
            Files.delete(directory.toPath());
            return true;
        } catch (DirectoryNotEmptyException e) {
            return false;
        } catch (NoSuchFileException e) {
            // Directory doesn't exist, treat this as "successfully deleted since the end state is what was desired
            return true;
        } catch (IOException e) {
            log.warn("Issue deleting temporary prearchive lock directory {}", directory, e);
            return false;
        }
    }

    private static Lock obtainAndLockStripedLockForPrearchiveSession(final SessionDataTriple session) {
        @SuppressWarnings("UnstableApiUsage") final Lock lockfileLock = lockFileSyncLock.get(session);
        log.debug("Acquiring lock for prearchive session {}", session);
        lockfileLock.lock();
        log.debug("Acquired lock for prearchive session {}", session);
        return lockfileLock;
    }

    private static void releaseStripedLockForPrearchiveSession(final SessionDataTriple session, final Lock lockfileLock) {
        log.debug("Releasing lock for prearchive session {}", session);
        lockfileLock.unlock();
    }

    /**
     * File Lock maintenance object.
     *
     * @author tim@deck5consulting.com
     */
    public static class PrearcFileLock {
        private final File             f;
        private final FileLock         lock;
        private final FileOutputStream stream;

        public PrearcFileLock(final File f, final FileLock fl, final FileOutputStream stream) {
            this.f = f;
            this.stream = stream;
            this.lock = fl;
        }

        /**
         * releases the lock on the file by closing the associated stream, and deleting the shadow file.
         * amended to specifically release the file lock, in case closing the stream was inadequate.
         */
        public void release() {
            try {
                if (lock != null) {
                    try {
                        lock.release();
                    } catch (Exception e) {
                        // ignore
                    }
                }
                if (stream != null) {
                    stream.close();
                }
            } catch (Exception e) {
                //ignore
            }

            FileUtils.deleteQuietly(f);
        }
    }

    /**
     * Thrown when a file is already locked, but an additional lock is requested.
     *
     * @author tim@deck5consulting.com
     */
    public static class SessionFileLockException extends Exception {
        private static final long serialVersionUID = 7752495772994240672L;

        public SessionFileLockException(SessionDataTriple session, String fileName) {
            this(session, fileName, new Exception());
        }

        public SessionFileLockException(SessionDataTriple session, String fileName, Exception e) {
            super("Unable to obtain lock on %4$s within %1$s/%2$s/%3$s".formatted(session.getProject(), session.getTimestamp(), session.getFolderName(), fileName), e);
        }
    }

    public static boolean parseParam(Map<String, Object> parameters, String paramName, boolean defaultValue) {
        if (!parameters.containsKey(paramName)) {
            return defaultValue;
        }
        Object value = parameters.get(paramName);
        if (value instanceof String string) {
            return Boolean.parseBoolean(string);
        } else if (value instanceof Boolean boolean1) {
            return boolean1;
        } else {
            log.error("{} is not a valid value for {}, using default {}", value, paramName, defaultValue);
            return defaultValue;
        }
    }

    /**
     * Update the prearchive session status to queued for the operation and queue the JMS request. If sending the JMS
     * request throws an exception, attempt to restore the prearchive session status to its prior state.
     *
     * @param request The request to be queued.
     *
     * @return true if the operation was queued, false otherwise.
     *
     * @throws Exception When an error occurs setting the prearchive session status or sending the JMS request.
     */
    public static boolean queuePrearchiveOperation(final PrearchiveOperationRequest request) throws Exception {
        return queuePrearchiveOperation(request, false);
    }

    /**
     * Update the prearchive session status to queued for the operation and queue the JMS request. If sending the JMS
     * request throws an exception, attempt to restore the prearchive session status to its prior state.
     *
     * @param request      The request to be queued.
     * @param overrideLock When true, the session is queued even if it is currently locked. Only site administrators
     *                     should be able to reach this with a value of true: see XNAT-8767.
     *
     * @return true if the operation was queued, false otherwise.
     *
     * @throws Exception When an error occurs setting the prearchive session status or sending the JMS request.
     */
    public static boolean queuePrearchiveOperation(final PrearchiveOperationRequest request, final boolean overrideLock) throws Exception {
        final SessionData sessionData = request.getSessionData();
        final Operation operation = request.getOperation();
        final PrearcStatus originalStatus = sessionData.getStatus();

        if (originalStatus != null && originalStatus.toString().startsWith(PREFIX_QUEUED)) {
            log.warn("Session {} is already queued with status {}, cannot queue another operation",
                    sessionData.getSessionDataTriple(), originalStatus);
            return false;
        }

        if (!PrearcDatabase.setStatus(sessionData, operation.getQueuedStatus(), overrideLock)) {
            log.warn("Unable to set prearchive status to {} for {} due to another active operation on the prearchive row",
                    operation.getQueuedStatus(), sessionData.getSessionDataTriple());
            return false;
        }

        return sendQueuedRequest(request, originalStatus, overrideLock);
    }

    /**
     * As {@link #queuePrearchiveOperation(PrearchiveOperationRequest)}, which refuses a session that is already queued
     * or locked, but the session is queued only if its status is still the one in the request's session data, checked
     * and changed in one statement. Of several callers racing to queue the same session, such as the session XML
     * rebuilders on two nodes, only one queues it.
     *
     * @param request The request to be queued.
     *
     * @return true if the operation was queued, false if the session was already queued or locked or its status had
     *         changed.
     *
     * @throws Exception When an error occurs setting the prearchive session status or sending the JMS request.
     */
    public static boolean queuePrearchiveOperationIfUnchanged(final PrearchiveOperationRequest request) throws Exception {
        final SessionData  sessionData    = request.getSessionData();
        final Operation    operation      = request.getOperation();
        final PrearcStatus originalStatus = sessionData.getStatus();
        if (originalStatus == null || originalStatus.toString().startsWith(PREFIX_QUEUED) || PrearcLockRecovery.isLockedStatus(originalStatus)) {
            log.warn("Session {} has status {}, which is unknown, already queued, or in process; not queuing {}",
                    sessionData.getSessionDataTriple(), originalStatus, operation);
            return false;
        }
        if (!PrearcDatabase.setStatusIfCurrent(sessionData, originalStatus, operation.getQueuedStatus())) {
            log.info("Session {} is no longer {}, so something else has queued or changed it; not queuing {}",
                    sessionData.getSessionDataTriple(), originalStatus, operation);
            return false;
        }
        return sendQueuedRequest(request, originalStatus, false);
    }

    private static boolean sendQueuedRequest(final PrearchiveOperationRequest request, final PrearcStatus originalStatus, final boolean overrideLock) throws Exception {
        final SessionData sessionData = request.getSessionData();
        final Operation   operation   = request.getOperation();
        try {
            XDAT.sendJmsRequest(request);
            return true;
        } catch (Exception e) {
            log.error("Unable to queue prearchive operation {} for {}", operation, sessionData, e);
            // The session is no longer locked at this point, since we just set it to a queued status, so restoring a
            // lock we were asked to override would succeed and strand the session all over again. Fail to ERROR
            // instead, which leaves it visible and recoverable. See XNAT-8767.
            //
            // overrideLock is passed through rather than hard-coded: callers that did not ask to break a lock must
            // keep the original behaviour of leaving the row alone if something else has taken it in the meantime.
            final PrearcStatus rollbackStatus = overrideLock && PrearcLockRecovery.isLockedStatus(originalStatus) ? PrearcStatus.ERROR : originalStatus;
            PrearcDatabase.setStatus(sessionData, rollbackStatus, overrideLock);
            throw e;
        }
    }

    @Nonnull
    private static String fixRootPath(final String rootPath) {
        return StringUtils.appendIfMissing(StringUtils.replaceChars(rootPath, '\\', '/'), "/");
    }

    private static boolean getChecksumConfiguration(final XnatProjectdata project) {
        try {
            return CatalogUtils.getChecksumConfiguration(project);
        } catch (ConfigServiceException e) {
            return false;
        }
    }
}
