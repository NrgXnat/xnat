/*
 * web: org.nrg.xnat.turbine.BreadcrumbTemplateEscapingTest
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
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Renders the lines of the breadcrumb template that write an id, a type or a label into script. A project's display
 * name and the label a subject or experiment has in a project are not held to the rule for an ID, so each value is
 * escaped for the string it is written into.
 */
public class BreadcrumbTemplateEscapingTest {
    private static final String TEMPLATE = "src/main/webapp/xnat-templates/navigations/Breadcrumb.vm";
    private static final String HOSTILE  = "Study';x();//\\</script><tag>x</tag>";

    private VelocityEngine  _engine;
    private VelocityContext _context;

    @Before
    public void setUp() throws Exception {
        _engine = new VelocityEngine();
        _engine.setProperty("runtime.log.logsystem.class", "org.apache.velocity.runtime.log.NullLogChute");
        _engine.init();
        _context = new VelocityContext();
        _context.put("turbineUtils", TurbineUtils.GetInstance());
        final Item item = new Item();
        for (final String name : new String[]{"om", "mr", "pet", "imageSession", "subject"}) {
            _context.put(name, item);
        }
        _context.put("displayManager", item);
        _context.put("displayId", HOSTILE);
        _context.put("subjectId", HOSTILE);
        _context.put("projectId", HOSTILE);
    }

    @Test
    public void noStoredValueCanEndItsString() throws Exception {
        final List<String> lines = new ArrayList<>();
        for (final String line : Files.readAllLines(new File(TEMPLATE).toPath(), StandardCharsets.UTF_8)) {
            final String trimmed = line.trim();
            if ((trimmed.startsWith("id:") || trimmed.startsWith("label:") || trimmed.startsWith("type:")) && trimmed.contains("$") && !trimmed.contains("$pageName")) {
                lines.add(trimmed);
            }
        }
        assertThat(lines.size()).isGreaterThanOrEqualTo(70);

        for (final String line : lines) {
            assertThat(line).as("not escaped").contains("escapeJsString");
            final StringWriter writer = new StringWriter();
            assertThat(_engine.evaluate(_context, writer, "BreadcrumbTemplateEscapingTest", line)).as(line).isTrue();
            final String rendered = writer.toString();
            // The two quotes around the string are the only ones, and nothing of the value is left as itself.
            assertThat(rendered.chars().filter(character -> character == '\'').count()).as(line + " -> " + rendered).isEqualTo(2);
            // The type lines write their value in upper case, so the comparison ignores case.
            assertThat(rendered.toLowerCase()).as(line).contains("study\\u0027;x();").doesNotContain("</script>").doesNotContain("<tag>").doesNotContain("$");
            assertThat(rendered.replaceAll("\\\\u[0-9a-f]{4}", "")).as(line).doesNotContain("\\");
        }
    }

    /** Stands in for the items and the display manager of the template. Every text it returns is hostile. */
    public static class Item {
        public String getId() {
            return HOSTILE;
        }

        public String getLabel() {
            return HOSTILE;
        }

        public String getIdentifier(final String project, final boolean returnNull) {
            return HOSTILE;
        }

        public String getSingularDisplayNameForProject() {
            return HOSTILE;
        }

        public String getSingularDisplayNameForSubject() {
            return HOSTILE;
        }

        public String getSingularDisplayNameForImageSession() {
            return HOSTILE;
        }
    }
}
