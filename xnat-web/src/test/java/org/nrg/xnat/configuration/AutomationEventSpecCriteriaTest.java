/*
 * web: org.nrg.xnat.configuration.AutomationEventSpecCriteriaTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.configuration;

import org.junit.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests that both event criteria are available: the one XNAT runs, which binds the event name, and the one earlier
 * releases published, which a plugin fills in for itself. They are separate beans because a plugin that looks the
 * old one up and fills it in would otherwise send a question mark to the database.
 */
@SuppressWarnings("deprecation")
public class AutomationEventSpecCriteriaTest {
    @Test
    public void theCriterionXnatRunsBindsTheEventName() {
        assertThat(new AutomationConfig().boundEventSpecCriteria()).isEqualTo(" AND event_id LIKE ?");
    }

    @Test
    public void theOlderCriterionStillHasAPlaceForTheNameToBeFilledIn() {
        final String criterion = new AutomationConfig().eventSpecCriteria();

        assertThat(criterion).doesNotContain("?");
        assertThat(String.format(criterion, "Archived")).isEqualTo(" AND event_id LIKE '%Archived%'");
    }
}
