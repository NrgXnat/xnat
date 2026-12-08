/*
 * web: org.nrg.xnat.initialization.tasks.DropLowCardinalityHashIndexes
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.initialization.tasks;

import lombok.extern.slf4j.Slf4j;
import org.nrg.xft.schema.XFTManager;
import org.nrg.xnat.services.XnatAppInfo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Drops the hash indexes XFT used to create on columns that hold only a few distinct values: insert_user and
 * activation_user on every meta_data table, and the extension column that records each row's data type. Each insert
 * into one of these indexes walks a bucket chain as long as the table, so archiving slows as the site grows. XFT no
 * longer creates them; this removes them from existing databases. The columns are found by the foreign keys XFT gives
 * them, to xdat_user and xdat_meta_element, not by table name: XFT truncates long table names, which can cut off the
 * _meta_data suffix. The btree index on each column stays, and a hash index is only dropped when a valid btree on the
 * same column covers every row.
 *
 * <p>A concurrent drop waits for every transaction that has the table open, and the initialization tasks run one
 * after another, so each drop gives up after 5 seconds and the task stops trying after 60 seconds. What it leaves is
 * dropped on a later start.</p>
 */
@Component
@Slf4j
public class DropLowCardinalityHashIndexes extends AbstractInitializingTask {
    @Autowired
    public DropLowCardinalityHashIndexes(final XnatAppInfo appInfo, final JdbcTemplate template) {
        super();
        _appInfo  = appInfo;
        _template = template;
    }

    @Override
    public String getTaskName() {
        return "Drop hash indexes on low-cardinality columns";
    }

    @Override
    protected void callImpl() throws InitializingTaskException {
        if (!_appInfo.isPrimaryNode()) {
            return;
        }
        if (!XFTManager.isComplete()) {
            throw new InitializingTaskException(InitializingTaskException.Level.RequiresInitialization);
        }
        dropIndexes();
    }

    List<String> dropIndexes() {
        final long         start   = System.currentTimeMillis();
        final List<String> indexes = _template.queryForList(QUERY_FIND_INDEXES, String.class);
        final List<String> dropped = new ArrayList<>();
        for (int i = 0; i < indexes.size(); i++) {
            final long remaining = MAX_RUN_SECONDS * 1000L - (System.currentTimeMillis() - start);
            if (remaining <= 0) {
                log.warn("Stopped dropping hash indexes on low-cardinality columns after {} seconds; a later start will try the {} left.", MAX_RUN_SECONDS, indexes.size() - i);
                break;
            }
            final String index = indexes.get(i);
            try {
                _template.execute((ConnectionCallback<Void>) connection -> drop(connection, index, Math.min(DROP_TIMEOUT_MILLIS, remaining)));
                dropped.add(index);
            } catch (DataAccessException e) {
                log.warn("Couldn't drop the hash index {}: {}. It only slows inserts; the next start will try again.", index, e.getMostSpecificCause().getMessage());
                log.debug("Couldn't drop the hash index {}", index, e);
            }
        }
        if (!dropped.isEmpty()) {
            log.info("Dropped {} hash indexes on low-cardinality columns in {} ms: {}", dropped.size(), System.currentTimeMillis() - start, String.join(", ", dropped));
        }
        return dropped;
    }

    /**
     * Drops the index, giving up after the timeout. A statement timeout bounds the whole drop, where a lock timeout
     * would bound each of its waits for an open transaction separately. The connection comes from the pool, so its own
     * statement timeout is put back afterwards.
     */
    private static Void drop(final Connection connection, final String index, final long timeoutMillis) throws SQLException {
        try (final Statement statement = connection.createStatement()) {
            final String previous;
            try (final ResultSet result = statement.executeQuery("SHOW statement_timeout")) {
                result.next();
                previous = result.getString(1);
            }
            statement.execute("SET statement_timeout = " + timeoutMillis);
            try {
                statement.execute("DROP INDEX CONCURRENTLY IF EXISTS " + index);
            } finally {
                try (final PreparedStatement restore = connection.prepareStatement("SELECT set_config('statement_timeout', ?, false)")) {
                    restore.setString(1, previous);
                    restore.execute();
                }
            }
        }
        return null;
    }

    private static final long DROP_TIMEOUT_MILLIS = 5_000L;
    private static final int  MAX_RUN_SECONDS     = 60;

    private static final String QUERY_FIND_INDEXES = """
                                                     SELECT format('%I.%I', n.nspname, c.relname)
                                                     FROM pg_index i
                                                         JOIN pg_class c ON c.oid = i.indexrelid
                                                         JOIN pg_am am ON am.oid = c.relam
                                                         JOIN pg_class t ON t.oid = i.indrelid
                                                         JOIN pg_namespace n ON n.oid = t.relnamespace
                                                         JOIN pg_attribute a ON a.attrelid = t.oid AND a.attnum = i.indkey[0]
                                                     WHERE am.amname = 'hash'
                                                       AND n.nspname = 'public'
                                                       AND EXISTS (SELECT 1
                                                                   FROM pg_constraint k
                                                                   WHERE k.conrelid = t.oid
                                                                     AND k.contype = 'f'
                                                                     AND k.conkey = ARRAY[a.attnum]
                                                                     AND ((a.attname = 'extension' AND k.confrelid = to_regclass('public.xdat_meta_element'))
                                                                          OR (a.attname IN ('insert_user_xdat_user_id', 'activation_user_xdat_user_id') AND k.confrelid = to_regclass('public.xdat_user'))))
                                                       AND EXISTS (SELECT 1
                                                                   FROM pg_index b
                                                                       JOIN pg_class bc ON bc.oid = b.indexrelid
                                                                       JOIN pg_am bam ON bam.oid = bc.relam
                                                                   WHERE b.indrelid = i.indrelid
                                                                     AND b.indkey[0] = i.indkey[0]
                                                                     AND bam.amname = 'btree'
                                                                     AND b.indisvalid
                                                                     AND b.indpred IS NULL)
                                                     ORDER BY 1
                                                     """;

    private final XnatAppInfo  _appInfo;
    private final JdbcTemplate _template;
}
