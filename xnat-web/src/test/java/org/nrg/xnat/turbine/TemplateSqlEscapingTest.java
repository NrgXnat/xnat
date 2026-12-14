/*
 * web: org.nrg.xnat.turbine.TemplateSqlEscapingTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine;

import org.apache.velocity.VelocityContext;
import org.apache.velocity.app.VelocityEngine;
import org.junit.Before;
import org.junit.Test;
import org.nrg.xdat.turbine.utils.TurbineUtils;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Renders every template line that builds a query, with hostile values for what the lines put between quotes. A
 * template can't bind a value. The lines are read from the template files themselves, so the test fails if a new one
 * writes a value between quotes as it is.
 */
public class TemplateSqlEscapingTest {
    private static final String WEBAPP  = "src/main/webapp";
    private static final String HOSTILE = "o'brien x";

    private VelocityEngine  _engine;
    private VelocityContext _context;
    private UserHelper      _helper;

    @Before
    public void setUp() throws Exception {
        _engine = new VelocityEngine();
        _engine.setProperty("runtime.log.logsystem.class", "org.apache.velocity.runtime.log.NullLogChute");
        _engine.init();

        _helper = new UserHelper();
        _context = new VelocityContext();
        _context.put("turbineUtils", TurbineUtils.GetInstance());
        _context.put("data", new Data(_helper));
        _context.put("project", HOSTILE);
        _context.put("currentScanner", HOSTILE);
        _context.put("datatype", HOSTILE);
        _context.put("scan", new Scan());
        _context.put("om", new Om());
    }

    @Test
    public void noTemplateWritesAValueBetweenQuotesAsItIs() throws Exception {
        final List<String> lines = queryLines();
        // There were 53 such lines in 33 templates when this was written.
        assertThat(lines.size()).isGreaterThanOrEqualTo(53);

        for (final String line : lines) {
            _helper.queries.clear();
            final StringWriter writer = new StringWriter();
            assertThat(_engine.evaluate(_context, writer, "TemplateSqlEscapingTest", line)).as(line).isTrue();
            assertThat(_helper.queries).as("the line ran no query: %s", line).isNotEmpty();
            for (final String query : _helper.queries) {
                // The hostile value is in the query, as one literal: its quote is doubled, so the text after it is
                // still inside the literal.
                assertThat(query).as(line).doesNotContain("$").contains("'o''brien x'");
                assertThat(quotesArePaired(query)).as("unpaired quote in: %s", query).isTrue();
            }
        }
    }

    @Test
    public void anOrdinaryValueIsWrittenAsBefore() throws Exception {
        _context.put("project", "PROJECT_1");
        _context.put("currentScanner", "MRC35177");
        _context.put("datatype", "xnat:mrSessionData");
        final String line = queryLines().stream().filter(candidate -> candidate.contains("$currentScanner")).findFirst().orElseThrow(AssertionError::new);

        _engine.evaluate(_context, new StringWriter(), "TemplateSqlEscapingTest", line);

        assertThat(_helper.queries).hasSize(1);
        assertThat(_helper.queries.get(0)).contains("xme.element_name='xnat:mrSessionData'").contains("scan.scanner='MRC35177'");
    }

    @Test
    public void theHelperDoublesQuotesAndNothingElse() {
        assertThat(TurbineUtils.escapeSqlText("MRC35177")).isEqualTo("MRC35177");
        assertThat(TurbineUtils.escapeSqlText("O'Brien's scanner")).isEqualTo("O''Brien''s scanner");
        assertThat(TurbineUtils.escapeSqlText(null)).isEmpty();
        assertThat(TurbineUtils.escapeSqlText(42)).isEqualTo("42");
        assertThat(TurbineUtils.escapeSqlText("a\u0000b")).isEqualTo("ab");
    }

    /** Tells whether every single quote in a statement belongs to a literal that is closed again. */
    private static boolean quotesArePaired(final String sql) {
        return sql.chars().filter(character -> character == '\'').count() % 2 == 0;
    }

    private static List<String> queryLines() throws IOException {
        final List<String> lines = new ArrayList<>();
        try (final Stream<Path> files = Files.walk(new File(WEBAPP).toPath())) {
            for (final Path file : files.filter(path -> path.toString().endsWith(".vm")).sorted().collect(Collectors.toList())) {
                for (final String line : Files.readAllLines(file, StandardCharsets.ISO_8859_1)) {
                    if (line.contains("getQueryResults") && line.contains("'$")) {
                        lines.add(line.trim());
                    }
                }
            }
        }
        return lines;
    }

    /** Stands in for the user helper the templates call, and keeps the queries it is given. */
    public static class UserHelper {
        final List<String> queries = new ArrayList<>();

        public List<List<Object>> getQueryResultsAsArrayList(final String query) {
            queries.add(query);
            return new ArrayList<>();
        }

        public Object getQueryResults(final String query) {
            queries.add(query);
            return new ArrayList<>();
        }
    }

    public static class Data {
        private final UserHelper _helper;

        Data(final UserHelper helper) {
            _helper = helper;
        }

        public Data getSession() {
            return this;
        }

        public Object getAttribute(final String name) {
            return "userHelper".equals(name) ? _helper : null;
        }
    }

    public static class Scan {
        public String getXSIType() {
            return HOSTILE;
        }
    }

    public static class Om {
        public Om getItem() {
            return this;
        }

        public Om getGenericSchemaElement() {
            return this;
        }

        public String getSQLName() {
            return "xnat_mrSessionData";
        }
    }
}
