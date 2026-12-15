/*
 * web: org.nrg.xnat.xft.ExperimentCustomFieldDateSuffixTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.xft;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import java.io.File;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.Hashtable;
import java.util.Map;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.nrg.framework.services.ContextService;
import org.nrg.xft.XFT;
import org.nrg.xft.XFTItem;
import org.nrg.xft.exception.InvalidValueException;
import org.nrg.xft.meta.XFTMetaManager;
import org.nrg.xft.references.XFTPseudonymManager;
import org.nrg.xft.references.XFTReferenceManager;
import org.nrg.xft.schema.XFTManager;

/**
 * Experiment custom fields ({@code xnat:experimentData/fields/field}) are typed {@code xdat:LONGVARCHAR} since
 * XNAT-6064. Forms built with the {@code #xdatTimeBox} macro post those fields as split
 * {@code .hours/.minutes/.seconds/.year/.month/.date} parameters, which {@link XFTItem} only accepted for
 * {@code date}, {@code dateTime} and {@code string} fields. The split parameters must assemble a date for
 * LONGVARCHAR fields exactly as they do for the (still {@code xs:string}) subject custom fields.
 */
public class ExperimentCustomFieldDateSuffixTest {
    private static final String EXPERIMENT_FIELD = "xnat:petSessionData/fields/field[name=injection_time]/field";
    private static final String SUBJECT_FIELD    = "xnat:subjectData/fields/field[name=injection_time]/field";

    @BeforeClass
    public static void loadSchema() throws Exception {
        ContextService.getInstance().setApplicationContext(null);
        final File schema = new File(ExperimentCustomFieldDateSuffixTest.class.getClassLoader().getResource("schemas/xnat/xnat.xsd").toURI());
        XFT.init(schema.getParentFile().getParentFile().getParent());
    }

    @AfterClass
    public static void unloadSchema() {
        XFTManager.clean();
        XFTMetaManager.clean();
        XFTReferenceManager.clean();
        XFTPseudonymManager.clean();
    }

    @Test
    public void splitDateAndTimeParametersPopulateExperimentCustomField() throws Exception {
        final XFTItem item = XFTItem.NewItem("xnat:petSessionData", null);

        setSplitDateTime(item, EXPERIMENT_FIELD, "2012", "1", "22", "13", "3", "15");

        assertDateTime(item.getDateProperty(EXPERIMENT_FIELD), 2012, Calendar.FEBRUARY, 22, 13, 3, 15);
    }

    @Test
    public void splitDateAndTimeParametersStillPopulateSubjectCustomField() throws Exception {
        final XFTItem item = XFTItem.NewItem("xnat:subjectData", null);

        setSplitDateTime(item, SUBJECT_FIELD, "2012", "1", "22", "13", "3", "15");

        assertDateTime(item.getDateProperty(SUBJECT_FIELD), 2012, Calendar.FEBRUARY, 22, 13, 3, 15);
    }

    @Test
    public void timeParametersUpdateExistingStoredDateString() throws Exception {
        final XFTItem item   = XFTItem.NewItem("xnat:petSessionData", null);
        final Date    stored = new GregorianCalendar(2012, Calendar.FEBRUARY, 22, 13, 3, 15).getTime();
        item.setProperty(EXPERIMENT_FIELD, stored.toString());

        item.setProperty(EXPERIMENT_FIELD + ".hours", "9");

        assertDateTime(item.getDateProperty(EXPERIMENT_FIELD), 2012, Calendar.FEBRUARY, 22, 9, 3, 15);
    }

    @Test
    public void timeParametersUpdateExistingStoredTimeStringOnBaseDate() throws Exception {
        final XFTItem item = XFTItem.NewItem("xnat:petSessionData", null);
        item.setProperty(EXPERIMENT_FIELD, "13:03:15");

        item.setProperty(EXPERIMENT_FIELD + ".hours", "9");

        // A bare time is put on the same base date as an empty field, not on the 1970 epoch, and the field now
        // holds a Date, which DBAction.ValueParser writes as Date.toString().
        final Date expected = new GregorianCalendar(2000, Calendar.JANUARY, 1, 9, 3, 15).getTime();
        assertDateTime(item.getDateProperty(EXPERIMENT_FIELD), 2000, Calendar.JANUARY, 1, 9, 3, 15);
        assertEquals(expected.toString(), item.getProperty(EXPERIMENT_FIELD).toString());
    }

