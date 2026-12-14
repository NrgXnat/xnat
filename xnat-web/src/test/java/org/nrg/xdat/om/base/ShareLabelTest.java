/*
 * web: org.nrg.xdat.om.base.ShareLabelTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.om.base;

import org.assertj.core.api.ThrowableAssert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.nrg.action.ClientException;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.XnatImagesessiondata;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xft.XFTItem;
import org.restlet.data.Status;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Tests the check on the label an item is given in a project it is shared into, and the query that looks for another
 * item with the same label. A share label with a quote, an angle bracket, a backslash or a control character is
 * refused as a bad request, unless the item's own stored share in that project already has exactly that label, and
 * the queries bind their values.
 */
public class ShareLabelTest {
    private static final String SUBJECT_SHARES    = "xnat_projectparticipant";
    private static final String EXPERIMENT_SHARES = "xnat_experimentdata_share";
    private static final String STUDY             = "Study";
    private static final String OTHER_STUDY       = "Other";
    private static final String SUBJECT           = "XNAT_S00001";
    private static final String SESSION           = "XNAT_E00001";
    private static final String ASSESSOR          = "XNAT_E00002";
    private static final String STORED_LABEL      = "O'Brien";

    @Test
    public void anOrdinaryShareLabelIsAccepted() {
        for (final String label : new String[]{null, "", "Subject_01", "Visit 2 (repeat)", "scan.v2"}) {
            assertThatCode(() -> BaseXnatExperimentdata.checkShareLabel(label)).as("label [%s]", label).doesNotThrowAnyException();
        }
    }

    @Test
    public void aShareLabelWithAQuoteOrMarkupIsRefused() {
        for (final String label : new String[]{"o'brien", "<tag>x</tag>", "x\"y", "back\\slash"}) {
            assertRefused(() -> BaseXnatExperimentdata.checkShareLabel(label), label);
        }
    }

    @Test
    public void aShareLabelWithAControlCharacterIsRefused() {
        for (final String label : new String[]{"line\nbreak", "tab\there"}) {
            assertRefused(() -> BaseXnatExperimentdata.checkShareLabel(label), label);
        }
    }

    @Test
    public void aRefusedShareLabelIsABadRequestThatSaysWhy() {
        // The REST resources answer a ClientException, as they do any ActionException, with its status and message,
        // so the caller gets a 400 that says what a label can't hold rather than a server error.
        assertThatThrownBy(() -> BaseXnatExperimentdata.checkShareLabel("o'brien"))
                .isInstanceOfSatisfying(ClientException.class, refused -> {
                    assertThat(refused.getStatus()).isEqualTo(Status.CLIENT_ERROR_BAD_REQUEST);
                    assertThat(refused.getMessage()).isEqualTo("A label in a shared project cannot contain quotes, angle brackets, backslashes or control characters.");
                });
    }

    @Test
    public void anUnchangedLabelIsAcceptedFromADocumentWithoutTheSharesKey() throws Exception {
        // A document a script writes itself doesn't carry the key XNAT writes for each share. The item's stored share
        // in the project is found without it.
        try (final MockedStatic<XDAT> ignored = xdat(storedShares(new Stored(SUBJECT_SHARES, SUBJECT, STUDY, STORED_LABEL),
                                                                  new Stored(EXPERIMENT_SHARES, SESSION, STUDY, STORED_LABEL),
                                                                  new Stored(EXPERIMENT_SHARES, ASSESSOR, STUDY, STORED_LABEL)))) {
            assertThatCode(subjectSave(STUDY, STORED_LABEL, withoutKey())).doesNotThrowAnyException();
            assertThatCode(experimentSave(STUDY, STORED_LABEL, withoutKey())).doesNotThrowAnyException();
            assertThatCode(assessorSave(STUDY, STORED_LABEL, withoutKey())).doesNotThrowAnyException();
        }
    }

