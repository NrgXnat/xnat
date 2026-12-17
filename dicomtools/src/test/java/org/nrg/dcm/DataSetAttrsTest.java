/*
 * DicomDB: org.nrg.dcm.DataSetAttrsTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2017, Washington University School of Medicine
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */
package org.nrg.dcm;

import com.google.common.collect.Sets;
import org.dcm4che3.data.Tag;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.nrg.attr.ConversionFailureException;
import org.nrg.util.FileURIOpener;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;

public class DataSetAttrsTest {
    // Tests based on the sample1 dataset, with each file gzipped
    private static final String DICOM_RESOURCE = "dicom/1.MR.head_DHead.4.1.20061214.091206.156000.1632817982.dcm.gz";

    private static final DicomAttributeIndex SEQUENCE_NAME = new FixedDicomAttributeIndex(Tag.SequenceName);
    private static final DicomAttributeIndex ACQUISITION_DATE = new FixedDicomAttributeIndex(Tag.AcquisitionDate);
    private static final DicomAttributeIndex ACQUISITION_TIME = new FixedDicomAttributeIndex(Tag.AcquisitionTime);
    private static final DicomAttributeIndex OPERATORS_NAME = new FixedDicomAttributeIndex(Tag.OperatorsName);

    private static final String sequenceName = "*tfl3d1_ns";

    /** Carries a private block on each side of the pixel data. */
    private static final String AFTER_PIXEL_DATA_RESOURCE = "dataSetAttrs/tagAfterPixelData.dcm";

    /** A sequence at a low tag holding a private tag far above it. */
    private static final String NESTED_RESOURCE = "dataSetAttrs/tagNestedInSequence.dcm";

    private static final DicomAttributeIndex BEFORE_PIXEL_DATA = new FixedDicomAttributeIndex(0x00191050);
    private static final DicomAttributeIndex AFTER_PIXEL_DATA  = new FixedDicomAttributeIndex(0xF2151050);

    /**
     * A copy of what the DICOM restructurer asks for (org.nrg.dcm.Restructurer.ALL_KEYS in xnat-web, which this
     * module cannot see). RestructurerTest covers the real set end to end.
     */
    private static final Set<DicomAttributeIndex> RESTRUCTURER_KEYS = Sets.newHashSet(
            NamedAttributes.StudyInstanceUID, NamedAttributes.Modality, NamedAttributes.SeriesNumber,
            NamedAttributes.PatientID, new FixedDicomAttributeIndex(Tag.StudyID), NamedAttributes.SeriesInstanceUID,
            NamedAttributes.SeriesDescription, NamedAttributes.TransferSyntaxUID);

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    /**
     * Writes a file that starts the way an Analyze 7.5 or NIfTI header does: a little-endian int32 giving the
     * header size. Read as implicit VR little endian, that int is a tag in a group far above (0020,0011).
     */
    static File writeHeaderFile(final File folder, final String name, final int headerSize) throws IOException {
        final ByteBuffer header = ByteBuffer.allocate(headerSize).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(headerSize);
        final File file = new File(folder, name);
        Files.write(file.toPath(), header.array());
        return file;
    }

    /**
     * An Analyze or NIfTI-1 header (size 348) is not DICOM. Read as implicit VR it parses as junk elements, and a
     * read that goes as far as the pixel data runs into their pseudo-lengths and fails.
     */
    @Test
    public final void rejectsAnAnalyzeOrNifti1HeaderAsNotDicom() throws IOException {
        final File header = writeHeaderFile(temporaryFolder.getRoot(), "image.4dfp.hdr", 348);

        assertThrows(IOException.class,
                     () -> DataSetAttrs.create(header.toURI(), RESTRUCTURER_KEYS, FileURIOpener.getInstance()));
    }

    /** The same for a NIfTI-2 header (size 540). */
    @Test
    public final void rejectsANifti2HeaderAsNotDicom() throws IOException {
        final File header = writeHeaderFile(temporaryFolder.getRoot(), "image.nii", 540);

        assertThrows(IOException.class,
                     () -> DataSetAttrs.create(header.toURI(), RESTRUCTURER_KEYS, FileURIOpener.getInstance()));
    }

