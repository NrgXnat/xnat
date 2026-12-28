/*
 * web: org.nrg.xnat.restlet.resources.files.XNATCatalogTemplateResourceQueryTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.resources.files;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assume.assumeTrue;

/**
 * The query {@link XNATCatalogTemplate} runs for resources requested by numeric ID, on a real PostgreSQL database.
 *
 * The query finds the requested resources with the object that secures each, then keeps those the user can read by
 * calling {@code data_type_fns_can_action_entity} on each candidate row. On a large database the planner inlined the
 * CTE and moved that call into the scan of {@code xnat_experimentdata}, so it ran once for every experiment in the
 * database. Here the permission function is a stand-in that logs each call and reads a small table of grants, and the
 * tests count the calls.
 *
 * Each test runs under two planner configurations: the defaults, and nested loops and index, index-only and bitmap
 * scans turned off for the session. On this fixture the second gives the plan seen on the large database, a sequential
 * scan of {@code xnat_experimentdata} hashed against the resource joins, on which the inlined query calls the function
 * for every experiment. Turning methods off doesn't force a particular plan; the call counts are what the tests check.
 *
 * The tests run on PostgreSQL 12 (the oldest version XNAT supports) and 16 with Testcontainers, and are skipped when
 * Docker isn't available.
 */
@RunWith(Parameterized.class)
public class XNATCatalogTemplateResourceQueryTest {
    /** The query as it was before the CTE was materialized, for comparing results. */
    private static final String INLINED_QUERY = Pattern.compile("(?i)\\bresources\\s+AS\\s+MATERIALIZED\\s*\\(")
                                                       .matcher(XNATCatalogTemplate.QUERY_FIND_RESOURCE_SECURE_OBJECTS)
                                                       .replaceFirst("resources AS (");

    private static final Map<String, PostgreSQLContainer<?>> CONTAINERS = new HashMap<>();

    /** Experiments that only make the table large, each with one resource numbered from {@link #FILLER_RESOURCES}. */
    private static final int FILLER_EXPERIMENTS = 60;
    private static final int FILLER_RESOURCES   = 100;

    /**
     * The fixture's resources and the securing object of each candidate row the query gives for it. The orphan,
     * resource 10, gives no row; resource 15 gives two; resource 16 gives one with no securing object.
     */
    private static final Map<Integer, List<String>> SECURED_BY = new LinkedHashMap<>();

    static {
        SECURED_BY.put(1, List.of("E1"));        // experiment resource
        SECURED_BY.put(2, List.of("E1"));        // scan resource, scan of E1
        SECURED_BY.put(3, List.of("A1"));        // assessor output
        SECURED_BY.put(4, List.of("A1"));        // assessor input
        SECURED_BY.put(5, List.of("E1"));        // reconstruction input, reconstruction of E1
        SECURED_BY.put(6, List.of("E2"));        // reconstruction output, reconstruction of E2
        SECURED_BY.put(7, List.of("S1"));        // subject resource
        SECURED_BY.put(8, List.of("P1"));        // project resource
        SECURED_BY.put(9, List.of("E2"));        // experiment resource in a project the member can't read
        SECURED_BY.put(11, List.of("E1"));       // input of a reconstruction of E1 and output of one of E2: the input wins
        SECURED_BY.put(12, List.of("S2"));       // subject resource in a project the member can't read
        SECURED_BY.put(13, List.of("P2"));       // project resource the member can't read
        SECURED_BY.put(14, List.of("E3"));       // experiment resource that guest can read
        SECURED_BY.put(15, List.of("S1", "P2")); // linked to a subject and to a project: two rows
        SECURED_BY.put(16, Collections.singletonList(null)); // linked to a subject that doesn't exist
        IntStream.rangeClosed(1, FILLER_EXPERIMENTS).forEach(index -> SECURED_BY.put(FILLER_RESOURCES + index, List.of("F" + index)));
    }

    private static final int ORPHAN = 10;

    private static final List<Integer> EVERY_PARENT_TYPE = Arrays.asList(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16);
    private static final List<Integer> ALL               = new ArrayList<>();

    static {
        ALL.addAll(EVERY_PARENT_TYPE);
        IntStream.rangeClosed(1, FILLER_EXPERIMENTS).forEach(index -> ALL.add(FILLER_RESOURCES + index));
    }

