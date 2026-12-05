/*
 * web: org.nrg.xnat.task.AbstractRunOnceTask
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.task;

import lombok.extern.slf4j.Slf4j;
import org.nrg.framework.node.NodeLockService;
import org.nrg.framework.orm.DatabaseHelper;
import org.nrg.xft.schema.XFTManager;
import org.nrg.xnat.services.XnatAppInfo;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.SQLException;
import java.time.Duration;

/**
 * A scheduled task that every node schedules and one node runs per cycle, through a
 * {@link NodeLockService#runOnce(String, Duration, Runnable) run-once lock}. A node doesn't try for the lock until
 * XNAT is initialized and the prearchive table exists, the same wait {@link AbstractXnatTask} does.
 */
@Slf4j
public abstract class AbstractRunOnceTask extends AbstractXnatRunnable {
    /**
     * @param nodeLockService The node lock service.
     * @param lockName        The run-once lock name, global to the deployment.
     * @param cycle           The cycle length, normally the interval the task is scheduled at.
     * @param appInfo         For the initialization check.
     * @param template        For the prearchive table check.
     */
    protected AbstractRunOnceTask(final NodeLockService nodeLockService, final String lockName, final Duration cycle, final XnatAppInfo appInfo, final JdbcTemplate template) {
        _nodeLockService = nodeLockService;
        _lockName        = lockName;
        _cycle           = cycle;
        _appInfo         = appInfo;
        _helper          = new DatabaseHelper(template);
    }

    /**
     * The work for one cycle. Runs on the node that took the cycle.
     */
    protected abstract void runCycle();

    /**
     * Tries for the run-once lock and runs {@link #runCycle()} if this node takes the cycle. Subclasses that override
     * this must call it.
     */
    @Override
    protected void runTask() {
        if (isInitialized()) {
            _nodeLockService.runOnce(_lockName, _cycle, this::runCycle);
        }
    }

    private boolean isInitialized() {
        try {
            if (_appInfo.isInitialized() && XFTManager.isInitialized() && _helper.tableExists("xdat_search", "prearchive")) {
                return true;
            }
        } catch (SQLException e) {
            log.error("An error occurred trying to access the database while checking for system initialization for the task {}", getClass().getName(), e);
            return false;
        }
        if (!_markedUninitialized) {
            log.info("XNAT is not yet initialized, {} task delayed until initialization completed.", getClass().getName());
            _markedUninitialized = true;
        }
        return false;
    }

    private final NodeLockService _nodeLockService;
    private final String          _lockName;
    private final Duration        _cycle;
    private final XnatAppInfo     _appInfo;
    private final DatabaseHelper  _helper;

    private boolean _markedUninitialized;
}
