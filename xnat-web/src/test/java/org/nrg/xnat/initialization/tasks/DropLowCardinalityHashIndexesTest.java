/*
 * web: org.nrg.xnat.initialization.tasks.DropLowCardinalityHashIndexesTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.initialization.tasks;

import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.nrg.xnat.services.XnatAppInfo;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.mock;

/**
 * Runs {@link DropLowCardinalityHashIndexes} against a Testcontainers Postgres holding tables indexed the way XFT
 * indexed them: a btree and a hash index on each key column, and foreign keys from the user columns to xdat_user and
 * from extension to xdat_meta_element. Needs Docker; skipped without it.
 */
public class DropLowCardinalityHashIndexesTest {
    private static final String TRUNCATED_META_TABLE = "plugin_" + "a".repeat(48) + "_meta_da";

    private static PostgreSQLContainer<?> postgres;
    private static PGSimpleDataSource     dataSource;
    private static JdbcTemplate           template;

    @BeforeClass
    public static void startPostgres() {
        assumeTrue("Docker is not available, skipping hash index tests", DockerClientFactory.instance().isDockerAvailable());
        postgres = new PostgreSQLContainer<>("postgres:12");
        postgres.start();
        dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        template = new JdbcTemplate(dataSource);
    }

    @AfterClass
    public static void stopPostgres() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Before
    public void createTables() {
        template.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public");
        template.execute("""
                         CREATE TABLE xdat_user (xdat_user_id int PRIMARY KEY);
                         CREATE TABLE xdat_meta_element (xdat_meta_element_id int PRIMARY KEY);
                         CREATE TABLE xnat_scan_meta_data (meta_data_id int PRIMARY KEY, insert_user_xdat_user_id int REFERENCES xdat_user,
                                                           activation_user_xdat_user_id int REFERENCES xdat_user);
                         CREATE INDEX xnat_scan_meta_data_insert_user_xdat_user_id1 ON xnat_scan_meta_data (insert_user_xdat_user_id);
                         CREATE INDEX xnat_scan_meta_data_insert_user_xdat_user_id1_hash ON xnat_scan_meta_data USING HASH (insert_user_xdat_user_id);
                         CREATE INDEX xnat_scan_meta_data_activation_user_xdat_user_id1 ON xnat_scan_meta_data (activation_user_xdat_user_id);
                         CREATE INDEX xnat_scan_meta_data_activation_user_xdat_user_id1_hash ON xnat_scan_meta_data USING HASH (activation_user_xdat_user_id);
                         CREATE INDEX xnat_scan_meta_data_meta_data_id1_hash ON xnat_scan_meta_data USING HASH (meta_data_id);
                         CREATE TABLE xnat_scan (id int PRIMARY KEY, extension int REFERENCES xdat_meta_element, image_session_id varchar(255));
                         CREATE INDEX xnat_scan_extension1 ON xnat_scan (extension);
                         CREATE INDEX xnat_scan_extension1_hash ON xnat_scan USING HASH (extension);
                         CREATE INDEX xnat_scan_image_session_id1 ON xnat_scan (image_session_id);
                         CREATE INDEX xnat_scan_image_session_id1_hash ON xnat_scan USING HASH (image_session_id);
                         CREATE TABLE xnat_unindexed_meta_data (meta_data_id int PRIMARY KEY, insert_user_xdat_user_id int REFERENCES xdat_user);
                         CREATE INDEX xnat_unindexed_meta_data_insert_user_xdat_user_id1_hash ON xnat_unindexed_meta_data USING HASH (insert_user_xdat_user_id);
                         """);
    }

    @Test
    public void dropsOnlyTheHashIndexesOnLowCardinalityColumnsThatHaveABtree() {
        final List<String> dropped = task().dropIndexes();

        assertThat(dropped).containsExactlyInAnyOrder("public.xnat_scan_extension1_hash",
                                                      "public.xnat_scan_meta_data_activation_user_xdat_user_id1_hash",
                                                      "public.xnat_scan_meta_data_insert_user_xdat_user_id1_hash");
        assertThat(hashIndexes()).containsExactlyInAnyOrder("xnat_scan_image_session_id1_hash",
                                                            "xnat_scan_meta_data_meta_data_id1_hash",
                                                            "xnat_unindexed_meta_data_insert_user_xdat_user_id1_hash");
        assertThat(btreeIndexes()).contains("xnat_scan_extension1",
                                            "xnat_scan_meta_data_activation_user_xdat_user_id1",
                                            "xnat_scan_meta_data_insert_user_xdat_user_id1");
    }

