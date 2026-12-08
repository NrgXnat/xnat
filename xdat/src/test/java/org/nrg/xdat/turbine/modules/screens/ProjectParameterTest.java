/*
 * core: org.nrg.xdat.turbine.modules.screens.ProjectParameterTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.turbine.modules.screens;

import org.junit.Test;
import org.nrg.xdat.turbine.utils.TurbineUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests which values of the <b>project</b> request parameter a screen hands to its page. Templates write the value
 * into script, so only a value that could be a project ID is kept.
 */
public class ProjectParameterTest {
    @Test
    public void aProjectIdIsKept() {
        for (final String project : new String[]{"PROJECT_1", "my-project", "Proj.2026", "Legacy Project 3"}) {
            assertThat(SecureScreen.isProjectParameter(TurbineUtils.escapeParam(project))).as("project [%s]", project).isTrue();
        }
    }

    @Test
    public void anEmptyParameterReachesThePageEmpty() {
        // A form with no project chosen sends the parameter empty, and its page gets it empty, as it always has.
        assertThat(SecureScreen.projectForPage("")).isEmpty();
        assertThat(SecureScreen.projectForPage("  ")).isEmpty();
        assertThat(SecureScreen.projectForPage("PROJECT_1")).isEqualTo("PROJECT_1");
        // No parameter value at all, or one no project ID could be, gives the page nothing.
        assertThat(SecureScreen.projectForPage(null)).isNull();
        assertThat(SecureScreen.projectForPage(TurbineUtils.escapeParam("<tag>x</tag>"))).isNull();
    }

    @Test
    public void aValueNoProjectIdCouldBeIsDropped() {
        for (final String project : new String[]{
                null,
                "",
                "  ",
                // The parameter helper encodes the angle brackets, and they are refused all the same.
                "<tag>x</tag>",
                "P\" title=\"x",
                "P';x();//",
                // No character here is touched by the encoding, and a script string turns it into markup.
                "\\u003ctag\\u003e",
                "P\\",
                "P\nx()"}) {
            assertThat(SecureScreen.isProjectParameter(project == null ? null : TurbineUtils.escapeParam(project))).as("project [%s]", project).isFalse();
        }
    }
}
