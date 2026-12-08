/*
 * web: org.nrg.xdat.turbine.modules.actions.ChangingActionsListTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.turbine.modules.actions;

import org.junit.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks that every action XNAT ships is either on {@link SecureAction#CHANGING_ACTIONS}, and so refuses a request a
 * browser sent from another site's page, or is named here with the reason it may stay off. A new action has to go in
 * one or the other. The test lives in xnat-web because the list names actions from both modules.
 */
public class ChangingActionsListTest {
    private static final Set<String> MAY_STAY_OFF = new HashSet<>(Arrays.asList(
            // Shows the results of a stored search.
            "org.nrg.xdat.turbine.modules.actions.BundleAction",
            // Sets up a search and shows it as CSV.
            "org.nrg.xdat.turbine.modules.actions.CSVAction",
            // Picks the report page for an item.
            "org.nrg.xdat.turbine.modules.actions.DisplayItemAction",
            // Runs a search and shows the results.
            "org.nrg.xdat.turbine.modules.actions.DisplaySearchAction",
            // Shows an item as XML.
            "org.nrg.xdat.turbine.modules.actions.DisplayXMLAction",
            // Opens an item's edit page; the save is a separate, listed action.
            "org.nrg.xdat.turbine.modules.actions.EditItemAction",
            // Only sets a message saying it isn't supported.
            "org.nrg.xdat.turbine.modules.actions.ModifyGroupPrivileges",
            // Finds subjects by ID and shows them.
            "org.nrg.xdat.turbine.modules.actions.QuickSearchAction",
            // Does nothing.
            "org.nrg.xdat.turbine.modules.actions.RemoveItemReference",
            // Runs a search and shows the results.
            "org.nrg.xdat.turbine.modules.actions.SearchAction",
            // Opens the current search in the edit page; saving it is ModifyStoredSearch, which is listed.
            "org.nrg.xdat.turbine.modules.actions.StoreActiveSearchAction",
            // Picks the screen to show.
            "org.nrg.xdat.turbine.modules.actions.XDATActionRouter",
            // The emailed invitation link reaches it from a mail program, which may be another site's page.
            "org.nrg.xnat.turbine.modules.actions.AcceptProjectAccess",
            // Shows the items to choose from; the delete is a separate request.
            "org.nrg.xnat.turbine.modules.actions.BulkDeleteAction",
            // Shows the new account for confirmation; the account is created by a separate request.
            "org.nrg.xnat.turbine.modules.actions.ConfirmRegister",
            // Picks the page for a new experiment.
            "org.nrg.xnat.turbine.modules.actions.CreateExperiment",
            // Runs a search and shows the results.
            "org.nrg.xnat.turbine.modules.actions.DisplayMRSuperSearchAction",
            // Sends the requested files as a download.
            "org.nrg.xnat.turbine.modules.actions.DownloadImages",
            // Shows the download page for the sessions in a search.
            "org.nrg.xnat.turbine.modules.actions.DownloadSessionsAction",
            // An example listing page.
            "org.nrg.xnat.turbine.modules.actions.ExampleListingAction",
            // Looks up prearchive sessions and shows them.
            "org.nrg.xnat.turbine.modules.actions.FindStudy",
            // Reads a prearchive session to show it.
            "org.nrg.xnat.turbine.modules.actions.LoadImageData",
            // Does nothing.
            "org.nrg.xnat.turbine.modules.actions.ManageProjectPermissions",
            // Shows the download page for a project.
            "org.nrg.xnat.turbine.modules.actions.ProjectDownloadAction",
            // Finds an item by ID or label and shows it.
            "org.nrg.xnat.turbine.modules.actions.QuickSearchAction",
            // Shows the download page for a subject.
            "org.nrg.xnat.turbine.modules.actions.SubjectDownloadAction",
            // Finds a subject and picks the page for a new session.
            "org.nrg.xnat.turbine.modules.actions.SubjectForMRAction"));

    @Test
    public void everyActionIsListedOrNamedHere() {
        final Set<String> unaccounted = coreActions().stream()
                                                      .filter(name -> !SecureAction.CHANGING_ACTIONS.contains(name) && !MAY_STAY_OFF.contains(name))
                                                      .collect(Collectors.toCollection(TreeSet::new));
        assertThat(unaccounted).as("actions that are neither in SecureAction.CHANGING_ACTIONS nor named in this test").isEmpty();
    }

    @Test
    public void everyNamedActionExistsAndIsNamedOnce() {
        final Set<String> actions = coreActions();
        assertThat(actions).as("the scan finds actions from both modules").contains("org.nrg.xdat.turbine.modules.actions.DeleteAction", "org.nrg.xnat.turbine.modules.actions.AddProject");
        assertThat(actions).as("SecureAction.CHANGING_ACTIONS").containsAll(SecureAction.CHANGING_ACTIONS);
        assertThat(actions).as("the actions named in this test").containsAll(MAY_STAY_OFF);
        assertThat(MAY_STAY_OFF).doesNotContainAnyElementsOf(SecureAction.CHANGING_ACTIONS);
    }

    /**
     * Finds the concrete actions in XNAT's two action packages. Nested classes are left out: the actions XNAT ships are
     * top-level classes, and a test in these packages may hold a nested one of its own.
     */
    private static Set<String> coreActions() {
        final ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(SecureAction.class));
        return Stream.of("org.nrg.xdat.turbine.modules.actions", "org.nrg.xnat.turbine.modules.actions")
                     .map(scanner::findCandidateComponents)
                     .flatMap(Set::stream)
                     .map(BeanDefinition::getBeanClassName)
                     .filter(name -> !name.contains("$"))
                     .collect(Collectors.toCollection(TreeSet::new));
    }
}