    /**
     * A file whose first pseudo-tag after its zero background sorts above even the tag before the pixel data --
     * here (7FE1,0000) -- ends the read before any element without error. Taken as an empty object it would be
     * cached with no UIDs, so it is refused.
     */
    @Test
    public final void rejectsAFileThatEndsTheReadBeforeAnyElement() throws IOException {
        final ByteBuffer image = ByteBuffer.allocate(200 + 4 + 64).order(ByteOrder.LITTLE_ENDIAN);
        image.position(200);    // zero background
        image.putShort((short) 0x7FE1).putShort((short) 0x0000);
        final File file = new File(temporaryFolder.getRoot(), "image.4dfp.img");
        Files.write(file.toPath(), image.array());

        assertThrows(IOException.class,
                     () -> DataSetAttrs.create(file.toURI(), RESTRUCTURER_KEYS, FileURIOpener.getInstance()));
    }

    /**
     * Writes an int16 little-endian Analyze/4dfp image: a zero background, then the voxel pair 1,1 -- bytes
     * 01 00 01 00, which read as implicit VR make the tag (0001,0001) -- then signal. That pseudo-tag sorts inside
     * a narrow window, so a read stopping at (0020,0011) parses a junk element and returns it without error.
     */
    static File writeAnalyzeImage(final File folder, final String name) throws IOException {
        final ByteBuffer image = ByteBuffer.allocate(2 * (1000 + 4 + 64000)).order(ByteOrder.LITTLE_ENDIAN);
        for (int voxel = 0; voxel < 1000; voxel++) {
            image.putShort((short) 0);
        }
        image.putShort((short) 1).putShort((short) 1).putShort((short) 0).putShort((short) 0);
        for (int voxel = 0; voxel < 64000; voxel++) {
            image.putShort((short) (200 + (voxel * 37) % 800));
        }
        final File file = new File(folder, name);
        Files.write(file.toPath(), image.array());
        return file;
    }

    /**
     * An image whose leading voxels parse as low tags is not taken for DICOM either. A window reaching the pixel
     * data runs into the image's huge pseudo-lengths and fails, as it did before the window was narrowed.
     */
    @Test
    public final void rejectsAnAnalyzeImageWhoseLeadingVoxelsParseAsLowTags() throws IOException {
        final File image = writeAnalyzeImage(temporaryFolder.getRoot(), "image.4dfp.img");

        assertThrows(IOException.class,
                     () -> DataSetAttrs.create(image.toURI(), RESTRUCTURER_KEYS, FileURIOpener.getInstance()));
    }

    /** A real DICOM object read for the restructurer's attributes still yields them. */
    @Test
    public final void readsADicomObjectThroughTheRestructurersWindow()
            throws IOException, ConversionFailureException, URISyntaxException {
        final URL url = getClass().getClassLoader().getResource(DICOM_RESOURCE);
        assertNotNull(url);

        final DataSetAttrs dsa = DataSetAttrs.create(url.toURI(), RESTRUCTURER_KEYS, FileURIOpener.getInstance());

        assertNotNull(dsa.get(NamedAttributes.StudyInstanceUID));
    }

    @Test
    public final void testDataSetAttrsFileSetOfInteger() throws IOException,URISyntaxException {
        Set<DicomAttributeIndex> attrs = Sets.newHashSet();
        attrs.add(SEQUENCE_NAME);
        attrs.add(ACQUISITION_DATE);
        attrs.add(ACQUISITION_TIME);
        attrs.add(OPERATORS_NAME);

        final URL url = getClass().getClassLoader().getResource(DICOM_RESOURCE);
        assertNotNull(url);

        final DataSetAttrs dsa = DataSetAttrs.create(url.toURI(), attrs, FileURIOpener.getInstance());
        assertNotNull(dsa);
    }

    @Test
    public final void testGet() throws IOException,ConversionFailureException,URISyntaxException {
        Set<DicomAttributeIndex> attrs = Sets.newHashSet();
        DataSetAttrs dsa;

        attrs.add(SEQUENCE_NAME);

        // test some values without conversions,
        // and at least one value of each type requiring conversion
        final URL url = getClass().getClassLoader().getResource(DICOM_RESOURCE);
        assertNotNull(url);

        dsa = DataSetAttrs.create(url.toURI(), attrs, FileURIOpener.getInstance());
        assertNotNull(dsa);
        assertEquals(sequenceName, dsa.get(SEQUENCE_NAME));
    }

    /**
     * A private group &gt;= 0x8000 sorts after the pixel data, so an index pointing at one is only readable if the
     * window reaches past it. Without that the attribute comes back empty with no error.
     */
    @Test
    public final void readsAnAttributeThatSortsAfterThePixelData()
            throws IOException, ConversionFailureException, URISyntaxException {
        final Set<DicomAttributeIndex> attrs = Sets.newHashSet(BEFORE_PIXEL_DATA, AFTER_PIXEL_DATA);

        final URL url = getClass().getClassLoader().getResource(AFTER_PIXEL_DATA_RESOURCE);
        assertNotNull(url);
        final DataSetAttrs dsa = DataSetAttrs.create(url.toURI(), attrs, FileURIOpener.getInstance());

        assertEquals("before pixel data", dsa.get(BEFORE_PIXEL_DATA));
        assertEquals("after pixel data", dsa.get(AFTER_PIXEL_DATA));
    }