    /** Requested ID lists. Java collapses nothing: it sends the list as parsed, repeats included. */
    private static final Map<String, List<Integer>> REQUESTS = new LinkedHashMap<>();

    static {
        REQUESTS.put("single", Collections.singletonList(1));
        REQUESTS.put("repeated", Arrays.asList(1, 1, 7, 7));
        REQUESTS.put("partly denied", Arrays.asList(1, 9, 12, 13));
        REQUESTS.put("denied", Arrays.asList(9, 12));
        REQUESTS.put("missing and orphan", Arrays.asList(ORPHAN, 99999));
        REQUESTS.put("two securing objects", Collections.singletonList(15));
        REQUESTS.put("every parent type", EVERY_PARENT_TYPE);
        REQUESTS.put("all", ALL);
        for (final int resource : EVERY_PARENT_TYPE) {
            REQUESTS.put("resource " + resource, Collections.singletonList(resource));
        }
    }

    private static final List<String> USERS = Arrays.asList("admin", "member", "stranger", "guest");

    private enum Plan {
        DEFAULTS(),
        NO_NESTED_LOOPS_OR_INDEXES("enable_nestloop", "enable_indexscan", "enable_indexonlyscan", "enable_bitmapscan");

        Plan(final String... disabled) {
            _disabled = disabled;
        }

        private final String[] _disabled;
    }

    @Parameterized.Parameters(name = "{0}")
    public static List<String> databases() {
        return Arrays.asList("postgres:12", "postgres:16");
    }

    @Parameterized.Parameter
    public String database;

    private Connection                 _connection;
    private NamedParameterJdbcTemplate _template;
    private String                     _schema;

    @AfterClass
    public static void stopContainers() {
        CONTAINERS.values().forEach(PostgreSQLContainer::stop);
        CONTAINERS.clear();
    }

    @Before
    public void createFixture() throws SQLException {
        _connection = connect();
        try (final Statement statement = _connection.createStatement()) {
            final String schema = "fixture_" + UUID.randomUUID().toString().replace("-", "");
            statement.execute("CREATE SCHEMA " + schema);
            _schema = schema;
            statement.execute("SET search_path TO " + _schema);
            for (final String sql : FIXTURE) {
                statement.execute(sql);
            }
            statement.execute("ANALYZE " + String.join(", ", FIXTURE_TABLES));
        }
        _template = new NamedParameterJdbcTemplate(new SingleConnectionDataSource(_connection, true));
    }

    @After
    public void dropFixture() throws SQLException {
        if (_connection != null) {
            try (final Statement statement = _connection.createStatement()) {
                statement.execute("RESET ALL");
                if (_schema != null) {
                    statement.execute("DROP SCHEMA " + _schema + " CASCADE");
                }
            } finally {
                _connection.close();
            }
        }
    }

    /**
     * One read check per distinct candidate row, for that row's securing object. Fails with the CTE inlined: with
     * nested loops and indexes off, "single" checks every experiment, 64 calls for 1.
     */
    @Test
    public void permissionIsCheckedOncePerCandidateRow() {
        for (final Plan plan : Plan.values()) {
            for (final Map.Entry<String, List<Integer>> request : REQUESTS.entrySet()) {
                for (final String user : USERS) {
                    final List<String> called = permissionChecks(XNATCatalogTemplate.QUERY_FIND_RESOURCE_SECURE_OBJECTS, plan, request.getValue(), user);
                    assertThat(called).as("%s, %s, %s: entities checked", plan, request.getKey(), user)
                                      .containsExactlyInAnyOrderElementsOf(candidates(request.getValue()));
                    assertThat(_template.getJdbcTemplate().queryForList("SELECT DISTINCT action FROM permission_calls", String.class))
                            .as("%s, %s, %s: actions checked", plan, request.getKey(), user)
                            .isSubsetOf("read");
                    assertThat(_template.getJdbcTemplate().queryForList("SELECT DISTINCT username FROM permission_calls", String.class))
                            .as("%s, %s, %s: users checked", plan, request.getKey(), user)
                            .isSubsetOf(user);
                }
            }
        }
    }

