package org.nrg.xnat.archive.tasks;

import lombok.extern.slf4j.Slf4j;
import org.nrg.framework.node.NodeLockService;
import org.nrg.xnat.archive.services.DirectArchiveSessionService;
import org.nrg.xnat.services.XnatAppInfo;
import org.nrg.xnat.task.AbstractRunOnceTask;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;

@Slf4j
public class TriggerDirectArchiveRequests extends AbstractRunOnceTask {
    public static final String LOCK = "xnat:direct-archive-trigger";

    public TriggerDirectArchiveRequests(final DirectArchiveSessionService directArchiveSessionService,
                                        final NodeLockService nodeLockService,
                                        final XnatAppInfo appInfo,
                                        final JdbcTemplate jdbcTemplate,
                                        final Duration cycle) {
        super(nodeLockService, LOCK, cycle, appInfo, jdbcTemplate);
        this.directArchiveSessionService = directArchiveSessionService;
    }

    /**
     * Every node also completes its own pending merge workflows, outside the lock: they are tracked only on the node
     * that did the merge. It does this even when the trigger fails.
     */
    @Override
    protected void runTask() {
        try {
            super.runTask();
        } finally {
            directArchiveSessionService.completePendingMergeWorkflows();
        }
    }

    @Override
    protected void runCycle() {
        directArchiveSessionService.triggerArchive();
    }

    private final DirectArchiveSessionService directArchiveSessionService;
}
