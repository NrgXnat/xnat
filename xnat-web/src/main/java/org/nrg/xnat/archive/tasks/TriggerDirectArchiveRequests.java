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

    @Override
    protected void runCycle() {
        directArchiveSessionService.triggerArchive();
    }

    private final DirectArchiveSessionService directArchiveSessionService;
}
