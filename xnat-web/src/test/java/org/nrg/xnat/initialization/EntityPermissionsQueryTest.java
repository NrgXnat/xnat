/*
 * web: org.nrg.xnat.initialization.EntityPermissionsQueryTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.initialization;

import org.apache.commons.io.IOUtils;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.Assume.assumeTrue;

/**
 * The entity permission functions in {@code init_data_type_access_functions.sql} and the index that
 * {@code init_field_mapping_indexes.sql} creates, on a real PostgreSQL database.
 *
 * {@code data_type_fns_get_entity_permissions} joins the field mappings, with the groups and users they belong to, to
 * the projects {@code data_type_fns_get_entity_projects} returns for the entity. With that function's default estimate
 * of 1,000 rows the planner joins every mapping in the table before matching them to the entity's projects. With an
 * estimate of one row and an index on the mappings' field and field value it finds the entity's mappings first. The
 * tests load the functions and the index script from the init scripts themselves into a fixture shaped like XNAT's
 * security tables, compare every result with the previous definition (an estimate of 1,000 rows and no index), and
 * count the mapping rows one permission check reads, which a result-only test can't see.
 *
 * The tests run on PostgreSQL 12 (the oldest version XNAT supports) and 16 with Testcontainers, and are skipped when
 * Docker isn't available.
 */
@RunWith(Parameterized.class)
public class EntityPermissionsQueryTest {
    private static final String ACCESS_FUNCTIONS = "META-INF/xnat/scripts/init_data_type_access_functions.sql";
    private static final String INDEX_SCRIPT     = "META-INF/xnat/scripts/init_field_mapping_indexes.sql";
    private static final String INDEX            = "xdat_field_mapping_field_field_value";

    private static final Map<String, PostgreSQLContainer<?>> CONTAINERS = new HashMap<>();

    private static final int PROJECTS = 300;

    /** Experiment data types; each has a project and a share field. Subjects and projects are added to these. */
    private static final List<String> EXPERIMENT_TYPES = Arrays.asList("xnat:mrSessionData", "xnat:petSessionData", "xnat:ctSessionData",
                                                                       "xnat:megSessionData", "xnat:qcAssessmentData", "xnat:qcManualAssessorData",
                                                                       "xnat:otherDicomSessionData", "xnat:crSessionData");

    private static final List<String> USERS = Arrays.asList("guest", "member", "owner", "collaborator", "manygroups", "alldata", "stranger");

    /** Entity and project arguments, as Java passes them. A null project means the entity is looked up by ID only. */
    private static final List<String[]> CALLS = Arrays.asList(new String[]{"E1", null},                // experiment in P1
                                                              new String[]{"E1", "P1"},
                                                              new String[]{"E1_label", "P1"},          // by label
                                                              new String[]{"E1", "P2"},                // wrong project
                                                              new String[]{"E2", null},                // experiment in P2, shared into P1
                                                              new String[]{"E2", "P1"},                // by ID in the share project
                                                              new String[]{"E2_in_P1", "P1"},          // by its share label
                                                              new String[]{"E3", null},                // experiment in the public project
                                                              new String[]{"A1", null},                // assessor in P1
                                                              new String[]{"S1", null},                // subject in P1
                                                              new String[]{"S2", null},                // subject in P2, shared into P1
                                                              new String[]{"S2_in_P1", "P1"},
                                                              new String[]{"P1", null},                // project
                                                              new String[]{"P250", null},
                                                              new String[]{"NOPE", null},              // doesn't exist
                                                              new String[]{"", null});                 // a null username or ID arrives as ''

    private static final List<String> ACTIONS = Arrays.asList("read", "edit", "create", "delete", "active");

    @Parameterized.Parameters(name = "{0}")
    public static List<String> databases() {
        return Arrays.asList("postgres:12", "postgres:16");
    }

    @Parameterized.Parameter
    public String image;

    @AfterClass
    public static void stopContainers() {
        CONTAINERS.values().forEach(PostgreSQLContainer::stop);
        CONTAINERS.clear();
    }

