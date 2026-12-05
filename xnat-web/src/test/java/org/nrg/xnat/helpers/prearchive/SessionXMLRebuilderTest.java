/*
 * web: org.nrg.xnat.helpers.prearchive.SessionXMLRebuilderTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.helpers.prearchive;

import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.framework.node.NodeLockService;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.helpers.prearchive.PrearcUtils.PrearcStatus;
import org.nrg.xnat.services.XnatAppInfo;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jms.core.JmsTemplate;

import javax.sql.DataSource;
import java.time.Duration;
import java.util.Collections;
import java.util.Date;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;

public class SessionXMLRebuilderTest {
    @Test
    public void queuesAnIdleSessionOnlyIfItIsStillReceiving() throws Exception {
        final SessionData session = new SessionData().setFolderName("S1").setTimestamp("20261201_000000000").setProject("P1")
                                                     .setStatus(PrearcStatus.RECEIVING).setLastBuiltDate(new Date(System.currentTimeMillis() - 600_000));
        final UserI       user    = mock(UserI.class);
        try (final MockedStatic<PrearcDatabase> database = mockStatic(PrearcDatabase.class);
             final MockedStatic<PrearcUtils> utils = mockStatic(PrearcUtils.class)) {
            database.when(PrearcDatabase::getAllSessions).thenReturn(Collections.singletonList(session));

            new SessionXMLRebuilder(() -> user, mock(NodeLockService.class), mock(XnatAppInfo.class), mock(JmsTemplate.class), new JdbcTemplate(mock(DataSource.class)), 1, Duration.ofSeconds(10)).runCycle();

            utils.verify(() -> PrearcUtils.queuePrearchiveOperationIfUnchanged(any()));
            utils.verify(() -> PrearcUtils.queuePrearchiveOperation(any()), never());
        }
    }
}
