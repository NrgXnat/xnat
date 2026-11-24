package org.nrg.dicom.mizer.objects;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.IncompatibleSpecificCharacterSetException;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomInputStream;
import org.dcm4che3.io.DicomOutputStream;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

/**
 * Merging the file meta information into a dataset whose Specific Character Set dcm4che does not treat as
 * containing ASCII: GB18030 and its alias GBK. dcm4che refuses {@code addAll} for those as soon as the meta group
 * holds a value of a character-set VR, and every meta group carries Implementation Version Name (SH), so a plain
 * merge fails for every such instance and the importer used to drop it as unreadable.
 */
public class FileMetaInformationMergeTest {
    private static final String SOP_INSTANCE_UID = "1.2.826.0.1.3680043.8.498.2";
    // "Head scan": text only GB18030 can encode, so a wrong decode would show.
    private static final String CHINESE_DESCRIPTION = "头部扫描";

    private static Attributes dataset(final String characterSet, final String description) {
        final Attributes dataset = new Attributes();
        dataset.setString(Tag.SpecificCharacterSet, VR.CS, characterSet);
        dataset.setString(Tag.SOPClassUID, VR.UI, UID.MRImageStorage);
        dataset.setString(Tag.SOPInstanceUID, VR.UI, SOP_INSTANCE_UID);
        dataset.setString(Tag.StudyDescription, VR.LO, description);
        dataset.setString(Tag.PatientName, VR.PN, "Wang^Fang");
        return dataset;
    }

    private static Attributes fmiFor(final Attributes dataset) {
        final Attributes fmi = dataset.createFileMetaInformation(UID.ExplicitVRLittleEndian);
        fmi.setString(Tag.ImplementationVersionName, VR.SH, "SCANNER_1_0");
        fmi.setString(Tag.SourceApplicationEntityTitle, VR.AE, "CONSOLE");
        return fmi;
    }

    @Test(expected = IncompatibleSpecificCharacterSetException.class)
    public void dcm4cheRefusesAPlainMergeIntoAGb18030Dataset() {
        final Attributes dataset = dataset("GB18030", CHINESE_DESCRIPTION);
        dataset.addAll(fmiFor(dataset));
    }

    @Test
    public void mergeAddsTheMetaGroupToADatasetWhoseCharacterSetHasNoAscii() {
        for (final String characterSet : new String[] {"GB18030", "GBK"}) {
            final Attributes dataset = dataset(characterSet, CHINESE_DESCRIPTION);
            final Attributes fmi = fmiFor(dataset);

            Dcm4cheConvert.mergeFileMetaInformation(dataset, fmi, UID.ExplicitVRLittleEndian);

            for (final int tag : fmi.tags()) {
                assertEquals(characterSet + " " + Integer.toHexString(tag), fmi.getString(tag), dataset.getString(tag));
            }
            assertEquals(characterSet, dataset.getString(Tag.SpecificCharacterSet));
            assertEquals(CHINESE_DESCRIPTION, dataset.getString(Tag.StudyDescription));
            assertEquals("Wang^Fang", dataset.getString(Tag.PatientName));
        }
    }

    @Test
    public void mergeSynthesizesTheMetaGroupForAGb18030DatasetThatHadNone() {
        final Attributes dataset = dataset("GB18030", CHINESE_DESCRIPTION);

        final Attributes merged = Dcm4cheConvert.mergeFileMetaInformation(dataset, null, UID.ExplicitVRLittleEndian);

        assertEquals(UID.ExplicitVRLittleEndian, dataset.getString(Tag.TransferSyntaxUID));
        assertEquals(SOP_INSTANCE_UID, dataset.getString(Tag.MediaStorageSOPInstanceUID));
        assertEquals(merged.getString(Tag.ImplementationVersionName), dataset.getString(Tag.ImplementationVersionName));
        assertEquals(CHINESE_DESCRIPTION, dataset.getString(Tag.StudyDescription));
    }

    @Test
    public void mergeLeavesTheCallersMetaGroupAsItWas() {
        final Attributes dataset = dataset("GB18030", CHINESE_DESCRIPTION);
        final Attributes fmi = fmiFor(dataset);
        final Attributes before = new Attributes(fmi);

        final Attributes merged = Dcm4cheConvert.mergeFileMetaInformation(dataset, fmi, UID.ExplicitVRLittleEndian);

        assertEquals(fmi, merged);
        assertEquals(before, fmi);
        assertFalse(fmi.contains(Tag.SpecificCharacterSet));
    }