    @Test
    public void aLabelStoredForAnotherItemOrInAnotherProjectIsNotTheShares() throws Exception {
        // Each share's key finds a stored share with the label, but that share is another item's, or this item's in
        // another project. Only the item's own share in the project counts, and it has no such label.
        try (final MockedStatic<XDAT> ignored = xdat(storedShares(new Stored(SUBJECT_SHARES, "XNAT_S00002", STUDY, STORED_LABEL),
                                                                  new Stored(SUBJECT_SHARES, SUBJECT, OTHER_STUDY, STORED_LABEL),
                                                                  new Stored(EXPERIMENT_SHARES, "XNAT_E00003", STUDY, STORED_LABEL),
                                                                  new Stored(EXPERIMENT_SHARES, SESSION, OTHER_STUDY, STORED_LABEL),
                                                                  new Stored(EXPERIMENT_SHARES, ASSESSOR, OTHER_STUDY, STORED_LABEL)))) {
            assertRefused(subjectSave(STUDY, STORED_LABEL, keyedTo(STORED_LABEL)), STORED_LABEL);
            assertRefused(experimentSave(STUDY, STORED_LABEL, keyedTo(STORED_LABEL)), STORED_LABEL);
            assertRefused(assessorSave(STUDY, STORED_LABEL, keyedTo(STORED_LABEL)), STORED_LABEL);
        }
    }

    @Test
    public void aShareSavedOnItsOwnIsComparedWithItsItemsShareInTheProject() throws Exception {
        // The requests that share an item save the share object itself, tied to the item, so the item's own check never
        // sees it. Those shares don't carry their own key either.
        try (final MockedStatic<XDAT> ignored = xdat(storedShares(new Stored(SUBJECT_SHARES, SUBJECT, STUDY, STORED_LABEL),
                                                                  new Stored(EXPERIMENT_SHARES, SESSION, STUDY, STORED_LABEL)))) {
            assertThatCode(subjectShare(SUBJECT, STUDY, STORED_LABEL, withoutKey())::preSave).doesNotThrowAnyException();
            assertThatCode(experimentShare(SESSION, STUDY, STORED_LABEL, withoutKey())::preSave).doesNotThrowAnyException();
        }
    }

    @Test
    public void aShareSavedOnItsOwnThatIsNotTiedToAnItemIsNew() throws Exception {
        // Its key finds a stored share with the label, but without the item there is no share of the item's to compare
        // the label with.
        final NamedParameterJdbcTemplate jdbc = storedShares(new Stored(SUBJECT_SHARES, SUBJECT, STUDY, STORED_LABEL),
                                                             new Stored(EXPERIMENT_SHARES, SESSION, STUDY, STORED_LABEL));
        try (final MockedStatic<XDAT> ignored = xdat(jdbc)) {
            assertRefused(subjectShare(null, STUDY, STORED_LABEL, keyedTo(STORED_LABEL))::preSave, STORED_LABEL);
            assertRefused(experimentShare(null, STUDY, STORED_LABEL, keyedTo(STORED_LABEL))::preSave, STORED_LABEL);
        }
        verifyNoInteractions(jdbc);
    }

    @Test
    public void aChangedLabelIsRefused() throws Exception {
        // Only exactly the stored label is accepted, so one that differs from it only in case has changed too.
        try (final MockedStatic<XDAT> ignored = xdat(storedShares(new Stored(SUBJECT_SHARES, SUBJECT, STUDY, STORED_LABEL),
                                                                  new Stored(EXPERIMENT_SHARES, SESSION, STUDY, STORED_LABEL),
                                                                  new Stored(EXPERIMENT_SHARES, ASSESSOR, STUDY, STORED_LABEL)))) {
            for (final String label : new String[]{"O'Brien 2", "o'brien", "<b>O'Brien</b>"}) {
                assertRefusedOnEachPath(label);
            }
        }
    }

    @Test
    public void aNewLabelIsRefused() throws Exception {
        // None of the items has a share stored in the project yet.
        try (final MockedStatic<XDAT> ignored = xdat(storedShares())) {
            for (final String label : new String[]{STORED_LABEL, "<tag>x</tag>", "x\"y", "back\\slash", "tab\there"}) {
                assertRefusedOnEachPath(label);
            }
        }
    }

