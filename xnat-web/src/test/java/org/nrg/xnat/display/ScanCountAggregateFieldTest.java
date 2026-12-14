/*
 * web: org.nrg.xnat.display.ScanCountAggregateFieldTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.display;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assume.assumeTrue;

/**
 * The scan aggregate columns of the MR, CT, PET and DX session listings are computed per session from the field's
 * SQL content. Each must return exactly what its display document's catalog-wide view returns for that session,
 * including NULL for a session without scans and an empty string for one whose scans have no type.
 */
public class ScanCountAggregateFieldTest {
    private static final Map<String, String> DISPLAYS = Map.of("MR", "mrSessionData_display.xml",
                                                               "CT", "xnat_ctSessionData_display.xml",
                                                               "PET", "xnat_petSessionData_display.xml",
                                                               "DX", "xnat_dxSessionData_display.xml");

    private static final Map<String, String[]> SCANS = new LinkedHashMap<>();

    static {
        SCANS.put("no_scans", new String[0]);
        SCANS.put("one_each", new String[]{"T1", "T2", "FLAIR"});
        SCANS.put("doubled", new String[]{"T1", "T1", "T2", "T2", "BOLD"});
        SCANS.put("one_null", new String[]{"T1", null, "DWI"});
        SCANS.put("all_null", new String[]{null, null});
        SCANS.put("punctuation", new String[]{"T1, post", " lead", "x(y)", "trail ", ","});
        SCANS.put("case_and_blank", new String[]{"b", "B", "a", "", "b"});
    }

    private static PostgreSQLContainer<?> postgres;

    @BeforeClass
    public static void startPostgres() throws SQLException {
        assumeTrue("Docker is not available, skipping scan aggregate tests", DockerClientFactory.instance().isDockerAvailable());
        postgres = new PostgreSQLContainer<>("postgres:12").withDatabaseName("test").withUsername("test").withPassword("test");
        postgres.start();
        try (final Connection connection = connect(); final Statement statement = connection.createStatement()) {
            statement.execute("CREATE AGGREGATE xs_a_concat(BASETYPE = text, SFUNC = textcat, STYPE = text, INITCOND = '')");
            statement.execute("CREATE TABLE sessions (id varchar(255) PRIMARY KEY)");
            statement.execute("CREATE TABLE xnat_imageScanData (image_session_id varchar(255), id varchar(255), type varchar(255))");
            for (final Map.Entry<String, String[]> session : SCANS.entrySet()) {
                statement.execute("INSERT INTO sessions VALUES ('" + session.getKey() + "')");
                int scan = 1;
                for (final String type : session.getValue()) {
                    statement.execute("INSERT INTO xnat_imageScanData VALUES ('" + session.getKey() + "', '" + scan++ + "', "
                                      + (type == null ? "NULL" : "'" + type.replace("'", "''") + "'") + ")");
                }
            }
        }
    }

    @AfterClass
    public static void stopPostgres() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @Test
    public void testFieldMatchesViewForEverySession() throws Exception {
        for (final Map.Entry<String, String> display : DISPLAYS.entrySet()) {
            final Document document = parse(display.getValue());
            final String   view     = display.getKey().toLowerCase() + "_scan_count_agg";
            final String   content  = fieldContent(document, display.getKey() + "_SCAN_COUNT_AGG");
            assertThat(content).as(display.getValue()).contains("@Field1");

            try (final Connection connection = connect(); final Statement statement = connection.createStatement()) {
                statement.execute("CREATE OR REPLACE VIEW " + view + " AS " + viewSql(document, view));
                try (final ResultSet results = statement.executeQuery("SELECT s.id, v.TYPE_COUNT AS from_view, "
                                                                      + content.replace("@Field1", "s.id") + " AS from_field FROM sessions s "
                                                                      + "LEFT JOIN " + view + " v ON v.image_session_id = s.id ORDER BY s.id")) {
                    int sessions = 0;
                    while (results.next()) {
                        sessions++;
                        assertThat(results.getString("from_field")).as(display.getValue() + ": " + results.getString("id"))
                                                                  .isEqualTo(results.getString("from_view"));
                    }
                    assertThat(sessions).isEqualTo(SCANS.size());
                }
                assertThat(value(statement, content, "no_scans")).isNull();
                assertThat(value(statement, content, "all_null")).isEmpty();
                assertThat(value(statement, content, "doubled")).isEqualTo("BOLD(1), T1(2), T2(2)");
            }
        }
    }

    private static String value(final Statement statement, final String content, final String session) throws SQLException {
        try (final ResultSet results = statement.executeQuery("SELECT " + content.replace("@Field1", "'" + session + "'"))) {
            results.next();
            return results.getString(1);
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static Document parse(final String file) throws Exception {
        try (final InputStream input = ScanCountAggregateFieldTest.class.getResourceAsStream("/schemas/xnat/display/" + file)) {
            assertThat(input).as(file).isNotNull();
            return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(input);
        }
    }

    private static String fieldContent(final Document document, final String fieldId) {
        final NodeList fields = document.getElementsByTagName("DisplayField");
        for (int i = 0; i < fields.getLength(); i++) {
            final Element field = (Element) fields.item(i);
            if (fieldId.equals(field.getAttribute("id"))) {
                final NodeList content = field.getElementsByTagName("Content");
                assertThat(content.getLength()).as(fieldId + " has SQL content").isEqualTo(1);
                return content.item(0).getTextContent();
            }
        }
        throw new AssertionError("No display field " + fieldId);
    }

    private static String viewSql(final Document document, final String name) {
        final NodeList views = document.getElementsByTagName("SQLView");
        for (int i = 0; i < views.getLength(); i++) {
            final Element view = (Element) views.item(i);
            if (name.equalsIgnoreCase(view.getAttribute("name"))) {
                return view.getAttribute("sql");
            }
        }
        throw new AssertionError("No SQL view " + name);
    }
}
