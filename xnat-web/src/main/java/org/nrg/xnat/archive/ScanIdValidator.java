package org.nrg.xnat.archive;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.nrg.action.ClientException;
import org.nrg.action.ServerException;
import org.nrg.framework.status.StatusProducer;
import org.nrg.xdat.model.XnatAbstractresourceI;
import org.nrg.xdat.model.XnatImagescandataI;
import org.nrg.xdat.model.XnatResourcecatalogI;
import org.nrg.xdat.om.XnatImagesessiondata;
import org.nrg.xdat.om.XnatResourcecatalog;
import org.nrg.xft.XFTItem;
import org.nrg.xft.utils.FileUtils;
import org.nrg.xnat.helpers.merge.MergeUtils;
import org.nrg.xnat.helpers.prearchive.PrearcSession;
import org.nrg.xnat.utils.CatalogUtils;
import org.restlet.data.Status;
import org.xml.sax.SAXException;

import javax.annotation.Nullable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

import static org.nrg.dcm.xnat.CatalogBuilder.RESOURCE_LABEL_DICOM;
import static org.nrg.dcm.xnat.CatalogBuilder.SCANS_DIR;

@Slf4j
public class ScanIdValidator extends StatusProducer implements Callable<Boolean> {
    private static final File NULL_FILE;

