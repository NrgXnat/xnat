package org.nrg.xnat.archive;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.model.XnatImagescandataI;
import org.nrg.xdat.om.XnatImagesessiondata;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.archive.PrearcSessionValidator.Notice;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * What archive validation reports for a new scan whose series the existing session holds under another scan ID.
 */
public class PrearcSessionValidatorTest {
    private static final int SAME_UID_DIFFERENT_NUMBER = 18;

    private MockedStatic<XDAT> xdat;

    @Before
    public void setUp() {
        xdat = mockStatic(XDAT.class);
    }

    @After
    public void tearDown() {
        xdat.closeOnDemand();
    }

    @Test
    public void aSeriesHeldUnderAnotherScanIdIsReportedAsOneThatWillBeMerged() {
        final String message = sameUidDifferentNumber(scan("10", "1.2.840.1"), scan("10-CT1", "1.2.840.1"));

        assertThat(message).contains("(10-CT1)").contains("same UID, but a different number").contains("will be merged into it");
    }

    @Test
    public void aScanWithNoUidIsNotReportedAsOneThatWillBeMerged() {
        final String message = sameUidDifferentNumber(scan("5", null), scan("3", null));

        assertThat(message).contains("(3)").contains("same UID, but a different number").doesNotContain("merged");
    }

    /**
     * Validates one new scan against a session that holds one scan, and returns the message of the notice that the
     * series is held under another scan ID.
     */
    private static String sameUidDifferentNumber(final XnatImagescandataI newScan, final XnatImagescandataI existingScan) {
        final XnatImagesessiondata src      = session(newScan);
        final XnatImagesessiondata existing = session(existingScan);

        final PrearcSessionValidator validator = new PrearcSessionValidator(src, null, mock(UserI.class), "PROJ", new HashMap<>());
        validator.checkForConflicts(src, null, existing, null);

        @SuppressWarnings("unchecked") final List<Notice> notices = (List<Notice>) ReflectionTestUtils.getField(validator, "notices");
        assertThat(notices).isNotNull();
        return notices.stream().filter(notice -> notice.getCode() == SAME_UID_DIFFERENT_NUMBER).findFirst().orElseThrow().getMessage();
    }

    private static XnatImagesessiondata session(final XnatImagescandataI scan) {
        final XnatImagesessiondata session = mock(XnatImagesessiondata.class);
        doReturn(Collections.singletonList(scan)).when(session).getScans_scan();
        return session;
    }

    private static XnatImagescandataI scan(final String id, final String uid) {
        final XnatImagescandataI scan = mock(XnatImagescandataI.class);
        when(scan.getId()).thenReturn(id);
        when(scan.getUid()).thenReturn(uid);
        return scan;
    }
}
