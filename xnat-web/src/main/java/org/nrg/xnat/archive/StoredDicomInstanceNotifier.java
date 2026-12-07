/*
 * web: org.nrg.xnat.archive.StoredDicomInstanceNotifier
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.archive;

import lombok.extern.slf4j.Slf4j;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.BulkData;
import org.dcm4che3.data.Fragments;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.BulkDataDescriptor;
import org.dcm4che3.util.TagUtils;
import org.nrg.dicom.mizer.objects.DicomObjectFactory;
import org.nrg.dicom.mizer.objects.DicomObjectI;
import org.nrg.xnat.helpers.prearchive.SessionData;
import org.springframework.aop.support.AopUtils;

import java.io.File;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Tells the {@link StoredDicomInstanceListener}s about one received instance: it keeps the header as it arrived and,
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
final class StoredDicomInstanceNotifier {
    private final List<StoredDicomInstanceListener> _listeners;
    private final FailureLog                    _failures;
    private final ReceivedTags                  _receivedTags;

    /** Null when there is nothing to tell: no listener, a header that could not be kept, or a failed read-back. */
    private DicomObjectI _received;
    private String       _receivedStudy;
    private String       _receivedSeries;
    private String       _receivedInstance;
    private DicomObjectI _readBack;

    /**
     * @param listeners        The listeners to tell.
     * @param failures         Where the listeners' failures are logged. The importer shares one among all its
     *                         notifiers for as long as the server runs, so a listener that fails for every
     *                         instance leaves a stack trace an hour and a line per instance, however the instances
     *                         were handed to the importer.
     * @param receivedTags     What the listeners want of the received header, worked out once for the import with
     *                         {@link ReceivedTags#of}.
     */
    StoredDicomInstanceNotifier(final Collection<? extends StoredDicomInstanceListener> listeners, final FailureLog failures, final ReceivedTags receivedTags) {
        _listeners = listeners == null ? Collections.emptyList() : List.copyOf(listeners);
        _failures = failures;
        _receivedTags = receivedTags;
    }

    /**
     * What the listeners of one import want kept of each received header: the tags any of them asked for.
     */
    static final class ReceivedTags {
        private final int[] _tags;

        private ReceivedTags(final int[] tags) {
            _tags = tags;
        }

        /**
         * Asks each listener what it wants. A listener that fails to answer is logged and adds nothing; it is still
         * called for each instance, with what the others asked for.
         */
        static ReceivedTags of(final Collection<? extends StoredDicomInstanceListener> listeners, final FailureLog failures) {
            // Always: without them the strings kept could not be decoded, nor the dates and times read, the way
            // they arrived.
            final Set<Integer> tags = new TreeSet<>(Arrays.asList(Tag.SpecificCharacterSet, Tag.TimezoneOffsetFromUTC));
            if (listeners != null) {
                for (final StoredDicomInstanceListener listener : listeners) {
                    try {
                        final int[] wanted = listener.receivedTags();
                        if (wanted == null) {
                            throw new IllegalStateException("receivedTags() returned null");
                        }
                        for (final int tag : wanted) {
                            // A private element's tag means whatever the creator that reserved its block in one
                            // instance says it means: kept by tag, it would be read as another vendor's in the next.
                            if (!TagUtils.isPrivateGroup(tag)) {
                                tags.add(tag);
                            }
                        }
                    } catch (Throwable e) {
                        if (e instanceof InterruptedException) {
                            Thread.currentThread().interrupt();
                        }
                        // Whatever it is, as for a listener that fails when it is told: one written in another
                        // language can throw a checked exception here, and none of this may stop an import.
                        rethrowIfJvmError(e);
                        final String name = nameOf(listener);
                        failures.error(log, name + ".receivedTags", e,
                                       "The listener {} could not say which elements of a received header it wants, so none is kept on its account",
                                       name);
                    }
                }
            }
            return new ReceivedTags(tags.stream().mapToInt(Integer::intValue).toArray());
        }
    }

    /**
     * Keeps the header as it was received. Called right after the read, before any archive processor: processors and
     * scripts change the importer's dataset in place.
     * <p>
     * Only the top-level elements the listeners asked for are kept, and never a sequence, pixel data or other bulk data.
     * Copying a sequence copies every item in it, which for an enhanced multi-frame object is an item tree per frame,
     * for every instance received. The elements kept share their values with the dataset, so bulk data it references
     * is not duplicated either.
     * <p>
     * If the copy fails, no listener is told about this instance. The import carries on: a listener observes, and
     * must not be a reason an instance is refused.
     *
     * @param received The dataset the read produced.
     */
    void keepReceived(final Attributes received) {
        if (_listeners.isEmpty()) {
            return;
        }
        try {
            // Kept here, not read from the copy: the listeners may not have asked for them, and the log of a failed
            // read-back has to say which instance it was.
            _receivedStudy = received.getString(Tag.StudyInstanceUID);
            _receivedSeries = received.getString(Tag.SeriesInstanceUID);
            _receivedInstance = received.getString(Tag.SOPInstanceUID);
            final Attributes copy = new Attributes(received.bigEndian(), _receivedTags._tags.length);
            for (final int tag : _receivedTags._tags) {
                if (received.contains(tag)) {
                    keep(copy, tag, received.getVR(tag), received.getValue(tag));
                }
            }
            // A listener observes. Reading still works on a read-only dataset; a change fails in the listener.
            copy.setReadOnly();
            _received = new DicomObjectFactory.MizerDicomObject(copy);
        } catch (Throwable e) {
            rethrowIfJvmError(e);
            log.error("Unable to keep the header of an instance as it was received, so no listener is told about it", e);
        }
    }

    private static void keep(final Attributes copy, final int tag, final VR vr, final Object value) {
        // Not bulk data either, in any form. Encapsulated pixel data's fragments are a list the copy would share with
        // the dataset, and marking the copy read-only would close that list to the importer as well. Spooled, bulk
        // data is a reference into a file that is gone by the time a listener could follow it. And a partial read
        // loads what bulk data lies before its last tag, such as a palette's lookup tables or an overlay, as plain
        // bytes, so the value's type does not tell: the tag does, by the list dcm4che spools from.
        if (vr != VR.SQ && !(value instanceof Fragments) && !(value instanceof BulkData)
            && !BulkDataDescriptor.DEFAULT.isBulkData(Collections.emptyList(), null, tag, vr, 0)) {
            copy.setValue(tag, vr, value);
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
        if (_received == null) {
            return;
        }
        try {
            _readBack = new DicomObjectFactory.MizerDicomObject(stored, Tag.PixelData);
        } catch (Throwable e) {
            rethrowIfJvmError(e);
            _received = null;
            // By the identifiers it arrived with, though a script may have been there to remove them: there is no
            // stored header to name it by, and without them nobody could tell which instance no listener heard of.
            log.error("Unable to read back the header of {} after anonymizing it, so no listener is told about the instance received as study {}, series {}, SOP instance {}",
                      stored, _receivedStudy, _receivedSeries, _receivedInstance, e);
        }
    }

    /**
     * Tells every listener the instance was stored. One listener failing does not stop the others, and none of them
     * can fail the import: the instance is stored by now, and a failure reported to the sender would have it sent
     * again. That holds for an {@link Error} too, such as a class a plugin's listener cannot load or a stack it
     * overflowed. Only the JVM's own failures, such as running out of memory, are let through.
     * <p>
     * Every failure of a listener is logged in a line that names the instance by the identifiers it was stored under,
     * and with its stack trace as often as {@link FailureLog} allows. A listener that is interrupted ends the round:
     * the thread is being asked to stop, so the rest are not called and the interrupt is left set for the caller.
     *
     * @param written       The dataset the importer wrote, which is marked read-only here and so must not be
     *                      changed afterwards. Ignored when {@link #readBack} read the stored header.
     * @param scriptApplied Whether at least one anonymization script ran on the instance.
     * @param session       The session the instance was stored in.
     * @param parameters    The parameters of the import request.
     */
    void stored(final Attributes written, final boolean scriptApplied, final SessionData session, final Map<String, Object> parameters) {
        if (_received == null) {
            return;
        }
        final DicomObjectI storedHeader = _readBack != null ? _readBack : new DicomObjectFactory.MizerDicomObject(written);
        final Map<String, Object> readOnly = Collections.unmodifiableMap(parameters);
        try {
            // Read-only like the received header: every listener is given this one object, so a change one of them made
            // would be what the next one read. The importer is done with the dataset by now.
            storedHeader.getAttributes().setReadOnly();
            for (final StoredDicomInstanceListener listener : _listeners) {
                try {
                    listener.instanceStored(_received, storedHeader, scriptApplied, session, readOnly);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    log.warn("Interrupted in the listener {} for an instance stored in session {} of project {}, so the listeners after it are not told",
                             nameOf(listener), session.getName(), session.getProject());
                    break;
                } catch (Throwable e) {
                    rethrowIfJvmError(e);
                    final String name = nameOf(listener);
                    _failures.error(log, name + ".instanceStored", e,
                                    "The listener {} failed for the instance stored as {} in session {} of project {}",
                                    name, storedAs(storedHeader), session.getName(), session.getProject());
                }
            }
        } finally {
            if (_readBack != null) {
                _readBack.releaseScratchFiles();
            }
        }
    }

    /**
     * Lets an error of the JVM itself, such as running out of memory, go on to the importer's caller. A stack overflow
     * is the listener's own, and is not one of them.
     */
    private static void rethrowIfJvmError(final Throwable e) {
        if (e instanceof VirtualMachineError && !(e instanceof StackOverflowError)) {
            throw (VirtualMachineError) e;
        }
    }

    /**
     * Names a stored instance for a log line, by the identifiers it has after anonymization: those are what it can be
     * found by in the archive, and the ones it arrived with may be what a script was there to remove.
     */
    static String storedAs(final DicomObjectI storedHeader) {
        try {
            return String.format("series %s, SOP instance %s", storedHeader.getString(Tag.SeriesInstanceUID), storedHeader.getString(Tag.SOPInstanceUID));
        } catch (Throwable e) {
            // Naming the instance must not be what loses the line about the listener.
            rethrowIfJvmError(e);
            return "an instance whose identifiers could not be read";
        }
    }

    /**
     * Names a listener for a log line by the class that was written, not by the proxy Spring may have wrapped it in:
     * proxies of the same interfaces share one class, whose name says nothing.
     */
    static String nameOf(final StoredDicomInstanceListener listener) {
        try {
            return AopUtils.getTargetClass(listener).getName();
        } catch (Throwable e) {
            rethrowIfJvmError(e);
            return listener.getClass().getName();
        }
    }

    /**
     * Logs what goes wrong with listeners. Every failure gets a line. The stack trace goes with the first failure of
     * a kind and then at most once an hour: a listener can fail for every instance of a large retrieve, and a trace
     * for each would bury the log. A kind is the source, the exception's class and its root cause's class, and the
     * line without a trace names the root cause, so a listener that starts failing for another reason shows it at
     * once. The hour is there so that a failure that goes on for days still has a trace in whatever log is kept.
     * <p>
     * One is shared for as long as the server runs. Sharing it for one import scope would not do: a caller that sets
     * no scope gets a scope, and so a trace, for every instance.
     */
    static final class FailureLog {
        private static final long TRACE_EVERY_NANOS = TimeUnit.HOURS.toNanos(1);

        private final ConcurrentMap<String, Long> _lastTraced = new ConcurrentHashMap<>();
        private final LongSupplier                _nanoClock;

        FailureLog() {
            this(System::nanoTime);
        }

        FailureLog(final LongSupplier nanoClock) {
            _nanoClock = nanoClock;
        }

        /**
         * @param logger  The logger of the class reporting the failure.
         * @param source  What failed and where, such as a listener's class name and the method that threw: two
         *                methods of one listener that fail alike must not take each other's stack trace.
         * @param failure What it threw.
         * @param message What happened, as a logging pattern with no closing period.
         * @param args    The pattern's arguments.
         */
        void error(final org.slf4j.Logger logger, final String source, final Throwable failure, final String message, final Object... args) {
            final Object[] andLast = Arrays.copyOf(args, args.length + 1);
            try {
                final Throwable root = rootOf(failure);
                final String    kind = source + ":" + failure.getClass().getName() + (root == failure ? "" : ">" + root.getClass().getName());
                if (traceDue(kind)) {
                    andLast[args.length] = failure;
                    logger.error(message + ". Failures of this kind are logged without the stack trace for the next hour", andLast);
                } else {
                    andLast[args.length] = describe(failure);
                    logger.error(message + ": {}", andLast);
                }
            } catch (Throwable unreadable) {
                // An exception can fail when asked for its cause or its message, and with an Error as readily as
                // with an exception. Every caller is in a catch block that must not throw, so the failure is logged
                // by its class, which cannot. Only the JVM's own errors go on, as from a listener.
                rethrowIfJvmError(unreadable);
                andLast[args.length] = failure.getClass().getName() + ", which could not be described";
                logger.error(message + ": {}", andLast);
            }
        }

        /** The kinds of failure that have been logged with a stack trace. */
        Set<String> traced() {
            return _lastTraced.keySet();
        }

        private boolean traceDue(final String kind) {
            final long      now = _nanoClock.getAsLong();
            final boolean[] due = {false};
            _lastTraced.compute(kind, (key, last) -> {
                if (last == null || now - last >= TRACE_EVERY_NANOS) {
                    due[0] = true;
                    return now;
                }
                return last;
            });
            return due[0];
        }

        /** The failure in one line, with the root cause when it has one: a wrapper's own message rarely says why. */
        static String describe(final Throwable failure) {
            final Throwable root = rootOf(failure);
            return root == failure ? String.valueOf(failure) : failure + ", caused by " + root;
        }

        private static Throwable rootOf(final Throwable failure) {
            Throwable root = failure;
            // Bounded: a chain of causes can be made to loop.
            for (int depth = 0; depth < 32 && root.getCause() != null && root.getCause() != root; depth++) {
                root = root.getCause();
            }
            return root;
        }
    }
}
