/*
 * web: org.nrg.xnat.helpers.merge.MergePrearcToArchiveSession
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.helpers.merge;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.nrg.action.ClientException;
import org.nrg.action.ServerException;
import org.nrg.dicom.mizer.exceptions.MizerException;
import org.nrg.dicom.mizer.objects.AnonymizationResult;
import org.nrg.dicom.mizer.objects.AnonymizationResultError;
import org.nrg.dicom.mizer.objects.AnonymizationResultNoOp;
import org.nrg.xdat.model.*;
import org.nrg.xdat.om.XnatAbstractresource;
import org.nrg.xdat.om.XnatImagesessiondata;
import org.nrg.xdat.preferences.HandlePetMr;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.security.UserI;
import org.nrg.xft.utils.FileUtils;
import org.nrg.xnat.archive.ScanIdValidator;
import org.nrg.xnat.archive.XNATSessionBuilder;
import org.nrg.xnat.helpers.prearchive.PrearcSession;
import org.nrg.xnat.helpers.prearchive.PrearcUtils;
import org.nrg.xnat.turbine.utils.XNATSessionPopulater;
import org.nrg.xnat.utils.CatalogUtils;
import org.nrg.xnat.utils.PhaseTimer;
import org.restlet.data.Status;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static java.lang.Boolean.TRUE;
import static org.nrg.xdat.preferences.HandlePetMr.SEPARATE_PET_MR;
import static org.nrg.xnat.helpers.prearchive.PrearcDatabase.removePrearcVariables;

@Slf4j
public class MergePrearcToArchiveSession extends MergeSessionsA<XnatImagesessiondata> {
    public static final String PROJECT               = "project";
    public static final String LABEL                 = "label";
    public static final String SUBJECT_ID            = "subject_ID";
    public static final String DEFAULT_BACKUP_FOLDER = "merge";
    public static final String CATALOG_BACKUP        = "catalog_bk";
    public static final String XML_EXTENSION         = ".xml";
    public static final String LOGS_FOLDER           = "logs";

    private final PrearcSession _prearcSession;

    public MergePrearcToArchiveSession(Object control, final PrearcSession prearcSession, final XnatImagesessiondata src, final String srcRootPath, final File destDIR, final XnatImagesessiondata existing, final String destRootPath, boolean addFilesToExisting, boolean overwrite_files, SaveHandlerI<XnatImagesessiondata> saver, final UserI u, final EventMetaI now) {
        super(control, prearcSession.getSessionDir(), src, srcRootPath, destDIR, existing, destRootPath, addFilesToExisting, overwrite_files, saver, u, now);
        setAnonymizer(new PrearcSessionAnonymizer(src, src.getProject(), srcDIR.getAbsolutePath(), false));
        _prearcSession = prearcSession;
    }

    @Override
    public String getCacheBKDirName() {
        return DEFAULT_BACKUP_FOLDER;
    }

    /**
     * Keeps the prearchive session's log, the notes {@link PrearcUtils#log} writes into its logs folder, out of the
     * archive. The merge leaves log files behind only when it moves files one by one: when the archived session has no
     * logs folder yet, the logs folder is renamed into it whole. Once the merge has succeeded, a logs folder it brought
     * in is removed. A failed merge moves it back to the prearchive with everything else.
     */
    @Override
    public XnatImagesessiondata call() throws ClientException, ServerException, IOException {
        final File                 logs    = new File(destDIR, LOGS_FOLDER);
        final boolean              existed = logs.exists();
        final XnatImagesessiondata merged  = super.call();
        if (!existed) {
            FileUtils.DeleteFile(logs);
        }
        return merged;
    }

    @Override
    public void finalize(final XnatImagesessiondata session) {
        PrearcUtils.setupScans(session, destRootPath);
    }

    @Override
    public void postSave(final XnatImagesessiondata session) {
        PrearcUtils.cleanupScans(session, destRootPath, c);
    }

    @Override
    public MergeSessionsA.Results<XnatImagesessiondata> mergeSessions(final XnatImagesessiondata original, final String sourcePath, final XnatImagesessiondata destination, final String destinationPath, final File backupFolder) throws ClientException, ServerException {
        if (destination == null) {
            return new Results<>(original);
        }

        final Results<XnatImagesessiondata> results            = new Results<>();
        final List<XnatImagescandataI>      sourceScans        = original.getScans_scan();
        final List<XnatImagescandataI>      destinationScans   = destination.getScans_scan();
        final String                        sourceProject      = original.getProject();
        final String                        destinationProject = destination.getProject();

        final List<File> toDelete = new ArrayList<>();
        processing("Merging new meta-data into existing meta-data.");
        try {
            for (final XnatImagescandataI sourceScan : sourceScans) {
                final XnatImagescandataI destinationScan = MergeUtils.getMatchingScan(sourceScan, destinationScans);
                if (destinationScan == null) {
                    destination.addScans_scan(sourceScan);
                } else {
                    final List<XnatAbstractresourceI> destinationScanResources = destinationScan.getFile();
                    for (final XnatAbstractresourceI sourceScanResource : sourceScan.getFile()) {
                        final XnatAbstractresourceI destinationScanResource = MergeUtils.getMatchingResource(sourceScanResource, destinationScanResources);
                        if (destinationScanResource instanceof XnatResourcecatalogI resourcecatalogI) {
                            final MergeSessionsA.Results<File> result = mergeCatalogs(sourceProject, sourcePath, (XnatResourcecatalogI) sourceScanResource, destinationProject, destinationPath, resourcecatalogI);
                            if (result != null) {
                                toDelete.add(result.result);
                                results.addAll(result);
                            } else {
                                CatalogUtils.populateStats((XnatAbstractresource) sourceScanResource, sourcePath);
                            }
                        } else if (destinationScanResource instanceof XnatResourceseriesI) {
                            sourceScanResource.setLabel(sourceScanResource.getLabel() + "2");
                            sourceScan.addFile(destinationScanResource);
                            destinationScan.addFile(sourceScanResource);
                        } else if (destinationScanResource instanceof XnatResourceI) {
                            sourceScanResource.setLabel(sourceScanResource.getLabel() + "2");
                            sourceScan.addFile(destinationScanResource);
                            destinationScan.addFile(sourceScanResource);
                        } else {
                            destinationScan.addFile(sourceScanResource);
                        }
                    }
                }
            }
        } catch (MergeCatCatalog.DCMEntryConflict e) {
            failed("Duplicate DCM UID cannot be merged at this time.");
            throw new ClientException(Status.CLIENT_ERROR_CONFLICT, e.getMessage(), e);
        } catch (Exception e) {
            failed("Failed to merge upload into existing data.");
            throw new ServerException(e.getMessage(), e);
        }

        final File backup = new File(backupFolder, CATALOG_BACKUP);
        if (!backup.mkdirs() && !backup.exists()) {
            throw new ServerException("Unable to create back-up folder: " + backup.getAbsolutePath());
        }

        if (StringUtils.equals(original.getXSIType(), destination.getXSIType())) {
            try {
                original.copyValuesFrom(destination);
            } catch (Exception e) {
                failed("Failed to merge upload into existing data.");
                throw new ServerException(e.getMessage(), e);
            }
            results.setResult(original);
        } else {
            results.setResult(destination);
        }

        results.getBeforeDirMerge().add(() -> {
            try {
                final AtomicInteger count = new AtomicInteger();
                for (final File file : toDelete) {
                    final File catalogBackupFolder = new File(backup, Integer.toString(count.getAndIncrement()));
                    if (!catalogBackupFolder.mkdirs() && !catalogBackupFolder.exists()) {
                        throw new ServerException("Unable to create back-up folder: " + catalogBackupFolder.getAbsolutePath());
                    }
                    FileUtils.MoveFile(file, new File(catalogBackupFolder, file.getName()), false);
                }
                return Boolean.TRUE;
            } catch (Exception e) {
                throw new ServerException(e.getMessage(), e);
            }
        });
        return results;
    }

    @Override
    protected XnatImagesessiondata getPostAnonSession() throws Exception {
        // Now that we're at the project level, let's re-anonymize.
        final PhaseTimer timer = new PhaseTimer();
        boolean wasAnonymized = anonymizeSession();
        timer.lap("anonymize");

        final File sessionXml = new File(srcDIR.getPath() + XML_EXTENSION);

        // If anonymization wasn't performed or the session XML doesn't exist yet...
        if (!wasAnonymized || !sessionXml.exists()) {
            // Return the original session XML.
            PhaseTimer.LOG.info("Project anonymization of {} changed nothing: {}", srcDIR, timer);
            return src;
        }

        // Otherwise, we need to rebuild the session XML to match the anonymized DICOM.
        final Map<String, String> params = new LinkedHashMap<>();
        params.put(PROJECT, StringUtils.defaultString(src.getProject(), ""));
        params.put(LABEL, StringUtils.defaultString(src.getLabel(), ""));
        params.put(SUBJECT_ID, getSubjectId(src));
        final HandlePetMr separatePetMr = HandlePetMr.getSeparatePetMr(params.get(PROJECT));
        if (separatePetMr != HandlePetMr.Default) {
            params.put(SEPARATE_PET_MR, separatePetMr.value());
        }

        final Map<String, Object> sessionValues = removePrearcVariables(_prearcSession.getAdditionalValues());
        for (Map.Entry<String, Object> entry : sessionValues.entrySet()) {
            final String key = entry.getKey();
            final Object value = entry.getValue();
            if (value == null) {
                continue;
            }
            params.put(key, value instanceof String s ? s : value.toString());
        }

        final Boolean sessionRebuildSuccess = new XNATSessionBuilder(srcDIR, sessionXml, true, params).call();
        timer.lap("rebuild");
        if (!sessionRebuildSuccess || sessionXml.length() == 0) {
            try (final Stream<Path> paths = Files.walk(srcDIR.toPath())) {
                // Are there any non-log files? Then I'm not sure what's wrong.
                if (paths.filter(path -> !path.toString().endsWith(".log"))
                        .anyMatch(path -> path.toFile().isFile())) {
                    throw new ServerException("Something went wrong: I anonymized the data in " + srcDIR.getPath() + " but something failed during the session rebuild.");
                } else {
                    throw new ServerException("No files were left in " + srcDIR.getName() + " after anonymization, leaving an empty session.");
                }
            }
        }

        final XnatImagesessiondata session = populateSession(sessionXml);
        timer.lap("populate");
        PhaseTimer.LOG.info("Project anonymization of {} rebuilt the session: {}", srcDIR, timer);
        try (final ScanIdValidator scanIdValidator = new ScanIdValidator(control, dest, session, _prearcSession, allowSessionMerge, overwriteFiles)) {
            if (scanIdValidator.needsScanIdCorrection()) {
                scanIdValidator.call();
                final XnatImagesessiondata renamed = populateSession(sessionXml);
                // checkForConflict() looked for files that are already archived before the project's script ran. A
                // scan that has only now been renamed onto an archived scan, because the script gave it that scan's
                // UID, was not compared with that scan then.
                checkForOverwrite(renamed);
                return renamed;
            } else {
                return session;
            }
        }
    }

    private XnatImagesessiondata populateSession(final File sessionXml) throws Exception {
        final XnatImagesessiondata session = new XNATSessionPopulater(user, sessionXml, src.getProject(), false).populate();
        session.setId(src.getId());
        return session;
    }

    private boolean anonymizeSession() throws Exception {
        if (TRUE.equals(_prearcSession.getSessionData().getPreventAnon())) {
            return false;
        }
        final List<AnonymizationResult> anonResults = anonymizer.call();
        if (anonResults.stream().anyMatch(AnonymizationResultError.class::isInstance)) {
            log.error("Anonymization failed for prearcSession at {} ", _prearcSession.getSessionDir().getAbsolutePath());
            // A MizerException, not an ArchivingException: MergeSessionsA knows that nothing has moved yet
            // when anonymization fails and leaves the directories alone. Any other exception takes its
            // rollback, which moves the prearchive session into the cache and leaves an empty session.
            throw new MizerException("Anonymization failed for prearcSession at " + _prearcSession.getSessionDir().getAbsolutePath());
        }
        if (anonResults.stream().allMatch(AnonymizationResultNoOp.class::isInstance)) {
            return false;
        }
        MergeUtils.deleteRejectedFiles(log, anonResults, src.getProject());
        return true;
    }

    private String getSubjectId(final XnatImagesessiondata session) {
        return Optional.ofNullable(session.getSubjectId()).orElseGet(() -> session.getSubjectData() != null ? session.getSubjectData().getId() : "");
    }
}

