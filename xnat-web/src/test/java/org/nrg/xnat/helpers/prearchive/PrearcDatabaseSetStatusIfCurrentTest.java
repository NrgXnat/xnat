/*
 * web: org.nrg.xnat.helpers.prearchive.PrearcDatabaseSetStatusIfCurrentTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.helpers.prearchive;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xft.utils.predicates.ProjectAccessPredicate;
import org.nrg.xnat.archive.Operation;
import org.nrg.xnat.helpers.prearchive.PrearcUtils.PrearcStatus;
import org.nrg.xnat.services.messaging.prearchive.PrearchiveOperationRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assume.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

/**
 * {@link PrearcDatabase#setStatusIfCurrent} and {@link PrearcUtils#queuePrearchiveOperationIfUnchanged} against a
 * Testcontainers Postgres, on a table with the columns they use. JMS isn't sent: {@link XDAT} is mocked.
 */
public class PrearcDatabaseSetStatusIfCurrentTest {
    private static final String TIMESTAMP = "20261201_000000000";

    private static PostgreSQLContainer<?> postgres;
    private static JdbcTemplate           template;

    private MockedStatic<XDAT> xdat;

    @BeforeClass
    public static void startPostgres() {
        assumeTrue("Docker is not available, skipping prearchive status tests", DockerClientFactory.instance().isDockerAvailable());
        postgres = new PostgreSQLContainer<>("postgres:12").withDatabaseName("test").withUsername("test").withPassword("test");
        postgres.start();
        template = new JdbcTemplate(new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
        template.execute("CREATE SCHEMA xdat_search");
        template.execute("CREATE TABLE xdat_search.prearchive (foldername VARCHAR(255), timestamp VARCHAR(255), project VARCHAR(255), status VARCHAR(255), lastmod TIMESTAMP)");
    }

    @AfterClass
    public static void stopPostgres() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Before
    public void setUp() {
        template.update("DELETE FROM xdat_search.prearchive");
        xdat = mockStatic(XDAT.class);
        xdat.when(XDAT::getJdbcTemplate).thenReturn(template);
    }

    @After
    public void tearDown() {
        xdat.close();
    }

    @Test
    public void onlyTheFirstOfTwoCallersMovesTheSession() {
        insert("S1", "P1", PrearcStatus.RECEIVING);
        insert("S1", "P2", PrearcStatus.RECEIVING);

        assertThat(PrearcDatabase.setStatusIfCurrent(session("S1", "P1"), PrearcStatus.RECEIVING, PrearcStatus.QUEUED_BUILDING)).isTrue();
        assertThat(PrearcDatabase.setStatusIfCurrent(session("S1", "P1"), PrearcStatus.RECEIVING, PrearcStatus.QUEUED_BUILDING)).isFalse();
        assertThat(status("P1")).isEqualTo("QUEUED_BUILDING");
        assertThat(status("P2")).isEqualTo("RECEIVING");
    }

    @Test
    public void aCallerRacingAnotherNodesUncommittedClaimLosesWhenItCommits() throws Exception {
        insert("S1", "P1", PrearcStatus.RECEIVING);
        final ExecutorService committer = Executors.newSingleThreadExecutor();
        try (final Connection other = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             final Statement statement = other.createStatement()) {
            other.setAutoCommit(false);
            statement.executeUpdate("UPDATE xdat_search.prearchive SET status = 'QUEUED_BUILDING' WHERE foldername = 'S1' AND status = 'RECEIVING'");
            committer.submit(() -> {
                TimeUnit.MILLISECONDS.sleep(300);
                other.commit();
                return null;
            });
            // Waits on the other node's row lock, then finds the session no longer RECEIVING.
            assertThat(PrearcDatabase.setStatusIfCurrent(session("S1", "P1"), PrearcStatus.RECEIVING, PrearcStatus.QUEUED_BUILDING)).isFalse();
        } finally {
            committer.shutdownNow();
        }
        assertThat(status("P1")).isEqualTo("QUEUED_BUILDING");
    }

    @Test
    public void anUnassignedSessionMatchesTheRowWithNoProject() {
        insert("S1", null, PrearcStatus.RECEIVING);
        assertThat(PrearcDatabase.setStatusIfCurrent(session("S1", ProjectAccessPredicate.UNASSIGNED), PrearcStatus.RECEIVING, PrearcStatus.QUEUED_BUILDING)).isTrue();
        assertThat(template.queryForObject("SELECT status FROM xdat_search.prearchive WHERE project IS NULL", String.class)).isEqualTo("QUEUED_BUILDING");
    }

    @Test
    public void aReceivingSessionIsQueuedOnlyOnce() throws Exception {
        insert("S1", "P1", PrearcStatus.RECEIVING);

        assertThat(PrearcUtils.queuePrearchiveOperationIfUnchanged(rebuild(PrearcStatus.RECEIVING))).isTrue();
        assertThat(PrearcUtils.queuePrearchiveOperationIfUnchanged(rebuild(PrearcStatus.RECEIVING))).isFalse();
        assertThat(status("P1")).isEqualTo("QUEUED_BUILDING");
        xdat.verify(() -> XDAT.sendJmsRequest(any()), times(1));
    }

    @Test
    public void aSessionThatIsAlreadyQueuedIsNotQueuedAgain() throws Exception {
        insert("S1", "P1", PrearcStatus.QUEUED_BUILDING);

        assertThat(PrearcUtils.queuePrearchiveOperationIfUnchanged(rebuild(PrearcStatus.QUEUED_BUILDING))).isFalse();
        assertThat(status("P1")).isEqualTo("QUEUED_BUILDING");
        xdat.verify(() -> XDAT.sendJmsRequest(any()), never());
    }

    @Test
    public void aLockedSessionIsNotQueued() throws Exception {
        insert("S1", "P1", PrearcStatus._BUILDING);

        assertThat(PrearcUtils.queuePrearchiveOperationIfUnchanged(rebuild(PrearcStatus._BUILDING))).isFalse();
        assertThat(status("P1")).isEqualTo("_BUILDING");
        xdat.verify(() -> XDAT.sendJmsRequest(any()), never());
    }

    private static PrearchiveOperationRequest rebuild(final PrearcStatus status) {
        return new PrearchiveOperationRequest("admin", Operation.Rebuild, session("S1", "P1").setStatus(status), new File("S1"));
    }

    private static SessionData session(final String folder, final String project) {
        return new SessionData().setFolderName(folder).setTimestamp(TIMESTAMP).setProject(project).setStatus(PrearcStatus.RECEIVING);
    }

    private static void insert(final String folder, final String project, final PrearcStatus status) {
        template.update("INSERT INTO xdat_search.prearchive (foldername, timestamp, project, status, lastmod) VALUES (?, ?, ?, ?, now())", folder, TIMESTAMP, project, status.toString());
    }

    private static String status(final String project) {
        return template.queryForObject("SELECT status FROM xdat_search.prearchive WHERE project = ?", String.class, project);
    }
}