    @Before
    public void createFixture() throws SQLException, IOException {
        assumeTrue("Docker is not available, skipping the entity permission query tests", DockerClientFactory.instance().isDockerAvailable());
        _container = CONTAINERS.computeIfAbsent(image, name -> {
            final PostgreSQLContainer<?> container = new PostgreSQLContainer<>(name);
            container.start();
            return container;
        });
        _schema = "fixture_" + UUID.randomUUID().toString().replace("-", "");
        try (final Connection connection = connect(); final Statement statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA " + _schema);
            _created = true;
            statement.execute("SET search_path = " + _schema);
            statement.execute(FIXTURE_TABLES);
            statement.execute(fixtureData());
            for (final String function : Arrays.asList("data_type_fns_get_entity_projects", "data_type_fns_get_entity_permissions", "data_type_fns_can_action_entity")) {
                statement.execute(inFixture(functionStatement(function)));
            }
            statement.execute("ANALYZE " + String.join(", ", TABLES));
        }
    }

    @After
    public void dropFixture() throws SQLException {
        if (_created) {
            try (final Connection connection = connect(); final Statement statement = connection.createStatement()) {
                statement.execute("DROP SCHEMA " + _schema + " CASCADE");
            }
        }
    }

    @Test
    public void theScriptsSetTheEstimateAndCreateTheIndex() throws SQLException, IOException {
        runIndexScript();

        withTemplate(template -> {
            assertThat(estimate(template)).isEqualTo(1);
            assertThat(indexes(template).get(INDEX)).startsWith("CREATE INDEX " + INDEX + " ON ").endsWith("xdat_field_mapping USING btree (field, field_value)");
            return null;
        });
    }

    @Test
    public void anExistingDatabaseGetsTheEstimateWhenTheScriptRunsAgain() throws SQLException, IOException {
        withTemplate(template -> {
            template.execute("ALTER FUNCTION data_type_fns_get_entity_projects(VARCHAR, VARCHAR) ROWS 1000");
            assertThat(estimate(template)).isEqualTo(1000);
            return null;
        });

        try (final Connection connection = connect(); final Statement statement = connection.createStatement()) {
            statement.execute("SET search_path = " + _schema);
            statement.execute(inFixture(functionStatement("data_type_fns_get_entity_projects")));
        }

        withTemplate(template -> {
            assertThat(estimate(template)).isEqualTo(1);
            return null;
        });
    }

    @Test
    public void returnsWhatThePreviousDefinitionReturned() throws SQLException, IOException {
        useThePreviousDefinition();
        final Map<String, List<String>> before = everyResult();

        useTheNewDefinition();
        final Map<String, List<String>> after = everyResult();

        assertThat(after).isEqualTo(before);
        // The fixture gives each kind of answer, so the comparison covers more than empty results.
        assertThat(after.get("permissions member E1 null")).containsExactly("P1_member xnat:mrSessionData/project P1 t t t f t");
        assertThat(after.get("permissions member E2 null")).containsExactly("P1_member xnat:petSessionData/sharing/share/project P1 t t t f t");
        assertThat(after.get("permissions owner S2 null")).containsExactly("P1_owner xnat:subjectData/sharing/share/project P1 t t t t t");
        assertThat(after.get("permissions alldata P250 null")).containsExactly("ALL_DATA_ACCESS xnat:projectData/ID * t f f f t");
        assertThat(after.get("permissions guest E3 null")).containsExactly("guest xnat:mrSessionData/project P3 t f f f t");
        assertThat(after.get("permissions manygroups E1 null")).containsExactly("P1_collaborator xnat:mrSessionData/project P1 t f f f t");
        assertThat(after.get("permissions member E1 P2")).isEmpty();
        assertThat(after.get("permissions stranger E1 null")).isEmpty();
        assertThat(after.get("can member read E1")).containsExactly("true");
        assertThat(after.get("can member delete E1")).containsExactly("false");
        assertThat(after.get("can stranger read E1")).containsExactly("false");
        assertThat(after.get("can guest read E3")).containsExactly("true");
        assertThat(after.get("can guest read E1")).containsExactly("false");
    }

