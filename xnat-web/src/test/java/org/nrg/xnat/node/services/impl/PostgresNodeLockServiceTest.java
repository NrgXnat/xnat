/*
 * web: org.nrg.xnat.node.services.impl.PostgresNodeLockServiceTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.node.services.impl;

import lombok.extern.slf4j.Slf4j;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.nrg.framework.exceptions.NrgServiceRuntimeException;
import org.nrg.framework.node.NodeLeader;
import org.nrg.framework.node.NodeLeaderListener;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.Assume.assumeTrue;

/**
 * Runs {@link PostgresNodeLockService} against a Testcontainers Postgres. Each service instance opens its own lock
 * connection, so two instances in one JVM behave exactly like two nodes.
 */
@Slf4j
public class PostgresNodeLockServiceTest {
    private static final String   LOCK          = "test:leader";
    private static final String   RUN           = "test:run-once";
    private static final Runnable NOTHING       = () -> { };
    private static final Duration TICK          = Duration.ofMillis(200);
    private static final Duration CHECK_TIMEOUT = Duration.ofMillis(300);
    private static final int      MAX_TIMEOUTS  = 3;
    private static final Duration WAIT          = Duration.ofSeconds(5);

    private static PostgreSQLContainer<?> postgres;

    private final List<PostgresNodeLockService> _services = new ArrayList<>();

    @BeforeClass
    public static void startPostgres() {
        assumeTrue("Docker is not available, skipping node lock tests", DockerClientFactory.instance().isDockerAvailable());
        postgres = new PostgreSQLContainer<>("postgres:12").withDatabaseName("test").withUsername("test").withPassword("test");
        postgres.start();
    }

    @AfterClass
    public static void stopPostgres() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Before
    public void resetDriver() {
        InstrumentedTestDriver.reset();
    }

    @After
    public void closeServices() {
        for (final PostgresNodeLockService service : _services) {
            service.close();
        }
        _services.clear();
    }

    @Test
    public void singleNodeElectsAtOnce() {
        final PostgresNodeLockService service  = node("A");
        final RecordingListener       listener = new RecordingListener();
        final NodeLeader              leader   = service.registerLeader(LOCK, listener);

        await().atMost(WAIT).until(leader::isLeader);
        await().atMost(WAIT).until(() -> listener.elected.size() == 1);
        assertThat(listener.demoted).isEmpty();
        assertThat(service.isEnabled()).isTrue();
        assertThat(service.isConnected()).isTrue();
        assertThat(lockHolders()).containsExactly(PostgresNodeLockService.APPLICATION_NAME_PREFIX + "A");
    }

    @Test
    public void secondNodeWaitsUntilLockIsFree() {
        final PostgresNodeLockService a        = node("A");
        final RecordingListener       aEvents  = new RecordingListener();
        final NodeLeader              aLeader  = a.registerLeader(LOCK, aEvents);
        await().atMost(WAIT).until(aLeader::isLeader);

        final PostgresNodeLockService b        = node("B");
        final RecordingListener       bEvents  = new RecordingListener();
        final NodeLeader              bLeader  = b.registerLeader(LOCK, bEvents);

        sleep(TICK.multipliedBy(5));
        assertThat(bLeader.isLeader()).isFalse();
        assertThat(bEvents.elected).isEmpty();
        assertThat(aLeader.isLeader()).isTrue();
    }

    @Test
    public void terminatedBackendDemotesAtOnceAndOtherNodeElects() throws SQLException {
        final PostgresNodeLockService a       = node("A");
        final RecordingListener       aEvents = new RecordingListener();
        final NodeLeader              aLeader = a.registerLeader(LOCK, aEvents);
        await().atMost(WAIT).until(aLeader::isLeader);

        final PostgresNodeLockService b       = node("B");
        final RecordingListener       bEvents = new RecordingListener();
        final NodeLeader              bLeader = b.registerLeader(LOCK, bEvents);
        sleep(TICK.multipliedBy(2));
        assertThat(bLeader.isLeader()).isFalse();

        terminateLockConnection("A");

        await().atMost(WAIT).until(() -> !aLeader.isLeader());
        await().atMost(WAIT).until(bLeader::isLeader);
        await().atMost(WAIT).until(() -> aEvents.demoted.size() == 1);
        assertThat(aEvents.demoted.get(0)).contains("lock connection lost");
        assertThat(bEvents.elected).hasSize(1);

        // A reconnects, and stays a follower because B holds the lock.
        await().atMost(WAIT).until(a::isConnected);
        sleep(TICK.multipliedBy(3));
        assertThat(aLeader.isLeader()).isFalse();
        assertThat(bLeader.isLeader()).isTrue();
        assertThat(lockHolders()).containsExactly(PostgresNodeLockService.APPLICATION_NAME_PREFIX + "B");
    }

