/*
 * core: org.nrg.xft.search.RootQueryPermissionFilterTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.search;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.nrg.xdat.exceptions.InvalidSearchException;
import org.nrg.xdat.security.helpers.Groups;
import org.nrg.xdat.security.helpers.Permissions;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xft.db.ViewManager;
import org.nrg.xft.exception.FieldNotFoundException;
import org.nrg.xft.schema.Wrappers.GenericWrapper.GenericWrapperElement;
import org.nrg.xft.schema.design.SchemaElementI;
import org.nrg.xft.schema.design.SchemaFieldI;
import org.nrg.xft.security.UserI;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * A search's criteria go into its root query, along with the permission filter. If the root query can't be built, the
 * search fails rather than running on the table alone. A criterion the search rules refuse reaches the caller as it is,
 * so the caller can say why; anything else fails the query as a permission failure. When the guest may read none of a
 * secured type, its search matches no rows, whatever criteria it carries. The guest, and callers that keep no root queries, take the legacy root query; a
 * logged-in user's search on subjects, experiments, scans or projects takes the cached one.
 */
public class RootQueryPermissionFilterTest {
    private static final String ELEMENT = "xnat:subjectData";
    private static final String TABLE   = "xnat_subjectData";

    private MockedStatic<GenericWrapperElement> elements;
    private MockedStatic<Permissions>           permissions;
    private MockedStatic<Groups>                groups;
    private MockedStatic<Users>                 users;
    private SchemaElementI                      rootElement;
    private SQLClause                           criterion;
    private CriteriaCollection                  where;

    @Before
    public void setUp() throws Exception {
        final GenericWrapperElement element = mock(GenericWrapperElement.class);
        when(element.getXSIType()).thenReturn(ELEMENT);
        when(element.getFullXMLName()).thenReturn(ELEMENT);
        when(element.getSQLName()).thenReturn(TABLE);
        when(element.instanceOf(anyString())).thenAnswer(invocation -> ELEMENT.equals(invocation.getArgument(0)));

        rootElement = mock(SchemaElementI.class);
        when(rootElement.getGenericXFTElement()).thenReturn(element);
        when(rootElement.getFullXMLName()).thenReturn(ELEMENT);
        when(rootElement.getSQLName()).thenReturn(TABLE);

        elements = mockStatic(GenericWrapperElement.class);
        elements.when(() -> GenericWrapperElement.GetElement(ELEMENT)).thenReturn(element);
        elements.when(() -> GenericWrapperElement.TranslateXMLPathToTables(anyString())).thenReturn(new String[]{ELEMENT, TABLE});

        // The guest may read one project.
        final SQLClause projectFilter = mock(SQLClause.class);
        when(projectFilter.getSQLClause(any())).thenReturn("(xnat_subjectData.project = 'P1')");
        final CriteriaCollection readable = new CriteriaCollection("OR");
        readable.add(projectFilter);
        permissions = mockStatic(Permissions.class);
        permissions.when(() -> Permissions.getCriteriaForXDATRead(any(), any())).thenReturn(readable);

        groups = mockStatic(Groups.class);
        users = mockStatic(Users.class);

        criterion = mock(SQLClause.class);
        where = new CriteriaCollection("AND");
        where.add(criterion);
    }

    @After
    public void tearDown() {
        users.close();
        groups.close();
        permissions.close();
        elements.close();
    }

    @Test
    public void aGuestsRefusedCriterionFailsTheSearch() {
        refuseTheCriterion();
        final QueryOrganizer organizer = organizerFor(guest(), new LinkedHashMap<>());
        // This gave the table on its own.
        assertThatThrownBy(() -> rootQuery(organizer)).isInstanceOf(InvalidSearchException.class).hasMessageContaining("BETWEEN");
    }

