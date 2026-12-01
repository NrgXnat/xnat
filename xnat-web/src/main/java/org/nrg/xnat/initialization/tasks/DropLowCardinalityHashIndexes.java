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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Drops the hash indexes XFT used to create on columns that hold only a few distinct values: insert_user and
 * activation_user on every meta_data table, and the extension column that records each row's data type. Each insert
 * into one of these indexes walks a bucket chain as long as the table, so archiving slows as the site grows. XFT no
 * longer creates them; this removes them from existing databases. The btree index on each column stays, and an index
 * is only dropped when that btree exists.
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
        final List<String> dropped = new ArrayList<>();
        for (final String index : _template.queryForList(QUERY_FIND_INDEXES, String.class)) {
            try {
                _template.execute("DROP INDEX CONCURRENTLY IF EXISTS " + index);
                dropped.add(index);
            } catch (DataAccessException e) {
                log.warn("Couldn't drop the hash index {}. It only slows inserts; the next start will try again.", index, e);
            }
        }
        if (!dropped.isEmpty()) {
            log.info("Dropped {} hash indexes on low-cardinality columns in {} ms: {}", dropped.size(), System.currentTimeMillis() - start, String.join(", ", dropped));
        }
        return dropped;
    }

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
                                                       AND (a.attname = 'extension'
                                                            OR (t.relname LIKE '%\\_meta\\_data' AND a.attname IN ('insert_user_xdat_user_id', 'activation_user_xdat_user_id')))
                                                       AND EXISTS (SELECT 1
                                                                   FROM pg_index b
                                                                       JOIN pg_class bc ON bc.oid = b.indexrelid
                                                                       JOIN pg_am bam ON bam.oid = bc.relam
                                                                   WHERE b.indrelid = i.indrelid AND b.indkey[0] = i.indkey[0] AND bam.amname = 'btree')
                                                     ORDER BY 1
                                                     """;

    private final XnatAppInfo  _appInfo;
    private final JdbcTemplate _template;
}