    @Test
    public void returnsTheSameRowsAsTheInlinedQuery() {
        assertThat(INLINED_QUERY).isNotEqualTo(XNATCatalogTemplate.QUERY_FIND_RESOURCE_SECURE_OBJECTS);
        for (final Plan plan : Plan.values()) {
            for (final Map.Entry<String, List<Integer>> request : REQUESTS.entrySet()) {
                for (final String user : USERS) {
                    assertThat(rows(XNATCatalogTemplate.QUERY_FIND_RESOURCE_SECURE_OBJECTS, plan, request.getValue(), user))
                            .as("%s, %s, %s", plan, request.getKey(), user)
                            .containsExactlyInAnyOrderElementsOf(rows(INLINED_QUERY, plan, request.getValue(), user));
                }
            }
        }
    }

    @Test
    public void readsWhatEachUserMayRead() {
        for (final Plan plan : Plan.values()) {
            assertThat(readable(plan, EVERY_PARENT_TYPE, "admin")).as("admin").containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 11, 12, 13, 14, 15, 15);
            assertThat(readable(plan, EVERY_PARENT_TYPE, "member")).as("member").containsExactly(1, 2, 3, 4, 5, 7, 8, 11, 14, 15);
            assertThat(readable(plan, EVERY_PARENT_TYPE, "stranger")).as("stranger, through guest's rights").containsExactly(14);
            assertThat(readable(plan, EVERY_PARENT_TYPE, "guest")).as("guest").containsExactly(14);
            assertThat(readable(plan, Arrays.asList(1, 9, 12, 13), "member")).as("partly denied").containsExactly(1);
            assertThat(readable(plan, Arrays.asList(9, 12), "member")).as("denied").isEmpty();
            assertThat(readable(plan, Arrays.asList(ORPHAN, 99999), "admin")).as("orphan and missing").isEmpty();
            assertThat(readable(plan, Collections.singletonList(16), "admin")).as("no securing object").isEmpty();
        }
    }

    /** A resource linked to two securing objects gives a row for each, checked separately. */
    @Test
    public void eachSecuringObjectIsARow() {
        for (final Plan plan : Plan.values()) {
            assertThat(rows(XNATCatalogTemplate.QUERY_FIND_RESOURCE_SECURE_OBJECTS, plan, Collections.singletonList(15), "admin"))
                    .containsExactlyInAnyOrder("15|/data/r15|xnat:subjectData|S1|P1", "15|/data/r15|xnat:projectData|P2|P2");
            assertThat(rows(XNATCatalogTemplate.QUERY_FIND_RESOURCE_SECURE_OBJECTS, plan, Collections.singletonList(15), "member"))
                    .containsExactly("15|/data/r15|xnat:subjectData|S1|P1");
        }
    }

    /** IN collapses a repeated ID to one row, so Java, which counts the requested IDs, still sees fewer rows. */
    @Test
    public void aRepeatedIdGivesOneRow() {
        for (final Plan plan : Plan.values()) {
            assertThat(readable(plan, Arrays.asList(1, 1, 7, 7), "member")).containsExactly(1, 7);
        }
    }

    @Test
    public void aReconstructionInputWinsOverAnOutput() {
        for (final Plan plan : Plan.values()) {
            assertThat(rows(XNATCatalogTemplate.QUERY_FIND_RESOURCE_SECURE_OBJECTS, plan, Collections.singletonList(11), "admin"))
                    .containsExactly("11|/data/r11|xnat:mrSessionData|E1|P1");
        }
    }

    private Connection connect() throws SQLException {
        assumeTrue("Docker is not available, skipping the catalog resource query tests", DockerClientFactory.instance().isDockerAvailable());
        final PostgreSQLContainer<?> postgres = CONTAINERS.computeIfAbsent(database, image -> {
            final PostgreSQLContainer<?> container = new PostgreSQLContainer<>(image).withDatabaseName("test").withUsername("test").withPassword("test");
            container.start();
            return container;
        });
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    /** The entities the query must check: one per distinct candidate row. */
    private static List<String> candidates(final List<Integer> requested) {
        return requested.stream().distinct().filter(SECURED_BY::containsKey).flatMap(resource -> SECURED_BY.get(resource).stream()).collect(Collectors.toList());
    }

    private List<String> permissionChecks(final String query, final Plan plan, final List<Integer> requested, final String user) {
        _template.getJdbcTemplate().update("TRUNCATE permission_calls");
        rows(query, plan, requested, user);
        return _template.getJdbcTemplate().queryForList("SELECT entity_id FROM permission_calls", String.class);
    }

    private List<Integer> readable(final Plan plan, final List<Integer> requested, final String user) {
        return rows(XNATCatalogTemplate.QUERY_FIND_RESOURCE_SECURE_OBJECTS, plan, requested, user).stream()
                                                                                                  .map(row -> Integer.parseInt(row.substring(0, row.indexOf('|'))))
                                                                                                  .sorted()
                                                                                                  .collect(Collectors.toList());
    }

    /** Every row the query returns, all five columns. */
    private List<String> rows(final String query, final Plan plan, final List<Integer> requested, final String user) {
        for (final String setting : plan._disabled) {
            _template.getJdbcTemplate().execute("SET " + setting + " = off");
        }
        try {
            return _template.query(query, parameters(requested, user), (row, index) -> String.join("|", row.getString("resourceId"), row.getString("uri"),
                                                                                                   row.getString("xsiType"), row.getString("securityId"),
                                                                                                   row.getString("projectId")));
        } finally {
            _template.getJdbcTemplate().execute("RESET ALL");
            _template.getJdbcTemplate().execute("SET search_path TO " + _schema);
        }
    }

    private static MapSqlParameterSource parameters(final List<Integer> requested, final String user) {
        return new MapSqlParameterSource("resourceIds", requested).addValue("username", user);
    }

    /**
     * The tables the query reads, with only the columns it uses, and a stand-in for the permission function. A user
     * reads an entity granted to them or to guest; "*" grants every entity. As in the real function, no one reads a
     * null entity.
     */
    private static final List<String> FIXTURE = new ArrayList<>(Arrays.asList(
            "CREATE TABLE xdat_meta_element (xdat_meta_element_id integer PRIMARY KEY, element_name varchar(250))",
            "CREATE TABLE xnat_projectdata (id varchar(255) PRIMARY KEY)",
            "CREATE TABLE xnat_subjectdata (id varchar(255) PRIMARY KEY, project varchar(255))",
            "CREATE TABLE xnat_experimentdata (id varchar(255) PRIMARY KEY, project varchar(255), extension integer)",
            "CREATE TABLE xnat_imagescandata (xnat_imagescandata_id integer PRIMARY KEY, image_session_id varchar(255))",
            "CREATE TABLE xnat_reconstructedimagedata (xnat_reconstructedimagedata_id varchar(255) PRIMARY KEY, image_session_id varchar(255))",
            "CREATE TABLE xnat_abstractresource (xnat_abstractresource_id integer PRIMARY KEY, xnat_imagescandata_xnat_imagescandata_id integer)",
            "CREATE TABLE xnat_resource (xnat_abstractresource_id integer PRIMARY KEY, uri varchar(255))",
            "CREATE TABLE xnat_experimentdata_resource (xnat_experimentdata_id varchar(255), xnat_abstractresource_xnat_abstractresource_id integer, PRIMARY KEY (xnat_experimentdata_id, xnat_abstractresource_xnat_abstractresource_id))",
            "CREATE TABLE xnat_subjectdata_resource (xnat_subjectdata_id varchar(255), xnat_abstractresource_xnat_abstractresource_id integer, PRIMARY KEY (xnat_subjectdata_id, xnat_abstractresource_xnat_abstractresource_id))",
            "CREATE TABLE xnat_projectdata_resource (xnat_projectdata_id varchar(255), xnat_abstractresource_xnat_abstractresource_id integer, PRIMARY KEY (xnat_projectdata_id, xnat_abstractresource_xnat_abstractresource_id))",
            "CREATE TABLE img_assessor_in_resource (xnat_imageassessordata_id varchar(255), xnat_abstractresource_xnat_abstractresource_id integer, PRIMARY KEY (xnat_imageassessordata_id, xnat_abstractresource_xnat_abstractresource_id))",
            "CREATE TABLE img_assessor_out_resource (xnat_imageassessordata_id varchar(255), xnat_abstractresource_xnat_abstractresource_id integer, PRIMARY KEY (xnat_imageassessordata_id, xnat_abstractresource_xnat_abstractresource_id))",
            "CREATE TABLE recon_in_resource (xnat_reconstructedimagedata_xnat_reconstructedimagedata_id varchar(255), xnat_abstractresource_xnat_abstractresource_id integer, PRIMARY KEY (xnat_reconstructedimagedata_xnat_reconstructedimagedata_id, xnat_abstractresource_xnat_abstractresource_id))",
            "CREATE TABLE recon_out_resource (xnat_reconstructedimagedata_xnat_reconstructedimagedata_id varchar(255), xnat_abstractresource_xnat_abstractresource_id integer, PRIMARY KEY (xnat_reconstructedimagedata_xnat_reconstructedimagedata_id, xnat_abstractresource_xnat_abstractresource_id))",
            "CREATE TABLE permission_calls (username varchar(255), action varchar(15), entity_id varchar(255))",
            "CREATE TABLE grants (username varchar(255), entity_id varchar(255))",
            "CREATE FUNCTION data_type_fns_can_action_entity(username varchar(255), action varchar(15), entityId varchar(255)) RETURNS boolean AS $f$ "
            + "BEGIN "
            + "    INSERT INTO permission_calls VALUES ($1, $2, $3); "
            + "    RETURN $3 IS NOT NULL AND EXISTS (SELECT 1 FROM grants g WHERE g.username IN ($1, 'guest') AND g.entity_id IN ($3, '*')); "
            + "END $f$ LANGUAGE plpgsql",
            "INSERT INTO grants VALUES ('admin', '*'), ('member', 'E1'), ('member', 'A1'), ('member', 'S1'), ('member', 'P1'), ('guest', 'E3')",
            "INSERT INTO xdat_meta_element VALUES (1, 'xnat:mrSessionData'), (2, 'xnat:qcAssessmentData')",
            "INSERT INTO xnat_projectdata VALUES ('P1'), ('P2'), ('P3')",
            "INSERT INTO xnat_subjectdata VALUES ('S1', 'P1'), ('S2', 'P2')",
            "INSERT INTO xnat_experimentdata VALUES ('E1', 'P1', 1), ('E2', 'P2', 1), ('E3', 'P3', 1), ('A1', 'P1', 2)",
            "INSERT INTO xnat_experimentdata SELECT 'F' || n, 'P1', 1 FROM generate_series(1, " + FILLER_EXPERIMENTS + ") n",
            "INSERT INTO xnat_imagescandata VALUES (10, 'E1')",
            "INSERT INTO xnat_reconstructedimagedata VALUES ('R1', 'E1'), ('R2', 'E2')",
            "INSERT INTO xnat_abstractresource SELECT n, CASE WHEN n = 2 THEN 10 END FROM generate_series(1, 16) n",
            "INSERT INTO xnat_abstractresource SELECT " + FILLER_RESOURCES + " + n, NULL FROM generate_series(1, " + FILLER_EXPERIMENTS + ") n",
            "INSERT INTO xnat_resource SELECT xnat_abstractresource_id, '/data/r' || xnat_abstractresource_id FROM xnat_abstractresource",
            "INSERT INTO xnat_experimentdata_resource VALUES ('E1', 1), ('E2', 9), ('E3', 14)",
            "INSERT INTO xnat_experimentdata_resource SELECT 'F' || n, " + FILLER_RESOURCES + " + n FROM generate_series(1, " + FILLER_EXPERIMENTS + ") n",
            "INSERT INTO img_assessor_out_resource VALUES ('A1', 3)",
            "INSERT INTO img_assessor_in_resource VALUES ('A1', 4)",
            "INSERT INTO recon_in_resource VALUES ('R1', 5), ('R1', 11)",
            "INSERT INTO recon_out_resource VALUES ('R2', 6), ('R2', 11)",
            "INSERT INTO xnat_subjectdata_resource VALUES ('S1', 7), ('S2', 12), ('S1', 15), ('S9', 16)",
            "INSERT INTO xnat_projectdata_resource VALUES ('P1', 8), ('P2', 13), ('P2', 15)"));

    private static final List<String> FIXTURE_TABLES = Arrays.asList(
            "xdat_meta_element", "xnat_projectdata", "xnat_subjectdata", "xnat_experimentdata", "xnat_imagescandata", "xnat_reconstructedimagedata",
            "xnat_abstractresource", "xnat_resource", "xnat_experimentdata_resource", "xnat_subjectdata_resource", "xnat_projectdata_resource",
            "img_assessor_in_resource", "img_assessor_out_resource", "recon_in_resource", "recon_out_resource", "permission_calls", "grants");
}
