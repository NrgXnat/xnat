/*
 * web: org.nrg.xnat.archive.GradualDicomImporter
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.archive;

import com.google.common.base.Objects;
import com.google.common.base.Strings;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.commons.lang3.time.DateUtils;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.io.DicomInputStream;
import org.dcm4che3.util.TagUtils;
import org.nrg.action.ActionException;
import org.nrg.action.ClientException;
import org.nrg.action.ServerException;
import org.nrg.config.entities.Configuration;
import org.nrg.dcm.Decompress;
import org.nrg.dcm.Restructurer;
import org.nrg.dicom.mizer.exceptions.MizerException;
import org.nrg.dicom.mizer.objects.AnonymizationResult;
import org.nrg.dicom.mizer.objects.AnonymizationResultError;
import org.nrg.dicom.mizer.objects.AnonymizationResultReject;
import org.nrg.dicom.mizer.objects.DicomObjectFactory;
import org.nrg.dicom.mizer.objects.DicomObjectI;
import org.nrg.dicom.mizer.service.MizerContext;
import org.nrg.dicom.mizer.service.MizerService;
import org.nrg.framework.constants.PrearchiveCode;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.ArcProject;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.turbine.utils.TurbineUtils;
import org.nrg.xft.db.PoolDBUtils;
import org.nrg.xft.security.UserI;
import org.nrg.xnat.DicomObjectIdentifier;
import org.nrg.xnat.Files;
import org.nrg.xnat.archive.services.DirectArchiveSessionService;
import org.nrg.xnat.entities.ArchiveProcessorInstance;
import org.nrg.xnat.helpers.file.StoredFile;
import org.nrg.xnat.helpers.merge.anonymize.DefaultAnonUtils;
import org.nrg.xnat.helpers.prearchive.DatabaseSession;
import org.nrg.xnat.helpers.prearchive.PrearcDatabase;
import org.nrg.xnat.helpers.prearchive.PrearcDatabase.Either;
import org.nrg.xnat.helpers.prearchive.PrearcUtils;
import org.nrg.xnat.helpers.prearchive.PrearcUtils.SessionFileLockException;
import org.nrg.xnat.helpers.prearchive.SessionData;
import org.nrg.xnat.helpers.prearchive.SessionException;
import org.nrg.xnat.helpers.uri.URIManager;
import org.nrg.xnat.processor.services.ArchiveProcessorInstanceService;
import org.nrg.xnat.processors.ArchiveProcessor;
import org.nrg.xnat.restlet.actions.importer.ImporterHandler;
import org.nrg.xnat.restlet.actions.importer.ImporterHandlerA;
import org.nrg.xnat.restlet.util.FileWriterWrapperI;
import org.nrg.xnat.restlet.util.RequestUtil;
import org.nrg.xnat.services.cache.UserProjectCache;
import org.nrg.xnat.turbine.utils.ArcSpecManager;
import org.restlet.data.Status;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@SuppressWarnings("ThrowFromFinallyBlock")
@Slf4j
@ImporterHandler(handler = ImporterHandlerA.GRADUAL_DICOM_IMPORTER)
public class GradualDicomImporter extends ImporterHandlerA {
    @SuppressWarnings("RedundantThrows")
    public GradualDicomImporter(final Object listenerControl, final UserI user, final FileWriterWrapperI fileWriter, final Map<String, Object> parameters) throws ServerException {
        super(listenerControl, user);
        _user = user;
        _fileWriter = fileWriter;
        _parameters = parameters;
        if (_parameters.containsKey(TSUID_PARAM)) {
            _transferSyntax = (String) _parameters.get(TSUID_PARAM);
        }
        //noinspection unchecked
        _cache = XDAT.getContextService().getBean(UserProjectCache.class);
        _doCustomProcessing = PrearcUtils.parseParam(_parameters, CUSTOM_PROC_PARAM, false);
        _directArchive = PrearcUtils.parseParam(_parameters, DIRECT_ARCHIVE_PARAM, false);
        _directArchiveOverwrite = (String) _parameters.getOrDefault(DIRECT_ARCHIVE_OVERWRITE_PARAM, null);

        // spring beans
        _mizer = XDAT.getContextService().getBeanSafely(MizerService.class);
        _processorInstanceService = XDAT.getContextService().getBeanSafely(ArchiveProcessorInstanceService.class);
        _directArchiveSessionService = XDAT.getContextService().getBeanSafely(DirectArchiveSessionService.class);
        _directArchive &= _directArchiveSessionService != null;
    }

    public static boolean isAutoArchive(Map<String, Object> params) {
        if (params.containsKey(RequestUtil.AA) && (RequestUtil.TRUE.equalsIgnoreCase((String) params.get(RequestUtil.AA)))) {
            return true;
        }
        if (params.containsKey(RequestUtil.AUTO_ARCHIVE) && (RequestUtil.TRUE.equalsIgnoreCase((String) params.get(RequestUtil.AUTO_ARCHIVE)))) {
            return true;
        }
        return false;
    }

    private ImportScope _scope;

    /**
     * Sets the scope this instance's import reads its settings in: the scope of the association, uploaded archive
     * or inbox request the instance belongs to. Without one the import reads its settings for itself.
     */
    public void setScope(final ImportScope scope) {
        _scope = scope;
    }

    /**
     * The session this instance went into, as {@link #call()} returns it. It is set as soon as the session is found or
     * created, so it is there when the instance then fails, and cleared if this importer deletes the session it created.
     *
     * @return The session's URI, or null if the instance failed before it had a session.
     */
    public String getSessionUri() {
        return _sessionUri;
    }

    @Override
    public List<String> call() throws ClientException, ServerException {
        final ImportScope scope = _scope != null ? _scope : new ImportScope();
        try (ImportScope.Binding ignored = scope.bind()) {
            final List<String> imported = importObject();
            // Last, and outside importObject: the instance is in place, its lock is released, and what the read
            // spooled is gone, so a slow listener holds none of it and nothing after this can fail the import.
            if (_tellListeners != null) {
                _tellListeners.run();
            }
            return imported;
        } finally {
            // It holds the dataset and the session, which nothing needs once the listeners are told.
            _tellListeners = null;
        }
    }

    @SuppressWarnings("ResultOfMethodCallIgnored")
    private List<String> importObject() throws ClientException, ServerException {
        final String name = _fileWriter.getName();
        final XnatProjectdata project;
        final DicomObjectIdentifier<XnatProjectdata> dicomObjectIdentifier = getIdentifier();
        // DICOM tags are unsigned, but the identifier's tag set is naturally ordered, so a tag above
        // 0x7FFFFFFF sorts first rather than last and last() would miss it. Both the maximum and the
        // comparison against SeriesDescription therefore have to be unsigned, or the read below stops
        // short of the tag and the identifier finds nothing.
        final int maxIdentifierTag = dicomObjectIdentifier.getTags().stream()
                                                          .max(Integer::compareUnsigned)
                                                          .orElse(Tag.SeriesDescription);
        // The last tag the identifier needs, not a stop tag: dcm4che's stop tag is exclusive, so the read
        // below adds the one. Adding it here as well reserved a slot past the tag we actually want.
        final int lastTag = Integer.compareUnsigned(maxIdentifierTag, Tag.SeriesDescription) > 0
                            ? maxIdentifierTag
                            : Tag.SeriesDescription;
        // A processor running a script with alterPixels stages the redacted pixels in a scratch
        // file of its own and points the dataset at that instead. It is not one of the spool files
        // the read may leave -- those belong to the received object and go when it closes -- so
        // closing it does not delete this. Each round below wraps the dataset afresh, so a
        // registration can be left on any of the wrappers and every one of them has to be released.
        final List<DicomObjectI> processedObjects = new ArrayList<>();
        // Whether a script is going to run on this instance decides how much of a stream to read:
        // everything, so the scripts can run in memory and the instance be written once, or only the
        // identifying header, after which the rest of the stream is copied through unchanged.
        final boolean anonymizeOnReceive = anonymizesOnReceive();
        // A file-backed source -- the inbox hands the importer StoredFiles -- has its pixel data
        // referenced in place instead of copied to the spool. The file outlives the write (inbox
        // cleanup runs after the whole import), and the read still spools when the transfer syntax
        // demands it. With no spool to pay for, a file is always read whole: that finds a file cut
        // short, such as one still being copied into the inbox, before any of it is written, where a
        // partial read would copy it through as far as it goes.
        final File sourceFile = _fileWriter instanceof StoredFile ? ((StoredFile) _fileWriter).getStored() : null;
        try (final ReceivedDicomObject received = ReceivedDicomObject.read(_fileWriter.getInputStream(), _transferSyntax, lastTag, anonymizeOnReceive || sourceFile != null, sourceFile)) {
            log.debug("Read {} of {}", received.isWhole() ? "the whole object" : "the identifying header", name);
            final String transferSyntaxUID = received.getTransferSyntax();
            Attributes dataset = received.getDataset();

            // Before any processor: processors and scripts change the dataset in place.
            final StoredDicomInstanceNotifier notifier = new StoredDicomInstanceNotifier(storedDicomInstanceListeners(), LISTENER_FAILURES, receivedTagsWanted());
            notifier.keepReceived(dataset);

            DicomObjectI dicomObject = new DicomObjectFactory.MizerDicomObject(dataset);
            processedObjects.add(dicomObject);
            if (_doCustomProcessing & !customProcessing(NAME_OF_LOCATION_AT_BEGINNING_AFTER_DICOM_OBJECT_IS_READ, dicomObject, null)) {
                return returnEmptyList();
            }
            dataset = dicomObject.getAttributes();

            log.trace("handling file with query parameters {}", _parameters);
            try {
                // project identifier is expensive, so avoid if possible
                final Attributes datasetForProject = dataset;
                project = getProject(PrearcUtils.identifyProject(_parameters),
                        () -> dicomObjectIdentifier.getProject(datasetForProject));
            } catch (MalformedURLException e1) {
                log.error("unable to parse supplied destination flag", e1);
                throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, e1);
            }

            final SessionData tempSession = new SessionData();
            tempSession.setProject(project == null ? null : project.getId());
            tempSession.setSubject("");
            tempSession.setFolderName("");

            dicomObject = new DicomObjectFactory.MizerDicomObject(dataset);
            processedObjects.add(dicomObject);
            if (_doCustomProcessing & !customProcessing(NAME_OF_LOCATION_AFTER_PROJECT_HAS_BEEN_ASSIGNED, dicomObject, tempSession)) {
                return returnEmptyList();
            }
            dataset = dicomObject.getAttributes();

            if (Strings.isNullOrEmpty(dataset.getString(Tag.SOPClassUID))) {
                throw new ClientException("object " + name + " contains no SOP Class UID");
            }
            if (Strings.isNullOrEmpty(dataset.getString(Tag.SOPInstanceUID))) {
                throw new ClientException("object " + name + " contains no SOP Instance UID");
            }

            final String studyInstanceUID = dataset.getString(Tag.StudyInstanceUID);
            log.trace("Looking for study {} in project {}", studyInstanceUID, null == project ? null : project.getId());

            String sessionLabel = null;
            if (_parameters.containsKey(URIManager.EXPT_LABEL)) {
                sessionLabel = (String) _parameters.get(URIManager.EXPT_LABEL);
                log.trace("using provided experiment label {}", _parameters.get(URIManager.EXPT_LABEL));
            }
            if (sessionLabel == null) {
                sessionLabel = StringUtils.defaultIfBlank(dicomObjectIdentifier.getSessionLabel(dataset), "dicom_upload");
            }

            String folderName = null;
            if (_parameters.containsKey(PrearcUtils.PREARC_SESSION_FOLDER)) {
                folderName = (String) _parameters.get(PrearcUtils.PREARC_SESSION_FOLDER);
                log.trace("using provided prearchive session folder {}", _parameters.get(PrearcUtils.PREARC_SESSION_FOLDER));
            }
            if (folderName == null) {
                folderName = sessionLabel;
            }

            final String visit;
            if (_parameters.containsKey(URIManager.VISIT_LABEL)) {
                visit = (String) _parameters.get(URIManager.VISIT_LABEL);
                log.trace("using provided visit label {}", _parameters.get(URIManager.VISIT_LABEL));
            } else {
                visit = null;
            }

            final String subtype;
            if (_parameters.containsKey(URIManager.SUBTYPE_LABEL)) {
                subtype = (String) _parameters.get(URIManager.SUBTYPE_LABEL);
                log.trace("using provided subtype label {}", _parameters.get(URIManager.SUBTYPE_LABEL));
            } else {
                subtype = null;
            }

            final String subject;
            if (_parameters.containsKey(URIManager.SUBJECT_ID)) {
                subject = (String) _parameters.get(URIManager.SUBJECT_ID);
            } else {
                subject = dicomObjectIdentifier.getSubjectLabel(dataset);
            }

            // Fill a SessionData object in case it is the first upload
            final File root;
            final File prearchiveRoot;

            final String timestamp;
            if (_parameters.containsKey(PrearcUtils.PREARC_TIMESTAMP)) {
                timestamp = (String) _parameters.get(PrearcUtils.PREARC_TIMESTAMP);
                log.trace("using provided timestamp {}", _parameters.get(PrearcUtils.PREARC_TIMESTAMP));
            } else {
                timestamp = PrearcUtils.makeTimestamp();
            }

            if (null == project) {
                prearchiveRoot = new File(ArcSpecManager.GetInstance().getGlobalPrearchivePath(), timestamp);
                _directArchive = false;
            } else {
                prearchiveRoot = Paths.get(ArcSpecManager.GetInstance().getGlobalPrearchivePath(), project.getId(),
                        timestamp).toFile();
            }
            root = _directArchive
                    ? new File(project.getRootArchivePath(), project.getCurrentArc())
                    : prearchiveRoot;

            if (null == subject) {
                log.trace("subject is null for session {}/{}", root, sessionLabel);
            }

            // Query the cache for an existing session that has this Study Instance UID, project name, and optional modality.
            // If found the SessionData object we just created is over-ridden with the values from the cache.
            // Additionally a record of which operation was performed is contained in the Either<SessionData,SessionData>
            // object returned.
            //
            // This record is necessary so that, if this row was created by this call, it can be deleted if anonymization
            // goes wrong. In case of any other error the file is left on the filesystem.
            final SessionData session;
            final AtomicBoolean isNew = new AtomicBoolean();
            try {
                final SessionData initialize = new SessionData();
                initialize.setFolderName(folderName);
                initialize.setName(sessionLabel);
                initialize.setProject(project == null ? null : project.getId());
                initialize.setVisit(visit);
                initialize.setProtocol(subtype);
                Date studyDate = dataset.getDate(Tag.StudyDate);
                try {
                    Date d2 = dataset.getDate(Tag.StudyTime);
                    if (d2 != null) {
                        studyDate.setHours(d2.getHours());
                        studyDate.setMinutes(d2.getMinutes());
                        studyDate.setSeconds(d2.getSeconds());
                    }
                } catch (Exception e1) {
                    // Ignore
                }
                initialize.setScan_date(studyDate);
                initialize.setTag(studyInstanceUID);
                initialize.setTimestamp(timestamp);
                initialize.setStatus(PrearcUtils.PrearcStatus.RECEIVING);
                initialize.setLastBuiltDate(Calendar.getInstance().getTime());
                initialize.setSubject(subject);
                initialize.setUrl((new File(root, folderName)).getAbsolutePath());
                initialize.setSource(_parameters.get(URIManager.SOURCE));
                initialize.setPreventAnon(Boolean.valueOf((String) _parameters.get(URIManager.PREVENT_ANON)));
                initialize.setPreventAutoCommit(Boolean.valueOf((String) _parameters.get(URIManager.PREVENT_AUTO_COMMIT)));
                if (isAutoArchive(_parameters)) {
                    initialize.setAutoArchive(PrearchiveCode.AutoArchive);
                }
                session = eitherGetOrCreateSession(initialize, prearchiveRoot, project, dataset, isNew);
            } catch (Exception e) {
                if (isDestinationTaken(e)) {
                    // Another session is already at the requested prearchive folder. It holds a different study, or
                    // this instance would have joined it, so the request is at fault.
                    throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, "unable to import DICOM object " + name
                                                                               + ": a session of another study is already at its destination", e);
                }
                throw new ServerException(Status.SERVER_ERROR_INTERNAL, e);
            }
            // There is no direct archive commit (yet) so just return the session triple
            _sessionUri = _directArchive
                          ? String.format("/xapi/direct-archive/%s/%s/%s", session.getProject(), session.getTag(), session.getName())
                          : session.getExternalUrl();

            Callable<Void> cleanupPrearcDb = isNew.get() ? () -> {
                deleteSessionFromDb(session); return null;} : () -> null;

            dicomObject = new DicomObjectFactory.MizerDicomObject(dataset);
            processedObjects.add(dicomObject);
            if (_doCustomProcessing &&
                    !customProcessing(NAME_OF_LOCATION_NEAR_END_AFTER_SESSION_HAS_BEEN_ADDED_TO_THE_PREARCHIVE_DATABASE,
                            dicomObject, session, cleanupPrearcDb)
            ) {
                return returnEmptyList();
            }
            dataset = dicomObject.getAttributes();

            // Build the scan label
            final String seriesNum = dataset.getString(Tag.SeriesNumber);
            final String seriesUID = dataset.getString(Tag.SeriesInstanceUID);
            final String scan = Restructurer.determineScanSubdir(StringUtils.startsWith(seriesNum, "+")? "_"+seriesNum.substring(1): seriesNum, seriesUID);

            final String source = getString(_parameters, SENDER_ID_PARAM, _user.getLogin());

            final File sessionFolder = new File(session.getUrl());
            final File outputFile = getSafeFile(sessionFolder, scan, name, dataset,
                    Boolean.parseBoolean((String) _parameters.get(RENAME_PARAM)));

            ScriptOutcome scripts = ScriptOutcome.NOT_APPLIED;
            final PrearcUtils.PrearcFileLock lock;
            try {
                // Because filenames can overlap across scans, we need to include the scan id. Because the prearchive
                // doesn't use the DICOM/secondary distinction, DICOM filenames must be unique within a scan
                // (see getSafeFile method within this class, particularly if rename=False).
                final String uniqueFilename = scan + outputFile.getName();
                lock = PrearcUtils.lockFile(session.getSessionDataTriple(), uniqueFilename);
            } catch (SessionFileLockException e) {
                throw new ClientException("Concurrent file sends of the same data is not supported.");
            }

            try {
                if (_directArchive) {
                    // The status check in getOrCreate ran before this lock was taken. A delete claims the session and
                    // then looks for locks, so only a check made under the lock guarantees the directory is not about
                    // to be removed; nothing is created in the session directory until it passes (XNAT-7944).
                    _directArchiveSessionService.requireReceiving(session);
                }
                outputFile.getParentFile().mkdirs();

                // With the whole instance in hand the scripts run against the dataset and the instance is
                // written once. After a partial read the header and the rest of the stream are written
                // first and the scripts run against the file.
                // The sender's AE title goes in before the scripts run, so a script can change or remove it.
                ReceivedDicomObject.stampSourceAeTitle(dataset, _parameters.get(SENDER_AE_TITLE_PARAM));
                final AtomicReference<DicomObjectI> toAnonymize = received.isWhole() ? new AtomicReference<>(new DicomObjectFactory.MizerDicomObject(dataset)) : null;
                if (toAnonymize != null) {
                    processedObjects.add(toAnonymize.get());
                    final ScriptApplication inMemory = context -> {
                        final AnonymizationResult result = _mizer.anonymize(toAnonymize.get(), context);
                        // Carry on with the object the script returned, which is what the file path writes:
                        // an anonymizer may hand back a new object rather than edit the one it was given.
                        final DicomObjectI returned = result.getDicomObject();
                        if (returned != null && returned != toAnonymize.get()) {
                            toAnonymize.set(returned);
                            processedObjects.add(returned);
                        }
                        return result;
                    };
                    scripts = applyScripts(inMemory, session, isNew, outputFile);
                    if (scripts == ScriptOutcome.REJECTED) {
                        return returnEmptyList();
                    }
                    // Write what the scripts left, re-read like every round above: a processor may give
                    // the wrapper a new dataset instead of editing this one.
                    dataset = toAnonymize.get().getAttributes();
                }

                try {
                    received.write(dataset, outputFile, source);
                } catch (ReceivedDicomObject.SourceReadException e) {
                    // The rest of the instance could not be read from the upload: unparsable, like a header that cannot
                    // be read, not a failure of the server's storage.
                    throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, "unable to read DICOM object " + name, e.getCause());
                } catch (IOException e) {
                    // Named by the instance, not by the IOException's message: that holds the server's paths.
                    throw new ServerException(Status.SERVER_ERROR_INTERNAL, "unable to write DICOM object " + name, e);
                }

                if (nativeDicomPreCompressionEnabled()) {
                    NativeDicomPreCompressor.preCompressIfNeeded(outputFile, transferSyntaxUID);
                }

                if (toAnonymize == null) {
                    scripts = applyScripts(context -> _mizer.anonymize(outputFile, context), session, isNew, outputFile);
                    if (scripts == ScriptOutcome.REJECTED) {
                        return returnEmptyList();
                    }
                    if (scripts == ScriptOutcome.APPLIED) {
                        // The script changed the file, not the dataset, so what was stored has to be read from it.
                        notifier.readBack(outputFile);
                    }
                }
            } finally {
                //release the file lock
                lock.release();
            }

            log.trace("Stored object {}/{}/{} as {} for {}", project, studyInstanceUID,
                    dataset.getString(Tag.SOPInstanceUID), session.getUrl(), source);

            // Told by call(), once this method has let go of the received object and every scratch file.
            final Attributes written = dataset;
            final boolean anonymized = scripts == ScriptOutcome.APPLIED;
            _tellListeners = () -> notifier.stored(written, anonymized, session, _parameters);

            return Collections.singletonList(_sessionUri);
        } catch (ClientException | ServerException e) {
            // A ServerException is the server's own failure, such as a failed write or a script or processor error.
            throw e;
        } catch (Throwable t) {
            throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, "unable to read DICOM object " + name, t);
        } finally {
            // Only safe here: the dataset holds references into the staged pixels and write() reads
            // them. The received object's own spool files went with it when it closed, above.
            for (final DicomObjectI processed : processedObjects) {
                processed.releaseScratchFiles();
            }
        }
    }

    /**
     * The enableNativeDicomPreCompression site preference, read once per import scope: reading a preference is
     * a database round trip, and every received instance needs this one.
     */
    private static boolean nativeDicomPreCompressionEnabled() {
        return ImportScope.scoped("site.enableNativeDicomPreCompression", () -> XDAT.getSiteConfigPreferences().getEnableNativeDicomPreCompression());
    }

    /**
     * Reject a Dicom instance by simply returning.
     *
     * @return empty list of Strings
     */
    private List<String> returnEmptyList() {
        return Collections.emptyList();
    }

    void handleAnonymizationError(AtomicBoolean isNew, SessionData session,File outputFile, Throwable e) throws ServerException {
        // Site-wide and other system-level anonymization failures surface as a 500 caused by the underlying error.
        // One that is already a ServerException is carried as it is: ServerException(Status, Throwable) delegates to
        // Exception(Throwable), whose message is cause.toString(), so every wrap prepends another
        // "org.nrg.action.ServerException: " to the text the uploader is shown.
        handleAnonymizationError(isNew, session, outputFile, e,
                                 e instanceof ServerException
                                 ? (ServerException) e
                                 : new ServerException(Status.SERVER_ERROR_INTERNAL, e));
    }

    /**
     * Cleans up the artifacts of a failed ingest &mdash; the newly-created prearchive/direct-archive session if this
     * import created it, otherwise just the written file &mdash; then throws {@code toThrow}. Shared by the
     * site-wide/system error path (which throws a 500 {@link ServerException}) and the inline Anon-Script error path
     * (which throws a 400 {@link ClientException}). If the cleanup itself fails, a {@link ServerException} for that
     * failure is thrown instead of {@code toThrow}.
     *
     * @param isNew      Whether this import created the session row, in which case the row is deleted
     * @param session    The session being ingested
     * @param outputFile The file written by this import
     * @param cause      The underlying failure, used only for logging (may be the same object as {@code toThrow})
     * @param toThrow    The exception to throw once cleanup completes
     */
    private <E extends ActionException> void handleAnonymizationError(AtomicBoolean isNew, SessionData session, File outputFile, Throwable cause, E toThrow) throws E, ServerException {
        log.debug("Dicom anonymization failed: {}", outputFile, cause);
        try {
            // if we created a row in the database table for this session
            // delete it.
            if (isNew.get()) {
                deleteSessionFromDb(session);
            } else {
                outputFile.delete();
            }
        } catch (Throwable t) {
            log.debug("Unable to delete relevant file: " + outputFile, cause);
            throw new ServerException(Status.SERVER_ERROR_INTERNAL, t);
        }
        throw toThrow;
    }

    /**
     * Whether a script is expected to run on this instance, decided from what is known before it is
     * read: the request's own anonymization flag, any inline script, and whether the site-wide
     * script is enabled, so the prediction only misses what cannot be known yet. The session row
     * looked up later has the final say (an upload marked prevent-anon on its session row cannot be
     * seen from here), so the prediction can still be wrong in either direction without harm: a
     * whole read that turns out to need no script is written as it is -- re-encoded, so parse-equal
     * rather than byte-equal to what was sent, as any whole read is -- and a partial read that
     * turns out to need one is anonymized on the file.
     */
    private boolean anonymizesOnReceive() {
        try {
            if (StringUtils.isNotBlank((String) TurbineUtils.unescapeParam(_parameters.get(ANON_SCRIPT_PARAM)))) {
                return true;
            }
            return !Boolean.parseBoolean((String) _parameters.get(URIManager.PREVENT_ANON))
                   && DefaultAnonUtils.getService().isSiteWideScriptEnabled();
        } catch (Exception e) {
            // This runs before the read's error handling, and the whole read is correct whether or not
            // a script runs, so predict that one will and leave surfacing the real failure to
            // applyScripts, which runs inside it.
            log.debug("Unable to check whether a script applies before the read, assuming one does", e);
            return true;
        }
    }

    /**
     * The beans to tell about each stored instance, looked up once per import scope: this runs for every received
     * instance, and the beans do not change while the server runs. A caller that sets no scope gets one per
     * instance (see {@link #call}), and so a lookup per instance. A lookup that fails, such as for a listener bean
     * that cannot be created, is logged and leaves the import with no listeners: listeners observe, and must not be
     * able to stop instances being received.
     */
    private static List<StoredDicomInstanceListener> storedDicomInstanceListeners() {
        return ImportScope.scoped("archive.storedDicomInstanceListeners", () -> {
            try {
                final Map<String, StoredDicomInstanceListener> listeners = XDAT.getContextService().getBeansOfType(StoredDicomInstanceListener.class);
                return listeners == null ? Collections.<StoredDicomInstanceListener>emptyList() : List.copyOf(listeners.values());
            } catch (RuntimeException | LinkageError e) {
                LISTENER_FAILURES.error(log, "listener lookup", e,
                                        "Unable to look up the listeners for anonymized DICOM instances, so none is told about the instance being received or the rest of its import");
                return Collections.<StoredDicomInstanceListener>emptyList();
            }
        });
    }

    /**
     * What the listeners want kept of each received header, asked of them once per import scope: the answer does not
     * depend on the instance, and this runs for every one received.
     */
    private static StoredDicomInstanceNotifier.ReceivedTags receivedTagsWanted() {
        return ImportScope.scoped("archive.storedDicomInstanceListenerReceivedTags", () -> StoredDicomInstanceNotifier.ReceivedTags.of(storedDicomInstanceListeners(), LISTENER_FAILURES));
    }

    /**
     * Where what goes wrong with the listeners is logged, so one that fails for every instance is not logged in full
     * each time. Not kept per import scope: a caller that sets no scope gets one per instance, and would get a
     * stack trace per instance with it.
     */
    private static final StoredDicomInstanceNotifier.FailureLog LISTENER_FAILURES = new StoredDicomInstanceNotifier.FailureLog();

    /** What {@link #applyScripts} did with an instance. */
    private enum ScriptOutcome {
        /** A script rejected the instance. Nothing of it is kept. */
        REJECTED,
        /** No script applies to the instance, which is stored as it is. */
        NOT_APPLIED,
        /** At least one script ran on the instance. */
        APPLIED
    }

    /** Runs one script, in memory or against the written file. */
    @FunctionalInterface
    interface ScriptApplication {
        AnonymizationResult apply(final MizerContext context) throws MizerException;
    }

    /**
     * Runs the site-wide script, if it applies to this session, and then any inline script supplied with the
     * import request (the "Anon-Script" parameter), in that order.
     *
     * @param apply      Applies one script: to the instance still in memory, or to the file already written.
     * @param session    The session being ingested.
     * @param isNew      Whether this import created the session row.
     * @param outputFile Where the instance is, or is about to be, written.
     *
     * @return Whether a script rejected the instance, in which case nothing of it is kept, and otherwise whether any
     *         script ran on it.
     */
    ScriptOutcome applyScripts(final ScriptApplication apply, final SessionData session, final AtomicBoolean isNew, final File outputFile) throws ServerException, ClientException {
        boolean applied = false;
        // check to see of this session came in through an application that may have performed anonymization
        // prior to transfer, e.g. the XNAT Upload Assistant.
        if (!session.getPreventAnon() && DefaultAnonUtils.getService().isSiteWideScriptEnabled()) {
            try {
                Configuration c = DefaultAnonUtils.getCachedSitewideAnon();
                if (c != null && c.getStatus().equals(Configuration.ENABLED_STRING)) {
                    final AnonymizationResult anonResult = apply.apply(_mizer.createContext(session.getProject(), session.getSubject(),
                            session.getFolderName(), c.getId(), c.getContents(), true, false));
                    if (anonResult instanceof AnonymizationResultReject) {
                        FileUtils.deleteQuietly(outputFile);
                        return ScriptOutcome.REJECTED;
                    }
                    else if (anonResult instanceof AnonymizationResultError) {
                        // Errors of this type are script evaluation problems.
                        handleAnonymizationError(isNew, session, outputFile, new ServerException(String.join("\n",anonResult.getMessages())));
                    }
                    applied = true;
                } else {
                    log.debug("Anonymization is not enabled, allowing session {} {} {} to proceed without " +
                            "anonymization.", session.getProject(), session.getSubject(), session.getName());
                }
            } catch (ServerException e) {
                // handleAnonymizationError above has already cleaned up and is on its way out. Catching it here
                // would run the cleanup a second time -- and if that second delete failed, throw its failure in
                // place of the anonymization error. The inline-script branch below guards its throw the same way.
                throw e;
            } catch(Throwable e){
                // Errors of this type are deeper system errors.
                handleAnonymizationError(isNew, session, outputFile, e);
            }
        } else if (session.getPreventAnon()) {
            log.debug("The session {} {} {} has already been anonymized by the uploader, proceeding without " +
                    "further anonymization.", session.getProject(), session.getSubject(), session.getName());
        }

        // Apply a one-off inline anonymization script supplied with the import request (the "Anon-Script"
        // parameter). This runs after, and in addition to, the site-wide script.
        final String inlineAnonScript = (String) TurbineUtils.unescapeParam(_parameters.get(ANON_SCRIPT_PARAM));
        if (StringUtils.isNotBlank(inlineAnonScript)) {
            try {
                final AnonymizationResult inlineResult = apply.apply(_mizer.createContext(session.getProject(), session.getSubject(),
                        session.getFolderName(), 0L, new ByteArrayInputStream(inlineAnonScript.getBytes(StandardCharsets.UTF_8)), false, false));
                if (inlineResult instanceof AnonymizationResultReject) {
                    FileUtils.deleteQuietly(outputFile);
                    return ScriptOutcome.REJECTED;
                } else if (inlineResult instanceof AnonymizationResultError) {
                    // A valid script that errors on this data (e.g. an absent tag) returns an error
                    // result: a 400, cleaned up like the site-wide path. A script that can't be parsed or run
                    // throws a MizerException instead, which the catch below makes a 400 as well.
                    final ClientException error = new ClientException(Status.CLIENT_ERROR_BAD_REQUEST,
                            "The supplied inline anonymization script could not be applied: " +
                                    String.join("\n", inlineResult.getMessages()));
                    handleAnonymizationError(isNew, session, outputFile, error, error);
                }
                applied = true;
            } catch (ClientException | ServerException e) {
                // Thrown by handleAnonymizationError, which has already cleaned up: a ServerException here is its
                // own cleanup failing, and catching it below would run that cleanup a second time.
                throw e;
            } catch (MizerException e) {
                if (isScriptFailure(e)) {
                    // The uploader's own script is at fault.
                    final ClientException error = new ClientException(Status.CLIENT_ERROR_BAD_REQUEST,
                            "The supplied inline anonymization script could not be applied: " + innermostMessage(e), e);
                    handleAnonymizationError(isNew, session, outputFile, error, error);
                } else {
                    handleAnonymizationError(isNew, session, outputFile, e);
                }
            } catch (Throwable e) {
                handleAnonymizationError(isNew, session, outputFile, e);
            }
        }
        return applied ? ScriptOutcome.APPLIED : ScriptOutcome.NOT_APPLIED;
    }

    /**
     * Whether creating the session failed because another session is already at its prearchive folder: the database's
     * unique constraint refused the row (PostgreSQL reports SQLState 23505 rather than an
     * {@link SQLIntegrityConstraintViolationException}), or, for a session with no project, the prearchive's own check
     * for duplicates gave up.
     */
    static boolean isDestinationTaken(final Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLIntegrityConstraintViolationException
                || cause instanceof SQLException sql && "23505".equals(sql.getSQLState())
                || cause instanceof SessionException session && session.getError() == SessionException.Error.AlreadyExists) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether an inline script failed as a script, because it could not be parsed or run, rather than because reading
     * or writing the instance failed. Mizer reports both as a {@link MizerException}; only the second has an
     * {@link IOException} among its causes.
     */
    static boolean isScriptFailure(final MizerException e) {
        return ExceptionUtils.indexOfType(e, IOException.class) < 0;
    }

    /** The most specific message in the cause chain, such as the parser's own over "Failed creating DE6Parser." */
    private static String innermostMessage(final Throwable e) {
        String message = e.getMessage();
        for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
            if (StringUtils.isNotBlank(cause.getMessage())) {
                message = cause.getMessage();
            }
        }
        return message;
    }

    private void deleteSessionFromDb(SessionData session) throws Exception {
        if (_directArchive) {
            _directArchiveSessionService.delete(session);
        } else {
            PrearcDatabase.deleteSession(session.getFolderName(), session.getTimestamp(), session.getProject());
        }
        _sessionUri = null;
    }

    private void updateSessionLastMod(SessionData session) {
        // If the last mod time is more then 15 seconds ago, update it.
        if (Calendar.getInstance().getTime().after(DateUtils.addSeconds(session.getLastBuiltDate(), 15))) {
            try {
                if (_directArchive) {
                    _directArchiveSessionService.touch(session);
                } else {
                    // this code builds and executes the sql directly, because the APIs for doing so generate multiple SELECT statements (to confirm the row is there)
                    // we've confirmed the row is there in eitherGetOrCreateSession, so that shouldn't be necessary here.
                    // this code executes for every file received, so any unnecessary sql should be eliminated.
                    PoolDBUtils.ExecuteNonSelectQuery(DatabaseSession.updateSessionLastModSQL(session.getName(), session.getTimestamp(), session.getProject()), null, null);
                }
            } catch (Exception e) {
                log.error("An error occurred trying to update the session update timestamp.", e);
            }
        }
    }

    private SessionData eitherGetOrCreateSession(SessionData initialize, File prearchiveRoot,
                                                 XnatProjectdata project, Attributes dicom, AtomicBoolean isNew)
            throws Exception {
        SessionData session = null;
        if (_directArchive) {
            try {
                session = _directArchiveSessionService.getOrCreate(initialize, isNew, _directArchiveOverwrite);
            } catch (Exception e) {
                log.warn("Unable to directly archive session, will proceed through prearchive", e);
            }
            if (session == null) {
                _directArchive = false;
                initialize.setUrl(new File(prearchiveRoot, initialize.getFolderName()).getAbsolutePath());
            }
        }

        if (session == null) {
            Either<SessionData, SessionData> getOrCreate = PrearcDatabase.eitherGetOrCreateSession(initialize,
                    prearchiveRoot, shouldAutoArchive(project, dicom));
            isNew.set(getOrCreate.isLeft());

            if (isNew.get()) {
                session = getOrCreate.getLeft();
            } else {
                session = getOrCreate.getRight();
            }
        }

        if (!isNew.get()) {
            updateSessionLastMod(session);
        }
        return session;
    }

    /**
     *
     * @param location
     * @param dicom
     * @param session
     * @return true if processing success, false if the instance is rejected.
     * @throws Exception
     */
    private boolean customProcessing(String location, DicomObjectI dicom, SessionData session)
            throws Exception {
        return customProcessing(location, dicom, session, () -> null);
    }

    /**
     *
     * @param location
     * @param dicom
     * @param session
     * @param onException
     * @return true if processing success, false if the instance is rejected.
     * @throws Exception
     */
    private boolean customProcessing(String location, DicomObjectI dicom, SessionData session, Callable<Void> onException)
            throws Exception {
        try {
            return iterateOverProcessorsAtLocation(location, dicom, session);
        } catch (Throwable e) {
            //If a processor throws an exception, processing should not proceed and that exception will be passed to the calling class.
            //We may be okay just passing an empty list in this case, but since I wasn't sure, I didn't want to change how it works now where if there's a problem importing part of a zip, the whole import fails.
            onException.call();
            throw new ServerException(Status.SERVER_ERROR_INTERNAL, e);
        }
    }

    /**
     * See XNAT-5441 and commit 73538bf for source of this code
     * @param location
     * @param dicom
     * @param session
     * @return true if processing success, false if the Dicom instance is rejected.
     * @throws Exception
     */
    private boolean iterateOverProcessorsAtLocation(String location, final DicomObjectI dicom, final SessionData session)
            throws Exception {
        boolean continueProcessingData = true;
        Map<Class<? extends ArchiveProcessor>, ArchiveProcessor> processorsMap = getProcessorsMap();
        //Later this map will be used when iterating over the processorInstances to get the processor for the given instance
        List<ArchiveProcessorInstance> processorInstances = _processorInstanceService.getAllEnabledSiteProcessorsInOrderForLocation(location);
        if (processorInstances != null) {
            for (ArchiveProcessorInstance processorInstance : processorInstances) {
                try {
                    Class<? extends ArchiveProcessor> processorClass =
                            (Class<? extends ArchiveProcessor>) Class.forName(processorInstance.getProcessorClass());
                    ArchiveProcessor processor = processorsMap.get(processorClass);
                    if (processor.accept(dicom, session, _mizer, processorInstance, _parameters)) {
                        // processor.process return false if the instance is rejected.
                        if (!processor.process(dicom, session, _mizer, processorInstance, _parameters)) {
                            continueProcessingData = false;
                            break;
                        }
                    }
                } catch (ClassNotFoundException e) {
                    final String label = processorInstance.getLabel();;
                    if (!missingArchiveProcessors.contains(label)) {
                        // only notify once(ish) for each processor where the class is missing
                        // this is an obscure failure that probably only happens in dev
                        missingArchiveProcessors.add(label);
                        log.error("unable to apply archive processor " + label, e);
                    }
                }
            }
        }
        return continueProcessingData;
    }

    private Map<Class<? extends ArchiveProcessor>, ArchiveProcessor> getProcessorsMap() {
        if (_processorsMap == null) {
            synchronized (this) {
                if (_processorsMap == null) {
                    _processorsMap = new HashMap<>();
                    Map<String, ArchiveProcessor> processorMap =
                            XDAT.getContextService().getBeansOfType(ArchiveProcessor.class);
                    if (processorMap != null) {
                        for (ArchiveProcessor processor : processorMap.values()) {
                            if (processor != null) {
                                _processorsMap.put(processor.getClass(), processor);
                            }
                        }
                    }
                }
            }
        }
        return _processorsMap;
    }

    private XnatProjectdata getProject(final String alias, final Callable<XnatProjectdata> lookupProject) {
        if (null != alias) {
            log.debug("looking for project matching alias {} from query parameters", alias);
            final XnatProjectdata project = _cache.get(_user, alias);
            if (project != null) {
                log.info("Storage request specified project or alias {}, found accessible project {}", alias, project.getId());
                return project;
            }
            log.info("storage request specified project {}, which does not exist or user does not have create perms", alias);
        } else {
            log.trace("no project alias found in query parameters");
        }

        // No alias, or we couldn't match it to a project. Run the identifier to see if that can get a project name/alias.
        // (Don't cache alias->identifier-derived-project because we didn't use the alias to derive the project.)
        try {
            return null == lookupProject ? null : lookupProject.call();
        } catch (Throwable t) {
            log.error("error in project lookup", t);
            return null;
        }
    }

    private File getSafeFile(File sessionDir, String scan, String name, Attributes o, boolean forceRename) {
        String fileName = getNamer().makeFileName(o);
        while (fileName.charAt(0) == '.') {
            fileName = fileName.substring(1);
        }
        final File safeFile = Files.getImageFile(sessionDir, scan, fileName);
        if (forceRename) {
            return safeFile;
        }
        final String valname = Files.toFileNameChars(name);
        if (!Files.isValidFilename(valname)) {
            return safeFile;
        }
        final File reqFile = Files.getImageFile(sessionDir, scan, valname);
        if (reqFile.exists()) {
            try (final DicomInputStream fin = new DicomInputStream(reqFile)) {
                final Attributes o1 = fin.readDataset(Tag.SOPInstanceUID + 1);
                if (Objects.equal(o.getString(Tag.SOPInstanceUID), o1.getString(Tag.SOPInstanceUID)) &&
                        Objects.equal(o.getString(Tag.SOPClassUID), o1.getString(Tag.SOPClassUID))) {
                    return reqFile;  // object are equivalent; ok to overwrite
                } else {
                    return safeFile;
                }
            } catch (Throwable t) {
                return safeFile;
            }
        } else {
            return reqFile;
        }
    }

    private PrearchiveCode shouldAutoArchive(final XnatProjectdata project, final Attributes o) {
        if (null == project) {
            return null;
        }
        Boolean fromDicomObject = getIdentifier().requestsAutoarchive(o);
        if (fromDicomObject != null) {
            return fromDicomObject ? PrearchiveCode.AutoArchive : PrearchiveCode.Manual;
        }
        ArcProject arcProject = project.getArcSpecification();
        if (arcProject == null) {
            log.warn("Tried to get the arc project from project {}, but got null in return. Returning null for the " +
                    "prearchive code, but it's probably not good that the arc project wasn't found.", project.getId());
            return null;
        }
        return PrearchiveCode.code(arcProject.getPrearchiveCode());
    }

    private static boolean initializeCanDecompress() {
        try {
            return Decompress.isSupported();
        } catch (NoClassDefFoundError error) {
            return false;
        }
    }

    @SuppressWarnings("SameParameterValue")
    private static <K, V> String getString(final Map<K, V> m, final K k, final V defaultValue) {
        final V v = m.get(k);
        if (null == v) {
            return null == defaultValue ? null : defaultValue.toString();
        } else {
            return v.toString();
        }
    }

    private static DicomObjectI read(final InputStream in, final String name) throws ClientException {
        try (final BufferedInputStream bis = new BufferedInputStream(in)) {
            // dcm4che3 - Use DicomObjectFactory to create DicomObjectI from InputStream
            final DicomObjectI o = DicomObjectFactory.newInstance(bis);
            if (Strings.isNullOrEmpty(o.getString(Tag.SOPClassUID))) {
                throw new ClientException("object " + name + " contains no SOP Class UID");
            }
            if (Strings.isNullOrEmpty(o.getString(Tag.SOPInstanceUID))) {
                throw new ClientException("object " + name + " contains no SOP Instance UID");
            }
            return o;
        } catch (Exception e) {
            throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, "unable to parse or close DICOM object", e);
        }
    }

    private static final String  RENAME_PARAM            = "rename";
    private static final boolean canDecompress           = initializeCanDecompress();

    private final UserProjectCache    _cache;
    private final FileWriterWrapperI  _fileWriter;
    private final UserI               _user;
    private final Map<String, Object> _parameters;
    private final boolean             _doCustomProcessing;
    private boolean                   _directArchive;
    private final String              _directArchiveOverwrite;

    private String     _transferSyntax;
    private String     _sessionUri;
    private Runnable   _tellListeners;

    private final MizerService _mizer;
    private final ArchiveProcessorInstanceService _processorInstanceService;
    private Map<Class<? extends ArchiveProcessor>, ArchiveProcessor> _processorsMap;
    private final DirectArchiveSessionService _directArchiveSessionService;

    private static final Set<String> missingArchiveProcessors = new HashSet<>();

    public static final String SENDER_AE_TITLE_PARAM = "Sender-AE-Title";
    public static final String RECEIVER_AE_TITLE_PARAM = "Receiver-AE-Title";
    public static final String RECEIVER_PORT_PARAM = "Receiver-Port";
    public static final String SENDER_ID_PARAM = "Sender-ID";
    public static final String TSUID_PARAM = "Transfer-Syntax-UID";
    public static final String CUSTOM_PROC_PARAM = "Custom-Processing";
    public static final String DIRECT_ARCHIVE_PARAM = "Direct-Archive";
    public static final String DIRECT_ARCHIVE_OVERWRITE_PARAM = "Direct-Archive-Overwrite";
    public static final String ANON_SCRIPT_PARAM = "Anon-Script";

    public final static String NAME_OF_LOCATION_AT_BEGINNING_AFTER_DICOM_OBJECT_IS_READ = "AfterDicomRead";
    public final static String NAME_OF_LOCATION_AFTER_PROJECT_HAS_BEEN_ASSIGNED = "AfterProjectSet";
    public final static String NAME_OF_LOCATION_NEAR_END_AFTER_SESSION_HAS_BEEN_ADDED_TO_THE_PREARCHIVE_DATABASE = "AfterAddedToPrearchiveDatabase";
}