    @Test
    public void aRefusedCriterionFailsTheSearchWithNoRootQueriesKept() {
        refuseTheCriterion();
        final QueryOrganizer organizer = organizerFor(member(), null);
        assertThatThrownBy(() -> rootQuery(organizer)).isInstanceOf(InvalidSearchException.class);
    }

    @Test
    public void aLoggedInUsersRefusedCriterionFailsTheSearchAndNothingIsCached() {
        refuseTheCriterion();
        final Map<String, QueryOrganizer.CachedRootQuery> rootQueries = new LinkedHashMap<>();
        final QueryOrganizer               organizer   = organizerFor(member(), rootQueries);
        // This cached the table on its own as the root query.
        assertThatThrownBy(() -> rootQuery(organizer)).isInstanceOf(InvalidSearchException.class);
        assertThat(rootQueries).doesNotContainKey(ELEMENT);
    }

    @Test
    public void aGuestsPermissionFilterThatCantBeBuiltFailsTheSearch() throws Exception {
        when(criterion.getSQLClause(any())).thenThrow(new IllegalStateException("broken"));
        final QueryOrganizer organizer = organizerFor(guest(), new LinkedHashMap<>());
        assertThatThrownBy(() -> rootQuery(organizer)).isInstanceOf(IllegalAccessException.class)
                                                      .hasMessageContaining(ELEMENT)
                                                      .hasRootCauseInstanceOf(IllegalStateException.class);
    }

    @Test
    public void aLoggedInUsersPermissionFilterThatCantBeBuiltFailsTheSearch() throws Exception {
        when(criterion.getSQLClause(any())).thenThrow(new IllegalStateException("broken"));
        final Map<String, QueryOrganizer.CachedRootQuery> rootQueries = new LinkedHashMap<>();
        final QueryOrganizer               organizer   = organizerFor(member(), rootQueries);
        assertThatThrownBy(() -> rootQuery(organizer)).isInstanceOf(IllegalAccessException.class).hasRootCauseInstanceOf(IllegalStateException.class);
        assertThat(rootQueries).doesNotContainKey(ELEMENT);
    }

    @Test
    public void theJoinLetsARefusedCriterionThrough() throws Exception {
        refuseTheCriterion();
        final QueryOrganizer organizer = organizerFor(guest(), new LinkedHashMap<>());
        organizer.addField(ELEMENT + "/label");
        // This turned the refusal into a FieldNotFoundException, which answered 500 instead of saying why.
        try (final MockedConstruction<QueryOrganizer> ignored = mockConstruction(QueryOrganizer.class)) {
            assertThatThrownBy(organizer::buildJoin).isInstanceOf(InvalidSearchException.class).isNotInstanceOf(FieldNotFoundException.class);
        }
    }

    @Test
    public void aSearchWithNoCriteriaStillGetsThePermissionFilter() throws Exception {
        final QueryOrganizer organizer = new QueryOrganizer(rootElement, guest(), ViewManager.ALL, new LinkedHashMap<>());
        try (final MockedConstruction<QueryOrganizer> ignored = mockConstruction(QueryOrganizer.class)) {
            assertThat(organizer.getRootQuery(ELEMENT, TABLE, ViewManager.ALL)).contains("xnat_subjectData.project = 'P1'");
        }
    }

    @Test
    public void aGuestWhoMayReadNoneOfASecuredTypeGetsNoRowsWhateverItSearchesFor() throws Exception {
        withPrimaryKey();
        userMayRead(new CriteriaCollection("OR"));
        renderTheCriterion();
        // This used the search's own criterion as the permission filter, so every row it matched came back.
        assertThat(rootQuery(organizerFor(guest(), new LinkedHashMap<>()))).contains(NO_ROWS).doesNotContain(CRITERION_SQL);
    }

    @Test
    public void aGuestWhoMayReadNoneOfASecuredTypeGetsNoRowsWithoutCriteriaToo() throws Exception {
        withPrimaryKey();
        userMayRead(new CriteriaCollection("OR"));
        assertThat(rootQuery(new QueryOrganizer(rootElement, guest(), ViewManager.ALL, new LinkedHashMap<>()))).contains(NO_ROWS);
    }