    @Test
    public void aPermissionCheckReadsOnlyTheMappingsForTheEntitysFields() throws SQLException, IOException {
        final long mappings = withTemplate(template -> template.queryForObject("SELECT count(*) FROM xdat_field_mapping", Long.class));

        // The previous definition reads every mapping, which is what the new one is measured against.
        useThePreviousDefinition();
        for (final String user : Arrays.asList("member", "manygroups", "guest")) {
            assertThat(mappingRowsRead(user, "E1", null)).as("mapping rows read for %s, previous definition", user).isGreaterThanOrEqualTo(mappings);
        }

        // With the new one a check reads the mappings for the fields of the entity's projects: for an experiment in one
        // project with one share, those of two fields out of the 19 in the fixture.
        useTheNewDefinition();
        for (final String user : USERS) {
            for (final String[] call : CALLS) {
                assertThat(mappingRowsRead(user, call[0], call[1])).as("mapping rows read for %s on %s in %s", user, call[0], call[1]).isLessThan(mappings / 8);
            }
        }
    }

    @Test
    public void theIndexScriptCreatesTheIndexOnce() throws SQLException, IOException {
        runIndexScript();
        runIndexScript();

        withTemplate(template -> {
            assertThat(indexes(template).keySet()).containsOnlyOnce(INDEX);
            assertThat(indexes(template).values().stream().filter(definition -> definition.contains("(field, field_value)"))).hasSize(1);
            return null;
        });
    }

    @Test
    public void theIndexScriptKeepsAnEquivalentIndex() throws SQLException, IOException {
        withTemplate(template -> {
            template.execute("CREATE INDEX site_mapping_lookup ON xdat_field_mapping (field, field_value, read_element)");
            return null;
        });

        runIndexScript();

        withTemplate(template -> {
            assertThat(indexes(template)).containsKey("site_mapping_lookup").doesNotContainKey(INDEX);
            return null;
        });
    }

    @Test
    public void theIndexScriptBuildsWhenTheExistingIndexesDontServe() throws SQLException, IOException {
        withTemplate(template -> {
            template.execute("CREATE INDEX mapping_field ON xdat_field_mapping (field)");
            template.execute("CREATE INDEX mapping_value_field ON xdat_field_mapping (field_value, field)");
            template.execute("CREATE INDEX mapping_partial ON xdat_field_mapping (field, field_value) WHERE read_element = 1");
            template.execute("CREATE INDEX mapping_include ON xdat_field_mapping (field) INCLUDE (field_value)");
            template.execute("CREATE INDEX mapping_hash ON xdat_field_mapping USING HASH (field)");
            return null;
        });

        runIndexScript();

        withTemplate(template -> {
            assertThat(indexes(template)).containsKey(INDEX);
            return null;
        });
    }

    @Test
    public void theIndexScriptReplacesAnInvalidIndexOfItsName() throws SQLException, IOException {
        withTemplate(template -> {
            template.execute("CREATE INDEX " + INDEX + " ON xdat_field_mapping (field, field_value)");
            template.update("UPDATE pg_index SET indisvalid = false WHERE indexrelid = '" + INDEX + "'::regclass");
            return null;
        });

        runIndexScript();

        withTemplate(template -> {
            assertThat(template.queryForObject("SELECT indisvalid FROM pg_index WHERE indexrelid = '" + INDEX + "'::regclass", Boolean.class)).isTrue();
            return null;
        });
    }

    @Test
    public void theIndexScriptKeepsAnotherIndexOfItsName() throws SQLException, IOException {
        final List<String> others = Arrays.asList("CREATE UNIQUE INDEX " + INDEX + " ON xdat_field_mapping (xdat_field_mapping_id)",
                                                  "CREATE INDEX " + INDEX + " ON xdat_usergroup (id)",
                                                  "ALTER TABLE xdat_usergroup ADD CONSTRAINT " + INDEX + " UNIQUE (xdat_usergroup_id)");
        for (final String other : others) {
            withTemplate(template -> {
                template.execute("DROP INDEX IF EXISTS " + INDEX);
                template.execute(other);
                return null;
            });
            final String before = definition();

            runIndexScript();
            runIndexScript();

            assertThat((String) definition()).as(other).isEqualTo(before);
            withTemplate(template -> {
                final List<String> built = indexes(template).entrySet().stream().filter(index -> index.getValue().endsWith("(field, field_value)")).map(Map.Entry::getKey).collect(Collectors.toList());
                assertThat(built).as(other).hasSize(1);
                template.execute("DROP INDEX " + built.get(0));
                return null;
            });
        }
    }

