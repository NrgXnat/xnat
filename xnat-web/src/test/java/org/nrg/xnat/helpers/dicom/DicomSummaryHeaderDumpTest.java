/*
 * web: org.nrg.xnat.helpers.dicom.DicomSummaryHeaderDumpTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.helpers.dicom;

import org.junit.Test;
import org.nrg.xft.XFTTable;

import java.io.File;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/**
 * The summary dump ({@code dicomdump?summary=true}) has a description column for each tag. Since the move to dcm4che3
 * it held the tag ("(0002,0001)") instead of the tag's name.
 */
public class DicomSummaryHeaderDumpTest {

    private static final String FIXTURE =
            Paths.get("src", "test", "resources", "dicomHeaderDump_tagAfterPixelData.dcm").toString();

    @Test
    public void describesStandardTagsByName() {
        assertEquals("File Meta Information Version", DicomSummaryHeaderDump.describe(0x00020001));
        assertEquals("Media Storage SOP Instance UID", DicomSummaryHeaderDump.describe(0x00020003));
        assertEquals("SOP Class UID", DicomSummaryHeaderDump.describe(0x00080016));
        assertEquals("Patient ID", DicomSummaryHeaderDump.describe(0x00100020));
        assertEquals("Modality", DicomSummaryHeaderDump.describe(0x00080060));
    }

    @Test
    public void splitsAcronymsIntoWords() {
        assertEquals("SOP Instance UID", DicomSummaryHeaderDump.describe(0x00080018));
        assertEquals("Referenced SOP Class UID In File", DicomSummaryHeaderDump.describe(0x00041510));
        assertEquals("Overlay Rows", DicomSummaryHeaderDump.describe(0x60020010));
    }

    /** A plural acronym stays one word. */
    @Test
    public void keepsPluralAcronymsWhole() {
        assertEquals("Other Patient IDs", DicomSummaryHeaderDump.describe(0x00101000));
        assertEquals("Other Patient IDs Sequence", DicomSummaryHeaderDump.describe(0x00101002));
        assertEquals("Other Clinical Trial Protocol IDs Sequence", DicomSummaryHeaderDump.describe(0x00120023));
        assertEquals("Component Welder IDs", DicomSummaryHeaderDump.describe(0x00140100));
        assertEquals("Source Image IDs", DicomSummaryHeaderDump.describe(0x00203100));
    }

    /** "2D" and "3D" stay one word; any other digit stays on the word before it, as in the keyword. */
    @Test
    public void handlesDigits() {
        assertEquals("X Ray 3D Frame Type Sequence", DicomSummaryHeaderDump.describe(0x00189504));
        assertEquals("X Ray 3D Acquisition Sequence", DicomSummaryHeaderDump.describe(0x00189507));
        assertEquals("X Ray 3D Reconstruction Sequence", DicomSummaryHeaderDump.describe(0x00189530));
        assertEquals("Implant Template 3D Model Surface Number", DicomSummaryHeaderDump.describe(0x00686350));
        assertEquals("Implant Template Group Member Matching 2D Coordinates Sequence", DicomSummaryHeaderDump.describe(0x00780070));
        assertEquals("Control Point 3D Position", DicomSummaryHeaderDump.describe(0x300A02D4));
        assertEquals("Wedge Element1 Position", DicomSummaryHeaderDump.describe(0x00145109));
        assertEquals("Focal Length In35mm Film", DicomSummaryHeaderDump.describe(0x00160045));
    }

    @Test
    public void fallsBackToTheTagWhenTheDictionaryHasNoName() {
        assertEquals("(0019,1050)", DicomSummaryHeaderDump.describe(0x00191050));
    }

    @Test
    public void namesAPrivateCreatorElement() {
        assertEquals("Private Creator ID", DicomSummaryHeaderDump.describe(0x00290010));
    }

    @Test
    public void summaryRowsCarryTheTagName() throws Exception {
        final XFTTable summary = new DicomSummaryHeaderDump(Collections.singletonList(new File(FIXTURE))).render();
        final int tagColumn  = summary.getColumnIndex("tag1");
        final int descColumn = summary.getColumnIndex("desc");

        final Map<String, String> descriptions = new HashMap<>();
        for (final Object[] row : summary.rows()) {
            descriptions.putIfAbsent((String) row[tagColumn], (String) row[descColumn]);
        }
        assertEquals("Media Storage SOP Instance UID", descriptions.get("(0002,0003)"));
        assertEquals("SOP Class UID", descriptions.get("(0008,0016)"));
        for (final Map.Entry<String, String> entry : descriptions.entrySet()) {
            final boolean standard = Integer.parseInt(entry.getKey().substring(1, 5), 16) % 2 == 0;
            if (standard) {
                assertNotEquals("a standard tag is described by its name: " + entry.getKey(), entry.getKey(), entry.getValue());
            }
        }
    }
}
