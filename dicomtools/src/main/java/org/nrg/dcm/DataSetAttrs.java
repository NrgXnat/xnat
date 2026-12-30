/*
 * DicomDB: org.nrg.dcm.DataSetAttrs
 * XNAT http://www.xnat.org
 * Copyright (c) 2017, Washington University School of Medicine
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */
package org.nrg.dcm;

import com.google.common.collect.Iterables;
import com.google.common.collect.Sets;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.nrg.attr.ConversionFailureException;
import org.nrg.dicomtools.utilities.DicomUtils;
import org.nrg.util.Opener;

import java.io.IOException;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.SortedSet;

/**
 * Manages reading DICOM files and retrieving attribute values.
 *
 * @author Kevin A. Archie &lt;karchie@wustl.edu&gt;
 */
public final class DataSetAttrs implements Iterable<DicomAttributeIndex> {
    private static final Comparator<DicomAttributeIndex> comparator = new DicomAttributeIndex.Comparator();
    private final Attributes attributes;
    private final SortedSet<DicomAttributeIndex> tagSet;

    DataSetAttrs(final Attributes attributes, final Collection<DicomAttributeIndex> indices) {
        this.attributes = attributes;
        this.tagSet = Sets.newTreeSet(comparator);
        tagSet.addAll(indices);
    }

    public static <T> DataSetAttrs create(final T resource,
                                          final Collection<DicomAttributeIndex> tags,
                                          Opener<T> opener) throws IOException {
        final Attributes attributes = DicomUtils.read(opener.open(resource), stopTagFor(tags));
        if (attributes.isEmpty()) {
            // Neither file meta information nor a single element before the stop tag. Not every non-DICOM file
            // fails to parse: one whose first pseudo-tag sorts above the stop tag ends the read before any
            // element. Taking that as an empty object would cache the file with no UIDs at all, so it is refused
            // the way a read error is.
            throw new IOException("no DICOM attributes read from " + resource + "; not a DICOM object");
        }
        return new DataSetAttrs(attributes, tags);
    }

    /**
     * The largest bound this can return. A caller turns the bound into an exclusive stop tag by adding one, and
     * one more than 0xFFFFFFFF is zero -- which dcm4che reads as "stop at the first element", so every file would
     * come back empty. Only a DICOM mapping can name a tag that high, since parseDicomTag accepts the whole
     * unsigned range, and (FFFF,FFFF) is not a legal tag in any case. Capping here reads to the end of the
     * object instead.
     */
    private static final int HIGHEST_STOP_TAG = 0xFFFFFFFE;

    /**
     * How far to read for these indices: the last tag any of them may ask for, but never short of the tag before
     * the pixel data.
     * <p>
     * An index may point at a tag sorting after the pixel data -- a private group &gt;= 0x8000, for instance -- and
     * the read has to reach it or the attribute comes back empty with no error. So the window widens to the
     * highest bound the indices report.
     * <p>
     * It does not narrow below the tag before the pixel data, where the read always stopped. Reading that far is
     * also what turns non-DICOM files away: an Analyze or NIfTI header or image read as implicit VR parses as junk
     * elements with huge lengths, and a read that runs on into them fails, so callers treat the file as not DICOM.
     * A read that stops early can return those junk elements, or none at all, without error, and the file is
     * then cached as an object with no UIDs.
     * <p>
     * For a session builder store the highest bound its indices report is (5200,9230), the per-frame functional
     * groups that DicomAttributes.chain reaches into. That sorts below the pixel data, so the read stops at the
     * floor, as it did before 1.10.2.
     *
     * @param tags the indices the store will query.
     *
     * @return the last tag to read, compared unsigned.
     */
    static int stopTagFor(final Collection<DicomAttributeIndex> tags) {
        int stopTag = Tag.PixelData - 1;
        for (final DicomAttributeIndex index : tags) {
            final int maxTag = index.getMaxTag();
            if (Integer.compareUnsigned(maxTag, stopTag) > 0) {
                stopTag = maxTag;
            }
        }
        return Integer.compareUnsigned(stopTag, HIGHEST_STOP_TAG) > 0 ? HIGHEST_STOP_TAG : stopTag;
    }

    /*
     * (non-Javadoc)
     * @see java.lang.Object#toString()
     */
    public String toString() {
        return super.toString() + Iterables.transform(tagSet,
                dai -> dai.getAttributeName(attributes));
    }

    /**
     * Retrieves the value of the indicated attribute from this data set. Performs
     * conversions for a few selected types: VR TM to xs:time, VR DA to xs:date
     *
     * @param index The index of the attribute for which value is requested
     *
     * @return The value of the specified attribute.
     *
     * @throws ConversionFailureException If the value of the attribute can't be converted.
     */
    public String get(final DicomAttributeIndex index) throws ConversionFailureException {
        return index.getString(attributes);
    }

    /*
     * (non-Javadoc)
     * @see java.lang.Iterable#iterator()
     */
    public Iterator<DicomAttributeIndex> iterator() {
        return Iterables.unmodifiableIterable(tagSet).iterator();
    }
}