    @Test
    public void aFailedBuildDoesNotUndoTheOtherScripts() throws SQLException, IOException {
        try (final Connection connection = connect(); final Statement statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("SET search_path = " + _schema);
            statement.execute("CREATE TABLE made_by_another_script (id INTEGER)");
            // A value too long for a btree index makes the build fail.
            statement.execute("ALTER TABLE xdat_field_mapping ALTER COLUMN field_value TYPE TEXT");
            statement.execute("INSERT INTO xdat_field_mapping (field, field_value) SELECT 'x', string_agg(md5(i::text), '') FROM generate_series(1, 1000) i");
            statement.execute(inFixture(resource(INDEX_SCRIPT)));
            assertThat(statement.getWarnings() == null).as("the script gave no warning").isFalse();
            assertThat(statement.getWarnings().getMessage()).contains("xdat_field_mapping");
            connection.commit();
        }

        withTemplate(template -> {
            assertThat(template.queryForObject("SELECT count(*) FROM made_by_another_script", Integer.class)).isZero();
            assertThat(indexes(template)).doesNotContainKey(INDEX);
            return null;
        });
    }

    private String definition() throws SQLException {
        return withTemplate(template -> template.queryForObject("SELECT pg_get_indexdef('" + INDEX + "'::regclass)", String.class));
    }

    /** The function as XNAT had it before: the default estimate for a set-returning function, and no index. */
    private void useThePreviousDefinition() throws SQLException, IOException {
        withTemplate(template -> {
            template.execute("ALTER FUNCTION data_type_fns_get_entity_projects(VARCHAR, VARCHAR) ROWS 1000");
            template.execute("DROP INDEX IF EXISTS " + INDEX);
            return null;
        });
    }

    private void useTheNewDefinition() throws SQLException, IOException {
        try (final Connection connection = connect(); final Statement statement = connection.createStatement()) {
            statement.execute("SET search_path = " + _schema);
            statement.execute(inFixture(functionStatement("data_type_fns_get_entity_projects")));
        }
        runIndexScript();
        withTemplate(template -> {
            template.execute("ANALYZE xdat_field_mapping");
            return null;
        });
    }

    /** Every user's permission rows for every call, and every action check, as sorted text. */
    private Map<String, List<String>> everyResult() throws SQLException, IOException {
        return withTemplate(template -> {
            final Map<String, List<String>> results = new LinkedHashMap<>();
            for (final String user : USERS) {
                for (final String[] call : CALLS) {
                    results.put("permissions " + user + " " + call[0] + " " + call[1],
                                template.queryForList("SELECT concat_ws(' ', id, field, field_value, can_read, can_edit, can_create, can_delete, can_active) AS row " +
                                                      "FROM data_type_fns_get_entity_permissions(?, ?, ?) ORDER BY row", String.class, user, call[0], call[1]));
                }
                for (final String action : ACTIONS) {
                    for (final String[] call : CALLS) {
                        if (call[1] == null) {
                            results.put("can " + user + " " + action + " " + call[0],
                                        template.queryForList("SELECT data_type_fns_can_action_entity(?, ?, ?)::TEXT", String.class, user, action, call[0]));
                        }
                    }
                }
            }
            return results;
        });
    }

    /**
     * Mapping rows the permission check reads, from the table's counters for the current transaction: rows from
     * sequential scans and rows fetched through indexes, bitmap scans included.
     */
    private long mappingRowsRead(final String user, final String entity, final String project) throws SQLException, IOException {
        try (final Connection connection = connect()) {
            connection.setAutoCommit(false);
            try (final Statement statement = connection.createStatement()) {
                statement.execute("SET search_path = " + _schema);
            }
            final JdbcTemplate template = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            template.queryForList("SELECT * FROM data_type_fns_get_entity_permissions(?, ?, ?)", user, entity, project);
            final Long read = template.queryForObject("SELECT seq_tup_read + coalesce(idx_tup_fetch, 0) FROM pg_stat_xact_user_tables WHERE relid = 'xdat_field_mapping'::regclass", Long.class);
            connection.rollback();
            return read == null ? 0 : read;
        }
    }