    @Test
    public void aGuestWhoMayReadSomeOfATypeGetsThePermissionFilterAndItsCriteria() throws Exception {
        withPrimaryKey();
        renderTheCriterion();
        assertThat(rootQuery(organizerFor(guest(), new LinkedHashMap<>()))).contains(PROJECT_FILTER).contains(CRITERION_SQL).doesNotContain(NO_ROWS);
    }

    @Test
    public void aGuestSearchOfAnUnsecuredTypeStillUsesItsCriteria() throws Exception {
        withPrimaryKey();
        userMayRead(null);
        renderTheCriterion();
        assertThat(rootQuery(organizerFor(guest(), new LinkedHashMap<>()))).contains(CRITERION_SQL).doesNotContain(NO_ROWS);
    }

    @Test
    public void aLoggedInUserWhoMayReadNoneOfATypeIsLeftAsItWas() throws Exception {
        withPrimaryKey();
        userMayRead(new CriteriaCollection("OR"));
        renderTheCriterion();
        // Only the guest is held to this so far. Doing the same for every user is planned for 1.11.
        assertThat(rootQuery(organizerFor(member(), null))).contains(CRITERION_SQL).doesNotContain(NO_ROWS);
    }

    @Test
    public void aQueryWithNoUserIsLeftAsItWas() throws Exception {
        withPrimaryKey();
        renderTheCriterion();
        assertThat(rootQuery(organizerFor(null, null))).contains(CRITERION_SQL).doesNotContain(NO_ROWS);
    }

    private static final String PROJECT_FILTER = "xnat_subjectData.project = 'P1'";
    private static final String CRITERION_SQL  = "xnat_subjectData.label LIKE '%a%'";
    private static final String NO_ROWS        = "id IS NULL";

    private void withPrimaryKey() {
        final SchemaFieldI id = mock(SchemaFieldI.class);
        when(id.getSQLName()).thenReturn("id");
        when(id.getXMLPathString(anyString())).thenReturn(ELEMENT + "/ID");
        doReturn(new ArrayList<>(Collections.singletonList(id))).when(rootElement).getAllPrimaryKeys();
    }

    private void userMayRead(final CriteriaCollection readable) {
        permissions.when(() -> Permissions.getCriteriaForXDATRead(any(), any())).thenReturn(readable);
    }

    private void renderTheCriterion() {
        try {
            when(criterion.getSQLClause(any())).thenReturn("(" + CRITERION_SQL + ")");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private void refuseTheCriterion() {
        try {
            when(criterion.getSQLClause(any())).thenThrow(new InvalidSearchException("Invalid search value for xnat:subjectData/label: BETWEEN takes two values joined by AND."));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private QueryOrganizer organizerFor(final UserI user, final Map<String, QueryOrganizer.CachedRootQuery> rootQueries) {
        final QueryOrganizer organizer = new QueryOrganizer(rootElement, user, ViewManager.ALL, rootQueries);
        organizer.setWhere(where);
        return organizer;
    }

    private String rootQuery(final QueryOrganizer organizer) throws Exception {
        // The root query builds its own organizers for the permission filter, which need XFT's schema.
        try (final MockedConstruction<QueryOrganizer> ignored = mockConstruction(QueryOrganizer.class)) {
            return organizer.getRootQuery(ELEMENT, TABLE, ViewManager.ALL);
        }
    }

    private static UserI guest() {
        final UserI user = mock(UserI.class);
        when(user.isGuest()).thenReturn(true);
        when(user.getUsername()).thenReturn("guest");
        return user;
    }

    private static UserI member() {
        final UserI user = mock(UserI.class);
        when(user.getID()).thenReturn(5);
        when(user.getUsername()).thenReturn("member");
        return user;
    }
}