    @Test
    public void stepDownReleasesAndWaitsOutBackoff() {
        final PostgresNodeLockService a       = node("A");
        final RecordingListener       aEvents = new RecordingListener();
        final NodeLeader              aLeader = a.registerLeader(LOCK, aEvents);
        await().atMost(WAIT).until(aLeader::isLeader);

        final PostgresNodeLockService b       = node("B");
        final RecordingListener       bEvents = new RecordingListener();
        final NodeLeader              bLeader = b.registerLeader(LOCK, bEvents);

        final Duration backoff = Duration.ofSeconds(2);
        final long     steppedDownAt = System.nanoTime();
        assertThat(aLeader.stepDown(backoff)).isTrue();
        assertThat(aLeader.isLeader()).isFalse();
        await().atMost(WAIT).until(() -> aEvents.demoted.size() == 1);
        assertThat(aEvents.demoted.get(0)).isEqualTo("stepped down");
        await().atMost(WAIT).until(bLeader::isLeader);

        // B goes away. A must not take the lock back until its backoff has passed.
        b.close();
        await().atMost(WAIT.plus(backoff)).until(aLeader::isLeader);
        final Duration waited = Duration.ofNanos(System.nanoTime() - steppedDownAt);
        assertThat(waited).isGreaterThanOrEqualTo(backoff);
        assertThat(aEvents.elected).hasSize(2);
    }

    @Test
    public void stepDownIsRefusedWhenNoOtherNodeIsConnected() {
        final PostgresNodeLockService a       = node("A");
        final RecordingListener       aEvents = new RecordingListener();
        final NodeLeader              aLeader = a.registerLeader(LOCK, aEvents);
        await().atMost(WAIT).until(aLeader::isLeader);

        assertThat(aLeader.stepDown(Duration.ofMinutes(5))).isFalse();
        assertThat(aLeader.isLeader()).isTrue();
        sleep(TICK.multipliedBy(2));
        assertThat(aEvents.demoted).isEmpty();
        assertThat(lockHolders()).containsExactly(PostgresNodeLockService.APPLICATION_NAME_PREFIX + "A");
    }

    @Test
    public void stepDownIsRefusedForFollower() {
        final PostgresNodeLockService a       = node("A");
        final NodeLeader              aLeader = a.registerLeader(LOCK, new RecordingListener());
        await().atMost(WAIT).until(aLeader::isLeader);

        final PostgresNodeLockService b       = node("B");
        final NodeLeader              bLeader = b.registerLeader(LOCK, new RecordingListener());
        sleep(TICK.multipliedBy(2));

        assertThat(bLeader.stepDown(Duration.ofSeconds(1))).isFalse();
        assertThat(aLeader.isLeader()).isTrue();
    }

    @Test
    public void slowTicksDemoteOnlyAfterThreeInARow() {
        final PostgresNodeLockService a       = node("A");
        final RecordingListener       aEvents = new RecordingListener();
        final NodeLeader              aLeader = a.registerLeader(LOCK, aEvents);
        await().atMost(WAIT).until(aLeader::isLeader);

        // Two checks in a row that outlast the check timeout: no demotion.
        InstrumentedTestDriver.slowNextQueries(MAX_TIMEOUTS - 1, CHECK_TIMEOUT.plus(TICK.dividedBy(2)));
        sleep(CHECK_TIMEOUT.plus(TICK).multipliedBy(MAX_TIMEOUTS + 2));
        assertThat(aLeader.isLeader()).isTrue();
        assertThat(aEvents.demoted).isEmpty();

        // Three in a row: the connection counts as lost and the leader is demoted.
        InstrumentedTestDriver.slowNextQueries(MAX_TIMEOUTS, CHECK_TIMEOUT.plus(TICK.dividedBy(2)));
        await().atMost(WAIT).until(() -> aEvents.demoted.size() == 1);
        assertThat(aEvents.demoted.get(0)).contains(MAX_TIMEOUTS + " ticks in a row timed out");

        // The connection is reopened on a later tick and, with nobody else around, the leader is re-elected.
        await().atMost(WAIT).until(aLeader::isLeader);
        assertThat(aEvents.elected).hasSize(2);
    }

    @Test
    public void shutdownReleasesImmediately() {
        final PostgresNodeLockService a       = node("A");
        final RecordingListener       aEvents = new RecordingListener();
        final NodeLeader              aLeader = a.registerLeader(LOCK, aEvents);
        await().atMost(WAIT).until(aLeader::isLeader);

        final PostgresNodeLockService b       = node("B");
        final RecordingListener       bEvents = new RecordingListener();
        final NodeLeader              bLeader = b.registerLeader(LOCK, bEvents);
        sleep(TICK.multipliedBy(2));

        a.close();
        assertThat(aLeader.isLeader()).isFalse();
        assertThat(aEvents.demoted).containsExactly("shutdown");
        assertThat(lockHolders()).doesNotContain(PostgresNodeLockService.APPLICATION_NAME_PREFIX + "A");
        await().atMost(WAIT).until(bLeader::isLeader);
    }