    private int estimate(final JdbcTemplate template) {
        return template.queryForObject("SELECT prorows::INTEGER FROM pg_proc WHERE oid = 'data_type_fns_get_entity_projects(VARCHAR, VARCHAR)'::regprocedure", Integer.class);
    }

    private Map<String, String> indexes(final JdbcTemplate template) {
        final Map<String, String> indexes = new LinkedHashMap<>();
        template.query("SELECT indexname, indexdef FROM pg_indexes WHERE schemaname = ? AND tablename = 'xdat_field_mapping' ORDER BY indexname",
                       result -> {
                           indexes.put(result.getString(1), result.getString(2));
                       }, _schema);
        return indexes;
    }

    private void runIndexScript() throws SQLException, IOException {
        try (final Connection connection = connect(); final Statement statement = connection.createStatement()) {
            statement.execute("SET search_path = " + _schema);
            statement.execute(inFixture(resource(INDEX_SCRIPT)));
        }
    }

    /** Runs the function on a new connection whose search path is the fixture schema, so no plan is cached from before. */
    private <T> T withTemplate(final Function<JdbcTemplate, T> function) throws SQLException {
        try (final Connection connection = connect()) {
            try (final Statement statement = connection.createStatement()) {
                statement.execute("SET search_path = " + _schema);
            }
            return function.apply(new JdbcTemplate(new SingleConnectionDataSource(connection, true)));
        }
    }

    private Connection connect() throws SQLException {
        return DriverManager.getConnection(_container.getJdbcUrl(), _container.getUsername(), _container.getPassword());
    }

    /** The scripts name the public schema; the fixture lives in its own. */
    private String inFixture(final String sql) {
        return sql.replace("public.", _schema + ".");
    }

    /** One CREATE FUNCTION statement from the access functions script, through the semicolon after its body. */
    private static String functionStatement(final String name) throws IOException {
        final String script = resource(ACCESS_FUNCTIONS);
        final int    start  = script.indexOf("CREATE OR REPLACE FUNCTION public." + name + "(");
        assertThat(start).as("the definition of %s in %s", name, ACCESS_FUNCTIONS).isNotNegative();
        final int bodyStart = script.indexOf("$_$", start);
        final int bodyEnd   = script.indexOf("$_$", bodyStart + 3);
        return script.substring(start, script.indexOf(';', bodyEnd) + 1);
    }

    private static String resource(final String path) throws IOException {
        try (final InputStream input = EntityPermissionsQueryTest.class.getClassLoader().getResourceAsStream(path)) {
            assertThat(input).as(path).isNotNull();
            return IOUtils.toString(input, StandardCharsets.UTF_8);
        }
    }

    private static final List<String> TABLES = Arrays.asList("xdat_meta_element", "xnat_projectdata", "xnat_subjectdata", "xnat_projectparticipant",
                                                             "xnat_experimentdata", "xnat_experimentdata_share", "xdat_user", "xdat_usergroup",
                                                             "xdat_user_groupid", "xdat_element_access", "xdat_field_mapping_set", "xdat_field_mapping");

