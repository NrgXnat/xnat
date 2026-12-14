/*
 * web: org.nrg.xnat.turbine.utils.ProjectAccessRequest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine.utils;

import com.google.common.collect.ImmutableMap;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.log4j.Logger;
import org.apache.velocity.Template;
import org.apache.velocity.app.Velocity;
import org.apache.velocity.context.Context;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.display.DisplayManager;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.om.base.BaseXnatProjectdata;
import org.nrg.xdat.security.UserGroupI;
import org.nrg.xdat.security.helpers.Groups;
import org.nrg.xdat.security.helpers.UserHelper;
import org.nrg.xdat.turbine.utils.TurbineUtils;
import org.nrg.xft.XFTTable;
import org.nrg.xft.db.ItemAccessHistory;
import org.nrg.xft.db.PoolDBUtils;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.event.EventUtils;
import org.nrg.xft.event.XftItemEventI;
import org.nrg.xft.event.persist.PersistentWorkflowI;
import org.nrg.xft.exception.DBPoolException;
import org.nrg.xft.exception.InvalidPermissionException;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.exceptions.XFTItemNotFoundException;
import org.nrg.xnat.exceptions.XNATException;
import org.nrg.xnat.utils.WorkflowUtils;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import javax.mail.MessagingException;
import java.io.StringWriter;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.nrg.xdat.om.base.BaseXnatProjectdata.getProjectByIDorAlias;
import static org.nrg.xdat.om.base.auto.AutoXnatProjectdata.*;
import static org.nrg.xft.event.XftItemEventI.OPERATION;

public class ProjectAccessRequest {
    public static final String PAR_BY_ID = " par_id=%s";
    public static final String PAR_BY_GUID = " guid='%s'";
    public static final String PAR_BY_USER_AND_PROJ_ID = " user_id=%s AND proj_id='%s'";
    public static final String PAR_BY_EMAIL = " xs_par_table.email='%s' AND approval_date IS NULL";

    public static final Map<String, Pattern> PAR_PATTERNS = new HashMap<String, Pattern>() {{
        put("ID %s", Pattern.compile(PAR_BY_ID.formatted("(.*?)")));
        put("GUID %s", Pattern.compile(PAR_BY_GUID.formatted("(.*?)")));
        put("ID %s for project %s", Pattern.compile(PAR_BY_USER_AND_PROJ_ID.formatted("(.*?)", "(.*?)")));
        put("Email %s", Pattern.compile(PAR_BY_EMAIL.formatted("(.*?)")));
    }};

    public ProjectAccessRequest(final String query, final UserI user) throws XNATException, SQLException, DBPoolException {
        XFTTable table = runInitQuery(query, user);
        table.resetRowCursor();
        int numRows = table.getNumRows();
        if (numRows == 0) {
            throw new XFTItemNotFoundException("Found no results for project access request search, should return one and only one.", user) {{
                setQuery(query);
            }};
        } else if (numRows > 1) {
            if (logger.isInfoEnabled()) {
                logger.info("Found " + numRows + " results for project access request search, should return one and only one for: " + getIdentifierFromQuery(query) + "\n" + query);
            }
        }
        initializeFromDataRow(table.nextRow());
    }

    @SuppressWarnings("RedundantThrows")
    public ProjectAccessRequest(Object[] row) throws SQLException, DBPoolException {
        initializeFromDataRow(row);
    }

    /**
     * @return the _userString
     */
    @SuppressWarnings("unused")
    public String getUserString() {
        return _userString;
    }
    /**
     * @param userString the user string to set
     */
    public void setUserString(String userString) {
        _userString = userString;
    }
    /**
     * @return The user ID for the request approver
     */
    @SuppressWarnings("unused")
    public Integer getApproverUserId() {
        return _approverUserId;
    }
    /**
     * @param approverUserId    The user ID to set for the request approver
     */
    public void setApproverUserId(Integer approverUserId) {
        _approverUserId = approverUserId;
    }
    /**
     * @return the username
     */
    public Integer getUserId() {
        return _userId;
    }

    /**
     * @param userId    The ID of the user
     */
    public void setUserId(Integer userId) {
        _userId = userId;
    }

    /**
     * Gets the email associated with this request.
     * @return A string containing the email associated with this request.
     */
    public String getEmail() {
		return _email;
	}

    /**
     * Sets the email associated with this request.
     * @param email    A string containing the email associated with this request.
     */
	public void setEmail(String email) {
		PoolDBUtils.CheckSpecialSQLChars(email);
		_email = email;
	}

	/**
     * Gets the email associated with this request.
     * @return A string containing the email associated with this request.
     */
    public String getHashedEmail() {
        return DigestUtils.md5Hex(_email);
    }

    /**
     * Gets the GUID for this request.
     * @return A string containing the GUID for this request.
     */
    public String getGuid() {
		return _guid;
	}

    /**
     * Sets the GUID for this request.
     * @param  guid    A string containing the GUID for this request.
     */
	public void setGuid(String guid) {
		PoolDBUtils.CheckSpecialSQLChars(guid);
		_guid = guid;
	}

	/**
     * @return the approvalDate
     */
    public Date getApprovalDate() {
        return _approvalDate;
    }
    /**
     * @param approvalDate the approvalDate to set
     */
    public void setApprovalDate(Date approvalDate) {
        _approvalDate = approvalDate;
    }
    /**
     * @return the createDate
     */
    public Date getCreateDate() {
        return _createDate;
    }
    /**
     * @param createDate the createDate to set
     */
    public void setCreateDate(Date createDate) {
        _createDate = createDate;
    }
    /**
     * @return the level
     */
    public String getLevel() {
        return _level;
    }
    /**
     * @param level the level to set
     */
    public void setLevel(String level) {
		PoolDBUtils.CheckSpecialSQLChars(level);
        _level = level;
    }
    /**
     * @return the _projectId
     */
    public String getProjectId() {
        return _projectId;
    }
    /**
     * @param projectId the _projectId to set
     */
    public void setProjectId(String projectId) {
		PoolDBUtils.CheckSpecialSQLChars(projectId);
        _projectId = projectId;
    }

    /**
     * @return the _requestId
     */
    public Integer getRequestId() {
        return _requestId;
    }

    /**
     * @param requestId the _requestId to set
     */
    public void setRequestId(Integer requestId) {
        _requestId = requestId;
    }

    /**
     * @return the approved
     */
    public Boolean getApproved(){
        return _approved;
    }

    /**
     * @param approved the approved to set
     */
    public void setApproved(boolean approved) {
        _approved = approved;
    }

    /**
     * Save the project access request with the <b>user</b> as the request approver.
     * @param user    The user to specify as the request approver.
     * @throws Exception When an unexpected error occurs.
     */
    public void save(UserI user) throws Exception{
        if (!CREATED_PAR_TABLE.get()) {
            CreatePARTable();
        }

        // Every value here is bound, never written into the SQL text. The project, level and email of a request
        // all come from requests.
        final MapSqlParameterSource parameters = new MapSqlParameterSource("projectId", _projectId).addValue("level", _level);
        final StringBuilder         query;
        if (_requestId == null) {
            // New request
            query = new StringBuilder("INSERT INTO xs_par_table (proj_id, level, user_id");
            if (_approved != null) {
                query.append(", approval_date, approved, approver_id");
            }
            query.append(") VALUES (:projectId, :level, :userId");
            parameters.addValue("userId", _userId);
            if (_approved != null) {
                query.append(", ").append(approvalDateExpression(parameters)).append(", :approved, :approverId");
                parameters.addValue("approved", _approved).addValue("approverId", user.getID());
            }
            query.append(")");
        } else {
            // Existing request
            query = new StringBuilder("UPDATE xs_par_table SET proj_id = :projectId, level = :level");
            if (_userId != null) {
                query.append(", user_id = :userId");
                parameters.addValue("userId", _userId);
            }
            if (_email != null) {
                query.append(", email = :email");
                parameters.addValue("email", _email);
            }
            if (_approved != null) {
                query.append(", approval_date = ").append(approvalDateExpression(parameters)).append(", approved = :approved");
                parameters.addValue("approved", _approved);
            }
            query.append(" WHERE par_id = :requestId");
            parameters.addValue("requestId", _requestId);
        }
        XDAT.getNamedParameterJdbcTemplate().update(query.toString(), parameters);
    }

    private String approvalDateExpression(final MapSqlParameterSource parameters) {
        if (_approvalDate == null) {
            return "NOW()";
        }
        parameters.addValue("approvalDate", new Timestamp(_approvalDate.getTime()));
        return ":approvalDate";
    }

    /**
     * Processes the project access request, setting the <b>user</b> as the accepting or declining user. If the user's
     * email is the address this request was sent to, ignoring case, this also processes the other open requests sent
     * to that address. A user with another email processes only this request, which is then set to the user's email.
     * @param user         The user who accepts or declines the request.
     * @param accept       Whether the request was accepted or declined.
     * @param eventType    A system event for tracking requests.
     * @param reason       The reason for the operation.
     * @param comment      Any related comments.
     * @return The display names of the projects whose requests were accepted or declined.
     * @throws Exception When an unexpected error occurs.
     */
    public List<String> process(UserI user, boolean accept, EventUtils.TYPE eventType, String reason, String comment) throws Exception {
        return process(user, accept, eventType, reason, comment, true);
    }

    public static boolean isParTableCreated() {
        return CREATED_PAR_TABLE.get();
    }

    public static ProjectAccessRequest RequestPARById(Integer id, UserI user) {
        return id == null ? null : findOne("par_id = :id", new MapSqlParameterSource("id", id), user);
    }

    public static ProjectAccessRequest RequestPARByGUID(String guid, UserI user) {
        // A PAR guid is a UUID, so anything else can't match a request. Return null without querying.
        if (guid == null || !GUID_PATTERN.matcher(guid).matches()) {
            return null;
        }
        return findOne("guid = :guid", new MapSqlParameterSource("guid", guid), user);
    }

    private static final Pattern GUID_PATTERN = Pattern.compile("^[0-9a-fA-F]{8}-([0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}$");

    public static ProjectAccessRequest RequestPARByUserProject(Integer userId, String projectId, UserI user) {
        return findOne("user_id = :userId AND proj_id = :projectId", new MapSqlParameterSource("userId", userId).addValue("projectId", projectId), user);
    }

    public static List<ProjectAccessRequest> RequestPARsByUserEmail(String email, UserI user) {
        return find("xs_par_table.email = :email AND approval_date IS NULL", new MapSqlParameterSource("email", email), user);
    }

    /**
     * Finds the requests that match a condition. The condition is SQL written in this class, with a named
     * parameter wherever a value goes, and the values are bound. An email address or a project ID can hold a quote
     * mark, so none of them may be written into the SQL text.
     *
     * @param where      The condition, with named parameters.
     * @param parameters The values for the parameters.
     * @param user       The user making the request, for the log. May be null.
     *
     * @return The matching requests. Empty if there are none or the query fails.
     */
    private static List<ProjectAccessRequest> find(final String where, final MapSqlParameterSource parameters, final UserI user) {
        try {
            if (!CREATED_PAR_TABLE.get()) {
                CreatePARTable();
            }
            return XDAT.getNamedParameterJdbcTemplate().query(QUERY_GET_PAR_WHERE + where, parameters, (results, index) -> {
                final Object[] row = new Object[PAR_COLUMN_COUNT];
                for (int column = 0; column < row.length; column++) {
                    row[column] = results.getObject(column + 1);
                }
                final ProjectAccessRequest par = new ProjectAccessRequest();
                par.initializeFromDataRow(row);
                return par;
            });
        } catch (Exception exception) {
            _logger.error("Error occurred while requesting project access requests for user [" + (user != null ? user.getUsername() : null) + "] where " + where, exception);
            return new ArrayList<>();
        }
    }

    private static ProjectAccessRequest findOne(final String where, final MapSqlParameterSource parameters, final UserI user) {
        final List<ProjectAccessRequest> found = find(where, parameters, user);
        if (found.size() > 1) {
            _logger.info("Found " + found.size() + " results for project access request search, should return one and only one, where " + where);
        }
        return found.isEmpty() ? null : found.get(0);
    }

    /**
     * Finds the group a request's level names, among the project's own groups. A level is either a group's full ID
     * or the part after the project's ID, such as <b>member</b>.
     *
     * <p>A level is stored as the requester or inviter wrote it. A group that is not tagged with the project is
     * never returned, whatever its ID looks like.</p>
     *
     * @param projectId The project's ID.
     * @param level     The level from the request.
     *
     * @return The group, or null if the level names no group of the project.
     */
    public static UserGroupI findProjectGroup(final String projectId, final String level) {
        if (StringUtils.isAnyBlank(projectId, level)) {
            return null;
        }
        for (final String groupId : Arrays.asList(level, projectId + "_" + level, projectId + "_" + level.toLowerCase())) {
            final UserGroupI group = Groups.getGroup(groupId);
            if (BaseXnatProjectdata.isGroupOfProject(group, projectId)) {
                return group;
            }
        }
        return null;
    }

    /**
     * Tests whether this is an invitation: a project owner asked someone, by email, to join. The other kind of
     * request is one a user files for themselves, which a project owner approves or declines.
     *
     * @return <b>true</b> if this request is an invitation, <b>false</b> otherwise.
     */
    public boolean isInvitation() {
        return StringUtils.isNotBlank(_guid) && StringUtils.isNotBlank(_email);
    }

    /**
     * @deprecated The condition is run as SQL as it is written. Nothing in XNAT calls this now. Use the methods that
     *             take the values to look for.
     */
    @Deprecated
    public static ProjectAccessRequest RequestPAR(String where, UserI user) {
        try {
            String query = getPARQuery(where);
            return new ProjectAccessRequest(query, user);
        } catch (Exception exception) {
            _logger.error("Error occurred while requesting project access request for user [" + (user != null ? user.getUsername() : null) + "]: " + where, exception);
            return null;
        }
    }

    /**
     * @deprecated The condition is run as SQL as it is written. Nothing in XNAT calls this now. Use the methods that
     *             take the values to look for.
     */
    @Deprecated
    public static List<ProjectAccessRequest> RequestPARs(String where, UserI user) {
        final List<ProjectAccessRequest> PARs = new ArrayList<>();
        try {
            String query = getPARQuery(where);
            XFTTable table = runInitQuery(query, user);
            table.resetRowCursor();
            while (table.hasMoreRows()) {
                ProjectAccessRequest par = new ProjectAccessRequest(query, user);
                par.initializeFromDataRow(table.nextRow());
                PARs.add(par);
            }
        } catch (Exception exception) {
            final String identifier = user != null ? user.getUsername() : getIdentifierFromWhere(where);
            _logger.error("Error occurred while requesting project access requests for user [" + identifier + "]: " + where, exception);
        }
        return PARs;
    }

    private static String getIdentifierFromQuery(final String query) {
        if (query.contains("where ")) {
            return query.substring(query.indexOf("where ") + "where ".length());
        }
        return query;
    }

    private static String getIdentifierFromWhere(final String where) {
        for (final Map.Entry<String, Pattern> entry: PAR_PATTERNS.entrySet()) {
            Pattern pattern = entry.getValue();
            Matcher matcher = pattern.matcher(where);
            if (matcher.matches()) {
                if (matcher.groupCount() == 2) {
                    return entry.getKey().formatted(matcher.group(1), matcher.group(2));
                } else {
                    return entry.getKey().formatted(matcher.group(1));
                }
            }
        }
        return null;
    }

    public static void CreatePAR(String pID, String level, UserI user){
        try {
            if (!CREATED_PAR_TABLE.get()) {
                CreatePARTable();
            }

            if (findProjectGroup(pID, level) == null) {
                _logger.warn("Refused a request by " + user.getUsername() + " for access to project " + pID + ": the level asked for is not one of the project's groups.");
                return;
            }
            XDAT.getNamedParameterJdbcTemplate().update("INSERT INTO xs_par_table (proj_id, user_id, level) VALUES (:projectId, :userId, :level)",
                                                        new MapSqlParameterSource("projectId", pID).addValue("userId", user.getID()).addValue("level", level));
        } catch (Exception e) {
            _logger.error("", e);
        }
    }

    public static synchronized void CreatePARTable() {
        try {
            if (!CREATED_PAR_TABLE.get()) {

                String query = "SELECT relname FROM pg_catalog.pg_class WHERE relname = LOWER('xs_par_table');";
                String exists = (String) PoolDBUtils.ReturnStatisticQuery(query, "relname", PoolDBUtils.getDefaultDBName(), null);

                if (exists != null) {
                    //check for email column (added 6/2/08)
                    boolean containsEmail = false, containsGuid = false;
                    PoolDBUtils con = new PoolDBUtils();
                    XFTTable t = con.executeSelectQuery("select LOWER(attname) as col_name,typname, attnotnull from pg_attribute, pg_class,pg_type where attrelid = pg_class.oid AND atttypid=pg_type.oid AND attnum>0 and LOWER(relname) = 'xs_par_table';", PoolDBUtils.getDefaultDBName(), null);
        			while (t.hasMoreRows()) {
        				t.nextRow();
                        String colName = t.getCellValue("col_name").toString();
                        if (colName.equals("email")) {
        					containsEmail =true;
                            if (containsGuid) {
        					break;
        				}
                        } else if (colName.equals("guid")) {
                            containsGuid = true;
                            if (containsEmail) {
                                break;
                            }
                        }
        			}

        			if (!containsEmail) {
        				query = "ALTER TABLE xs_par_table ADD COLUMN email VARCHAR(255);";
        				PoolDBUtils.ExecuteNonSelectQuery(query, PoolDBUtils.getDefaultDBName(), null);
        			}
                    if (!containsGuid) {
                        query = "ALTER TABLE xs_par_table ADD COLUMN guid VARCHAR(64);";
                        PoolDBUtils.ExecuteNonSelectQuery(query, PoolDBUtils.getDefaultDBName(), null);
                    }
                } else {
                    query = """
                    CREATE TABLE xs_par_table
                    (
                      par_id SERIAL,
                      proj_id VARCHAR(255),
                      level VARCHAR(255),
                      create_date timestamp DEFAULT now(),
                      user_id integer,
                      approval_date timestamp ,
                      approved boolean,
                      approver_id integer,
                      email VARCHAR(255),
                      guid VARCHAR(64),
                      CONSTRAINT xs_par_table_pkey PRIMARY KEY (par_id),
                      CONSTRAINT xs_par_table_guid_key UNIQUE (guid)
                    )""";

                    PoolDBUtils.ExecuteNonSelectQuery(query, PoolDBUtils.getDefaultDBName(), null);
                }
                CREATED_PAR_TABLE.set(true);
            }
        } catch (Exception exception) {
            _logger.error("Error occurred while creating PAR table", exception);
        }
    }

    public static void InviteUser(XnatProjectdata project, String invitee, UserI user, String subject, String access_level) throws Exception {
    	ProjectAccessRequest request = null;
		try {
            if (!CREATED_PAR_TABLE.get()) {
	             CreatePARTable();
	         }

            // The level has to be one of this project's groups. It is checked again when the invitation is accepted,
            // but an invitation to a level that could never be granted should not be sent at all.
            if (findProjectGroup(project.getId(), access_level) == null) {
                throw new InvalidPermissionException("The level " + StringUtils.abbreviate(access_level, 40) + " is not one of the groups of project " + project.getId());
            }

            String guid = UUID.randomUUID().toString();

            // The values are bound, so an address with an apostrophe in it is stored as it is, and the invitation
            // goes to that address.
            XDAT.getNamedParameterJdbcTemplate().update("INSERT INTO xs_par_table (email, guid, proj_id, approver_id, level) VALUES (:email, :guid, :projectId, :approverId, :level)",
                                                        new MapSqlParameterSource("email", invitee).addValue("guid", guid).addValue("projectId", project.getId()).addValue("approverId", user.getID()).addValue("level", access_level));

            request = findOne("xs_par_table.email = :email AND guid = :guid AND proj_id = :projectId AND approved IS NULL",
                              new MapSqlParameterSource("email", invitee).addValue("guid", guid).addValue("projectId", project.getId()), user);
	    } catch (InvalidPermissionException exception) {
	         throw exception;
	    } catch (Exception exception) {
	         _logger.error("General error occurred when inviting user " + invitee, exception);
	    }
        if (request == null) {
            throw new Exception("The invitation to project " + project.getId() + " could not be stored.");
        }

        String bcc = null;
        if (ArcSpecManager.GetInstance().getEmailspecifications_projectAccess()) {
	        bcc = XDAT.getSiteConfigPreferences().getAdminEmail();
        }

        String from = XDAT.getSiteConfigPreferences().getAdminEmail();

        if(XDAT.getNotificationsPreferences().getSmtpEnabled()) {
            String body = XDAT.getNotificationsPreferences().getEmailMessageInviteProjectAccess();
            body = XDAT.getNotificationsPreferences().replaceCommonAnchorTags(body, user);

            body = body.replaceAll("PROJECT_NAME", project.getName());

            String acceptURL = TurbineUtils.GetFullServerPath() + "/app/action/AcceptProjectAccess/par/" + request._guid + "?hash=" + request.getHashedEmail();

            String acceptLink = "<a href=\"" + acceptURL + "\">" + acceptURL + ".</a>";

            body = body.replaceAll("ACCEPT_URL", acceptLink);

            try {
                XDAT.getMailService().sendHtmlMessage(from, invitee, user.getEmail(), bcc, subject, body);
            } catch (MessagingException exception) {
                _logger.error("Unable to send mail", exception);
                throw exception;
            }
        }


    }

    private ProjectAccessRequest() {
        // Here for creation of objects from initialization functions.
    }

    private List<String> process(final UserI user, final boolean accept, final EventUtils.TYPE eventType, final String reason, final String comment, final boolean processRelated) throws Exception {

        final String parEmail = getEmail();

        // Accepting adds the caller to a group, so everything that could refuse it is checked before the request
        // is marked approved.
        //
        // Only an invitation is accepted by the person it names. A request a user filed for themselves is approved
        // by a project owner, through ProcessAccessRequest, and not by the requester.
        if (accept && !isInvitation()) {
            throw new InvalidPermissionException("The request " + _requestId + " for access to project " + _projectId + " is not an invitation, so it can't be accepted by the user it is for.");
        }
        final XnatProjectdata acceptedProject = accept ? getXnatProjectdatasById(_projectId, null, false) : null;
        final UserGroupI      acceptedGroup   = acceptedProject != null ? findProjectGroup(acceptedProject.getId(), _level) : null;
        if (accept && acceptedGroup == null) {
            throw new InvalidPermissionException("The request " + _requestId + " asks for a level that is not one of the groups of project " + _projectId + ".");
        }

    	setUserId(user.getID());
		setApproved(accept);
		setApprovalDate(Calendar.getInstance().getTime());
        if (!StringUtils.equalsIgnoreCase(parEmail, user.getEmail())) {
            setEmail(user.getEmail());
        }
        save(user);

		if (accept) {

            final XnatProjectdata     project   = acceptedProject;
            final PersistentWorkflowI workflow  = WorkflowUtils.getOrCreateWorkflowData(null, user, SCHEMA_ELEMENT_NAME, _projectId, _projectId, EventUtils.newEventInstance(EventUtils.CATEGORY.PROJECT_ACCESS, eventType, EventUtils.ADD_USER_TO_PROJECT, reason, comment));
            final EventMetaI          eventInfo = workflow.buildEvent();

			try {
                for (final UserGroupI group : Groups.getGroupsForUser(user).values()) {
                    if (StringUtils.equals(group.getTag(), _projectId) && !UserHelper.getUserHelperService(user).isOwner(_projectId)) {
                        Groups.removeUserFromGroup(user, user, group.getId(), eventInfo);
                    }
                }

				final UserGroupI group = Groups.addUserToGroup(acceptedGroup.getId(), user, user, eventInfo);
                Groups.updateUserForGroup(user, group.getId(), group);

                XDAT.triggerXftItemEvent(project, XftItemEventI.UPDATE, ImmutableMap.of(OPERATION, Groups.OPERATION_ADD_USERS, Groups.USERS, Collections.singleton(user.getUsername())));
				WorkflowUtils.complete(workflow, eventInfo);

				try {
					ItemAccessHistory.LogAccess(user, project.getItem(), "report");
				} catch (Throwable e) {
					_logger.error("", e);
				}
			} catch (Exception e) {
				WorkflowUtils.fail(workflow, eventInfo);
				throw e;
			}
        }

        List<String> processedProjects = new ArrayList<String>() {{
            add(getProjectByIDorAlias(getProjectId(), user, false).getDisplayName());
        }};
        // The other open requests sent to the same address are processed only for an account with that address. An
        // account with another address processes just the one request whose link it was given.
        if (processRelated && StringUtils.equalsIgnoreCase(parEmail, user.getEmail())) {
            processedProjects.addAll(processRelatedPARs(parEmail, user, accept, eventType, reason, comment));
        }
        return processedProjects;
    }

    private static XFTTable runInitQuery(final String query, final UserI user) throws SQLException, DBPoolException {
        if (!CREATED_PAR_TABLE.get()) {
            CreatePARTable();
        }

        final String dbName = user != null ? user.getDBName() : PoolDBUtils.getDefaultDBName();
        final String login = user != null ? user.getLogin() : null;

        return XFTTable.Execute(query, dbName, login);
    }

    private void initializeFromDataRow(final Object[] row) {
        if (row[0] != null) {
            setRequestId((Integer) row[0]);
        }

        if (row[1] != null) {
            setProjectId((String) row[1]);
        }

        if (row[2] != null) {
            setLevel((String) row[2]);
        }

        if (row[3] != null) {
            setCreateDate((Date) row[3]);
        }

        if (row[4] != null) {
            setUserId((Integer) row[4]);
        }

        if (row[5] != null) {
            setApprovalDate((Date) row[5]);
        }

        if (row[6] != null) {
            setApproved((Boolean) row[6]);
        }

        if (row[7] != null) {
            setApproverUserId((Integer) row[7]);
        }

        if (row[8] != null) {
            setUserString((String) row[8]);
        }

        if (row[9] != null) {
            setEmail((String) row[9]);
        }

        if (row[10] != null) {
            setGuid((String) row[10]);
        }
    }

    private List<String> processRelatedPARs(String parEmail, UserI user, boolean accept, EventUtils.TYPE eventType, String reason, String comment) {
        final List<String> processedProjects = new ArrayList<>();
        final List<ProjectAccessRequest> parsForEmail = RequestPARsByUserEmail(parEmail, user);
        for(final ProjectAccessRequest par : parsForEmail) {
            try {
                processedProjects.addAll(par.process(user, accept, eventType, reason, comment, false));
            } catch (Exception exception) {
                _logger.error("Error occurred trying to process project access request " + par.getRequestId());
            }
        }
        return processedProjects;
    }

    private static String getPARQuery(String where) {
        return QUERY_GET_PAR.formatted(where);
    }

    private static final Logger _logger = Logger.getLogger(ProjectAccessRequest.class);
    private static final int    PAR_COLUMN_COUNT    = 11;
    private static final String QUERY_GET_PAR_WHERE = "SELECT par_id, proj_id, level, create_date, user_id, approval_date, approved, approver_id, firstname || ' ' || lastname || '(' || xdat_user.email || ')' as user_string, xs_par_table.email, guid FROM xs_par_table LEFT JOIN xdat_user ON xs_par_table.user_id = xdat_user.xdat_user_id WHERE ";
    private static final String QUERY_GET_PAR = "SELECT par_id, proj_id, level, create_date, user_id, approval_date, approved, approver_id, firstname || ' ' || lastname || '(' || xdat_user.email || ')' as user_string, xs_par_table.email, guid FROM xs_par_table LEFT JOIN xdat_user ON xs_par_table.user_id = xdat_user.xdat_user_id WHERE %s;";
    private static final AtomicBoolean CREATED_PAR_TABLE = new AtomicBoolean();

    private Integer _requestId = null;
    private String _projectId = null;
    private String _level = null;
    private String _email = null;
    private String _guid = null;
    private Integer _userId = null;
    private Date _createDate = null;
    private Date _approvalDate = null;
    private Integer _approverUserId = null;
    private Boolean _approved = null;
    private String _userString = null;
}
