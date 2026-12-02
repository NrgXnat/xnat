/*
 * web: org.nrg.xnat.archive.AnonymizedDicomListener
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.archive;

import org.dcm4che3.data.Tag;
import org.nrg.dicom.mizer.objects.DicomObjectI;
import org.nrg.xnat.helpers.prearchive.SessionData;

import java.util.Map;

/**
 * Told about each DICOM instance {@link GradualDicomImporter} stores, with the header as it was received and the
 * header as it was stored. Implemented by a Spring bean, in XNAT or in a plugin; the importer finds every bean of
 * this type. A listener is how code that knows an instance by the identifiers it arrived with, such as its Study
 * and Series Instance UIDs, learns what an anonymization script turned them into.
 * <p>
 * A listener observes. It cannot reject the instance, and it must not change anything it is given.
 * <p>
 * What it covers is the scripts that run as an instance is received: the site-wide script and a script sent with the
 * request. A project's own anonymization script runs later, when the session is archived, renamed or moved, and may
 * change the identifiers again; no listener is told of that. Only {@link GradualDicomImporter} calls listeners, which
 * is every instance received over DICOM, from the inbox, or from an uploaded DICOM archive, and whatever else is
 * imported through that importer: an upload that names it as the import handler, or a plugin that uses it. An upload
 * of a whole session through the session importer does not.
 * <p>
 * One bean is called from every thread that is receiving, at the same time, so an implementation must be thread-safe.
 */
public interface AnonymizedDicomListener {
    /**
     * The elements of the header as it was received that this listener wants in <b>original</b>. The importer keeps
     * only what its listeners ask for, because it keeps it for every instance it receives: by default the three
     * identifiers that say which instance this is.
     * <p>
     * Only top-level elements can be asked for. A tag that names a sequence or encapsulated pixel data is left out,
     * and so is a tag the instance does not have. To read what is inside a sequence of the received instance, or its
     * pixel data, use an archive processor: this interface does not offer them. A private element cannot usefully be
     * asked for by tag, since its tag depends on the block the instance reserved for its creator: a listener that
     * needs private elements asks for everything with {@link #wantsAllOriginalTags()}. The Specific Character Set and
     * the Timezone Offset From UTC are kept whatever is asked for, so that what is kept reads as it arrived.
     * <p>
     * All the listeners of a server are given the same <b>original</b>, which holds what any of them asked for. So a
     * listener may find elements in it that it did not ask for, and must not take one's absence to mean anything.
     * <p>
     * This is not asked with an instance in hand, so the answer must not depend on one. It is asked once for an
     * import where the importer's caller shares one scope across the import, as the DICOM receiver, the DICOM archive
     * upload and the inbox do, and otherwise once for each instance. If it throws or returns null, the importer logs
     * it and keeps nothing on this listener's account; the listener is still called. An empty array asks for nothing.
     *
     * @return The tags wanted. Never null.
     */
    default int[] originalTags() {
        return new int[]{Tag.StudyInstanceUID, Tag.SeriesInstanceUID, Tag.SOPInstanceUID};
    }

    /**
     * Whether this listener wants every top-level element of the header as it was received, in place of the ones
     * {@link #originalTags()} names. That costs a copy of all of them for every instance received, and hands every
     * listener of the server the whole top-level header before any script has removed anything from it, so it is
     * something a listener says outright here: no answer from {@link #originalTags()} means it. Sequences and
     * encapsulated pixel data are left out all the same.
     * <p>
     * Asked when {@link #originalTags()} is, and under the same rules: if it throws, the importer logs it and takes
     * the answer to be no.
     *
     * @return True to be given every top-level element. False unless overridden.
     */
    default boolean wantsAllOriginalTags() {
        return false;
    }

    /**
     * Called once each time a received instance has been stored, after the site-wide script and any script sent with
     * the request have run on it and the file is in place. An instance sent again is stored again, and the listener is
     * called again. It is not called for an instance a script or an archive processor rejected, or one that failed to
     * import.
     * <p>
     * It is also called when no script ran, with <b>scriptApplied</b> false. That flag counts only the site-wide
     * script and a script sent with the request. An archive processor can change an instance too, with a script of
     * its own or a study remapping, and the flag stays false. A listener that needs to know whether an identifier
     * changed compares it in the two headers.
     * <p>
     * Both objects are for reading header elements only. Either may be partial: when the importer expects no script
     * it reads no further than the elements its identifier needs to place the instance, which with the identifiers
     * XNAT provides include the Study and Series Instance UIDs. <b>original</b> holds only the top-level elements
     * the listeners asked for with {@link #originalTags()} or {@link #wantsAllOriginalTags()}, and never a sequence or
     * encapsulated pixel data.
     * <b>anonymized</b> is not narrowed in that way: it has every element that was read, with its sequences, and when it was
     * read back from the stored file it stops before the pixel data and has no bulk data elements. So an element
     * that is in <b>anonymized</b> and not in <b>original</b> was not necessarily added: it may not have been asked
     * for, or be a sequence. An element that is in <b>original</b> and not in <b>anonymized</b> was removed by a
     * script or a processor, unless it is a bulk data element or lies past the end of a partial header.
     * <p>
     * Bulk data such as pixel data is not loaded, and must not be read through these objects: by the time of the call
     * the importer has released what it refers to. Neither object may be kept after the call returns.
     * <p>
     * The call is made on the thread that received the instance, so a slow listener slows the import. Anything a
     * listener throws is logged and otherwise ignored: the instance is already stored.
     * <p>
     * A stored instance goes unreported in these cases. The importer logs each of them but the last:
     * <ul>
     * <li>When a script had to be applied to the file after it was written, the stored header is read back from the
     * file. If that read fails there is nothing to report, and the error logged names the instance.</li>
     * <li>If the received header cannot be copied, no listener is told about the instance.</li>
     * <li>If the listener beans cannot be looked up, such as when one of them cannot be created, no listener is told
     * about any instance of that import.</li>
     * <li>If a listener throws {@link InterruptedException}, the listeners after it are not called.</li>
     * <li>If a listener fails with an error of the JVM itself, such as {@link OutOfMemoryError}, the listeners after
     * it are not called and the error goes on to the importer's caller.</li>
     * </ul>
     *
     * @param original      The elements of the header as it was received, before any archive processor or script,
     *                      that the listeners asked for with {@link #originalTags()} or
     *                      {@link #wantsAllOriginalTags()}. Read-only.
     * @param anonymized    The header as it was stored. When <b>scriptApplied</b> is false, the elements it shares
     *                      with <b>original</b> differ by what an archive processor changed and by the sender's AE
     *                      title, which the importer records in the file meta information. One difference from the
     *                      file: when the site compresses large instances as they are stored, the file's transfer
     *                      syntax may be the compressed one while this header, unless it was read back from the file,
     *                      still names the one the instance was written in.
     * @param scriptApplied Whether at least one anonymization script ran on the instance.
     * @param session       The prearchive or direct-archive session the instance was stored in. Not to be changed.
     * @param parameters    The parameters of the import request. Read-only.
     *
     * @throws Exception When the listener fails. The importer logs it and carries on.
     */
    void afterAnonymization(DicomObjectI original, DicomObjectI anonymized, boolean scriptApplied,
                            SessionData session, Map<String, Object> parameters) throws Exception;
}