    /** The columns the functions use, with the primary keys and the indexes XFT gives XNAT's foreign keys and IDs. */
    private static final String FIXTURE_TABLES = """
                                                 CREATE TABLE xdat_meta_element (xdat_meta_element_id INTEGER PRIMARY KEY, element_name VARCHAR(255));
                                                 CREATE TABLE xnat_projectdata (id VARCHAR(255) PRIMARY KEY);
                                                 CREATE TABLE xnat_subjectdata (id VARCHAR(255) PRIMARY KEY, label VARCHAR(255), project VARCHAR(255));
                                                 CREATE TABLE xnat_projectparticipant (xnat_projectparticipant_id SERIAL PRIMARY KEY, subject_id VARCHAR(255), label VARCHAR(255), project VARCHAR(255));
                                                 CREATE TABLE xnat_experimentdata (id VARCHAR(255) PRIMARY KEY, label VARCHAR(255), project VARCHAR(255), extension INTEGER);
                                                 CREATE TABLE xnat_experimentdata_share (xnat_experimentdata_share_id SERIAL PRIMARY KEY, sharing_share_xnat_experimentda_id VARCHAR(255),
                                                                                         label VARCHAR(255), project VARCHAR(255));
                                                 CREATE TABLE xdat_user (xdat_user_id INTEGER PRIMARY KEY, login VARCHAR(255));
                                                 CREATE TABLE xdat_usergroup (xdat_usergroup_id SERIAL PRIMARY KEY, id VARCHAR(255));
                                                 CREATE TABLE xdat_user_groupid (xdat_user_groupid_id SERIAL PRIMARY KEY, groupid VARCHAR(255), groups_groupid_xdat_user_xdat_user_id INTEGER);
                                                 CREATE TABLE xdat_element_access (xdat_element_access_id SERIAL PRIMARY KEY, element_name VARCHAR(255),
                                                                                   xdat_usergroup_xdat_usergroup_id INTEGER, xdat_user_xdat_user_id INTEGER);
                                                 CREATE TABLE xdat_field_mapping_set (xdat_field_mapping_set_id SERIAL PRIMARY KEY, permissions_allow_set_xdat_elem_xdat_element_access_id INTEGER);
                                                 CREATE TABLE xdat_field_mapping (xdat_field_mapping_id SERIAL PRIMARY KEY, xdat_field_mapping_set_xdat_field_mapping_set_id INTEGER,
                                                                                  field VARCHAR(255), field_value VARCHAR(255), read_element INTEGER, edit_element INTEGER,
                                                                                  create_element INTEGER, delete_element INTEGER, active_element INTEGER);
                                                 CREATE INDEX ON xnat_subjectdata (label);
                                                 CREATE INDEX ON xnat_subjectdata (project);
                                                 CREATE INDEX ON xnat_projectparticipant (subject_id);
                                                 CREATE INDEX ON xnat_experimentdata (label);
                                                 CREATE INDEX ON xnat_experimentdata (project);
                                                 CREATE INDEX ON xnat_experimentdata_share (sharing_share_xnat_experimentda_id);
                                                 CREATE INDEX ON xdat_user (login);
                                                 CREATE INDEX ON xdat_usergroup (id);
                                                 CREATE INDEX ON xdat_user_groupid (groupid);
                                                 CREATE INDEX ON xdat_user_groupid (groups_groupid_xdat_user_xdat_user_id);
                                                 CREATE INDEX ON xdat_element_access (xdat_usergroup_xdat_usergroup_id);
                                                 CREATE INDEX ON xdat_element_access (xdat_user_xdat_user_id);
                                                 CREATE INDEX ON xdat_field_mapping_set (permissions_allow_set_xdat_elem_xdat_element_access_id);
                                                 CREATE INDEX ON xdat_field_mapping (xdat_field_mapping_set_xdat_field_mapping_set_id);
                                                 """;

