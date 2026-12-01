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
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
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
