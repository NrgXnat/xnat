/*
 * web: org.nrg.xnat.turbine.FormMacroEscapingTest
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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Renders the shared form macros, and the script values of the project download page, with a stored value that tries
 * to leave the place it is written to. A stored value need not have come through a form, so the macros escape it for
 * the attribute it is written into. The macro library is loaded from its file. The text areas that edit forms write
 * themselves are rendered from their templates' lines.
 */
public class FormMacroEscapingTest {
    private static final String WEBAPP           = "src/main/webapp/";
    private static final String HOSTILE          = "Smith\" title=\"x\"><tag>x</tag>";
    private static final String HOSTILE_AS_TEXT  = "Smith&quot; title=&quot;x&quot;&gt;&lt;tag&gt;x&lt;/tag&gt;";

    private VelocityEngine  _engine;
    private VelocityContext _context;
    private Item            _item;

    @Before
    public void setUp() throws Exception {
        _engine = new VelocityEngine();
        _engine.setProperty("runtime.log.logsystem.class", "org.apache.velocity.runtime.log.NullLogChute");
        _engine.init();

        _item = new Item(HOSTILE);
        _context = new VelocityContext();
        _context.put("turbineUtils", TurbineUtils.GetInstance());
        _context.put("escUtils", new StringEscapeUtils());
        _context.put("item", _item);
        _context.put("datatype", "xnat:mrSessionData");

        // Defines every macro of the library for the lines rendered below.
        render(new String(Files.readAllBytes(new File(WEBAPP + "xdat-templates/macros/TurbineMacros.vm").toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void theFieldMacrosWriteAStoredValueAsTheValueAndNothingMore() throws Exception {
        for (final String call : new String[]{
                "#xdatTextBox(\"xnat:mrSessionData/operator\" $item \"\" $vr)",
                "#xdatTextBoxWID(\"xnat:mrSessionData/operator\" $item \"\" $vr \"operator\")",
                "#xdatStringBox(\"xnat:mrSessionData/operator\" $item \"\" $vr)",
                "#xdatStringBoxWSize(\"xnat:mrSessionData/operator\" $item \"\" $vr 30)",
                "#xdatStringBoxWSizeClass(\"xnat:mrSessionData/operator\" $item \"\" $vr 30 \"wide\")",
                "#xdatTextArea(\"xnat:mrSessionData/note\" $item \"\" $vr 4 40)",
                "#xdatHiddenBox(\"xnat:mrSessionData/operator\" $item \"\")"}) {
            final String rendered = render(call);
            assertThat(rendered).as(call).contains(HOSTILE_AS_TEXT);
            assertThat(rendered).as(call).doesNotContain("<tag>").doesNotContain("title=\"x\"").doesNotContain("#escapeCleanHTML");
        }
    }

    @Test
    public void aValueSavedFromAFormStillShowsAsItWasTyped() throws Exception {
        // A form save stores  Smith & Jones  with the ampersand as an entity. The field has to hand the browser one
        // entity, not an entity of an entity, or each save would add another layer.
        _item.value = "Smith &amp; Jones";

        assertThat(render("#xdatTextBox(\"xnat:mrSessionData/operator\" $item \"\" $vr)")).contains("value=\"Smith &amp; Jones\"");

        _item.value = "Smith & Jones";

        assertThat(render("#xdatTextBox(\"xnat:mrSessionData/operator\" $item \"\" $vr)")).contains("value=\"Smith &amp; Jones\"");
    }

    @Test
    public void theFieldTemplatesWriteAPropertyAsTheValueAndNothingMore() throws Exception {
        final List<String> lines = new ArrayList<>();
        for (final String name : new String[]{"xnat_imageSessionData", "xnat_mrSessionData", "xnat_ctSessionData", "xnat_petSessionData", "xnat_petmrSessionData"}) {
            for (final String line : Files.readAllLines(new File(WEBAPP + "xnat-templates/screens/" + name + "/upload/" + name + "_fields.vm").toPath(), StandardCharsets.UTF_8)) {
                if (line.contains("value=\"") && line.contains("$item.getProperty(")) {
                    lines.add(line.trim());
                }
            }
        }
        assertThat(lines.size()).isGreaterThanOrEqualTo(5);
        for (final String line : lines) {
            assertThat(render(line)).as(line).isEqualTo("value=\"" + HOSTILE_AS_TEXT + "\"");
        }
    }

    @Test
    public void theTextAreasOfTheEditFormsWriteAStoredValueAsText() throws Exception {
        // Each of these forms writes a stored note or description between the tags of a text area itself.
        final List<String> lines = new ArrayList<>();
        for (final String template : new String[]{
                "xnat-templates/screens/xnat_imageSessionData/edit/edit.vm",
                "xnat-templates/screens/xnat_subjectAssessorData/edit.vm",
                "xnat-templates/screens/xnat_projectData/edit/details.vm",
                "xnat-templates/screens/XDATScreen_validate.vm",
                "xnat-templates/screens/XDATScreen_edit_xnat_a_scidResearchData.vm",
                "xnat-templates/screens/XDATScreen_edit_xnat_a_sideEffectsPittsburghData.vm",
                "xnat-templates/screens/XDATScreen_edit_xnat_a_updrs3Data.vm",
                "xnat-templates/screens/XDATScreen_edit_xnat_a_ybocsData.vm",
                "xnat-templates/screens/XDATScreen_edit_xnat_a_ygtssData.vm",
                "xdat-templates/screens/XDATScreen_edit_xdat_newsEntry.vm",
                "xdat-templates/screens/XDATScreen_edit_xdat_stored_search.vm"}) {
            for (final String line : Files.readAllLines(new File(WEBAPP + template).toPath(), StandardCharsets.UTF_8)) {
                if (line.contains("<textarea")) {
                    lines.add(line.trim());
                }
            }
        }
        assertThat(lines).hasSize(11);

        // The text area shows the value as text, so nothing in it is read as markup or ends the text area.
        _item.value = "a'b \"c\" <b>x</b> & d";
        _context.put("notes", _item.value);
        for (final String line : lines) {
            assertThat(textAreaContents(render(line))).as(line).isEqualTo("a&apos;b &quot;c&quot; &lt;b&gt;x&lt;/b&gt; &amp; d");
        }

        // A form save stores the value with its entities, and the text area hands the browser one entity, not an
        // entity of an entity, so the value doesn't change each time the form is saved.
        _item.value = "Smith &amp; Jones";
        _context.put("notes", _item.value);
        for (final String line : lines) {
            assertThat(textAreaContents(render(line))).as(line).isEqualTo("Smith &amp; Jones");
        }
    }

    @Test
    public void theGroupEditPageWritesTheDisplayNameAsText() throws Exception {
        // A group's display name can't change once the group exists, so its edit page shows the name as text, beside a
        // hidden field that carries it.
        final List<String> lines = new ArrayList<>();
        for (final String line : Files.readAllLines(new File(WEBAPP + "xdat-templates/screens/XDATScreen_edit_xdat_userGroup.vm").toPath(), StandardCharsets.UTF_8)) {
            if (line.contains("type=\"hidden\" name=\"xdat:userGroup/displayName\"")) {
                lines.add(line.trim());
            }
        }
        assertThat(lines).hasSize(1);

        _item.value = "a'b <b>x</b>";
        assertThat(render(lines.get(0))).isEqualTo("a&apos;b &lt;b&gt;x&lt;/b&gt; <input id=\"xdat:userGroup/displayName\" type=\"hidden\" name=\"xdat:userGroup/displayName\" value=\"a&apos;b &lt;b&gt;x&lt;/b&gt;\"/>");
    }

    @Test
    public void theGroupEditPageWritesEachUsedNameAsAScriptString() throws Exception {
        // Nothing in core sets $usedNames, but a screen that does gets each name written into a script string, so a
        // quote, a backslash or markup in a name stays part of the string.
        final StringBuilder loop = new StringBuilder();
        boolean inLoop = false;
        for (final String line : Files.readAllLines(new File(WEBAPP + "xdat-templates/screens/XDATScreen_edit_xdat_userGroup.vm").toPath(), StandardCharsets.UTF_8)) {
            if (line.contains("#foreach($name in $usedNames)")) {
                inLoop = true;
            }
            if (inLoop) {
                loop.append(line.trim()).append('\n');
                if (line.trim().equals("#end")) {
                    break;
                }
            }
        }
        assertThat(loop.toString()).contains("XNAT.app.usedNames.push(");

        final String name = "a\"b <b>x</b> c\\d";
        _context.put("usedNames", Collections.singletonList(name));
        final String rendered = render(loop.toString());
        assertThat(rendered).contains("XNAT.app.usedNames.push(\"" + TurbineUtils.escapeJsString(name) + "\");");
        assertThat(rendered).doesNotContain(name);
    }

    @Test
    public void theDownloadPageValuesCannotEndTheirScriptStrings() throws Exception {
        final String hostile = "T1\\';x();//</script><tag>x</tag>";
        _context.put("sessionRow", Arrays.asList("XNAT_E00001", "MR_01", hostile, "Subject_01", "PROJECT"));
        _context.put("scan", Arrays.asList(hostile, "3", hostile));
        _context.put("format", Arrays.asList(hostile));
        _context.put("resource", Arrays.asList(hostile));
        final List<String> sets = new ArrayList<>();
        for (final String line : Files.readAllLines(new File(WEBAPP + "xnat-templates/screens/XDATScreen_download_sessions.vm").toPath(), StandardCharsets.UTF_8)) {
            if (line.contains("#set($_") && line.contains("escapeHTML")) {
                sets.add(line.trim());
            }
        }
        assertThat(sets).hasSize(14);
        for (final String set : sets) {
            assertThat(set).as("not escaped for the script string").contains("escapeMarkupForJsString");
            final String variable = set.substring(set.indexOf("$_"), set.indexOf(" ="));
            final String rendered = render(set + "'" + variable + "'");
            // The only quotes are the two around the string, and no backslash is left except in an escape.
            assertThat(rendered.chars().filter(character -> character == '\'').count()).as(set).isEqualTo(2);
            assertThat(rendered.replaceAll("\\\\u[0-9a-f]{4}", "")).as(set).doesNotContain("\\").doesNotContain("<").doesNotContain("$");
        }
    }

    private String render(final String text) throws Exception {
        final StringWriter writer = new StringWriter();
        assertThat(_engine.evaluate(_context, writer, "FormMacroEscapingTest", text)).as(text).isTrue();
        return writer.toString().trim();
    }

    private static String textAreaContents(final String rendered) {
        final int start = rendered.indexOf('>', rendered.indexOf("<textarea")) + 1;
        return rendered.substring(start, rendered.indexOf("</textarea>", start));
    }

    /** Stands in for the item of an edit page. Every property holds the same value. */
    public static class Item {
        String value;

        Item(final String value) {
            this.value = value;
        }

        public Object getProperty(final String name) {
            return value;
        }

        public String getStringProperty(final String name) {
            return value;
        }

        public boolean isPKField(final String name) {
            return false;
        }
    }
}
