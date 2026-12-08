/*
 * web: org.nrg.xdat.om.base.ProjectGroupScopeTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.om.base;

import org.junit.Test;
import org.nrg.xdat.security.UserGroupI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Tests the rule that decides which groups a project's member list can change. A group belongs to a project only when
 * it is tagged with the project's ID, so site-wide groups and other projects' groups are left out.
 */
public class ProjectGroupScopeTest {
    @Test
    public void aProjectsOwnGroupsBelongToIt() {
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("Study_owner", "Study"), "Study")).isTrue();
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("Study_member", "Study"), "Study")).isTrue();
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("Study_custom_readers", "Study"), "Study")).isTrue();
    }

    @Test
    public void aSiteWideGroupBelongsToNoProject() {
        // Site-wide groups have no tag.
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("SITE_READERS", null), "Study")).isFalse();
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("SITE_EDITORS", null), "Study")).isFalse();
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("SITE_READERS", ""), "Study")).isFalse();
    }

    @Test
    public void aSiteWideGroupDoesNotBelongToAProjectNamedLikeIt() {
        // A group whose ID starts with the project's ID is not the project's unless it is tagged with it.
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("SITE_READERS", null), "SITE")).isFalse();
    }

    @Test
    public void anotherProjectsGroupDoesNotBelong() {
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("Other_owner", "Other"), "Study")).isFalse();
        // A project ID that is a prefix of another's must not match it.
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("Study2_owner", "Study2"), "Study")).isFalse();
    }

    @Test
    public void aMissingGroupOrProjectNeverMatches() {
        assertThat(BaseXnatProjectdata.isGroupOfProject(null, "Study")).isFalse();
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("Study_owner", "Study"), null)).isFalse();
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("orphan", null), null)).isFalse();
        assertThat(BaseXnatProjectdata.isGroupOfProject(group("orphan", ""), "")).isFalse();
    }

    private static UserGroupI group(final String id, final String tag) {
        final UserGroupI group = mock(UserGroupI.class);
        when(group.getId()).thenReturn(id);
        when(group.getTag()).thenReturn(tag);
        return group;
    }
}