    @Test
    public void aSecondRunDropsNothing() {
        final DropLowCardinalityHashIndexes task = task();
        task.dropIndexes();

        assertThat(task.dropIndexes()).isEmpty();
    }

    @Test
    public void keepsTheHashIndexWhenTheBtreeIsPartial() {
        template.execute("DROP INDEX xnat_scan_extension1; CREATE INDEX xnat_scan_extension1 ON xnat_scan (extension) WHERE extension = 1");

        assertThat(task().dropIndexes()).doesNotContain("public.xnat_scan_extension1_hash");
        assertThat(hashIndexes()).contains("xnat_scan_extension1_hash");
    }

    @Test
    public void keepsTheHashIndexWhenTheBtreeIsInvalid() {
        template.update("UPDATE pg_index SET indisvalid = false WHERE indexrelid = 'xnat_scan_extension1'::regclass");

        assertThat(task().dropIndexes()).doesNotContain("public.xnat_scan_extension1_hash");
        assertThat(hashIndexes()).contains("xnat_scan_extension1_hash");
    }

    @Test
    public void keepsHashIndexesOnColumnsThatAreNotXftReferences() {
        template.execute("""
                         CREATE TABLE plugin_records (id int PRIMARY KEY, extension int, insert_user_xdat_user_id int);
                         CREATE INDEX plugin_records_extension ON plugin_records (extension);
                         CREATE INDEX plugin_records_extension_hash ON plugin_records USING HASH (extension);
                         CREATE INDEX plugin_records_insert_user ON plugin_records (insert_user_xdat_user_id);
                         CREATE INDEX plugin_records_insert_user_hash ON plugin_records USING HASH (insert_user_xdat_user_id);
                         """);

        assertThat(task().dropIndexes()).doesNotContain("public.plugin_records_extension_hash", "public.plugin_records_insert_user_hash");
        assertThat(hashIndexes()).contains("plugin_records_extension_hash", "plugin_records_insert_user_hash");
    }

    @Test
    public void dropsTheHashIndexesOfAMetaDataTableWhoseNameXftTruncated() {
        template.execute("CREATE TABLE " + TRUNCATED_META_TABLE + " (meta_data_id int PRIMARY KEY, insert_user_xdat_user_id int REFERENCES xdat_user, "
                         + "activation_user_xdat_user_id int REFERENCES xdat_user);"
                         + "CREATE INDEX long_insert_user ON " + TRUNCATED_META_TABLE + " (insert_user_xdat_user_id);"
                         + "CREATE INDEX long_insert_user_hash ON " + TRUNCATED_META_TABLE + " USING HASH (insert_user_xdat_user_id);"
                         + "CREATE INDEX long_activation_user ON " + TRUNCATED_META_TABLE + " (activation_user_xdat_user_id);"
                         + "CREATE INDEX long_activation_user_hash ON " + TRUNCATED_META_TABLE + " USING HASH (activation_user_xdat_user_id)");

        assertThat(task().dropIndexes()).contains("public.long_insert_user_hash", "public.long_activation_user_hash");
        assertThat(hashIndexes()).doesNotContain("long_insert_user_hash", "long_activation_user_hash");
    }

    /**
     * A concurrent drop waits for every transaction that has the table open. One that stays open mustn't hold up the
     * task, and with it the initialization tasks that run after it: that table's index is left for a later run.
     */
    @Test(timeout = 120_000)
    public void leavesTheIndexOfATableAnOpenTransactionHoldsAndDropsTheRest() throws Exception {
        final ExecutorService runner = Executors.newSingleThreadExecutor();
        try (final Connection open = dataSource.getConnection()) {
            open.setAutoCommit(false);
            try (final Statement statement = open.createStatement()) {
                statement.execute("SELECT count(*) FROM xnat_scan");
            }

            final Future<List<String>> run = runner.submit(() -> task().dropIndexes());
            final List<String>         dropped;
            try {
                dropped = run.get(30, TimeUnit.SECONDS);
            } finally {
                open.rollback();
            }

            assertThat(dropped).containsExactlyInAnyOrder("public.xnat_scan_meta_data_activation_user_xdat_user_id1_hash",
                                                          "public.xnat_scan_meta_data_insert_user_xdat_user_id1_hash");
            assertThat(hashIndexes()).contains("xnat_scan_extension1_hash");
        } finally {
            runner.shutdown();
            runner.awaitTermination(60, TimeUnit.SECONDS);
        }

        assertThat(task().dropIndexes()).containsExactly("public.xnat_scan_extension1_hash");
    }