    @Test
    public void timeParametersUpdateExistingStoredDateStringFromAnotherZone() throws Exception {
        final XFTItem item = XFTItem.NewItem("xnat:petSessionData", null);
        item.setProperty(EXPERIMENT_FIELD, "Wed Feb 22 13:03:15 PST 2012");

        item.setProperty(EXPERIMENT_FIELD + ".minutes", "9");

        final Calendar calendar = Calendar.getInstance();
        calendar.setTime(item.getDateProperty(EXPERIMENT_FIELD));
        assertEquals(2012, calendar.get(Calendar.YEAR));
        assertEquals(Calendar.FEBRUARY, calendar.get(Calendar.MONTH));
        assertEquals(9, calendar.get(Calendar.MINUTE));
        assertEquals(15, calendar.get(Calendar.SECOND));
    }

    @Test
    public void storedDicomTimeAndSlashDateAreUpdatedNotReplaced() throws Exception {
        // A DICOM TM value and MM/dd/yyyy are kept: strict parsing of HHmmss stops short of "20120222" (see the
        // replaced cases) but accepts "130315".
        final XFTItem timeItem = XFTItem.NewItem("xnat:petSessionData", null);
        timeItem.setProperty(EXPERIMENT_FIELD, "130315");
        timeItem.setProperty(EXPERIMENT_FIELD + ".hours", "9");
        assertDateTime(timeItem.getDateProperty(EXPERIMENT_FIELD), 2000, Calendar.JANUARY, 1, 9, 3, 15);

        final XFTItem dateItem = XFTItem.NewItem("xnat:petSessionData", null);
        dateItem.setProperty(EXPERIMENT_FIELD, "02/22/2012");
        dateItem.setProperty(EXPERIMENT_FIELD + ".hours", "9");
        assertDateTime(dateItem.getDateProperty(EXPERIMENT_FIELD), 2012, Calendar.FEBRUARY, 22, 9, 0, 0);
    }

    @Test
    public void storedIsoDateTimeWithoutSecondsOrWithMillisecondsIsUpdatedNotReplaced() throws Exception {
        // ISO 8601 values a whole-value write can leave in the field: the date part must survive a time update.
        final XFTItem noSeconds = XFTItem.NewItem("xnat:petSessionData", null);
        noSeconds.setProperty(EXPERIMENT_FIELD, "2012-02-22T13:03");
        noSeconds.setProperty(EXPERIMENT_FIELD + ".seconds", "15");
        assertDateTime(noSeconds.getDateProperty(EXPERIMENT_FIELD), 2012, Calendar.FEBRUARY, 22, 13, 3, 15);

        final XFTItem milliseconds = XFTItem.NewItem("xnat:petSessionData", null);
        milliseconds.setProperty(EXPERIMENT_FIELD, "2012-02-22T13:03:15.123");
        milliseconds.setProperty(EXPERIMENT_FIELD + ".hours", "9");
        assertDateTime(milliseconds.getDateProperty(EXPERIMENT_FIELD), 2012, Calendar.FEBRUARY, 22, 9, 3, 15);
    }

    @Test
    public void storedIsoDateTimeWithOffsetIsUpdatedNotReplaced() throws Exception {
        // The offset is honored, so the hour (and near midnight the day) read back depends on the server zone; the
        // year, month and untouched seconds show that the value was parsed instead of replaced from the base date.
        for (final String stored : new String[]{"2012-02-22T13:03:15-06:00", "2012-02-22T13:03:15.123-06:00", "2012-02-22T13:03:15Z"}) {
            final XFTItem item = XFTItem.NewItem("xnat:petSessionData", null);
            item.setProperty(EXPERIMENT_FIELD, stored);

            item.setProperty(EXPERIMENT_FIELD + ".minutes", "9");

            final Calendar calendar = Calendar.getInstance();
            calendar.setTime(item.getDateProperty(EXPERIMENT_FIELD));
            assertEquals(stored, 2012, calendar.get(Calendar.YEAR));
            assertEquals(stored, Calendar.FEBRUARY, calendar.get(Calendar.MONTH));
            assertEquals(stored, 9, calendar.get(Calendar.MINUTE));
            assertEquals(stored, 15, calendar.get(Calendar.SECOND));
        }
    }

    @Test
    public void storedValueThatIsNotADateOrTimeIsReplacedFromBaseDate() throws Exception {
        // A DICOM DA value, a date with trailing text and free text must not be read as a date or time
        // (lenient SimpleDateFormat would take "20120222" as 20:12:02); they are replaced from the base date.
        for (final String stored : new String[]{"20120222", "2012-02-22 notes", "120 MBq"}) {
            final XFTItem item = XFTItem.NewItem("xnat:petSessionData", null);
            item.setProperty(EXPERIMENT_FIELD, stored);

            item.setProperty(EXPERIMENT_FIELD + ".hours", "9");

            assertDateTime(item.getDateProperty(EXPERIMENT_FIELD), 2000, Calendar.JANUARY, 1, 9, 0, 0);
        }
    }

