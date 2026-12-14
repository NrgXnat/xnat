/*
 * web: org.nrg.xnat.turbine.DumpTableTemplateEscapingTest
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
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Renders the cells of the three header-dump tables. The cells are escaped where the page writes them. The dumps
 * themselves are left as they are, because REST clients read them as JSON, CSV or XML. Some dumps arrive already
 * encoded (the full DICOM dump and the Siemens header values always were), and those must not be encoded twice.
 */
public class DumpTableTemplateEscapingTest {
    private static final String       SCREENS   = "src/main/webapp/xnat-templates/screens/";
    private static final List<String> TEMPLATES = Arrays.asList("DicomScanTable.vm", "DicomFileTable.vm", "EcatScanTable.vm");

    private VelocityEngine  _engine;
    private VelocityContext _context;

    @Before
    public void setUp() throws Exception {
        _engine = new VelocityEngine();
        _engine.setProperty("runtime.log.logsystem.class", "org.apache.velocity.runtime.log.NullLogChute");
        _engine.init();
        _context = new VelocityContext();
        _context.put("turbineUtils", TurbineUtils.GetInstance());
    }

    @Test
    public void aValueFromTheFileIsWrittenAsText() throws Exception {
        _context.put("row", row("<tag>x</tag>"));
        for (final String line : cellLines()) {
            assertThat(render(line)).as(line).doesNotContain("<tag>").contains("&lt;tag&gt;x&lt;/tag&gt;");
        }
    }

    @Test
    public void aValueThatArrivesEncodedIsNotEncodedTwice() throws Exception {
        _context.put("row", row("T1 &amp; T2 &lt;b&gt;"));
        for (final String line : cellLines()) {
            assertThat(render(line)).as(line).contains("T1 &amp; T2 &lt;b&gt;").doesNotContain("&amp;amp;").doesNotContain("&amp;lt;");
        }
    }

    private List<String> cellLines() throws Exception {
        final List<String> lines = TEMPLATES.stream().flatMap(name -> {
            try {
                return Files.readAllLines(new File(SCREENS + name).toPath(), StandardCharsets.ISO_8859_1).stream();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).map(String::trim).filter(line -> line.startsWith("<td") && line.contains("row.get(")).collect(Collectors.toList());
        // Four cells in the scan table, three in the file table, two in the ECAT table.
        assertThat(lines).hasSize(9).allMatch(line -> line.contains("escapeHtmlText"));
        return lines;
    }

    private static List<String> row(final String value) {
        return Arrays.asList(value, value, value, value, value);
    }

    private String render(final String line) throws Exception {
        final StringWriter writer = new StringWriter();
        assertThat(_engine.evaluate(_context, writer, "DumpTableTemplateEscapingTest", line)).isTrue();
        return writer.toString();
    }
}