    @Test
    public void mergedGb18030InstanceIsWrittenAndReadBackUnchanged() throws IOException {
        final Attributes dataset = dataset("GB18030", CHINESE_DESCRIPTION);
        final Attributes fmi = fmiFor(dataset);
        Dcm4cheConvert.mergeFileMetaInformation(dataset, fmi, UID.ExplicitVRLittleEndian);

        final Dcm4cheConvert.SplitAttributes split = Dcm4cheConvert.extractFmiFromDataset(dataset);
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (final DicomOutputStream out = new DicomOutputStream(bytes, UID.ExplicitVRLittleEndian)) {
            out.writeDataset(split.fmi, split.onlyDataset);
        }

        try (final DicomInputStream in = new DicomInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            final Attributes readFmi = in.readFileMetaInformation();
            final Attributes readDataset = in.readDataset();
            assertEquals("SCANNER_1_0", readFmi.getString(Tag.ImplementationVersionName));
            assertEquals("CONSOLE", readFmi.getString(Tag.SourceApplicationEntityTitle));
            assertFalse(readFmi.contains(Tag.SpecificCharacterSet));
            assertArrayEquals(new String[] {"GB18030"}, readDataset.getStrings(Tag.SpecificCharacterSet));
            assertEquals(CHINESE_DESCRIPTION, readDataset.getString(Tag.StudyDescription));
        }
    }

    @Test
    public void mergeIntoADatasetWhoseCharacterSetContainsAsciiIsAPlainMerge() {
        for (final String characterSet : new String[] {"ISO_IR 100", "ISO_IR 192"}) {
            final Attributes dataset = dataset(characterSet, "Müller head scan");
            final Attributes plain = new Attributes(dataset);
            final Attributes fmi = fmiFor(dataset);
            plain.addAll(fmi);

            Dcm4cheConvert.mergeFileMetaInformation(dataset, fmi, UID.ExplicitVRLittleEndian);

            assertEquals(characterSet, plain, dataset);
        }
    }

    /**
     * Through mizer as XNAT uses it: read with {@link DicomObjectFactory#newInstance(java.io.InputStream)}, which
     * merges the meta group in, then {@link DicomObjectI#write(java.io.OutputStream)}, which splits it out to write
     * and merges it back afterwards. Both merges used to be a plain {@code addAll} and threw for GB18030.
     */
    @Test
    public void gb18030InstanceRoundTripsThroughMizer() throws Exception {
        final Attributes dataset = dataset("GB18030", CHINESE_DESCRIPTION);
        final ByteArrayOutputStream file = new ByteArrayOutputStream();
        try (final DicomOutputStream out = new DicomOutputStream(file, UID.ExplicitVRLittleEndian)) {
            out.writeDataset(fmiFor(dataset), dataset);
        }

        final DicomObjectI object = DicomObjectFactory.newInstance(new ByteArrayInputStream(file.toByteArray()));
        assertEquals("SCANNER_1_0", object.getString(Tag.ImplementationVersionName));
        assertEquals(CHINESE_DESCRIPTION, object.getString(Tag.StudyDescription));

        final ByteArrayOutputStream written = new ByteArrayOutputStream();
        object.write(written);

        // The meta group is back in the object after the write, for whatever processing follows.
        assertEquals("SCANNER_1_0", object.getAttributes().getString(Tag.ImplementationVersionName));
        assertEquals(SOP_INSTANCE_UID, object.getAttributes().getString(Tag.MediaStorageSOPInstanceUID));

        try (final DicomInputStream in = new DicomInputStream(new ByteArrayInputStream(written.toByteArray()))) {
            final Attributes readFmi = in.readFileMetaInformation();
            final Attributes readDataset = in.readDataset();
            assertEquals("SCANNER_1_0", readFmi.getString(Tag.ImplementationVersionName));
            assertFalse(readFmi.contains(Tag.SpecificCharacterSet));
            assertArrayEquals(new String[] {"GB18030"}, readDataset.getStrings(Tag.SpecificCharacterSet));
            assertEquals(CHINESE_DESCRIPTION, readDataset.getString(Tag.StudyDescription));
        }
    }
}
