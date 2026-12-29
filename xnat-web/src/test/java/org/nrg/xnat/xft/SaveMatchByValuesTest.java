/*
 * web: org.nrg.xnat.xft.SaveMatchByValuesTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.xft;

import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.nrg.framework.services.ContextService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.security.UserGroupServiceI;
import org.nrg.xdat.security.helpers.Groups;
import org.nrg.xft.XFT;
import org.nrg.xft.XFTItem;
import org.nrg.xft.cache.CacheManager;
import org.nrg.xft.db.DBAction;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.generators.SQLCreateGenerator;
import org.nrg.xft.meta.XFTMetaManager;
import org.nrg.xft.references.XFTPseudonymManager;
import org.nrg.xft.references.XFTReferenceManager;
import org.nrg.xft.schema.XFTManager;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.io.File;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A project's pipelines have no identifier, so a save finds a stored one by its values. Earlier versions couldn't match
 * a pipeline with an empty or a boolean field and added another row with each save. Saving again must not add rows, whether or not
 * there are duplicates from before. Needs Docker; skipped without it.
 */
public class SaveMatchByValuesTest {
    private static final String PROJECT  = "arc:project";
    private static final String PIPELINE = PROJECT + "/pipelines/pipeline";
    /** The search's value check refuses this, because it could be SQL. */
    private static final String REFUSED  = "SELECT the scan, then convert it";

    private static PostgreSQLContainer<?> postgres;
    private static JdbcTemplate           jdbc;

    @BeforeClass
    public static void createDatabase() throws Exception {
        Assume.assumeTrue("Docker is needed for the PostgreSQL container", DockerClientFactory.instance().isDockerAvailable());
        postgres = new PostgreSQLContainer<>("postgres:12");
        postgres.start();

        // The schemas are read before there is a context, which would have to provide more services.
        ContextService.getInstance().setApplicationContext(null);
        final File schema = new File(SaveMatchByValuesTest.class.getClassLoader().getResource("schemas/xnat/xnat.xsd").toURI());
        XFT.init(schema.getParentFile().getParentFile().getParent());

        final PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(postgres.getJdbcUrl());
        dataSource.setUser(postgres.getUsername());
        dataSource.setPassword(postgres.getPassword());
        jdbc = new JdbcTemplate(dataSource);

        final UserGroupServiceI groups = mock(UserGroupServiceI.class);
        when(groups.getGroupDatatype()).thenReturn("xdat:userGroup");
        final GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean(DataSource.class, () -> dataSource);
        context.registerBean(ContextService.class);
        context.registerBean(UserGroupServiceI.class, () -> groups);
        context.registerBean(CacheManager.class, () -> mock(CacheManager.class));
        context.refresh();
        clearXdat();

        jdbc.execute(String.join("\n", SQLCreateGenerator.GetSQLCreate(true)));
    }

    @AfterClass
    public static void removeDatabase() throws Exception {
        if (postgres != null) {
            XFTManager.clean();
            XFTMetaManager.clean();
            XFTReferenceManager.clean();
            XFTPseudonymManager.clean();
            ContextService.getInstance().setApplicationContext(null);
            clearXdat();
            postgres.stop();
        }
    }

    @Before
    public void clearProjects() {
        jdbc.execute("TRUNCATE arc_project, arc_project_pipeline, arc_pipelinedata CASCADE");
    }

    @Test
    public void savingAgainKeepsTheSameRow() throws Exception {
        save("A");
        final List<Map<String, Object>> stored = pipelines();
        assertThat(stored).hasSize(1);
        assertThat(stored.getFirst()).containsEntry("project", "A").containsEntry("location", null);

        save("A");
        save("A");

        assertThat(pipelines()).isEqualTo(stored);
    }

    @Test
    public void aFieldLeftOutMatchesTheDefaultItWasStoredWith() throws Exception {
        save("A", null);
        final List<Map<String, Object>> stored = pipelines();
        assertThat(stored).hasSize(1);
        assertThat(stored.getFirst()).containsEntry("dependent", 1);

        save("A", null);
        save("A", "true");
        assertThat(pipelines()).isEqualTo(stored);

        save("A", "false");
        assertThat(pipelines()).as("another value is another pipeline").hasSize(2);
        save("A", "false");
        assertThat(pipelines()).hasSize(2);
    }