    static {
        try {
            NULL_FILE = Files.createTempFile("null-", ".txt").toFile();
            NULL_FILE.deleteOnExit();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private final XnatImagesessiondata existing;
    private final XnatImagesessiondata source;
    private final PrearcSession        prearcSession;
    private final boolean              allowSessionMerge;
    private final boolean              overrideExceptions;
    private final boolean              needsScanIdCorrection;

    /**
     * Creates a new scan ID validator in "default" mode. This just returns <pre>false</pre> when
     * {@link #needsScanIdCorrection()} is called. This should be used when no existing session is
     * present with which to check for conflicts.
     *
     * @param control The control object for status reporting.
     *
     * @throws ClientException When an error occurs during validation.
     */
    public ScanIdValidator(final Object control) throws ClientException {
        this(control, null, null, null, false, false);
    }

    public ScanIdValidator(final Object control, final XnatImagesessiondata existing, final XnatImagesessiondata source, final PrearcSession prearcSession, final boolean allowSessionMerge, final boolean overrideExceptions) throws ClientException {
        super(control);
        this.existing           = existing;
        this.source             = source;
        this.prearcSession      = prearcSession;
        this.allowSessionMerge  = allowSessionMerge;
        this.overrideExceptions = overrideExceptions;

        // Figure out if we need scan ID correction
        needsScanIdCorrection = validate();
    }

    /**
     * Performs the scan ID correction, if needed.
     *
     * @return Returns <pre>true</pre> if any scan IDs were modified, <pre>false</pre> otherwise.
     *
     * @throws ClientException When a rename would put a scan on top of another scan in the prearchive session, or
     *                         onto an existing scan whose catalog is not in a scans folder. Nothing has been renamed
     *                         when this is thrown.
     * @throws ServerException When an error occurs during scan ID correction.
     */
    @Override
    public Boolean call() throws ClientException, ServerException {
        if (!needsScanIdCorrection) {
            return false;
        }

        final List<ScanRename> renames = planRenames();
        checkForCollisions(renames);
        for (final ScanRename rename : renames) {
            final String originalScanId = rename.scan().getId();
            processing("Renaming scan " + originalScanId + " to " + rename.newId() + " due to " + (rename.existingScan() == null ? "ID conflict" : "UID match") + ".");
            moveScan(rename.scan(), rename.newId(), originalScanId, rename.existingScan());
        }
        return true;
    }

    /**
     * A scan in the prearchive session that is to be moved to another scan ID.
     *
     * @param scan         The scan in the prearchive session.
     * @param newId        The ID to give it.
     * @param existingScan The scan in the existing session that holds the same series, when the scan is renamed to
     *                     merge into it. Null when the scan is renamed because an existing scan with another series
     *                     has its ID.
     */
    private record ScanRename(XnatImagescandataI scan, String newId, @Nullable XnatImagescandataI existingScan) {
    }

    /**
     * Works out which scans in the prearchive session are to be renamed, without renaming any.
     *
     * @return The renames in the order they are applied: first the scans whose ID belongs to an existing scan with
     *         another series, then the scans that match an existing scan by UID.
     */
    private List<ScanRename> planRenames() {
        final List<ScanRename> renames    = new ArrayList<>();
        final List<ScanRename> uidMatches = new ArrayList<>();

        final List<String> usedIds = existing.getScans_scan().stream().map(XnatImagescandataI::getId).collect(Collectors.toList());
        //the IDs the scans in the prearchive session have now. A scan that needs a new ID isn't given one of these,
        //not even one that a later rename frees: the renames are applied one after another, and a rename onto an ID
        //that another scan still has is refused (see checkForCollisions)
        final Set<String> incomingIds = source.getScans_scan().stream().map(XnatImagescandataI::getId).collect(Collectors.toSet());

        for (final XnatImagescandataI newScan : source.getScans_scan()) {
            //build modality code via parsing of the xsi:type.  modality code matches first 2 characters after the : for xnat types.  Otherwise, leave it empty.
            //this is a bit of a hack.  It would be better to have an official mapping
            String modalityCode = (newScan.getXSIType().startsWith("xnat:")) ? newScan.getXSIType().substring(5, 7).toUpperCase() : "";
            if ("PE".equals(modalityCode)) {
                modalityCode = "PT";//this works for everything but PET, which gets called PE instead of PT, so we correct it.
            }

            //find matching scan by UID
            //two scans with no UID are not known to be the same series, so a scan with no UID has no match by UID
            final boolean            hasUid = StringUtils.isNotBlank(newScan.getUid());
            final XnatImagescandataI match2 = hasUid ? MergeUtils.getMatchingScanByUID(newScan, existing.getScans_scan()) : null;
            if (match2 != null) {
                if ((!StringUtils.equals(match2.getId(), newScan.getId())) || match2.getId().contains("-" + modalityCode)) {
                    //this UID has been mapped to a different scan ID (or possibly different file system path)
                    //update the prearc session to match
                    //these are applied after the others, to avoid temporary conflicts
                    uidMatches.add(new ScanRename(newScan, match2.getId(), match2));
                }
                //scan with matching UID is done (whether their ID's matched or not)
                continue;
            }

            final XnatImagescandataI sameId = MergeUtils.getMatchingScanById(newScan.getId(), existing.getScans_scan());
            if (sameId != null && (StringUtils.equals(sameId.getUid(), newScan.getUid()) || StringUtils.isEmpty(sameId.getUid()))) {
                //validate() lets this scan merge into the existing scan with its ID, which has no UID, so it stays
                //there whatever else in the session is renamed
                continue;
            }

            String  scanId    = newScan.getId();
            String  scanStub  = null;
            int     count     = 1;
            boolean needsMove = false;

            if (scanId.matches("^.*-" + modalityCode + "[0-9]+$")) {
                scanStub = scanId.substring(0, scanId.lastIndexOf("-"));
            }

            // Make sure there aren't any matches by ID. If there aren't needsMove stays false. And it identifies a good scan ID to use in the process.
            // The scan keeps its own ID when that is free. Once it needs a new one, the IDs of the other scans in the prearchive session are skipped too.
            while (usedIds.contains(scanId) || (needsMove && incomingIds.contains(scanId))) {
                scanId    = scanStub != null
                            ? scanStub + "-" + modalityCode + count++
                            : newScan.getId() + "-" + modalityCode + count++;
                needsMove = true;
            }

            usedIds.add(scanId);

            if (needsMove) {
                //the scan id conflicted with a pre-existing one, so we have to rename this one.
                renames.add(new ScanRename(newScan, scanId, null));
            }
        }

        renames.addAll(uidMatches);
        return renames;
    }

    /**
     * Refuses a set of renames in which one scan would be put on top of another scan in the prearchive session.
     *
     * <p>The renames are applied one after another, and each moves a scan's files and catalogs to where its new ID
     * keeps them. If another scan is still there, its catalog is replaced and its files are left in no catalog, and
     * nothing later notices. That happens when a scan is given an ID that a later scan in the list has not yet been
     * moved away from, or that an earlier scan in the list was given. A rename to an ID that an earlier rename has
     * already freed is fine.</p>
     *
     * <p>Only a scan that is merging into an existing scan can collide by ID, because its new ID is that scan's. A
     * scan that is renamed because its ID is taken gets an ID that no other scan in the prearchive session has (see
     * {@link #planRenames()}).</p>
     *
     * <p>Each rename is checked by scan ID and by folder. The two differ for a scan that is merging into an existing
     * scan, which goes where that scan keeps its catalogs: the folder named for the existing scan's ID in an archive
     * that XNAT laid out, but any scans folder in one that it didn't, such as the one named for the ID the existing
     * scan had before it was edited. Another scan in the prearchive session can be in that folder under an ID that no
     * rename touches.</p>
     *
     * @param renames The renames in the order they are applied.
     *
     * @throws ClientException When a rename would collide with another scan, or has no folder to go to. Nothing has
     *                         been renamed.
     */
    private void checkForCollisions(final List<ScanRename> renames) throws ClientException {
        final Map<String, XnatImagescandataI> scansById     = new HashMap<>();
        final Map<Path, XnatImagescandataI>   scansByFolder = new HashMap<>();
        for (final XnatImagescandataI scan : source.getScans_scan()) {
            scansById.put(scan.getId(), scan);
            for (final XnatAbstractresourceI resource : scan.getFile()) {
                if (resource instanceof XnatResourcecatalog cat) {
                    scansByFolder.put(getFolder(cat.getUri()), scan);
                }
            }
        }

        for (final ScanRename rename : renames) {
            final XnatImagescandataI scan   = rename.scan();
            final XnatImagescandataI holder = scansById.get(rename.newId());
            if (holder != null && holder != scan) {
                throw new ClientException(Status.CLIENT_ERROR_CONFLICT, "Scan " + scan.getId() + " would be renamed to " + rename.newId() + " to fit the existing session, but another scan in the prearchive session has that ID.", new Exception());
            }

            final List<Path> folders = new ArrayList<>();
            for (final XnatAbstractresourceI resource : scan.getFile()) {
                if (resource instanceof XnatResourcecatalog cat) {
                    final Path               folder   = getFolder(getDestCatalogPath(cat, scan.getId(), rename.newId(), rename.existingScan()));
                    final XnatImagescandataI occupant = scansByFolder.get(folder);
                    if (occupant != null && occupant != scan) {
                        throw new ClientException(Status.CLIENT_ERROR_CONFLICT, "Scan " + scan.getId() + " would be renamed to " + rename.newId() + " to fit the existing session, but its files would go into the folder of another scan in the prearchive session (" + occupant.getId() + ").", new Exception());
                    }
                    folders.add(folder);
                }
            }

            scansById.remove(scan.getId());
            scansById.put(rename.newId(), scan);
            scansByFolder.values().removeIf(moved -> moved == scan);
            folders.forEach(folder -> scansByFolder.put(folder, scan));
        }
    }

    /**
     * @param catalogPath A catalog's path, relative to the prearchive session folder.
     *
     * @return The folder the catalog is in, which is also where its files are.
     */
    private static Path getFolder(final String catalogPath) {
        return Paths.get(catalogPath).normalize().getParent();
    }

    /**
     * Indicates whether scan ID correction is needed.
     *
     * @return Returns <pre>true</pre> if scan ID correction is needed, <pre>false</pre> otherwise.
     */
    public boolean needsScanIdCorrection() {
        return needsScanIdCorrection;
    }

    private boolean validate() throws ClientException {
        if (existing == null) {
            return false;
        }

        boolean needsScanIdCorrection = false;
        for (final XnatImagescandataI newScan : source.getScans_scan()) {
            final XnatImagescandataI matchById = MergeUtils.getMatchingScanById(newScan.getId(), existing.getScans_scan());//match by ID
            if (matchById != null) {
                if (StringUtils.equals(matchById.getUid(), newScan.getUid())) {
                    if (!allowSessionMerge) {
                        throw new ClientException(Status.CLIENT_ERROR_CONFLICT, "Session already contains a scan (" + matchById.getId() + ") with the same UID and number.", new Exception());
                    }
                } else if (StringUtils.isNotEmpty(matchById.getUid())) {
                    if (!allowSessionMerge) {
                        throw new ClientException(Status.CLIENT_ERROR_CONFLICT, "Session already contains a scan (" + matchById.getId() + ") with the same number, but a different UID.", new Exception());
                    } else {
                        needsScanIdCorrection = true;
                    }
                }
            }
            final XnatImagescandataI matchByUid = MergeUtils.getMatchingScanByUID(newScan, existing.getScans_scan());//match by UID
            if (matchByUid != null && matchById == null) {
                // No existing scan has the new scan's ID, but one holds the same series under another ID: for example
                // "10-CT1" when the series was first archived with another series that has the same number, and "10"
                // now that it is sent on its own.
                if (allowSessionMerge && StringUtils.isNotBlank(newScan.getUid())) {
                    // call() renames the new scan to the existing scan's ID, so that the two merge.
                    needsScanIdCorrection = true;
                } else if (!overrideExceptions) {
                    // A scan with no UID gets here too: it is never renamed onto another scan with no UID.
                    throw new ClientException(Status.CLIENT_ERROR_CONFLICT, "Session already contains a scan with the same UID, but a different number (" + matchByUid.getId() + ").", new Exception());
                }
            }
        }
        return needsScanIdCorrection;
    }

    /**
     * Used to move a scan to a different scan ID within the prearchive, prior to transfer
     *
     * @param srcScan      The new scan to move to.
     * @param destScanId   The new scan ID.
     * @param srcScanId    The original scan ID
     * @param existingScan The scan in the existing session that the new scan is merging into, or null when the new scan
     *                     is not merging into an existing scan.
     *
     * @throws ClientException When the scan has no folder to go to. {@link #checkForCollisions(List)} has already
     *                         refused such a rename by the time a scan is moved.
     * @throws ServerException When an error occurs moving the specified scan.
     */
    private void moveScan(final XnatImagescandataI srcScan, final String destScanId, final String srcScanId, @Nullable final XnatImagescandataI existingScan) throws ClientException, ServerException {
        for (final XnatAbstractresourceI resource : srcScan.getFile()) {
            final XnatResourcecatalog cat                = (XnatResourcecatalog) resource;
            final String              srcScanCatalogPath = cat.getUri();
            final File                srcCatalog         = new File(source.getPrearchivepath(), srcScanCatalogPath);
            final String              srcScanFolderPath  = Paths.get(SCANS_DIR, srcScanId).toString();

            //confirm expected structure
            if (!srcCatalog.exists()) {
                throw new ServerException("Non-standard prearchive structure (no catalog)- failed scan rename.");
            }

            if (destScanId.equals(srcScanId)) {
                if (!srcScanCatalogPath.startsWith(srcScanFolderPath)) {
                    throw new ServerException("Non-standard prearchive structure (invalid catalog location)- failed scan rename.");
                }
            }

            // Each resource has its own catalog, so each gets its own destination.
            final String destScanCatalogPath   = getDestCatalogPath(cat, srcScanId, destScanId, existingScan);
            final File   destCatalogFile       = new File(source.getPrearchivepath(), destScanCatalogPath);
            final String originalScanFolder    = new File(source.getPrearchivepath(), srcScanCatalogPath).getParent();
            final File   destinationScanFolder = destCatalogFile.getParentFile();

            //get catalog bean
            CatalogUtils.CatalogData catalogData = new CatalogUtils.CatalogData(srcCatalog, prearcSession.getProject(), false);
            //move each entry to its new location
            final Map<File, File> fileMap = catalogData.catBean.getEntries_entry().stream().collect(
                                                               Collectors.toMap(entry -> new File(destinationScanFolder, entry.getUri()),
                                                                                entry -> ObjectUtils.defaultIfNull(CatalogUtils.getFile(entry, originalScanFolder, prearcSession.getProject()), NULL_FILE)))
                                                               .entrySet().stream()
                                                               .filter(entry -> !entry.getValue().equals(NULL_FILE)).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
            for (final Map.Entry<File, File> entry : fileMap.entrySet()) {
                final File source      = entry.getValue();
                final File destination = entry.getKey();
                try {
                    FileUtils.MoveFile(source, destination, false);
                } catch (IOException e) {
                    throw new ServerException("An error occurred trying to move the file " + source.getAbsolutePath() +
                                              " to the destination " + destination.getAbsolutePath(), e);
                }
            }

            //move catalog file
            try {
                if (!StringUtils.equals(srcCatalog.getAbsolutePath(), destCatalogFile.getAbsolutePath())) {
                    FileUtils.MoveFile(srcCatalog, destCatalogFile, true);
                }
            } catch (IOException e) {
                throw new ServerException(e);
            }

            // fix the file path
            cat.setUri(destScanCatalogPath);
        }

        srcScan.setId(destScanId);
        try {
            updatePrearchiveSessionXML(prearcSession.getSessionDir().getAbsolutePath(), source);
        } catch (Throwable e) {
            throw new ServerException(e);
        }
    }

    /**
     * Works out where a resource's catalog goes when its scan is moved to another scan ID.
     *
     * <p>A scan that is merging into an existing scan uses the catalog path of that scan's resource with the same
     * label, so that the two resources end up in one folder with one catalog. Anything else gets the standard
     * layout for the new scan ID: a scan that is not merging into an existing scan, a resource the existing scan
     * doesn't have, and an existing resource that isn't a catalog.</p>
     *
     * <p>An existing catalog that isn't under a scans folder is refused. Its path can't be turned into one inside the
     * prearchive session, and with the standard layout the merge would write one catalog for both resources in the
     * new folder and leave the existing files where they are, in no catalog.</p>
     *
     * @param cat          The resource in the prearchive session.
     * @param srcScanId    The scan's ID before the move.
     * @param destScanId   The new scan ID.
     * @param existingScan The scan in the existing session that the new scan is merging into, or null.
     *
     * @return The catalog's path, relative to the prearchive session folder.
     *
     * @throws ClientException When the existing scan keeps the resource's catalog outside a scans folder.
     */
    private static String getDestCatalogPath(final XnatResourcecatalog cat, final String srcScanId, final String destScanId, @Nullable final XnatImagescandataI existingScan) throws ClientException {
        final String label = cat.getLabel();
        if (existingScan != null && MergeUtils.getMatchingResource(cat, existingScan.getFile()) instanceof XnatResourcecatalogI existingCat) {
            final String archivedPath = existingCat.getUri();
            final int    scansIndex   = StringUtils.lastIndexOf(archivedPath, SCANS_DIR);
            if (scansIndex < 0) {
                throw new ClientException(Status.CLIENT_ERROR_CONFLICT, "Scan " + srcScanId + " is the same series as existing scan " + existingScan.getId() + ", but that scan's " + label + " catalog is not in a " + SCANS_DIR + " folder, so the two can't be merged.", new Exception());
            }
            return archivedPath.substring(scansIndex);
        }

        final String name = RESOURCE_LABEL_DICOM.equals(label) ? "scan_" + destScanId + "_catalog.xml" : "scan_" + destScanId + "_" + label + "_catalog.xml";
        return Paths.get(SCANS_DIR, destScanId, label, name).toString();
    }

    /**
     * Updates the prearchive session XML, if possible. Errors here are logged but not
     * otherwise handled; messing up the prearchive session XML is not a disaster.
     *
     * @param prearcSessionPath path of session directory in prearchive
     */
    private void updatePrearchiveSessionXML(final String prearcSessionPath, final XnatImagesessiondata newSession) {
        final File prearcSessionDir = new File(prearcSessionPath);
        try (final FileWriter prearcXML = new FileWriter(prearcSessionDir.getPath() + ".xml")) {
            log.debug("Preparing to update prearchive XML for {}", newSession);
            ((XFTItem) newSession.getItem().clone()).toXML(prearcXML, false);
        } catch (RuntimeException e) {
            log.error("unable to update prearchive session XML", e);
            warning("updated prearchive session XML could not be written: " + e.getMessage());
        } catch (SAXException e) {
            log.error("attempted to write invalid updated prearchive session XML", e);
            warning("updated prearchive session XML is invalid: " + e.getMessage());
        } catch (FileNotFoundException e) {
            log.error("unable to update prearchive session XML", e);
            warning("prearchive session XML not found, cannot update");
        } catch (IOException e) {
            log.error("error updating prearchive session XML", e);
            warning("could not update prearchive session XML: " + e.getMessage());
        }
    }
}