    /**
     * A concurrent drop waits for the transactions open on the table one after another. Each wait here is shorter than
     * 5 seconds, but together they're longer, and the drop still gives up after 5 seconds.
     */
    @Test(timeout = 120_000)
    public void givesUpOnADropThatWaitsForSeveralTransactionsInTurn() throws Exception {
        final Map<Integer, Connection> open   = new HashMap<>();
        final ExecutorService          runner = Executors.newSingleThreadExecutor();
        try {
            for (int i = 0; i < 4; i++) {
                final Connection connection = dataSource.getConnection();
                connection.setAutoCommit(false);
                try (final Statement statement = connection.createStatement();
                     final ResultSet result = statement.executeQuery("SELECT pg_backend_pid(), count(*) FROM xnat_scan")) {
                    result.next();
                    open.put(result.getInt(1), connection);
                }
            }

            final long                 start        = System.currentTimeMillis();
            final Future<List<String>> run          = runner.submit(() -> task().dropIndexes());
            final Map<Integer, Long>   waitingSince = new HashMap<>();
            while (!run.isDone()) {
                // End each transaction once the drop has waited 3 seconds for it
                for (final Integer blocker : template.queryForList("SELECT unnest(pg_blocking_pids(pid)) FROM pg_stat_activity WHERE state = 'active' AND query LIKE 'DROP INDEX CONCURRENTLY%'", Integer.class)) {
                    final long since = waitingSince.computeIfAbsent(blocker, ignored -> System.currentTimeMillis());
                    if (System.currentTimeMillis() - since >= 3_000 && open.containsKey(blocker)) {
                        try (final Connection connection = open.remove(blocker)) {
                            connection.rollback();
                        }
                    }
                }
                Thread.sleep(100);
            }
            final List<String> dropped = run.get();

            // Takes about 5 seconds; before the statement timeout, it took 12.8
            assertThat(System.currentTimeMillis() - start).isLessThan(11_000);
            assertThat(dropped).doesNotContain("public.xnat_scan_extension1_hash");
        } finally {
            for (final Connection connection : open.values()) {
                connection.rollback();
                connection.close();
            }
            runner.shutdown();
            runner.awaitTermination(60, TimeUnit.SECONDS);
        }
    }

    /**
     * The task borrows a connection from the pool, where a site can give each connection its own settings with
     * {@code datasource.connectionInitSql}. The requests that use the connection after the task get them unchanged.
     */
    @Test
    public void leavesThePooledConnectionsTimeoutsAsTheyWere() throws Exception {
        try (final Connection connection = dataSource.getConnection()) {
            try (final Statement statement = connection.createStatement()) {
                statement.execute("SET lock_timeout = '2s'");
                statement.execute("SET statement_timeout = '3min'");
            }
            final JdbcTemplate pooled = new JdbcTemplate(new SingleConnectionDataSource(connection, true));

            assertThat(new DropLowCardinalityHashIndexes(mock(XnatAppInfo.class), pooled).dropIndexes()).hasSize(3);

            assertThat(pooled.queryForObject("SHOW lock_timeout", String.class)).isEqualTo("2s");
            assertThat(pooled.queryForObject("SHOW statement_timeout", String.class)).isEqualTo("3min");
        }
    }

    private static DropLowCardinalityHashIndexes task() {
        return new DropLowCardinalityHashIndexes(mock(XnatAppInfo.class), template);
    }

    private static List<String> hashIndexes() {
        return indexes("hash");
    }

    private static List<String> btreeIndexes() {
        return indexes("btree");
    }

    private static List<String> indexes(final String method) {
        return template.queryForList("SELECT c.relname FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid JOIN pg_am am ON am.oid = c.relam "
                                     + "JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'public' AND am.amname = ?", String.class, method);
    }
}