    /**
     * Projects P1 to P300, each with owner, member and collaborator groups as XNAT creates them: an element access per
     * data type, with a mapping for the type's project field and one for its share field (the project data type has
     * only its ID field). The ALL_DATA_ACCESS group reads everything through '*' mappings. Guest reads the public
     * project P3 through its own element accesses. "manygroups" is a collaborator on P1 and a member of 200 other
     * projects.
     */
    private static String fixtureData() {
        final List<String> types = new ArrayList<>(EXPERIMENT_TYPES);
        types.add("xnat:subjectData");
        final StringBuilder elements = new StringBuilder();
        for (int index = 0; index < types.size(); index++) {
            elements.append(index == 0 ? "" : ", ").append("(").append(index + 1).append(", '").append(types.get(index)).append("')");
        }
        final String fields = "SELECT t.element_name || f.suffix AS field FROM xdat_meta_element t CROSS JOIN (VALUES ('/project'), ('/sharing/share/project')) f(suffix) " +
                              "UNION ALL SELECT 'xnat:projectData/ID'";
        return "INSERT INTO xdat_meta_element VALUES " + elements + ";\n" +
               "INSERT INTO xnat_projectdata SELECT 'P' || p FROM generate_series(1, " + PROJECTS + ") p;\n" +
               "INSERT INTO xdat_user VALUES (1, 'guest'), (2, 'member'), (3, 'owner'), (4, 'collaborator'), (5, 'manygroups'), (6, 'alldata'), (7, 'stranger');\n" +
               // Groups and their mappings.
               "INSERT INTO xdat_usergroup (id) SELECT 'P' || p || '_' || r FROM generate_series(1, " + PROJECTS + ") p CROSS JOIN (VALUES ('owner'), ('member'), ('collaborator')) roles(r);\n" +
               "INSERT INTO xdat_usergroup (id) VALUES ('ALL_DATA_ACCESS');\n" +
               "CREATE TEMPORARY TABLE fixture_fields AS " + fields + ";\n" +
               "INSERT INTO xdat_element_access (element_name, xdat_usergroup_xdat_usergroup_id) SELECT f.field, g.xdat_usergroup_id FROM xdat_usergroup g CROSS JOIN fixture_fields f;\n" +
               "INSERT INTO xdat_element_access (element_name, xdat_user_xdat_user_id) SELECT f.field, 1 FROM fixture_fields f WHERE f.field LIKE '%/project' OR f.field LIKE '%/ID';\n" +
               "INSERT INTO xdat_field_mapping_set (permissions_allow_set_xdat_elem_xdat_element_access_id) SELECT xdat_element_access_id FROM xdat_element_access;\n" +
               "INSERT INTO xdat_field_mapping (xdat_field_mapping_set_xdat_field_mapping_set_id, field, field_value, read_element, edit_element, create_element, delete_element, active_element) " +
               "SELECT s.xdat_field_mapping_set_id, a.element_name, " +
               "       CASE WHEN g.id = 'ALL_DATA_ACCESS' THEN '*' WHEN g.id IS NULL THEN 'P3' ELSE split_part(g.id, '_', 1) END, " +
               "       1, " +
               "       CASE WHEN g.id LIKE '%_owner' OR g.id LIKE '%_member' THEN 1 ELSE 0 END, " +
               "       CASE WHEN g.id LIKE '%_owner' OR g.id LIKE '%_member' THEN 1 ELSE 0 END, " +
               "       CASE WHEN g.id LIKE '%_owner' THEN 1 ELSE 0 END, " +
               "       1 " +
               "FROM xdat_field_mapping_set s JOIN xdat_element_access a ON a.xdat_element_access_id = s.permissions_allow_set_xdat_elem_xdat_element_access_id " +
               "     LEFT JOIN xdat_usergroup g ON g.xdat_usergroup_id = a.xdat_usergroup_xdat_usergroup_id;\n" +
               "DROP TABLE fixture_fields;\n" +
               // Memberships.
               "INSERT INTO xdat_user_groupid (groupid, groups_groupid_xdat_user_xdat_user_id) VALUES ('P1_member', 2), ('P1_owner', 3), ('P1_collaborator', 4), ('P1_collaborator', 5), ('ALL_DATA_ACCESS', 6);\n" +
               "INSERT INTO xdat_user_groupid (groupid, groups_groupid_xdat_user_xdat_user_id) SELECT 'P' || p || '_member', 5 FROM generate_series(10, 209) p;\n" +
               // Data: the entities the calls name, and other experiments and subjects across the projects.
               "INSERT INTO xnat_subjectdata VALUES ('S1', 'S1_label', 'P1'), ('S2', 'S2_label', 'P2');\n" +
               "INSERT INTO xnat_subjectdata SELECT 'SF' || i, 'SF' || i, 'P' || (i % " + PROJECTS + " + 1) FROM generate_series(1, 3000) i;\n" +
               "INSERT INTO xnat_projectparticipant (subject_id, label, project) VALUES ('S2', 'S2_in_P1', 'P1');\n" +
               "INSERT INTO xnat_experimentdata VALUES ('E1', 'E1_label', 'P1', 1), ('E2', 'E2_label', 'P2', 2), ('E3', 'E3_label', 'P3', 1), ('A1', 'A1_label', 'P1', 5);\n" +
               "INSERT INTO xnat_experimentdata SELECT 'EF' || i, 'EF' || i, 'P' || (i % " + PROJECTS + " + 1), i % 8 + 1 FROM generate_series(1, 6000) i;\n" +
               "INSERT INTO xnat_experimentdata_share (sharing_share_xnat_experimentda_id, label, project) VALUES ('E2', 'E2_in_P1', 'P1');\n";
    }

    private PostgreSQLContainer<?> _container;
    private String                 _schema;
    private boolean                _created;
}
