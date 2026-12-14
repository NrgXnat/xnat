/*
 * web: org.nrg.xnat.turbine.SessionEditTemplateEscapingTest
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
import org.nrg.xdat.om.base.BaseXnatImagescandata;
import org.nrg.xdat.turbine.utils.TurbineUtils;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Renders the lines of the session edit pages that write a scan's contrast agent and its file counts into script.
 * The agent is escaped for the string it is written into. The file counts are markup that names each resource by its
 * label, which is whatever its creator typed, and the label is written into that markup as text.
 */
public class SessionEditTemplateEscapingTest {
    private static final String SCREENS       = "src/main/webapp/xnat-templates/screens";
    private static final String HOSTILE_AGENT = "Gadovist\";x();//</script><tag>x</tag>";
    private static final String HOSTILE_LABEL = "NIFTI<tag>x</tag>'\"";
    private static final String HOSTILE_ID    = "7\"><tag>x</tag>'";
    private static final String ENCODED_ID    = "7&quot;&gt;&lt;tag&gt;x&lt;/tag&gt;&#39;";

    private VelocityEngine  _engine;
    private VelocityContext _context;

    @Before
    public void setUp() throws Exception {
        _engine = new VelocityEngine();
        _engine.setProperty("runtime.log.logsystem.class", "org.apache.velocity.runtime.log.NullLogChute");
        _engine.init();
        _context = new VelocityContext();
        _context.put("turbineUtils", TurbineUtils.GetInstance());
        _context.put("contrast", new Contrast());
        _context.put("scan", new Scan());
        _context.put("user", "user");
    }

    @Test
    public void theContrastAgentCannotEndItsString() throws Exception {
        final List<String> lines = linesWith("contrast.agent=");
        assertThat(lines.size()).isGreaterThanOrEqualTo(15);
        for (final String line : lines) {
            final String rendered = render(line);
            assertThat(rendered).as(line).startsWith("contrast.agent=\"Gadovist\\u0022;x();").endsWith("\";");
            assertThat(rendered).as(line).doesNotContain("</script>").doesNotContain("<tag>").doesNotContain("$");
        }
    }

    @Test
    public void theFileCountsReachTheScriptAsMarkupWithTheLabelAsText() throws Exception {
        final List<String> lines = linesWith("getFormattedReadableFileStats").stream().filter(line -> line.contains("tempScan.stats")).collect(Collectors.toList());
        assertThat(lines.size()).isGreaterThanOrEqualTo(17);
        for (final String line : lines) {
            final String rendered = render(line);
            // Nothing in the string can end it or the script block.
            final String inside = rendered.substring(rendered.indexOf('\'') + 1, rendered.lastIndexOf('\''));
            assertThat(inside).as(line).doesNotContain("'").doesNotContain("<").doesNotContain(">").doesNotContain("$");
            // What the script gets back is the markup, with the label still encoded as text.
            final String markup = readAsScriptString(inside);
            assertThat(markup).as(line).startsWith("<span class=\"tip_text\">").contains("NIFTI&lt;tag&gt;x&lt;/tag&gt;&#39;&quot;").doesNotContain("<tag>");
        }
    }

    @Test
    public void theScanIdInThePlaceholderMarkupIsText() throws Exception {
        // A scan's ID is written into the placeholder markup as text.
        _context.put("scanId", HOSTILE_ID);
        _context.put("scanIdTrim", HOSTILE_ID);
        final List<String> lines = linesWith("scanActions").stream().filter(line -> line.contains("tempScan.stats")).collect(Collectors.toList());
        assertThat(lines.size()).isGreaterThanOrEqualTo(17);
        for (final String line : lines) {
            final String rendered = render(line);
            // The two quotes around the string are the only ones, and no markup of the ID's own is there.
            assertThat(rendered.chars().filter(character -> character == '\'').count()).as(line).isEqualTo(2);
            assertThat(rendered).as(line).doesNotContain("<tag>").doesNotContain("$");
            final String markup = readAsScriptString(rendered.substring(rendered.indexOf('\'') + 1, rendered.lastIndexOf('\'')));
            assertThat(markup).as(line).isEqualTo("<div id=\"scan" + ENCODED_ID + "Actions\" data-scan-id=\"" + ENCODED_ID + "\" class=\"scanActions\"></div>");
        }
    }

    @Test
    public void theMarkupBuilderEscapesEveryLine() {
        final String markup = BaseXnatImagescandata.getListAsTipText(Arrays.asList("TOTAL: 12 MB in 5 files", HOSTILE_LABEL + ": 12 MB in 5 files", "<tag>x</tag>: 1 B in 1 files"));

        assertThat(markup).doesNotContain("<tag>").doesNotContain("<script>").contains("TOTAL: 12 MB in 5 files").contains("&lt;tag&gt;x&lt;/tag&gt;: 1 B in 1 files");
        // The markup the builder writes itself is still there.
        assertThat(markup).startsWith("<span class=\"tip_text\">").endsWith("</span></span>").contains("<br/>");
    }

    private String render(final String line) throws Exception {
        final StringWriter writer = new StringWriter();
        assertThat(_engine.evaluate(_context, writer, "SessionEditTemplateEscapingTest", line)).as(line).isTrue();
        return writer.toString().trim();
    }

    private static List<String> linesWith(final String marker) throws IOException {
        final List<String> lines = new ArrayList<>();
        try (final Stream<Path> files = Files.walk(new File(SCREENS).toPath())) {
            for (final Path file : files.filter(path -> path.toString().endsWith(".vm")).sorted().collect(Collectors.toList())) {
                for (final String line : Files.readAllLines(file, StandardCharsets.ISO_8859_1)) {
                    if (line.contains(marker) && line.contains("$")) {
                        lines.add(line.trim());
                    }
                }
            }
        }
        return lines;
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

    public static class Contrast {
        public String getAgent() {
            return HOSTILE_AGENT;
        }
    }

    public static class Scan {
        public String getId() {
            return HOSTILE_ID;
        }

        public String getFormattedReadableFileStats(final Object user) {
            return BaseXnatImagescandata.getListAsTipText(Arrays.asList("TOTAL: 12 MB in 5 files", HOSTILE_LABEL + ": 12 MB in 5 files"));
        }
    }
}
