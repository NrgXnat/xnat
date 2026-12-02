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
import org.dcm4che3.data.Fragments;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.VR;
import org.nrg.dicom.mizer.exceptions.MizerException;
import org.nrg.dicom.mizer.objects.DicomObjectFactory;
import org.nrg.dicom.mizer.objects.DicomObjectI;
import org.nrg.xnat.helpers.prearchive.SessionData;

import java.io.File;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tells the {@link AnonymizedDicomListener}s about one received instance: it keeps the header as it arrived and,
 * once the instance is stored, hands every listener that header and the stored one.
 * <p>
 * With no listener it does nothing at all: no copy of the header and no read of the stored file.
 * <p>
 * The importer calls {@link #stored} once it has let go of everything it held for the instance, so a slow listener
 * keeps no file lock and no spooled pixel data.
 * <p>
 * Kept apart from {@link GradualDicomImporter} for the reason {@link ReceivedDicomObject} is: this class can be
 * exercised without a Spring context.
 */
@Slf4j
final class AnonymizedDicomNotifier {
    private final List<AnonymizedDicomListener> _listeners;
    private final Set<String>                   _reportedFailures;

    private DicomObjectI _original;
    private DicomObjectI _readBack;
    private boolean      _readBackFailed;

    AnonymizedDicomNotifier(final Collection<? extends AnonymizedDicomListener> listeners) {
        this(listeners, new HashSet<>());
    }

    /**
     * @param listeners        The listeners to tell.
     * @param reportedFailures The class names of the listeners whose failure has been logged in full. Shared by the
     *                         notifiers of one import, so a listener that fails for every instance of a large
     *                         retrieve leaves one stack trace and then a line per instance.
     */
    AnonymizedDicomNotifier(final Collection<? extends AnonymizedDicomListener> listeners, final Set<String> reportedFailures) {
        _listeners = listeners == null ? Collections.emptyList() : List.copyOf(listeners);
        _reportedFailures = reportedFailures;
    }

    /**
     * Keeps the header as it was received. Called right after the read, before any archive processor: processors and
     * scripts change the importer's dataset in place.
     * <p>
     * Only the top-level elements are kept, and sequences and encapsulated pixel data are left out. Copying a sequence copies every item in it,
     * which for an enhanced multi-frame object is an item tree per frame, for every instance received. The elements
     * kept share their values with the dataset, so bulk data it references is not duplicated either.
     * <p>
     * If the copy fails, no listener is told about this instance. The import carries on: a listener observes, and
     * must not be a reason an instance is refused.
     *
     * @param received The dataset the read produced.
     */
    void keepOriginal(final Attributes received) {
        if (_listeners.isEmpty()) {
            return;
        }
        try {
            final Attributes copy = new Attributes(received.bigEndian(), received.size());
            received.accept((attributes, tag, vr, value) -> {
                // Not encapsulated pixel data either: its fragments are a list the copy would share with the
                // dataset, and marking the copy read-only would close that list to the importer as well.
                if (vr != VR.SQ && !(value instanceof Fragments)) {
                    copy.setValue(tag, vr, value);
                }
                return true;
            }, false);
            // A listener observes. Reading still works on a read-only dataset; a change fails in the listener.
            copy.setReadOnly();
            _original = new DicomObjectFactory.MizerDicomObject(copy);
        } catch (Exception | StackOverflowError e) {
            log.error("Unable to keep the header of an instance as it was received, so no listener is told about it", e);
        }
    }

    /**
     * Reads back the header of an instance a script changed on disk. Only a partial read that turned out to need a
     * script gets here (see {@link GradualDicomImporter}'s anonymizesOnReceive): the importer then holds the header
     * from before the script and nothing from after it. The read stops before the pixel data and loads no bulk data,
     * so it costs the header however large the instance is.
     * <p>
     * Called while the importer still holds the instance's file lock. If the read fails the listeners are not told
     * about this instance, since there is no stored header to give them; the error logged names the instance by the
     * identifiers it arrived with, so what is missing can be found.
     *
     * @param stored The file the script was applied to.
     */
    void readBack(final File stored) {
        if (_original == null) {
            return;
        }
        try {
            _readBack = new DicomObjectFactory.MizerDicomObject(stored, Tag.PixelData);
        } catch (MizerException | RuntimeException | StackOverflowError e) {
            _readBackFailed = true;
            log.error("Unable to read back the header of {} after anonymizing it, so no listener is told about the instance received as study {}, series {}, SOP instance {}",
                      stored, _original.getString(Tag.StudyInstanceUID), _original.getString(Tag.SeriesInstanceUID), _original.getString(Tag.SOPInstanceUID), e);
        }
    }

    /**
     * Tells every listener the instance was stored. One listener failing does not stop the others, and none of them
     * can fail the import: the instance is stored by now, and a failure reported to the sender would have it sent
     * again. That holds for an {@link Error} too, such as a class a plugin's listener cannot load or a stack it
     * overflowed. Only the JVM's own failures, such as running out of memory, are let through.
     * <p>
     * A listener's failure is logged with its stack trace the first time and in one line after that. A listener that
     * is interrupted ends the round: the thread is being asked to stop, so the rest are not called and the interrupt
     * is left set for the caller.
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
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    log.warn("Interrupted in the listener {} for an instance stored in session {} of project {}, so the listeners after it are not told",
                             listener.getClass().getName(), session.getName(), session.getProject());
                    break;
                } catch (Throwable e) {
                    if (e instanceof VirtualMachineError && !(e instanceof StackOverflowError)) {
                        throw (VirtualMachineError) e;
                    }
                    logFailure(listener, session, e);
                }
            }
        } finally {
            if (_readBack != null) {
                _readBack.releaseScratchFiles();
            }
        }
    }

    private void logFailure(final AnonymizedDicomListener listener, final SessionData session, final Throwable failure) {
        final String name = listener.getClass().getName();
        if (_reportedFailures.add(name)) {
            log.error("The listener {} failed for an instance stored in session {} of project {}. If it fails again in this import, only the message is logged",
                      name, session.getName(), session.getProject(), failure);
        } else {
            log.error("The listener {} failed again for an instance stored in session {} of project {}: {}",
                      name, session.getName(), session.getProject(), failure.toString());
        }
    }
}