    /**
     * Attributes that all sit low do not narrow the window below the tag before the pixel data: a read that stops
     * early lets non-DICOM files through as objects with no UIDs.
     */
    @Test
    public final void neverReadsShortOfThePixelData() {
        // SequenceName (0018,0024) is the highest of the three, and well below the pixel data.
        assertEquals(Tag.PixelData - 1,
                     DataSetAttrs.stopTagFor(Sets.newHashSet(SEQUENCE_NAME, ACQUISITION_DATE, OPERATORS_NAME)));
    }

    /**
     * An index that does not know its own bound reports the tag before the pixel data, which is where the read
     * always stopped -- so one such index in the set keeps the window open for all of them.
     */
    @Test
    public final void keepsTheOldWindowForAnIndexThatDoesNotKnowItsBound() {
        final DicomAttributeIndex unbounded = new DicomAttributeIndex() {
            public String getAttributeName(final org.dcm4che3.data.Attributes attributes) { return "unbounded"; }
            public String getColumnName() { return "unbounded"; }
            public Integer[] getPath(final org.dcm4che3.data.Attributes context) { return new Integer[0]; }
            public String getString(final org.dcm4che3.data.Attributes attributes) { return null; }
            public String getString(final org.dcm4che3.data.Attributes attributes, final String defaultValue) { return defaultValue; }
            public String[] getStrings(final org.dcm4che3.data.Attributes attributes) { return new String[0]; }
        };

        assertEquals(Tag.PixelData - 1, unbounded.getMaxTag());
        assertEquals(Tag.PixelData - 1, DataSetAttrs.stopTagFor(Sets.newHashSet(SEQUENCE_NAME, unbounded)));
    }

    /**
     * The caller adds one to get an exclusive stop tag, so a bound of 0xFFFFFFFF would wrap to 0 and dcm4che
     * would stop at the first element -- every file empty. A DICOM mapping can name that tag: parseDicomTag
     * accepts the whole unsigned range.
     */
    @Test
    public final void doesNotLetTheStopTagWrapToZero() {
        final DicomAttributeIndex highest = new FixedDicomAttributeIndex(0xFFFFFFFF);

        final int stopTag = DataSetAttrs.stopTagFor(Sets.newHashSet(highest));

        assertEquals("stepped back so the exclusive stop tag cannot wrap", 0xFFFFFFFE, stopTag);
        assertEquals("and that exclusive stop tag reads to the end", -1, stopTag + 1);
    }

    /**
     * The bound for a nested index is the sequence it enters, not the tag inside it -- and that is enough,
     * because reading a sequence element brings its items with it whatever the stop tag says. This is the
     * assertion that makes the narrower bound safe rather than merely smaller.
     */
    @Test
    public final void reachesANestedAttributeFromItsSequencesBound() throws Exception {
        final DicomAttributeIndex nested =
                new FixedDicomAttributeIndex("nested", Tag.ReferencedImageSequence, 0, 0xF2151050);

        assertEquals("bounded at the sequence, not the tag within it",
                     Tag.ReferencedImageSequence, nested.getMaxTag());

        final URL url = getClass().getClassLoader().getResource(NESTED_RESOURCE);
        assertNotNull(url);
        final DataSetAttrs dsa = DataSetAttrs.create(url.toURI(), Sets.newHashSet(nested),
                                                    FileURIOpener.getInstance());

        assertEquals("and the value inside the sequence is still found", "deep value", dsa.get(nested));
    }

    /** Asking for nothing reads as far as it always did rather than not at all. */
    @Test
    public final void readsTheOldWindowWhenNothingIsAskedFor() {
        assertEquals(Tag.PixelData - 1, DataSetAttrs.stopTagFor(Sets.newHashSet()));
    }

    /** ... and must move, unsigned, for one that reaches beyond it. */
    @Test
    public final void widensTheWindowForAnAttributeAfterThePixelData() {
        assertEquals(0xF2151050,
                     DataSetAttrs.stopTagFor(Sets.newHashSet(SEQUENCE_NAME, AFTER_PIXEL_DATA)));
    }
}
