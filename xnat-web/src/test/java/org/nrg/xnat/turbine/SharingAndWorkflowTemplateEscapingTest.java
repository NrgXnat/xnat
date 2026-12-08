/*
 * web: org.nrg.xnat.turbine.SharingAndWorkflowTemplateEscapingTest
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
 * Renders the lines of the sharing tabs and of the workflow lists that write stored values. The sharing tabs write a
 * project's display name and an item's label and group in the shared project into script strings as text encoded as
 * HTML, and a backslash escape typed into one of those values reaches the script as the characters that were typed.
 * The subject sharing tab's label editor gets the label as the text its cell shows. The workflow lists write a
 * workflow's pipeline name and status as text.
 */
public class SharingAndWorkflowTemplateEscapingTest {
    private static final String SCREENS = "src/main/webapp/xnat-templates/screens/";
    private static final String MACROS  = "src/main/webapp/xdat-templates/macros/TurbineMacros.vm";
    // The backslash escapes here are text: six characters each, as somebody would type them into a request.
    private static final String TYPED   = "Study " + "\\" + "u003ctag" + "\\" + "u003e\"<b>";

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
        _context.put("pp", new Stub());
        _context.put("workflow", new Stub());
        for (final String line : Files.readAllLines(new File(MACROS).toPath(), StandardCharsets.UTF_8)) {
            if (line.startsWith("#macro(escapeCleanHTML ")) {
                render(line);
            }
        }
    }

    @Test
    public void aSharingValueReachesTheScriptAsEncodedTextAndStaysThatWay() throws Exception {
        final List<String> lines = new ArrayList<>();
        for (final String name : new String[]{"xnat_subjectAssessorData", "xnat_imageAssessorData", "xnat_abstractProjectAsset", "xnat_subjectData"}) {
            for (final String line : Files.readAllLines(new File(SCREENS + name + "/sharing.vm").toPath(), StandardCharsets.UTF_8)) {
                if (line.contains("escapeMarkupForJsString")) {
                    lines.add(line.trim());
                }
            }
        }
        assertThat(lines).hasSize(16);

        for (final String line : lines) {
            final String rendered = render(line);
            final String inside   = rendered.substring(rendered.indexOf('"') + 1, rendered.lastIndexOf('"'));
            assertThat(inside).as(line).doesNotContain("\"").doesNotContain("<").doesNotContain("$").doesNotContain("#escape");
            // What the script reads back is the value encoded as HTML, with the typed escapes still six characters
            // each. The table shows that as text: no angle bracket is left for it to read as a tag.
            assertThat(readAsScriptString(inside)).as(line).isEqualTo("Study " + "\\" + "u003ctag" + "\\" + "u003e&quot;&lt;b&gt;");
        }
    }

    @Test
    public void theSubjectLabelEditorGetsTheLabelAsTheTextTheCellShows() throws Exception {
        final String template = new String(Files.readAllBytes(new File(SCREENS + "xnat_subjectData/sharing.vm").toPath()), StandardCharsets.UTF_8);

        // A label with an apostrophe reaches the table's record as HTML: the apostrophe is an entity.
        _context.put("pp", new Stub("a'b"));
        final String push = render(template.substring(template.indexOf("label:\"$!turbineUtils"), template.indexOf("group:\"$!turbineUtils")));
        assertThat(readAsScriptString(push.substring(push.indexOf('"') + 1, push.lastIndexOf('"')))).isEqualTo("a&#39;b");

        // The label column writes that HTML into its cell, and nothing else. It holds no markup of its own, so no value
        // is written into an attribute or a handler: the link is built from elements, its handler is a function, and the
        // editor gets the text the cell shows, which is a'b.
        final String formatter = render(template.substring(template.indexOf("{label:\"Label\",key:\"label\""), template.indexOf("{label:\"Group\",key:\"group\"}")));
        assertThat(formatter).doesNotContain("<").doesNotContain("onclick=").doesNotContain("innerHTML+=").doesNotContain("innerHTML +=");
        assertThat(formatter).contains("elCell.innerHTML = oRecord.getData(\"label\");").contains("var label = elCell.textContent;");
        assertThat(formatter).contains("document.createElement(\"a\")").contains("link.onclick = function(){").contains("}, label);");
        assertThat(template).contains("function modifyLabel(row, label){").contains("\"currentLabel\":label,");
    }

    @Test
    public void aWorkflowsNameAndStatusAreWrittenAsText() throws Exception {
        final List<String> lines = new ArrayList<>();
        for (final String name : new String[]{"workflow_summary.vm", "workflow_alert.vm"}) {
            for (final String line : Files.readAllLines(new File(SCREENS + name).toPath(), StandardCharsets.UTF_8)) {
                // Lines that only test or collect a value write nothing.
                final String trimmed = line.trim();
                if ((line.contains("$workflow.getOnlyPipelineName()") || line.contains("$!workflow.getStatus()")) && !trimmed.startsWith("#set") && !trimmed.startsWith("#if")) {
                    lines.add(trimmed);
                }
            }
        }
        assertThat(lines.size()).isGreaterThanOrEqualTo(5);

        for (final String line : lines) {
            assertThat(line).as("not escaped").contains("#escapeCleanHTML(");
            final String rendered = render(line);
            assertThat(rendered).as(line).doesNotContain("<b>&").doesNotContain("\"<b>").contains("&lt;b&gt;").doesNotContain("#escapeCleanHTML");
        }
    }

    private String render(final String text) throws Exception {
        final StringWriter writer = new StringWriter();
        assertThat(_engine.evaluate(_context, writer, "SharingAndWorkflowTemplateEscapingTest", text)).as(text).isTrue();
        return writer.toString().trim();
    }

    private static String readAsScriptString(final String contents) {
        final StringBuilder text = new StringBuilder();
        for (int index = 0; index < contents.length(); index++) {
            final char character = contents.charAt(index);
            if (character != '\\') {
                text.append(character);
                continue;
            }
            assertThat(contents.charAt(index + 1)).isEqualTo('u');
            text.append((char) Integer.parseInt(contents.substring(index + 2, index + 6), 16));
            index += 5;
        }
        return text.toString();
    }

    /** Stands in for a share and for a workflow. Every text it returns is the same typed value. */
    public static class Stub {
        private final String _text;

        Stub() {
            this(TYPED);
        }

        Stub(final String text) {
            _text = text;
        }

        public Object getProperty(final String name) {
            return _text;
        }

        public String getProjectDisplayID() {
            return _text;
        }

        public String getOnlyPipelineName() {
            return _text;
        }

        public String getStatus() {
            return _text;
        }

        public String getPercentagecomplete() {
            return _text;
        }

        public Integer getWrkWorkflowdataId() {
            return 7;
        }
    }
}