    @Test
    public void duplicatesFromBeforeDoNotMultiply() throws Exception {
        save("A");
        jdbc.execute("INSERT INTO arc_pipelinedata (displaytext, name, location, description, customwebpage, extension, pipelinedata_info) " +
                     "SELECT displaytext, name, location, description, customwebpage, extension, pipelinedata_info FROM arc_pipelinedata");
        jdbc.execute("INSERT INTO arc_project_pipeline (arc_pipelinedata_id, stepid, dependent, project_pipeline_info, pipelines_pipeline_arc_project_arc_project_id) " +
                     "SELECT (SELECT max(arc_pipelinedata_id) FROM arc_pipelinedata), stepid, dependent, project_pipeline_info, pipelines_pipeline_arc_project_arc_project_id FROM arc_project_pipeline");
        final List<Map<String, Object>> stored = pipelines();
        assertThat(stored).hasSize(2);

        save("A");
        save("A");

        assertThat(pipelines()).isEqualTo(stored);
    }

    @Test
    public void theSamePipelineOfAnotherProjectIsNotTaken() throws Exception {
        save("A");
        save("B");
        final List<Map<String, Object>> stored = pipelines();
        assertThat(stored).extracting(row -> row.get("project")).containsExactly("A", "B");

        save("B");
        save("A");

        assertThat(pipelines()).isEqualTo(stored);
    }

    @Test
    public void quotesAndBackslashesMatch() throws Exception {
        for (final String description : new String[]{"Converts the subject's scan", "Reads C:\\data\\new", "The subject's C:\\data", "Says ''done''"}) {
            clearProjects();
            save("A", "true", description);
            final List<Map<String, Object>> stored = pipelines();
            assertThat(stored).as(description).hasSize(1);

            save("A", "true", description);
            save("A", "true", description);

            assertThat(pipelines()).as(description).isEqualTo(stored);
        }
    }

    @Test
    public void aValueTheSearchRefusesDoesNotMatchAnotherRow() throws Exception {
        save("A");
        final List<Map<String, Object>> stored = pipelines();

        save("A", "true", REFUSED);

        assertThat(pipelines()).hasSize(2).containsAll(stored);
    }

    /** Every stored pipeline with the project it belongs to. A row that has lost its project is listed too. */
    private static List<Map<String, Object>> pipelines() {
        return jdbc.queryForList("SELECT p.id AS project, pp.dependent, d.* FROM arc_pipelinedata d LEFT JOIN arc_project_pipeline pp ON pp.arc_pipelinedata_id = d.arc_pipelinedata_id " +
                                 "LEFT JOIN arc_project p ON p.arc_project_id = pp.pipelines_pipeline_arc_project_arc_project_id ORDER BY d.arc_pipelinedata_id");
    }

    /** Saves a project with one pipeline that has no location and no custom web page. */
    private static void save(final String project) throws Exception {
        save(project, "true");
    }

    private static void save(final String project, final String dependent) throws Exception {
        save(project, dependent, "Converts a scan");
    }

    private static void save(final String project, final String dependent, final String description) throws Exception {
        final XFTItem item = XFTItem.NewItem(PROJECT, null);
        item.setProperty(PROJECT + "/id", project);
        item.setProperty(PIPELINE + "[0]/name", "convert");
        item.setProperty(PIPELINE + "[0]/displayText", "Convert");
        item.setProperty(PIPELINE + "[0]/description", description);
        item.setProperty(PIPELINE + "[0]/stepId", "1");
        if (dependent != null) {
            item.setProperty(PIPELINE + "[0]/dependent", dependent);
        }
        DBAction.StoreItem(item, null, false, false, false, false, null, (EventMetaI) null);
    }

    /** Clears what XDAT keeps from this test's context, so that it doesn't reach other tests. */
    private static void clearXdat() throws ReflectiveOperationException {
        clear(XDAT.class, "_dataSource");
        clear(Groups.class, "_singleton");
    }

    private static void clear(final Class<?> type, final String name) throws ReflectiveOperationException {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, null);
    }
}