    @Test
    public void timeOnlyParametersUseYear2000BaseDate() throws Exception {
        final XFTItem item = XFTItem.NewItem("xnat:petSessionData", null);

        item.setProperty(EXPERIMENT_FIELD + ".hours", "13");
        item.setProperty(EXPERIMENT_FIELD + ".minutes", "3");
        item.setProperty(EXPERIMENT_FIELD + ".seconds", "15");

        assertDateTime(item.getDateProperty(EXPERIMENT_FIELD), 2000, Calendar.JANUARY, 1, 13, 3, 15);
    }

    @Test
    public void splitParametersThroughSetPropertiesPopulateExperimentCustomField() throws Exception {
        // The archiver and the Turbine edit action hand the request parameters to setProperties(Map) as a whole.
        final XFTItem             item   = XFTItem.NewItem("xnat:petSessionData", null);
        final Map<String, String> params = new Hashtable<>();
        params.put(EXPERIMENT_FIELD + ".hours", "13");
        params.put(EXPERIMENT_FIELD + ".minutes", "3");
        params.put(EXPERIMENT_FIELD + ".seconds", "15");
        params.put(EXPERIMENT_FIELD + ".year", "2012");
        params.put(EXPERIMENT_FIELD + ".date", "22");
        params.put(EXPERIMENT_FIELD + ".month", "1");

        item.setProperties(params, true);

        assertDateTime(item.getDateProperty(EXPERIMENT_FIELD), 2012, Calendar.FEBRUARY, 22, 13, 3, 15);
    }

    @Test
    public void nonNumericTimeParameterIsRejected() throws Exception {
        final XFTItem item = XFTItem.NewItem("xnat:petSessionData", null);

        try {
            item.setProperty(EXPERIMENT_FIELD + ".hours", "abc");
            fail("Expected InvalidValueException");
        } catch (InvalidValueException e) {
            assertEquals("Invalid Date.hours", e.getMessage());
        }
    }

    @Test
    public void timeOnlyParametersOnSubjectStringFieldUseYear2000BaseDate() throws Exception {
        final XFTItem item = XFTItem.NewItem("xnat:subjectData", null);

        item.setProperty(SUBJECT_FIELD + ".hours", "13");
        item.setProperty(SUBJECT_FIELD + ".minutes", "3");
        item.setProperty(SUBJECT_FIELD + ".seconds", "15");

        assertDateTime(item.getDateProperty(SUBJECT_FIELD), 2000, Calendar.JANUARY, 1, 13, 3, 15);
    }

    @Test
    public void timeOnlyParametersOnDateTimeFieldUseYear2000BaseDate() throws Exception {
        final XFTItem item = XFTItem.NewItem("xnat:petSessionData", null);

        item.setProperty("xnat:petSessionData/start_time_injection.hours", "13");
        item.setProperty("xnat:petSessionData/start_time_injection.minutes", "3");
        item.setProperty("xnat:petSessionData/start_time_injection.seconds", "15");

        assertDateTime(item.getDateProperty("xnat:petSessionData/start_time_injection"), 2000, Calendar.JANUARY, 1, 13, 3, 15);
    }

    private static void setSplitDateTime(final XFTItem item, final String field, final String year, final String month, final String day,
                                         final String hours, final String minutes, final String seconds) throws Exception {
        // The order a form posting time selects first and the date fields afterwards produces.
        item.setProperty(field + ".hours", hours);
        item.setProperty(field + ".minutes", minutes);
        item.setProperty(field + ".seconds", seconds);
        item.setProperty(field + ".year", year);
        item.setProperty(field + ".date", day);
        item.setProperty(field + ".month", month);
    }

    private static void assertDateTime(final Date date, final int year, final int month, final int day, final int hours, final int minutes, final int seconds) {
        assertNotNull(date);
        final Calendar calendar = Calendar.getInstance();
        calendar.setTime(date);
        assertEquals(year, calendar.get(Calendar.YEAR));
        assertEquals(month, calendar.get(Calendar.MONTH));
        assertEquals(day, calendar.get(Calendar.DAY_OF_MONTH));
        assertEquals(hours, calendar.get(Calendar.HOUR_OF_DAY));
        assertEquals(minutes, calendar.get(Calendar.MINUTE));
        assertEquals(seconds, calendar.get(Calendar.SECOND));
    }
}
