/*
 * web: org.nrg.xnat.helpers.prearchive.SessionXMLRebuilder
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.helpers.prearchive;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.nrg.framework.exceptions.NrgServiceError;
import org.nrg.framework.exceptions.NrgServiceRuntimeException;
import org.nrg.framework.node.NodeLockService;
import org.nrg.xft.exception.InvalidPermissionException;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.services.XnatAppInfo;
import org.nrg.xnat.services.messaging.prearchive.PrearchiveOperationRequest;
import org.nrg.xnat.task.AbstractRunOnceTask;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;

import javax.inject.Provider;
import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Calendar;
import java.util.List;

import static org.nrg.xnat.archive.Operation.Rebuild;

/**
 * The Class SessionXMLRebuilder.
 */
@Slf4j
public class SessionXMLRebuilder extends AbstractRunOnceTask {
    public static final String LOCK = "xnat:session-xml-rebuilder";

    /**
     * Instantiates a new session XML rebuilder.
     *
     * @param provider        the provider
     * @param nodeLockService the node lock service
     * @param appInfo         the app info
     * @param jmsTemplate     the jms template
     * @param jdbcTemplate    the jdbc template
     * @param interval        the interval
     * @param cycle           how often each node schedules the rebuilder
     */
    public SessionXMLRebuilder(final Provider<UserI> provider, final NodeLockService nodeLockService, final XnatAppInfo appInfo, final JmsTemplate jmsTemplate, final JdbcTemplate jdbcTemplate, final double interval, final Duration cycle) {
        super(nodeLockService, LOCK, cycle, appInfo, jdbcTemplate);
        _provider = provider;
        _interval = interval;
        _jmsTemplate = jmsTemplate;
    }

    /**
     * Checked before the run-once lock, so a node whose prearchive isn't ready can't take a cycle that a ready node
     * would run.
     */
    @Override
    protected void runTask() {
        if (!PrearcDatabase.ready) {
            log.info("The prearchive database is not ready, exiting.");
            return;
        }
        super.runTask();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void runCycle() {
        try {
            final UserI user = _provider.get();
            if (user == null) {
                log.warn("The user for running the session XML rebuilder process was not found. Aborting for now.");
                return;
            }

            log.trace("Running prearc job as {}", user.getLogin());
            final List<SessionData> allSessions       = PrearcDatabase.getAllSessions();
            final int               totalSessionCount = allSessions.size();

            int updatedSessionCount   = 0;
            int processedSessionCount = 0;
            log.info("Checking whether any prearc entries should be processed, found {} sessions", totalSessionCount);
            if (!allSessions.isEmpty()) {
                final long now = Calendar.getInstance().getTimeInMillis();
                for (final SessionData sessionData : allSessions) {
                    processedSessionCount++;
                    final SessionDataTriple        triple            = sessionData.getSessionDataTriple();
                    final PrearcUtils.PrearcStatus status            = sessionData.getStatus();
                    final Boolean                  preventAutoCommit = sessionData.getPreventAutoCommit();
                    final String                   source            = sessionData.getSource();

                    log.debug("Testing session #{} of {} total, '{}' with status {}, prevent auto commit {}, source {}", processedSessionCount, totalSessionCount, triple, status, preventAutoCommit, source);

                    if (status.equals(PrearcUtils.PrearcStatus.RECEIVING) && !preventAutoCommit && !StringUtils.trimToEmpty(source).equals(SessionData.UPLOADER)) {
                        try {
                            final File   sessionDir = PrearcUtils.getPrearcSessionDir(user, sessionData.getProject(), sessionData.getTimestamp(), sessionData.getFolderName(), false);
                            final long   then       = sessionData.getLastBuiltDate().getTime();
                            final double diff       = diffInMinutes(then, now);

                            log.debug("Prearchive session '{}' is {} minutes old", sessionData, diff);

                            if (diff >= _interval && !PrearcUtils.isSessionReceiving(triple)) {
                                if (PrearcUtils.queuePrearchiveOperationIfUnchanged(new PrearchiveOperationRequest(user, Rebuild, sessionData, sessionDir))) {
                                    updatedSessionCount++;
                                    log.info("Update #{}: prearchive session {} is {} minutes old, greater than configured interval {}, creating JMS queue entry for {} to archive {}", updatedSessionCount, sessionData, diff, _interval, user.getUsername(), sessionData.getExternalUrl());
                                }
                            } else if (diff >= (_interval * 10)) {
                                log.error(String.format("Prearchive session locked for an abnormally large time within %s", PrearcUtils.getLockFolderForSession(triple)));
                            } else if (diff < _interval) {
                                log.debug("Prearchive session {} is {} minutes old, less than configured interval {}, remaining in RECEIVING status", sessionData, diff, _interval);
                            }
                        } catch (IOException e) {
                            final String message = "An error occurred trying to write the session %s %s %s.".formatted(sessionData.getFolderName(), sessionData.getTimestamp(), sessionData.getProject());
                            log.error(message, e);
                        } catch (InvalidPermissionException e) {
                            final String message = "A permissions error occurred trying to write the session %s %s %s.".formatted(sessionData.getFolderName(), sessionData.getTimestamp(), sessionData.getProject());
                            log.error(message, e);
                        } catch (Exception e) {
                            final String message = "An unknown error occurred trying to write the session %s %s %s.".formatted(sessionData.getFolderName(), sessionData.getTimestamp(), sessionData.getProject());
                            log.error(message, e);
                        }
                    }
                }
            }
            log.info("Built {} of {}", updatedSessionCount, processedSessionCount);
        } catch (SessionException e) {
            log.error("", e);
        } catch (SQLException e) {
            // Swallow this message so it doesn't fill the logs before the prearchive is initialized.
            if (!e.getMessage().contains("relation \"xdat_search.prearchive\" does not exist")) {
                log.error("", e);
            }
        } catch (final NrgServiceRuntimeException e) {
            if (e.getServiceError() != NrgServiceError.UserServiceError) {
                throw e;
            }
            log.warn("The user for running the session XML rebuilder process could not be initialized. This probably means the system is still initializing. Check the database if this is not the case.");
        } catch (final Exception e) {
            log.error("An unknown error occurred", e);
        }
    }

    /**
     * Diff in minutes.
     *
     * @param start the start
     * @param end   the end
     *
     * @return the double
     */
    public static double diffInMinutes(final long start, final long end) {
        return Math.floor(Math.floor((double) (end - start) / 1000) / 60);
    }

    private final Provider<UserI> _provider;
    private final double          _interval;
    private final JmsTemplate     _jmsTemplate;
}