    @Test
    public void secondRegistrationForNameOnOneNodeIsRefused() {
        final PostgresNodeLockService a = node("A");
        a.registerLeader(LOCK, new RecordingListener());
        assertThatThrownBy(() -> a.registerLeader(LOCK, new RecordingListener()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(LOCK);
    }

    @Test
    public void configuredDriverIsUsedForFirstConnectionAndReconnect() throws SQLException {
        final PostgresNodeLockService a       = node("A");
        final NodeLeader              aLeader = a.registerLeader(LOCK, new RecordingListener());
        await().atMost(WAIT).until(aLeader::isLeader);
        assertThat(InstrumentedTestDriver.connects()).isEqualTo(1);

        terminateLockConnection("A");
        await().atMost(WAIT).until(() -> !aLeader.isLeader());
        await().atMost(WAIT).until(() -> InstrumentedTestDriver.connects() == 2);
        await().atMost(WAIT).until(aLeader::isLeader);
    }

    @Test
    public void startFailsWhenLockConnectionIsMisconfigured() {
        final NodeLockConnectionSettings badDriver = new NodeLockConnectionSettings("org.nrg.NoSuchDriver", postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        assertThatThrownBy(() -> start(new PostgresNodeLockService("A", true, () -> true, badDriver, TICK, CHECK_TIMEOUT, MAX_TIMEOUTS)))
                .isInstanceOf(NrgServiceRuntimeException.class)
                .hasMessageContaining("lock connection")
                .hasMessageContaining("org.nrg.NoSuchDriver")
                .hasMessageContaining(org.nrg.framework.node.NodeLockService.PROPERTY_ENABLED + "=false");

        final NodeLockConnectionSettings badPassword = new NodeLockConnectionSettings(InstrumentedTestDriver.CLASS_NAME, postgres.getJdbcUrl(), postgres.getUsername(), "wrong");
        assertThatThrownBy(() -> start(new PostgresNodeLockService("A", true, () -> true, badPassword, TICK, CHECK_TIMEOUT, MAX_TIMEOUTS)))
                .isInstanceOf(NrgServiceRuntimeException.class)
                .hasMessageContaining("lock connection");

        final NodeLockConnectionSettings noSuchDatabase = new NodeLockConnectionSettings(InstrumentedTestDriver.CLASS_NAME, postgres.getJdbcUrl().replace("/test?", "/no_such_database?"), postgres.getUsername(), postgres.getPassword());
        assertThatThrownBy(() -> start(new PostgresNodeLockService("A", true, () -> true, noSuchDatabase, TICK, CHECK_TIMEOUT, MAX_TIMEOUTS)))
                .isInstanceOf(NrgServiceRuntimeException.class)
                .hasMessageContaining("no_such_database");
    }

    @Test
    public void startRetriesWhenTheDatabaseCannotBeReached() {
        // The Postgres driver reports a refused connection, an unknown host and a connect timeout all as 08001.
        InstrumentedTestDriver.failNextConnects(2, "08001");
        final PostgresNodeLockService a = node("A");
        assertThat(a.isConnected()).isFalse();

        final RecordingListener aEvents = new RecordingListener();
        final NodeLeader        aLeader = a.registerLeader(LOCK, aEvents);
        await().atMost(WAIT).until(aLeader::isLeader);
        await().atMost(WAIT).until(() -> aEvents.elected.size() == 1);
        assertThat(a.isConnected()).isTrue();
        assertThat(InstrumentedTestDriver.connectAttempts()).isEqualTo(3);
        assertThat(lockHolders()).containsExactly(PostgresNodeLockService.APPLICATION_NAME_PREFIX + "A");
    }

    @Test
    public void startupErrorLeavesTheUrlQueryStringOut() {
        // The driver doesn't accept this URL, so both the startup error and its cause would name it.
        final String                     secret   = "url-secret";
        final NodeLockConnectionSettings rejected = new NodeLockConnectionSettings(InstrumentedTestDriver.CLASS_NAME, "jdbc:not-postgres://db.example:5432/xnat?user=xnat&password=" + secret, null, null);
        assertThat(rejected.toString()).doesNotContain(secret);
        assertThatThrownBy(() -> start(new PostgresNodeLockService("A", true, () -> true, rejected, TICK, CHECK_TIMEOUT, MAX_TIMEOUTS)))
                .isInstanceOf(NrgServiceRuntimeException.class)
                .hasMessageContaining("jdbc:not-postgres://db.example:5432/xnat")
                .hasMessageNotContaining(secret);
    }

    @Test
    public void killSwitchOffOpensNothingAndFollowsPrimaryNode() {
        final NodeLockConnectionSettings badDriver = new NodeLockConnectionSettings("org.nrg.NoSuchDriver", postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());

        final PostgresNodeLockService primary      = start(new PostgresNodeLockService("A", false, () -> true, badDriver, TICK, CHECK_TIMEOUT, MAX_TIMEOUTS));
        final RecordingListener       primaryEvents = new RecordingListener();
        final NodeLeader              primaryLeader = primary.registerLeader(LOCK, primaryEvents);

        final PostgresNodeLockService shadow       = start(new PostgresNodeLockService("B", false, () -> false, badDriver, TICK, CHECK_TIMEOUT, MAX_TIMEOUTS));
        final RecordingListener       shadowEvents = new RecordingListener();
        final NodeLeader              shadowLeader = shadow.registerLeader(LOCK, shadowEvents);

        assertThat(primary.isEnabled()).isFalse();
        assertThat(primary.isConnected()).isFalse();
        assertThat(InstrumentedTestDriver.connects()).isZero();
        assertThat(lockHolders()).isEmpty();

        assertThat(primaryLeader.isLeader()).isTrue();
        await().atMost(WAIT).until(() -> primaryEvents.elected.size() == 1);
        assertThat(primaryLeader.stepDown(Duration.ofSeconds(1))).isFalse();
        assertThat(primaryLeader.isLeader()).isTrue();

        sleep(TICK.multipliedBy(3));
        assertThat(shadowLeader.isLeader()).isFalse();
        assertThat(shadowEvents.elected).isEmpty();
        assertThat(shadowLeader.stepDown(Duration.ofSeconds(1))).isFalse();
    }

    @Test
    public void killSwitchOffShutdownStillDemotesThePrimary() {
        final NodeLockConnectionSettings badDriver = new NodeLockConnectionSettings("org.nrg.NoSuchDriver", postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        final PostgresNodeLockService    primary   = start(new PostgresNodeLockService("A", false, () -> true, badDriver, TICK, CHECK_TIMEOUT, MAX_TIMEOUTS));
        final RecordingListener          events    = new RecordingListener();
        final NodeLeader                 leader    = primary.registerLeader(LOCK, events);
        await().atMost(WAIT).until(() -> events.elected.size() == 1);

        primary.close();
        assertThat(leader.isLeader()).isFalse();
        assertThat(events.demoted).containsExactly("shutdown");
    }

    @Test
    public void driverPropertiesReachTheLockConnectionWithoutOverridingItsOwn() {
        final Properties datasource = new Properties();
        datasource.setProperty("driver", InstrumentedTestDriver.CLASS_NAME);
        datasource.setProperty("url", postgres.getJdbcUrl());
        datasource.setProperty("username", postgres.getUsername());
        datasource.setProperty("password", postgres.getPassword());
        datasource.setProperty("maximumPoolSize", "40");
        datasource.setProperty("dataSourceProperties.sslmode", "disable");
        datasource.setProperty("dataSourceProperties.tcpKeepAlive", "false");
        datasource.setProperty("dataSourceProperties.ApplicationName", "not-the-lock-connection");
        datasource.setProperty("connectionProperties", "socketTimeout=60;;sslmode=require");
        final NodeLockConnectionSettings settings = NodeLockConnectionSettings.fromDatasourceProperties(datasource);
        assertThat(settings.getDriverProperties()).containsOnlyKeys("sslmode", "tcpKeepAlive", "ApplicationName", "socketTimeout");
        assertThat(settings.toString()).doesNotContain("password", "driverProperties", "sslmode");

        final PostgresNodeLockService a       = start(new PostgresNodeLockService("A", true, () -> true, settings, TICK, CHECK_TIMEOUT, MAX_TIMEOUTS));
        final NodeLeader              aLeader = a.registerLeader(LOCK, new RecordingListener());
        await().atMost(WAIT).until(aLeader::isLeader);

        final Properties received = InstrumentedTestDriver.lastConnectProperties();
        assertThat(received.getProperty("sslmode")).isEqualTo("disable");
        assertThat(received.getProperty("socketTimeout")).isEqualTo("60");
        assertThat(received.getProperty("tcpKeepAlive")).isEqualTo("true");
        assertThat(received.getProperty("maximumPoolSize")).isNull();
        assertThat(lockHolders()).containsExactly(PostgresNodeLockService.APPLICATION_NAME_PREFIX + "A");
    }

    @Test
    public void stepDownWhoseUnlockFailsStillDemotesTheLeader() {
        final PostgresNodeLockService a       = node("A");
        final RecordingListener       aEvents = new RecordingListener();
        final NodeLeader              aLeader = a.registerLeader(LOCK, aEvents);
        await().atMost(WAIT).until(aLeader::isLeader);

        final PostgresNodeLockService b       = node("B");
        final RecordingListener       bEvents = new RecordingListener();
        final NodeLeader              bLeader = b.registerLeader(LOCK, bEvents);
        await().atMost(WAIT).until(b::isConnected);

        // The unlock statement fails on the wire. That is a lost connection, so the leader must be demoted and told,
        // not left flagged as a follower with its listener still believing it leads.
        InstrumentedTestDriver.failNextStatements("pg_advisory_unlock", 1);
        assertThat(aLeader.stepDown(Duration.ofSeconds(1))).isFalse();

        assertThat(aLeader.isLeader()).isFalse();
        await().atMost(WAIT).until(() -> aEvents.demoted.size() == 1);
        assertThat(aEvents.demoted.get(0)).startsWith("lock connection lost");

        // Postgres freed the lock with the aborted session; one of the two nodes ends up holding it, and only one.
        await().atMost(WAIT).until(() -> aLeader.isLeader() || bLeader.isLeader());
        await().atMost(WAIT).until(a::isConnected);
        assertThat(lockHolders()).hasSize(1);
        assertThat(aLeader.isLeader() && bLeader.isLeader()).isFalse();
    }

    @Test
    public void lockGrantedOnAConnectionAlreadyDeclaredLostIsNotKept() {
        final PostgresNodeLockService a       = node("A");
        final RecordingListener       aEvents = new RecordingListener();
        final NodeLeader              aLeader = a.registerLeader(LOCK, aEvents);
        await().atMost(WAIT).until(aLeader::isLeader);

        final PostgresNodeLockService b       = node("B");
        final RecordingListener       bEvents = new RecordingListener();
        final NodeLeader              bLeader = b.registerLeader(LOCK, bEvents);
        await().atMost(WAIT).until(b::isConnected);

        // A steps down with a backoff, so its next try-lock is at a known time. B takes the lock and is then closed,
        // which frees it, so A's try-lock after the backoff will be granted.
        final Duration backoff = Duration.ofSeconds(1);
        assertThat(aLeader.stepDown(backoff)).isTrue();
        await().atMost(WAIT).until(bLeader::isLeader);
        b.close();
        assertThat(lockHolders()).isEmpty();

        // That reply is held back long enough for A's tick thread to declare the connection lost and abort it. The
        // grant then arrives on a dead session, whose lock Postgres has already freed; A must not record it.
        final Duration pause = CHECK_TIMEOUT.plus(TICK).multipliedBy(MAX_TIMEOUTS + 2);
        InstrumentedTestDriver.pauseAfterNextQueries("pg_try_advisory_lock", 1, pause);

        await().atMost(WAIT.plus(backoff).plus(pause)).until(() -> !a.isConnected());
        // Without the guard A would have elected on the dead connection, been demoted on the next tick when the lock
        // wasn't held, and elected again: three elections and two demotions instead of two and one.
        await().atMost(WAIT.plus(pause)).until(aLeader::isLeader);
        sleep(TICK.multipliedBy(3));
        assertThat(aEvents.elected).hasSize(2);
        assertThat(aEvents.demoted).containsExactly("stepped down");
        assertThat(lockHolders()).containsExactly(PostgresNodeLockService.APPLICATION_NAME_PREFIX + "A");
    }

    @Test
    public void stepDownIgnoresLockSessionsOnOtherDatabases() throws SQLException {
        final PostgresNodeLockService a       = node("A");
        final NodeLeader              aLeader = a.registerLeader(LOCK, new RecordingListener());
        await().atMost(WAIT).until(aLeader::isLeader);

        // Another XNAT on another database of the same server. Advisory locks are per database, so it can never take
        // this lock and isn't a node to hand over to.
        try (final Connection connection = plainConnection(); final Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE other_xnat");
        }
        final Properties info = new Properties();
        info.setProperty("user", postgres.getUsername());
        info.setProperty("password", postgres.getPassword());
        info.setProperty("ApplicationName", PostgresNodeLockService.APPLICATION_NAME_PREFIX + "elsewhere");
        final String otherUrl = "jdbc:postgresql://" + postgres.getHost() + ":" + postgres.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT) + "/other_xnat";
        try (final Connection ignored = DriverManager.getConnection(otherUrl, info)) {
            assertThat(aLeader.stepDown(Duration.ofSeconds(1))).isFalse();
            assertThat(aLeader.isLeader()).isTrue();
        }
    }

    @Test
    public void closeDuringAReconnectLeavesNoLockConnectionBehind() throws SQLException {
        final PostgresNodeLockService a       = node("A");
        final NodeLeader              aLeader = a.registerLeader(LOCK, new RecordingListener());
        await().atMost(WAIT).until(aLeader::isLeader);

        // The reconnect after the session is ended returns only after close() has stopped waiting for the lock
        // thread and dropped its queued shutdown, so nothing else is left to close that connection.
        final Duration lateConnect = CHECK_TIMEOUT.multipliedBy(5);
        InstrumentedTestDriver.delayNextConnects(1, lateConnect);
        terminateLockConnection("A");
        await().atMost(WAIT).until(() -> InstrumentedTestDriver.connectAttempts() == 2);
        a.close();

        sleep(lateConnect.plus(TICK.multipliedBy(3)));
        assertThat(aLeader.isLeader()).isFalse();
        assertThat(lockHolders()).isEmpty();
        assertThat(lockSessions()).isEmpty();
    }

    @Test
    public void runOnceRunsEachCycleOnOneNodeWhenNodesRace() throws Exception {
        final PostgresNodeLockService a         = node("A");
        final PostgresNodeLockService b         = node("B");
        final Duration                cycle     = Duration.ofSeconds(1);
        final AtomicInteger           active    = new AtomicInteger();
        final AtomicInteger           maxActive = new AtomicInteger();
        final ExecutorService         racers    = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 4; i++) {
                final long            started  = awaitCycleStart(cycle);
                final List<String>    runs     = new CopyOnWriteArrayList<>();
                final CountDownLatch  go       = new CountDownLatch(1);
                final List<Future<?>> attempts = new ArrayList<>();
                for (final PostgresNodeLockService node : Arrays.asList(a, b)) {
                    // Attempts keep coming after the winner has finished, so a cycle taken by one node must stop the
                    // other from running later in it.
                    attempts.add(racers.submit(() -> {
                        go.await();
                        for (int attempt = 0; attempt < 5; attempt++) {
                            node.runOnce(RUN, cycle, () -> {
                                maxActive.accumulateAndGet(active.incrementAndGet(), Math::max);
                                sleep(Duration.ofMillis(10));
                                runs.add(node.getNodeId());
                                active.decrementAndGet();
                            });
                            sleep(Duration.ofMillis(25));
                        }
                        return null;
                    }));
                }
                go.countDown();
                for (final Future<?> attempt : attempts) {
                    attempt.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
                }
                assertThat(currentCycle(cycle)).as("all attempts fell in one cycle").isEqualTo(started);
                assertThat(runs).hasSize(1);
            }
        } finally {
            racers.shutdownNow();
        }
        assertThat(maxActive.get()).isEqualTo(1);
    }

    @Test
    public void runOnceNextCycleCanGoToTheOtherNode() {
        final PostgresNodeLockService a     = node("A");
        final PostgresNodeLockService b     = node("B");
        final Duration                cycle = Duration.ofSeconds(1);

        final long first = awaitCycleStart(cycle);
        assertThat(a.runOnce(RUN, cycle, NOTHING)).isTrue();
        assertThat(b.runOnce(RUN, cycle, NOTHING)).isFalse();
        assertThat(a.runOnce(RUN, cycle, NOTHING)).isFalse();
        assertThat(currentCycle(cycle)).isEqualTo(first);

        awaitCycleStart(cycle);
        assertThat(b.runOnce(RUN, cycle, NOTHING)).isTrue();
        assertThat(a.runOnce(RUN, cycle, NOTHING)).isFalse();
    }

    @Test
    public void runOnceSkipsWhileAnotherNodeIsStillRunning() throws Exception {
        final PostgresNodeLockService a        = node("A");
        final PostgresNodeLockService b        = node("B");
        final Duration                cycle    = Duration.ofMillis(300);
        final CountDownLatch          running  = new CountDownLatch(1);
        final CountDownLatch          finish   = new CountDownLatch(1);
        final ExecutorService         runner   = Executors.newSingleThreadExecutor();
        try {
            final Future<Boolean> aRun = runner.submit(() -> a.runOnce(RUN, cycle, () -> {
                running.countDown();
                awaitQuietly(finish);
            }));
            assertThat(running.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
            assertThat(runLockHolders()).containsExactly(PostgresNodeLockService.APPLICATION_NAME_PREFIX + "A");

            // Several cycles pass while A runs. B skips them, and so does a second run on A itself.
            final long until = System.nanoTime() + cycle.multipliedBy(4).toNanos();
            while (System.nanoTime() < until) {
                assertThat(b.runOnce(RUN, cycle, NOTHING)).isFalse();
                assertThat(a.runOnce(RUN, cycle, NOTHING)).isFalse();
                sleep(Duration.ofMillis(50));
            }

            finish.countDown();
            assertThat(aRun.get(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
            await().atMost(WAIT).until(() -> runLockHolders().isEmpty());
            await().atMost(WAIT).until(() -> b.runOnce(RUN, cycle, NOTHING));
        } finally {
            finish.countDown();
            runner.shutdownNow();
        }
    }

    @Test
    public void runOnceWhoseWorkThrowsLetsLaterRunsGoAhead() {
        final PostgresNodeLockService a     = node("A");
        final PostgresNodeLockService b     = node("B");
        final Duration                cycle = Duration.ofMillis(300);

        awaitCycleStart(cycle);
        assertThatThrownBy(() -> a.runOnce(RUN, cycle, () -> {
            throw new IllegalStateException("work failed");
        })).isInstanceOf(IllegalStateException.class).hasMessage("work failed");

        // A gives the run lock back, so another node runs a later cycle, and so does A itself after that.
        await().atMost(WAIT).until(() -> runLockHolders().isEmpty());
        await().atMost(WAIT).until(() -> b.runOnce(RUN, cycle, NOTHING));
        await().atMost(WAIT).until(() -> a.runOnce(RUN, cycle, NOTHING));
    }

    @Test
    public void crashedRunHolderDoesNotBlockLaterRuns() throws Exception {
        final PostgresNodeLockService a       = node("A");
        final PostgresNodeLockService b       = node("B");
        final Duration                cycle   = Duration.ofSeconds(3);
        final CountDownLatch          running = new CountDownLatch(1);
        final CountDownLatch          finish  = new CountDownLatch(1);
        final ExecutorService         runner  = Executors.newSingleThreadExecutor();
        try {
            final long            started = awaitCycleStart(cycle);
            final Future<Boolean> aRun    = runner.submit(() -> a.runOnce(RUN, cycle, () -> {
                running.countDown();
                awaitQuietly(finish);
            }));
            assertThat(running.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
            assertThat(b.runOnce(RUN, cycle, NOTHING)).isFalse();

            // A's database session ends mid-run, as when its node dies. B runs, even in the same cycle.
            terminateLockConnection("A");
            await().atMost(WAIT).until(() -> b.runOnce(RUN, cycle, NOTHING));
            assertThat(currentCycle(cycle)).isEqualTo(started);

            finish.countDown();
            assertThat(aRun.get(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
        } finally {
            finish.countDown();
            runner.shutdownNow();
        }

        // A reconnects and can take a later cycle.
        await().atMost(WAIT).until(() -> InstrumentedTestDriver.connects() == 3);
        awaitCycleStart(cycle);
        assertThat(a.runOnce(RUN, cycle, NOTHING)).isTrue();
        assertThat(b.runOnce(RUN, cycle, NOTHING)).isFalse();
    }

    @Test
    public void delayedClaimDoesNotRerunACycleAnotherNodeHasRun() throws Exception {
        final PostgresNodeLockService a      = node("A");
        final PostgresNodeLockService b      = node("B");
        final Duration                cycle  = Duration.ofMillis(300);
        final AtomicInteger           aRuns  = new AtomicInteger();
        final ExecutorService         runner = Executors.newSingleThreadExecutor();
        try {
            awaitCycleStart(cycle);
            assertThat(b.runOnce(RUN, cycle, NOTHING)).isTrue();

            // A's claim reads the cycle B has just run, and the reply is held back until the next cycle, in which B
            // runs again and lets go of the cycle before.
            InstrumentedTestDriver.pauseAfterNextQueries("clock_timestamp()", 1, Duration.ofMillis(450));
            final Future<Boolean> aRun = runner.submit(() -> a.runOnce(RUN, cycle, aRuns::incrementAndGet));
            awaitCycleStart(cycle);
            b.runOnce(RUN, cycle, NOTHING);

            assertThat(aRun.get(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isFalse();
            assertThat(aRuns).hasValue(0);
        } finally {
            runner.shutdownNow();
        }
    }

    @Test
    public void claimThatTimesOutGivesTheCycleBack() {
        final PostgresNodeLockService a     = node("A");
        final PostgresNodeLockService b     = node("B");
        final Duration                cycle = Duration.ofSeconds(3);
        final AtomicInteger           runs  = new AtomicInteger();
        final Duration                late  = CHECK_TIMEOUT.multipliedBy(2).plus(Duration.ofMillis(100));

        final long started = awaitCycleStart(cycle);
        // A stops waiting for its claim after twice the check timeout; the claim completes after that.
        InstrumentedTestDriver.pauseAfterNextQueries("clock_timestamp()", 1, late);
        assertThat(a.runOnce(RUN, cycle, runs::incrementAndGet)).isFalse();
        sleep(late);

        assertThat(b.runOnce(RUN, cycle, runs::incrementAndGet)).isTrue();
        assertThat(runs).hasValue(1);
        assertThat(currentCycle(cycle)).isEqualTo(started);
    }

    @Test
    public void runOnceWithLocksDisabledRunsOnlyOnThePrimary() {
        final NodeLockConnectionSettings badDriver = new NodeLockConnectionSettings("org.nrg.NoSuchDriver", postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        final PostgresNodeLockService    primary   = start(new PostgresNodeLockService("A", false, () -> true, badDriver, TICK, CHECK_TIMEOUT, MAX_TIMEOUTS));
        final PostgresNodeLockService    other     = start(new PostgresNodeLockService("B", false, () -> false, badDriver, TICK, CHECK_TIMEOUT, MAX_TIMEOUTS));
        final Duration                   cycle     = Duration.ofMinutes(1);

        assertThat(primary.runOnce(RUN, cycle, NOTHING)).isTrue();
        assertThat(primary.runOnce(RUN, cycle, NOTHING)).isTrue();
        assertThat(other.runOnce(RUN, cycle, NOTHING)).isFalse();
        assertThat(InstrumentedTestDriver.connects()).isZero();
    }

    // ---------------------------------------------------------------------------------------------------------------

    private PostgresNodeLockService node(final String nodeId) {
        return start(new PostgresNodeLockService(nodeId, true, () -> true, settings(), TICK, CHECK_TIMEOUT, MAX_TIMEOUTS));
    }

    private PostgresNodeLockService start(final PostgresNodeLockService service) {
        _services.add(service);
        service.start();
        return service;
    }

    private static NodeLockConnectionSettings settings() {
        return new NodeLockConnectionSettings(InstrumentedTestDriver.CLASS_NAME, postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static Connection plainConnection() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static void terminateLockConnection(final String nodeId) throws SQLException {
        try (final Connection connection = plainConnection();
             final PreparedStatement statement = connection.prepareStatement("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name = ?")) {
            statement.setString(1, PostgresNodeLockService.APPLICATION_NAME_PREFIX + nodeId);
            statement.execute();
        }
    }

    /**
     * The application names of the sessions holding the test lock, from {@code pg_locks}.
     */
    private static List<String> lockHolders() {
        final List<String> holders = new ArrayList<>();
        try (final Connection connection = plainConnection();
             final PreparedStatement statement = connection.prepareStatement("SELECT a.application_name FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid WHERE l.locktype = 'advisory' AND l.classid = ?::oid AND l.objid = hashtext(?)::oid AND l.granted ORDER BY 1")) {
            statement.setInt(1, PostgresNodeLockService.KEY_SPACE);
            statement.setString(2, LOCK);
            try (final ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    holders.add(results.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new AssertionError("Couldn't read pg_locks", e);
        }
        return holders;
    }

    /**
     * The application names of the open lock sessions, from {@code pg_stat_activity}.
     */
    private static List<String> lockSessions() {
        final List<String> sessions = new ArrayList<>();
        try (final Connection connection = plainConnection();
             final PreparedStatement statement = connection.prepareStatement("SELECT application_name FROM pg_stat_activity WHERE application_name LIKE ? ORDER BY 1")) {
            statement.setString(1, PostgresNodeLockService.APPLICATION_NAME_PREFIX + "%");
            try (final ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    sessions.add(results.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new AssertionError("Couldn't read pg_stat_activity", e);
        }
        return sessions;
    }

    /**
     * The application names of the sessions holding the run lock for {@link #RUN}, from {@code pg_locks}.
     */
    private static List<String> runLockHolders() {
        final List<String> holders = new ArrayList<>();
        try (final Connection connection = plainConnection();
             final PreparedStatement statement = connection.prepareStatement("SELECT a.application_name FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid WHERE l.locktype = 'advisory' AND l.classid = ?::oid AND l.objid = hashtext(?)::oid AND l.granted ORDER BY 1")) {
            statement.setInt(1, PostgresNodeLockService.RUN_KEY_SPACE);
            statement.setString(2, RUN);
            try (final ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    holders.add(results.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new AssertionError("Couldn't read pg_locks", e);
        }
        return holders;
    }

    /**
     * The number of the current run-once cycle by the database clock.
     */
    private static long currentCycle(final Duration cycle) {
        try (final Connection connection = plainConnection()) {
            return currentCycle(connection, cycle);
        } catch (SQLException e) {
            throw new AssertionError("Couldn't read the database clock", e);
        }
    }

    /**
     * Waits for the next run-once cycle to begin by the database clock and returns its number, so a test can do a
     * few quick steps inside one cycle.
     */
    private static long awaitCycleStart(final Duration cycle) {
        try (final Connection connection = plainConnection()) {
            final long current = currentCycle(connection, cycle);
            long next;
            do {
                sleep(Duration.ofMillis(5));
                next = currentCycle(connection, cycle);
            } while (next == current);
            return next;
        } catch (SQLException e) {
            throw new AssertionError("Couldn't read the database clock", e);
        }
    }

    private static long currentCycle(final Connection connection, final Duration cycle) throws SQLException {
        try (final PreparedStatement statement = connection.prepareStatement("SELECT floor(extract(epoch FROM clock_timestamp()) * 1000 / ?)::bigint")) {
            statement.setLong(1, cycle.toMillis());
            try (final ResultSet results = statement.executeQuery()) {
                results.next();
                return results.getLong(1);
            }
        }
    }

    private static void awaitQuietly(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleep(final Duration duration) {
        try {
            TimeUnit.MILLISECONDS.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static class RecordingListener implements NodeLeaderListener {
        final List<String> elected = new CopyOnWriteArrayList<>();
        final List<String> demoted = new CopyOnWriteArrayList<>();

        @Override
        public void onElected(final String name) {
            elected.add(name);
        }

        @Override
        public void onDemoted(final String name, final String reason) {
            demoted.add(reason);
        }
    }
}
