/*
 * web: org.nrg.xnat.turbine.ReportTemplateEscapingTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine;

import org.apache.commons.text.StringEscapeUtils;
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
 * Renders the lines of the report templates that write stored values into script or into an attribute, with a scan
 * whose type is hostile. Each value is escaped for the place it is written into. The lines are read from the template
 * files themselves, so the test fails if one of them loses its escaping or stops being valid Velocity.
 */
public class ReportTemplateEscapingTest {
    private static final String SCREENS = "src/main/webapp/xnat-templates/screens/";
    private static final String MACROS  = "src/main/webapp/xdat-templates/macros/TurbineMacros.vm";
    private static final String HOSTILE = "T1\"});x();//</script><tag>x</tag>'`\\";

    private VelocityEngine  _engine;
    private VelocityContext _context;

    @Before
    public void setUp() throws Exception {
        _engine = new VelocityEngine();
        _engine.setProperty("runtime.log.logsystem.class", "org.apache.velocity.runtime.log.NullLogChute");
        _engine.init();

        _context = new VelocityContext();
        _context.put("turbineUtils", TurbineUtils.GetInstance());
        _context.put("escUtils", new StringEscapeUtils());
        _context.put("scan", new Item("7", HOSTILE));
        _context.put("recon", new Item("recon1", HOSTILE));
        _context.put("assessor", new Item("XNAT_E00002", HOSTILE));
        _context.put("subject", new Item("XNAT_S00001", HOSTILE));
        _context.put("om", new Item("XNAT_E00001", HOSTILE));
        _context.put("scanID", "7");

        // The macro the attribute lines use is defined in the macro library, which is one definition per line.
        for (final String line : Files.readAllLines(new File(MACROS).toPath(), StandardCharsets.UTF_8)) {
            if (line.startsWith("#macro(escapeCleanHTML ")) {
                render(line);
            }
        }
    }

    @Test
    public void theSessionReportEscapesWhatItWritesIntoScript() throws Exception {
        assertScriptLinesAreEscaped("xnat_imageSessionData/xnat_imageSessionData_report.vm", 5);
    }

    @Test
    public void theAssessorReportEscapesWhatItWritesIntoScript() throws Exception {
        assertScriptLinesAreEscaped("xnat_imageAssessorData/report.vm", 5);
    }

    @Test
    public void theContrastSectionEscapesWhatItWritesIntoScript() throws Exception {
        assertScriptLinesAreEscaped("xnat_imageSessionData/report/postScans/Contrasts.vm", 6);
    }

    @Test
    public void theScanTableEscapesWhatItWritesIntoAttributes() throws Exception {
        final List<String> lines = linesWith("xnat_imageSessionData/xnat_imageSessionData_scans.vm", "=\"#escapeCleanHTML(", "quality-#escapeCleanHTML(");
        assertThat(lines).hasSize(3);
        for (final String line : lines) {
            final String rendered = render(line);
            assertThat(rendered).as(line).doesNotContain("#escapeCleanHTML").doesNotContain("<tag>").doesNotContain("</script>");
            // The value is inside a double-quoted attribute, so no quote of its own may be left in it.
            assertThat(rendered).as(line).doesNotContain("T1\"").contains("T1&quot;");
        }
    }

    @Test
    public void anOrdinaryScanTypeIsWrittenAsItIs() throws Exception {
        _context.put("scan", new Item("7", "T1 MPRAGE (sag) 1.0mm"));
        final String line = linesWith("xnat_imageSessionData/xnat_imageSessionData_report.vm", "obj.categories[\"scans\"].push(").get(0);

        assertThat(render(line).trim()).isEqualTo("obj.categories[\"scans\"].push({id:\"7\",label:\"7 T1 MPRAGE (sag) 1.0mm\"});");
    }

    private void assertScriptLinesAreEscaped(final String template, final int expected) throws Exception {
        final List<String> lines = linesWith(template, "turbineUtils.escapeJsString(");
        assertThat(lines).as(template).hasSize(expected);
        for (final String line : lines) {
            final String rendered = render(line);
            // Nothing left unrendered, which is what a mistake in the Velocity syntax looks like.
            assertThat(rendered).as(line).doesNotContain("turbineUtils").doesNotContain("$!");
            // No character of the value that could end the string or the script block is left as itself.
            assertThat(rendered).as(line).doesNotContain("x();//").doesNotContain("</script>").doesNotContain("<tag>").doesNotContain("'").doesNotContain("`");
            // The quote that could end the string is written as an escape, so what follows it stays text.
            if (rendered.contains("T1")) {
                assertThat(rendered).as(line).contains("T1\\u0022});x();\\u002f\\u002f\\u003c\\u002fscript\\u003e").doesNotContain("T1\"");
            }
        }
    }

    private List<String> linesWith(final String template, final String... markers) throws Exception {
        final List<String> found = new ArrayList<>();
        for (final String line : Files.readAllLines(new File(SCREENS + template).toPath(), StandardCharsets.UTF_8)) {
            for (final String marker : markers) {
                if (line.contains(marker)) {
                    found.add(line);
                    break;
                }
            }
        }
        return found;
    }

    private String render(final String line) throws Exception {
        final StringWriter writer = new StringWriter();
        assertThat(_engine.evaluate(_context, writer, "ReportTemplateEscapingTest", line)).isTrue();
        return writer.toString();
    }

    /**
     * Stands in for the scan, reconstruction, assessor, subject and session objects of the templates. Each of its
     * text properties holds the same value.
     */
    public static class Item {
        private final String _id;
        private final String _text;

        Item(final String id, final String text) {
            _id = id;
            _text = text;
        }

        public String getId() {
            return _id;
        }

        public Integer getXnatImagescandataId() {
            return 42;
        }

        public String getType() {
            return _text;
        }

        public String getModality() {
            return _text;
        }

        public String getLabel() {
            return _text;
        }

        public String getXSIType() {
            return _text;
        }

        public String getProperty(final String name) {
            return _text;
        }
    }
}
