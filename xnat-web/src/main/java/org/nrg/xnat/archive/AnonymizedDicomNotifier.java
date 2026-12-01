/*
 * web: org.nrg.xnat.archive.AnonymizedDicomNotifier
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.archive;

import lombok.extern.slf4j.Slf4j;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.io.DicomInputStream;
import org.nrg.dicom.mizer.exceptions.MizerException;
import org.nrg.dicom.mizer.objects.DicomObjectFactory;
import org.nrg.dicom.mizer.objects.DicomObjectI;
import org.nrg.xnat.helpers.prearchive.SessionData;

import java.io.File;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Tells the {@link AnonymizedDicomListener}s about one received instance: it keeps the header as it arrived and,
 * once the instance is stored, hands every listener that header and the stored one.
 * <p>
 * With no listener it does nothing at all: no copy of the header and no read of the stored file.
 * <p>
 * Kept apart from {@link GradualDicomImporter} for the reason {@link ReceivedDicomObject} is: this class can be
 * exercised without a Spring context.
 */
@Slf4j
final class AnonymizedDicomNotifier {
    private final List<AnonymizedDicomListener> _listeners;

    private DicomObjectI _original;
    private DicomObjectI _readBack;
    private boolean      _readBackFailed;

    AnonymizedDicomNotifier(final Collection<? extends AnonymizedDicomListener> listeners) {
        _listeners = listeners == null ? Collections.emptyList() : List.copyOf(listeners);
    }

    /**
     * Keeps the header as it was received. Called right after the read, before any archive processor: processors and
     * scripts change the importer's dataset in place.
     * <p>
     * The copy holds its own elements and shares their values, so bulk data the dataset references is not duplicated.
     *
     * @param received The dataset the read produced.
     */
    void keepOriginal(final Attributes received) {
        if (!_listeners.isEmpty()) {
            final Attributes copy = new Attributes(received);
            // A listener observes. Reading still works on a read-only dataset; a change fails in the listener.
            copy.setReadOnly();
            _original = new DicomObjectFactory.MizerDicomObject(copy);
        }
    }

    /**
     * Reads back the header of an instance a script changed on disk. Only a partial read that turned out to need a
     * script gets here (see {@link GradualDicomImporter}'s anonymizesOnReceive): the importer then holds the header
     * from before the script and nothing from after it. Bulk data is referenced in the file, not loaded.
     * <p>
     * Called while the importer still holds the instance's file lock. If the read fails the listeners are not told
     * about this instance, since there is no stored header to give them; the error logged names the instance by the
     * identifiers it arrived with, so what is missing can be found.
     *
     * @param stored The file the script was applied to.
     */
    void readBack(final File stored) {
        if (_listeners.isEmpty()) {
            return;
        }
        try {
            _readBack = new DicomObjectFactory.MizerDicomObject(stored, DicomInputStream.IncludeBulkData.URI);
        } catch (MizerException | RuntimeException e) {
            _readBackFailed = true;
            log.error("Unable to read back the header of {} after anonymizing it, so no listener is told about the instance received as study {}, series {}, SOP instance {}",
                      stored, _original.getString(Tag.StudyInstanceUID), _original.getString(Tag.SeriesInstanceUID), _original.getString(Tag.SOPInstanceUID), e);
        }
    }

    /**
     * Tells every listener the instance was stored. One listener failing does not stop the others, and none of them
     * can fail the import: the instance is stored by now, and a failure reported to the sender would have it sent
     * again. That holds for an {@link Error} too, such as a class a plugin's listener cannot load. Only the JVM's own
     * failures, such as running out of memory, are let through.
     *
     * @param written       The dataset the importer wrote. Ignored when {@link #readBack} read the stored header.
     * @param scriptApplied Whether at least one anonymization script ran on the instance.
     * @param session       The session the instance was stored in.
     * @param parameters    The parameters of the import request.
     */
    void stored(final Attributes written, final boolean scriptApplied, final SessionData session, final Map<String, Object> parameters) {
        if (_original == null || _readBackFailed) {
            return;
        }
        final DicomObjectI anonymized = _readBack != null ? _readBack : new DicomObjectFactory.MizerDicomObject(written);
        final Map<String, Object> readOnly = Collections.unmodifiableMap(parameters);
        try {
            for (final AnonymizedDicomListener listener : _listeners) {
                try {
                    listener.afterAnonymization(_original, anonymized, scriptApplied, session, readOnly);
                } catch (VirtualMachineError e) {
                    throw e;
                } catch (Throwable e) {
                    log.error("The listener {} failed for an instance stored in session {} of project {}",
                              listener.getClass().getName(), session.getName(), session.getProject(), e);
                }
            }
        } finally {
            if (_readBack != null) {
                // Nothing, unless the read had to spool bulk data it could not reference in the file.
                _readBack.releaseScratchFiles();
            }
        }
    }
}