    @Test
    public void aPlainLabelIsAcceptedWithoutALookup() throws Exception {
        // An image assessor without a label of its own is saved too.
        final NamedParameterJdbcTemplate jdbc = storedShares();
        try (final MockedStatic<XDAT> xdat = xdat(jdbc)) {
            for (final String label : new String[]{"Subject_01", "Visit 2 (repeat)", null}) {
                assertThatCode(subjectSave(STUDY, label, withoutKey())).as("label [%s]", label).doesNotThrowAnyException();
                assertThatCode(experimentSave(STUDY, label, withoutKey())).as("label [%s]", label).doesNotThrowAnyException();
                assertThatCode(assessorSave(STUDY, label, withoutKey())).as("label [%s]", label).doesNotThrowAnyException();
                assertThatCode(subjectShare(SUBJECT, STUDY, label, withoutKey())::preSave).as("label [%s]", label).doesNotThrowAnyException();
                assertThatCode(experimentShare(SESSION, STUDY, label, withoutKey())::preSave).as("label [%s]", label).doesNotThrowAnyException();
            }
            xdat.verify(XDAT::getNamedParameterJdbcTemplate, never());
        }
        verifyNoInteractions(jdbc);
    }

    @Test
    public void theStoredShareIsLookedUpByTheItemAndTheProject() throws Exception {
        final NamedParameterJdbcTemplate jdbc = storedShares();
        try (final MockedStatic<XDAT> ignored = xdat(jdbc)) {
            assertRefusedOnEachPath("a'b");
        }

        // One lookup for each path, in the order assertRefusedOnEachPath takes them.
        final ArgumentCaptor<String>             sql        = ArgumentCaptor.forClass(String.class);
        final ArgumentCaptor<SqlParameterSource> parameters = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc, times(5)).queryForList(sql.capture(), parameters.capture(), eq(String.class));
        final List<String> statements = sql.getAllValues();
        for (final int subjectLookup : new int[]{0, 3}) {
            assertThat(statements.get(subjectLookup)).contains("FROM " + SUBJECT_SHARES + " ").contains("subject_id = :owner").contains("project = :project");
        }
        for (final int experimentLookup : new int[]{1, 2, 4}) {
            assertThat(statements.get(experimentLookup)).contains("FROM " + EXPERIMENT_SHARES + " ").contains("sharing_share_xnat_experimentda_id = :owner").contains("project = :project");
        }
        assertThat(statements).allSatisfy(statement -> assertThat(statement).doesNotContain("'"));
        assertThat(parameters.getAllValues()).extracting(source -> source.getValue("owner")).containsExactly(SUBJECT, SESSION, ASSESSOR, SUBJECT, SESSION);
        assertThat(parameters.getAllValues()).extracting(source -> source.getValue("project")).containsOnly(STUDY);
    }

    @Test
    public void theDuplicateLabelQueriesBindTheProject() throws Exception {
        final String project = "P'x";
        final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Long.class))).thenReturn(0L);
        try (final MockedStatic<XDAT> xdat = mockStatic(XDAT.class)) {
            xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(jdbc);

            final BaseXnatExperimentdata experiment = mock(BaseXnatExperimentdata.class, CALLS_REAL_METHODS);
            doReturn("MR_01").when(experiment).getLabel();
            doReturn("XNAT_E00001").when(experiment).getId();
            doReturn(project).when(experiment).getProject();
            experiment.checkUniqueLabel();

            final BaseXnatSubjectdata subject = mock(BaseXnatSubjectdata.class, CALLS_REAL_METHODS);
            doReturn("Subject_01").when(subject).getLabel();
            doReturn("XNAT_S00001").when(subject).getId();
            doReturn(project).when(subject).getProject();
            subject.checkUniqueLabel();
        }

        final ArgumentCaptor<String>             sql        = ArgumentCaptor.forClass(String.class);
        final ArgumentCaptor<SqlParameterSource> parameters = ArgumentCaptor.forClass(SqlParameterSource.class);
        verify(jdbc, org.mockito.Mockito.times(2)).queryForObject(sql.capture(), parameters.capture(), eq(Long.class));
        for (final String statement : sql.getAllValues()) {
            assertThat(statement).doesNotContain("'").contains(":project").contains(":label").contains(":id");
        }
        for (final SqlParameterSource source : parameters.getAllValues()) {
            assertThat(source.getValue("project")).isEqualTo(project);
        }
    }

    /**
     * Checks that the label is refused for a share in the study on each path a share label is checked on: the save of
     * a subject, of an experiment and of an image assessor that hold the share, and a subject's and an experiment's
     * share saved on its own.
     */
    private static void assertRefusedOnEachPath(final String label) throws Exception {
        assertRefused(subjectSave(STUDY, label, withoutKey()), label);
        assertRefused(experimentSave(STUDY, label, withoutKey()), label);
        assertRefused(assessorSave(STUDY, label, withoutKey()), label);
        assertRefused(subjectShare(SUBJECT, STUDY, label, withoutKey())::preSave, label);
        assertRefused(experimentShare(SESSION, STUDY, label, withoutKey())::preSave, label);
    }

    private static void assertRefused(final ThrowableAssert.ThrowingCallable call, final String label) {
        assertThatThrownBy(call).as("label [%s]", label)
                                .isInstanceOfSatisfying(ClientException.class, refused -> assertThat(refused.getStatus()).isEqualTo(Status.CLIENT_ERROR_BAD_REQUEST));
    }

    /**
     * Mocks the XDAT statics the saves use: the site's preferences, and the template for the database lookups.
     */
    private static MockedStatic<XDAT> xdat(final NamedParameterJdbcTemplate jdbc) {
        final MockedStatic<XDAT> xdat = mockStatic(XDAT.class);
        xdat.when(XDAT::getSiteConfigPreferences).thenReturn(mock(SiteConfigPreferences.class));
        xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(jdbc);
        return xdat;
    }

    /**
     * A share as it is stored: the table it is in, the ID of the subject or experiment it belongs to, its project and
     * its label.
     */
    private record Stored(String table, String owner, String project, String label) {
    }

    /**
     * A database that holds the given shares. A lookup returns the labels of the shares, in the table it reads, that
     * belong to the item and are in the project it binds.
     */
    private static NamedParameterJdbcTemplate storedShares(final Stored... shares) {
        final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(SqlParameterSource.class), eq(String.class))).thenAnswer(lookup -> {
            final String             sql        = lookup.getArgument(0);
            final SqlParameterSource parameters = lookup.getArgument(1);
            return Arrays.stream(shares)
                         .filter(share -> sql.contains("FROM " + share.table() + " ")
                                          && share.owner().equals(parameters.getValue("owner"))
                                          && share.project().equals(parameters.getValue("project")))
                         .map(Stored::label)
                         .collect(Collectors.toList());
        });
        return jdbc;
    }

    /**
     * The item behind a share written without its key, as a script may write it. No stored share is found by its key.
     */
    private static XFTItem withoutKey() {
        return mock(XFTItem.class);
    }

    /**
     * The item behind a share written with a key, by which a stored share with the given label is found.
     */
    private static XFTItem keyedTo(final String storedLabel) throws Exception {
        final XFTItem stored = mock(XFTItem.class);
        when(stored.getStringProperty("label")).thenReturn(storedLabel);
        final XFTItem item = mock(XFTItem.class);
        when(item.getCurrentDBVersion(false)).thenReturn(stored);
        return item;
    }

    /**
     * Saves a subject whose document holds one share. A document that is put or posted can hold shares of its own,
     * which are saved with the item.
     */
    private static ThrowableAssert.ThrowingCallable subjectSave(final String project, final String label, final XFTItem shareItem) throws Exception {
        final BaseXnatProjectparticipant share = mock(BaseXnatProjectparticipant.class);
        doReturn(project).when(share).getProject();
        doReturn(label).when(share).getLabel();
        doReturn(shareItem).when(share).getItem();

        final BaseXnatSubjectdata subject = mock(BaseXnatSubjectdata.class, CALLS_REAL_METHODS);
        doReturn(SUBJECT).when(subject).getId();
        doReturn("Subject_01").when(subject).getLabel();
        doReturn(Collections.singletonList(share)).when(subject).getSharing_share();
        doReturn(mock(XnatProjectdata.class)).when(subject).getPrimaryProject(false);
        doNothing().when(subject).checkUniqueLabel();
        doReturn(new File("archive/Study/arc001/subjects/Subject_01")).when(subject).getExpectedCurrentDirectory();
        doReturn(Collections.emptyList()).when(subject).getResources_resource();
        doReturn(Collections.emptyList()).when(subject).getExperiments_experiment();
        return subject::preSave;
    }

    /**
     * Saves an experiment whose document holds one share.
     */
    private static ThrowableAssert.ThrowingCallable experimentSave(final String project, final String label, final XFTItem shareItem) throws Exception {
        final BaseXnatExperimentdata experiment = mock(BaseXnatExperimentdata.class, CALLS_REAL_METHODS);
        doReturn(SESSION).when(experiment).getId();
        doReturn("MR_01").when(experiment).getLabel();
        doReturn(Collections.singletonList(heldExperimentShare(project, label, shareItem))).when(experiment).getSharing_share();
        doReturn(mock(XnatProjectdata.class)).when(experiment).getPrimaryProject(false);
        doNothing().when(experiment).checkUniqueLabel();
        doReturn(new File("archive/Study/arc001/MR_01")).when(experiment).getExpectedSessionDir();
        doReturn(Collections.emptyList()).when(experiment).getResources_resource();
        return experiment::preSave;
    }

    /**
     * Saves an image assessor whose document holds one share. An image assessor's save doesn't run the experiment's,
     * because an assessor's own label may be blank, so it checks its shares itself.
     */
    private static ThrowableAssert.ThrowingCallable assessorSave(final String project, final String label, final XFTItem shareItem) throws Exception {
        final BaseXnatImageassessordata assessor = mock(BaseXnatImageassessordata.class, CALLS_REAL_METHODS);
        doReturn(ASSESSOR).when(assessor).getId();
        doReturn(null).when(assessor).getLabel();
        doReturn(Collections.singletonList(heldExperimentShare(project, label, shareItem))).when(assessor).getSharing_share();
        doReturn(mock(XnatImagesessiondata.class)).when(assessor).getImageSessionData();
        doReturn(mock(XnatProjectdata.class)).when(assessor).getPrimaryProject(false);
        doNothing().when(assessor).checkUniqueLabel();
        doReturn(new File("archive/Study/arc001/MR_01")).when(assessor).getExpectedSessionDir();
        doReturn(Collections.emptyList()).when(assessor).getResources_resource();
        doReturn(Collections.emptyList()).when(assessor).getOut_file();
        return assessor::preSave;
    }

    /**
     * An experiment's share as the experiment's document holds it.
     */
    private static BaseXnatExperimentdataShare heldExperimentShare(final String project, final String label, final XFTItem item) {
        final BaseXnatExperimentdataShare share = mock(BaseXnatExperimentdataShare.class);
        doReturn(project).when(share).getProject();
        doReturn(label).when(share).getLabel();
        doReturn(item).when(share).getItem();
        return share;
    }

    /**
     * A subject's share saved on its own, tied to the subject with the given ID, or to none.
     */
    private static BaseXnatProjectparticipant subjectShare(final String subjectId, final String project, final String label, final XFTItem item) throws Exception {
        when(item.getStringProperty("subject_ID")).thenReturn(subjectId);
        final BaseXnatProjectparticipant share = mock(BaseXnatProjectparticipant.class, CALLS_REAL_METHODS);
        doReturn(item).when(share).getItem();
        doReturn(project).when(share).getProject();
        doReturn(label).when(share).getLabel();
        return share;
    }

    /**
     * An experiment's share saved on its own, tied to the experiment with the given ID, or to none.
     */
    private static BaseXnatExperimentdataShare experimentShare(final String experimentId, final String project, final String label, final XFTItem item) throws Exception {
        when(item.getStringProperty("sharing_share_xnat_experimentda_id")).thenReturn(experimentId);
        final BaseXnatExperimentdataShare share = mock(BaseXnatExperimentdataShare.class, CALLS_REAL_METHODS);
        doReturn(item).when(share).getItem();
        doReturn(project).when(share).getProject();
        doReturn(label).when(share).getLabel();
        return share;
    }
}
