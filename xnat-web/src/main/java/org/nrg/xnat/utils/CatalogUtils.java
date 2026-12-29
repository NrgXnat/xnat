/*
 * web: org.nrg.xnat.utils.CatalogUtils
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.utils;

import static org.apache.commons.io.FileUtils.deleteQuietly;
import static org.apache.commons.io.FileUtils.listFiles;

import com.google.common.base.Joiner;
import com.google.common.collect.Lists;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.codec.binary.Hex;
import org.apache.commons.codec.digest.DigestUtils;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.io.filefilter.*;
import org.apache.commons.lang3.RegExUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.nrg.action.ClientException;
import org.nrg.action.ServerException;
import org.nrg.config.entities.Configuration;
import org.nrg.config.exceptions.ConfigServiceException;
import org.nrg.framework.constants.Scope;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.bean.*;
import org.nrg.xdat.bean.base.BaseElement;
import org.nrg.xdat.bean.reader.XDATXMLReader;
import org.nrg.xdat.model.*;
import org.nrg.xdat.om.*;
import org.nrg.xdat.om.base.BaseXnatExperimentdata;
import org.nrg.xft.XFTTable;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.event.EventUtils;
import org.nrg.xft.security.UserI;
import org.nrg.xft.utils.FileUtils;
import org.nrg.xft.utils.UnsafePathException;
import org.restlet.data.Status;
import org.nrg.xft.utils.fileExtraction.FileExtractor;
import org.nrg.xft.utils.zip.ZipUtils;
import org.nrg.xnat.exceptions.ResourceBusyException;
import org.nrg.xnat.helpers.file.StoredFile;
import org.nrg.xnat.helpers.resource.XnatResourceInfo;
import org.nrg.xnat.helpers.resource.XnatResourceInfoMap;
import org.nrg.xnat.presentation.ChangeSummaryBuilderA;
import org.nrg.xnat.restlet.util.FileWriterWrapperI;
import org.nrg.xnat.services.archive.RemoteFilesService;
import org.nrg.xnat.turbine.utils.ArchivableItem;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.io.*;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * @author timo
 */
@Slf4j
@SuppressWarnings({"deprecation", "UnusedReturnValue"})
public class CatalogUtils {

    public final static String[] FILE_HEADERS = {"Name", "Size", "URI", "collection", "file_tags", "file_format", "file_content", "cat_ID", "digest"};
    public final static String[] FILE_HEADERS_W_FILE = {"Name", "Size", "URI", "collection", "file_tags", "file_format", "file_content", "cat_ID", "file", "digest"};

    public static final String PROJECT_PATH  = "projectPath";
    public static final String ABSOLUTE_PATH = "absolutePath";
    public static final String LOCATOR       = "locator";
    public static final String URI           = "URI";
    public static final String XNAT_TMP_UPLOAD_PREFIX = ".xnat-tmp-upload-";
    public static final IOFileFilter XNAT_CATALOGABLE_FILE_FILTER = new AndFileFilter(new NotFileFilter(new SuffixFileFilter("_catalog.xml")),
            new NotFileFilter(new PrefixFileFilter(ThreadAndProcessFileLock.LOCKFILE_PREFIX)),
            new NotFileFilter(new PrefixFileFilter(XNAT_TMP_UPLOAD_PREFIX)));

    public static class CatalogEntryAttributes {
        public String relativePath;
        public String name;
        public long size;
        public Date lastModified;
        public String md5;
        public String format;
        public String content;

        public CatalogEntryAttributes(String relativePath, String name, long size, Date lastModified, String md5, String format, String content) {
            this.relativePath = relativePath;
            this.name = name;
            this.size = size;
            this.md5 = md5;
            this.lastModified = lastModified;
            this.format = format;
            this.content = content;
        }
    }

    public static class CatalogData {
        @Nullable
        public XnatResourcecatalog catRes = null;

        @Nonnull
        public File catFile;

        @Nullable
        public String catFileChecksum = null;

        @Nonnull
        public String catPath;

        @Nonnull
        public CatCatalogBean catBean;

        @Nullable
        public String project;

        /**
         * This constructor is provided for backwards compatibility, it shouldn't be used if you can avoid it,
         * esp if parameters are null
         * @param catBean the catalog bean
         * @param catFile the catalog file
         * @param project the project
         * @param catFileChecksum the checksum of the cat file when it was read
         */
        @Deprecated
        public CatalogData(@Nonnull CatCatalogBean catBean, @Nonnull File catFile, @Nullable String project,
                           @Nullable String catFileChecksum) {
            this.catBean = catBean;
            this.catFile = catFile;
            this.project = project;
            this.catFileChecksum = catFileChecksum;
            this.catPath = catFile.getParent();
        }

        public CatalogData(@Nonnull File catFile, @Nullable String project) throws ServerException {
            this(catFile, project, true);
        }

        public CatalogData(@Nonnull File catFile, @Nullable String project, boolean create) throws ServerException {
            this(catFile, null, project, null, create);
        }

        public CatalogData(@Nonnull File catFile, @Nullable XnatResourcecatalog catRes, @Nullable String project)
                throws ServerException {
            this(catFile, catRes, project, null);
        }

        public CatalogData(@Nonnull File catFile, @Nullable XnatResourcecatalog catRes, @Nullable String project,
                           @Nullable String catId) throws ServerException {
            this(catFile, catRes, project, catId, true);
        }

        public CatalogData(@Nonnull File catFile, @Nullable XnatResourcecatalog catRes, @Nullable String project,
                           @Nullable String catId, boolean create) throws ServerException {
            this(catFile, catRes, project, catId, create, false);
        }

        /**
         * @param lockHeld true when the caller already holds the exclusive lock on the catalog file (see
         *                 {@link CatalogUtils#updateCatalog(File, XnatResourcecatalog, String, boolean, Predicate)}),
         *                 so the read takes no lock of its own.
         */
        private CatalogData(@Nonnull File catFile, @Nullable XnatResourcecatalog catRes, @Nullable String project,
                            @Nullable String catId, boolean create, boolean lockHeld) throws ServerException {
            this.catFile = catFile;
            this.catPath = this.catFile.getParent();
            this.catRes  = catRes;
            if (this.catFile.exists()) {
                this.catBean = readCatalogBeanFromCatalogFile(catId, lockHeld);
            } else if (create) {
                CatCatalogBean cat = new CatCatalogBean();
                if (StringUtils.isNotBlank(catId)) cat.setId(catId);
                this.catBean = cat;
            } else {
                throw new ServerException(this.catFile.getAbsolutePath() + " doesn't exist");
            }

            // Determine project: it may be provided to this constructor, it may be in the catalog as a metafield,
            // or we may need to get it from the resource by running a SQL query
            if (StringUtils.isBlank(project)) {
                project = getCatalogProject(catBean);
                if (StringUtils.isBlank(project) && catRes != null) {
                    project = queryResourceProject();
                }
            }
            this.project = project;
            setCatalogProject(catBean, this.project);
        }

        private CatCatalogBean readCatalogBeanFromCatalogFile(final String catId, final boolean lockHeld) throws ServerException {
            CatCatalogBean cat = null;
            ThreadAndProcessFileLock fl = null;
            try {
                fl = lockHeld ? null : ThreadAndProcessFileLock.getThreadAndProcessFileLock(catFile, true);
                if (fl != null) {
                    fl.tryLock(2L, TimeUnit.MINUTES);
                }
                //log.trace("{} reader start: {}", System.currentTimeMillis(), fl.toString());
                try {
                    cat = parseCatalogFile(catId);
                } finally {
                    if (fl != null) {
                        fl.unlock();
                    }
                    //log.trace("{} reader finish: {}", System.currentTimeMillis(), fl.toString());
                }
            } catch (IOException e) {
                // The lock's message says what failed: a timeout names the file and how long the read waited.
                throw new ServerException(e.getMessage(), e);
            } finally {
                // Only release our reference if we actually obtained one, otherwise we'd decrement another accessor's
                if (fl != null) {
                    ThreadAndProcessFileLock.removeThreadAndProcessFileLock(catFile);
                }
            }

            if (cat == null) {
                throw new ServerException("No catalog bean stored in " + catFile);
            }
            return cat;
        }

        /**
         * Reads and parses the catalog file and records its checksum. Takes no lock: the caller holds one.
         *
         * @return The catalog bean, or null when the file could not be read or parsed (already logged).
         */
        @Nullable
        private CatCatalogBean parseCatalogFile(final String catId) {
            InputStream inputStream = null;
            try {
                // One read of the file serves both the parse and the checksum the writer later compares
                // against; a catalog is small, and on a network mount a second read would be mostly latency.
                final byte[] bytes = Files.readAllBytes(catFile.toPath());
                if (catFile.getName().endsWith(".gz")) {
                    inputStream = new GZIPInputStream(new ByteArrayInputStream(bytes));
                } else {
                    inputStream = new ByteArrayInputStream(bytes);
                }

                final XDATXMLReader reader = new XDATXMLReader();
                BaseElement base;
                try {
                    base = reader.parse(inputStream);
                } catch (SAXParseException exception) {
                    if (exception.getColumnNumber() == 1 && exception.getLineNumber() == 1 && StringUtils.startsWith(exception.getMessage(), PREMATURE_EOF)) {
                        log.warn("Tried to read the catalog file at {}, but it was empty. I'm going to regenerate the catalog but you should know something happened to the original file.", catFile.getAbsolutePath());
                        final CatCatalogBean catalog = new CatCatalogBean();
                        catalog.setId(catId);
                        base = catalog;
                    } else {
                        throw exception;
                    }
                }
                if (base instanceof CatCatalogBean bean) {
                    catFileChecksum = DigestUtils.md5Hex(bytes);
                    return bean;
                }
            } catch (FileNotFoundException | NoSuchFileException exception) {
                log.error("Couldn't find file: {}", catFile, exception);
            } catch (IOException exception) {
                log.error("Error occurred reading file: {}", catFile, exception);
            } catch (SAXException exception) {
                log.error("Error processing XML in file: {}", catFile, exception);
            } finally {
                try {
                    if (inputStream != null) inputStream.close();
                } catch (IOException e) {
                    // Ignore
                }
            }
            return null;
        }

        @Nullable
        private String queryResourceProject() {
            Integer id;
            if (catRes == null || (id = catRes.getXnatAbstractresourceId()) == null) {
                return null;
            }
            NamedParameterJdbcTemplate template = getNamedParameterJdbcTemplateInstance();
            if (template == null) {
                log.error("Unable to query for resource project bc couldn't acquire NamedParameterJdbcTemplate");
                return null;
            }
            final List<String> projects = template.query(QUERY_PROJECT_FROM_RESOURCE, new MapSqlParameterSource("abstractResourceId", id), (resultSet, index) -> resultSet.getString("project"));
            if (projects.isEmpty()) {
                log.warn("No projects associated with resource {}", catRes);
                return null;
            } else if (projects.size() > 1) {
                log.warn("Multiple projects associated with resource id={}: {}. Using the first...", id, projects);
            }
            return projects.getFirst();
        }

        public static Optional<CatalogData> get(final XnatResourcecatalog catalogResource, @Nullable final String projectId)
                throws ServerException {
            File catalogFile = new File(catalogResource.getUri());
            if (!catalogFile.exists()) {
                return Optional.empty();
            }
            return Optional.of(new CatalogData(catalogFile, catalogResource, projectId));
        }

        @Nonnull
        public static CatalogData getOrCreate(ArchivableItem item, final XnatResourcecatalogI resource)
                throws ServerException {
            String archivePath;
            try {
                archivePath = item.getArchiveRootPath();
            } catch (BaseXnatExperimentdata.UnknownPrimaryProjectException e) {
                throw new ServerException("Unable to determine item archive root path for " + item.getId());
            }
            return getOrCreate(archivePath, resource, item.getProject());
        }

        @Nonnull
        public static CatalogData getOrCreate(final String rootPath,
                                              final XnatResourcecatalogI resource,
                                              @Nullable final String project)
                throws ServerException {
            File f = getOrCreateCatalogFile(rootPath, resource, project);
            XnatResourcecatalog catRes = (resource instanceof XnatResourcecatalog xr) ?
                    xr : null;
            return new CatalogData(f, catRes, project);
        }

        @Nonnull
        public static CatalogData getOrCreateAndClean(final String rootPath,
                                                      final XnatResourcecatalogI resource,
                                                      final boolean includeFullPaths,
                                                      @Nullable final String project) throws ServerException {
            return getOrCreateAndClean(rootPath, resource, includeFullPaths, project, null, null);
        }

        /**
         * As {@link #getOrCreateAndClean(String, XnatResourcecatalogI, boolean, String)} for callers that only read:
         * the catalog is located with {@link CatalogUtils#findCatalogFile(String, XnatResourcecatalogI)}, a gzipped
         * catalog is read in place, and a missing catalog is reported rather than created. Nothing is written.
         *
         * @throws ServerException if the resource has no catalog file, or it cannot be read.
         */
        @Nonnull
        public static CatalogData getExistingAndClean(final String rootPath,
                                                      final XnatResourcecatalogI resource,
                                                      final boolean includeFullPaths,
                                                      @Nullable final String project) throws ServerException {
            final File catalogFile = findCatalogFile(rootPath, resource);
            if (catalogFile == null) {
                throw new ServerException("No catalog file for resource " + resource.getUri() + " under " + rootPath);
            }
            final XnatResourcecatalog catRes = (resource instanceof XnatResourcecatalog xr) ? xr : null;
            final CatalogData catalogData = new CatalogData(catalogFile, catRes, project, null, false);
            formalizeCatalog(catalogData.catBean, catalogData.catPath, catalogData.project, null, null);
            if (includeFullPaths) {
                CatCatalogMetafieldBean mf = new CatCatalogMetafieldBean();
                mf.setName("CATALOG_LOCATION");
                mf.setMetafield(catalogData.catPath);
                catalogData.catBean.addMetafields_metafield(mf);
            }
            return catalogData;
        }

        @Nonnull
        public static CatalogData getOrCreateAndClean(final String rootPath,
                                                      final XnatResourcecatalogI resource,
                                                      final boolean includeFullPaths,
                                                      @Nullable final String project,
                                                      final UserI user,
                                                      final EventMetaI c) throws ServerException {
            CatalogData catalogData = getOrCreate(rootPath, resource, project);

            formalizeCatalog(catalogData.catBean, catalogData.catPath, catalogData.project, user, c);

            if (includeFullPaths) {
                CatCatalogMetafieldBean mf = new CatCatalogMetafieldBean();
                mf.setName("CATALOG_LOCATION");
                mf.setMetafield(catalogData.catPath);
                catalogData.catBean.addMetafields_metafield(mf);
            }
            return catalogData;
        }
    }

    public static boolean getChecksumConfiguration(final XnatProjectdata project) throws ConfigServiceException {
        final String projectId = project.getId();
        final Configuration configuration = XDAT.getConfigService().getConfig("checksums", "checksums",
                StringUtils.isBlank(projectId) ? Scope.Site : Scope.Project, projectId);

        if (configuration != null) {
            final String checksumProperty = XDAT.getSiteConfigurationProperty("checksums");
            if (!StringUtils.isBlank(checksumProperty)) {
                return Boolean.parseBoolean(checksumProperty);
            }
        }

        return getChecksumConfiguration();
    }

    public static Boolean getChecksumConfiguration() throws ConfigServiceException {
        if (_checksumConfig == null) {
            String checksumProperty = XDAT.getSiteConfigurationProperty("checksums");
            if (!StringUtils.isBlank(checksumProperty)) {
                _checksumConfig = new AtomicBoolean(Boolean.parseBoolean(checksumProperty));
            }
        }
        return _checksumConfig.get();
    }

    /**
     * This sets the cached value for the checksum configuration. Note that this does <i>not</i> set the persisted
     * configuration value for the checksum configuration. This is used by the {@link org.nrg.xnat.utils.ChecksumsSiteConfigurationListener}
     * to update the cached value whenever the database value is changed elsewhere.
     *
     * @param checksumConfig The value to set for the cached checksum configuration setting.
     * @return The previous value for the cached checksum configuration setting.
     */
    public static Boolean setChecksumConfiguration(boolean checksumConfig) {
        try {
           getChecksumConfiguration();
        } catch(ConfigServiceException ignore) {}
        return _checksumConfig.getAndSet(checksumConfig);
    }

    public static void calculateResourceChecksums(final CatalogData catalogData) {
        for (CatEntryI entry : catalogData.catBean.getEntries_entry()) {
            CatalogUtils.setChecksum(entry, catalogData.catPath, catalogData.project);
        }
    }

    /**
     * Set digest field on entry with corresponding MD5
     *
     * @param entry CatEntryI for operation
     * @param path  Path to catalog (used for relative paths)
     * @param project The project
     * @return true if entry was modified, false if not.
     */
    private static boolean setChecksum(final CatEntryI entry, final String path, final String project) {
        if (StringUtils.isBlank(entry.getDigest())) {//this should only occur if the MD5 isn't already there.
            // Catalogs are sometimes generated by client tools / contain remote URLs.
            // Thus, URI may not stay relative to the catalog, as XNAT would make them.
            final File file = CatalogUtils.getFile(entry, path, project);
            if (file != null && file.exists()) {//fail safe to missing files, maybe the files haven't been put in place yet...
                final String checksum = getHash(file);
                if (StringUtils.isNotBlank(checksum)) {
                    entry.setDigest(checksum);
                    return true;
                }
            }
        }

        return false;
    }

    /**
     * Calculates a checksum hash for the submitted file based on the currently configured hash algorithm. Note that
     * currently XNAT only supports MD5 hashes. If an error occurs while calculating the checksum, the error is
     * logged and this method returns an empty string.
     *
     * Note that this method will attempt to obtain a read lock for this file. If you already have the lock, use
     * {@link #getHash(File, boolean)}
     *
     * @param file The file for which the checksum should be calculated.
     *
     * @return The checksum for the file if successful, an empty string otherwise.
     */
    @Nonnull
    public static String getHash(final File file) {
        return getHash(file, true);
    }

    /**
     * Calculates a checksum hash for the submitted file based on the currently configured hash algorithm. Note that
     * currently XNAT only supports MD5 hashes. If an error occurs while calculating the checksum, the error is
     * logged and this method returns an empty string.
     *
     * @param file The file for which the checksum should be calculated.
     * @param needLock set to false if you already have a lock for the file (attempting to acquire another would
     *                 result in deadlock)
     * @return The checksum for the file if successful, an empty string otherwise.
     */
    @Nonnull
    public static String getHash(File file, boolean needLock) {
        return getHash(file, needLock, "MD5");
    }

    @SuppressWarnings("SameParameterValue")
    @Nonnull
    private static String getHash(File file, boolean needLock, String hashType) {
        String digest = "";
        try {
            MessageDigest md5 = MessageDigest.getInstance(hashType);

            //read into buffer and update md5
            ThreadAndProcessFileLock fl = null;
            try {
                if (needLock) {
                    fl = ThreadAndProcessFileLock.getThreadAndProcessFileLock(file, true);
                    fl.tryLock(10L, TimeUnit.SECONDS);
                }
                try (RandomAccessFile store = new RandomAccessFile(file, "r");
                     FileChannel channel = store.getChannel()) {
                    ByteBuffer buffer = ByteBuffer.allocate(1024);
                    while (channel.read(buffer) > 0) {
                        buffer.flip();
                        md5.update(buffer);
                        buffer.clear();
                    }

                    //compute hex
                    digest = Hex.encodeHexString(md5.digest());

                } catch (IOException e) {
                    log.error("Error computing file hash for {}", file.getAbsolutePath(), e);
                } finally {
                    if (needLock) fl.unlock();
                }
            } catch (IOException e) {
                log.error("Unable to obtain read lock for file {}", file.getAbsolutePath(), e);
            } finally {
                if (fl != null) ThreadAndProcessFileLock.removeThreadAndProcessFileLock(file);
            }
        } catch(NoSuchAlgorithmException e){
            log.error("Unsupported hashing algorithm {}", hashType, e);
        }
        return digest;
    }

    /**
     * Get the relative path for the file indicated by the catalog entry.
     * Originally/by default, the relative path is in the URI attribute, but now that we support URL paths as URIs,
     * we store the relative path in the ID attribute (and also the cachePath if it's a URL).
     *
     * So: default to relative path = URI for backward compatibility (old IDs not set correctly), but if URI is an
     * absolute path, we try cachePath and then ID for the relative path.
     *
     * @param entry the catalog entry
     * @return the relative path
     */
    @SuppressWarnings("unused")
    public static String getRelativePathForCatalogEntry(final CatEntryI entry) {
        return getRelativePathForCatalogEntry(entry, null);
    }

    /**
     * The same as {@link #getRelativePathForCatalogEntry(CatEntryI)}, but if cachePath and ID are both blank and
     * a catalog path is provided, try to get a relative path by relativizing the URI against the catalog path
     *
     * @param entry the catalog entry
     * @param catalogPath the catalog path
     * @return the relative path
     */
    public static String getRelativePathForCatalogEntry(CatEntryI entry, String catalogPath) {
        // Originally/by default, the relative path is the URI, but now we support URL paths as URIs, it should be the ID (and
        // the cachePath if it's a URL). Still, we default to URI for backward compatibility (old IDs not set correctly)
        String uri = entry.getUri();
        String relPath = null;
        if (FileUtils.IsAbsolutePath(uri)) {
            relPath = StringUtils.defaultIfBlank(entry.getCachepath(), entry.getId());
            if (StringUtils.isBlank(relPath) && catalogPath != null) {
                // Try to relativize against parent
                relPath = Path.of(catalogPath).relativize(Path.of(uri)).toString();
            }
        }
        return StringUtils.defaultIfBlank(relPath, uri);
    }

    /**
     * Get catalog entry details
     * @param cat           the catalog bean
     * @param parentPath    the parent directory path
     * @param uriPath       the parent uri
     * @param _resource     the catalog resource
     * @param includeFile   T/F include java file object (includes pulling file if not local)
     * @param filter        catalog entry filter
     * @param proj          the project
     * @param locator       desired locator string, one of URI (uriPath + /RELPATH), absolutePath (path to entry,
     *                      may be remote URL), projectPath (path to entry relative to proj archive path, may be remote
     *                      URL)
     *
     * @return list of object arrays containing:
     *  0: name, 1: size, 2: URI/absolutePath/projectPath (based on locator input string), 3: label,
     *  4: cav of fields and tags, 5: format, 6: content, 7: abstract resource id, 8: file object if includeFile,
     *  8 or 9: MD5 digest
     *  (see also CatalogUtils.FILE_HEADERS_W_FILE / CatalogUtils.FILE_HEADERS)
     */
    public static List<Object[]> getEntryDetails(final @Nonnull CatCatalogI cat, final String parentPath,
                                                 final String uriPath, final XnatResource _resource,
                                                 final boolean includeFile, final CatEntryFilterI filter,
                                                 @Nullable final XnatProjectdata proj, final String locator) {
        final List<Object[]> catalogEntries = new ArrayList<>();
        for (final CatCatalogI subset : cat.getSets_entryset()) {
            catalogEntries.addAll(getEntryDetails(subset, parentPath, uriPath, _resource, includeFile, filter, proj, locator));
        }

        final String projectId;
        if (proj == null) {
            projectId = cat instanceof CatCatalogBean ccb ? getCatalogProject(ccb) : null;
        } else {
            projectId = proj.getId();
        }
        for (final CatEntryI entry : cat.getEntries_entry()) {
            if (filter == null || filter.accept(entry)) {
                final List<Object> row = Lists.newArrayList();
                final String entryPath = StringUtils.replace(FileUtils.AppendRootPath(parentPath, entry.getUri()),
                        "\\", "/");
                String name = entry.getName();
                if (StringUtils.isEmpty(name)) {
                    name = entryPath.replaceAll(".*/", "");
                }
                String size = getCatalogEntrySizeString(entry);
                File file = null;
                if (includeFile || StringUtils.isEmpty(size) || StringUtils.isEmpty(name)) {
                    file = getFile(entry, parentPath, projectId);
                    if (file != null) {
                        name = file.getName();
                        size = String.valueOf(file.length());
                    } else {
                        log.warn("Unable to locate file for catalog entry {}. Using metadata from catalog for " +
                                "now, but catalog {}/{} should probably be refreshed", entry, parentPath, cat.getId());
                    }
                }
                row.add(name);
                //TODO Why are we always setting size = 0 when includeFile = true? This looks broken, but I'm not going
                // to fix it in case things are coded against it as-is
                row.add(includeFile ? 0 : size);
                if (locator.equalsIgnoreCase(URI)) {
                    row.add(FileUtils.AppendSlash(uriPath, "") + getRelativePathForCatalogEntry(entry, parentPath));
                } else if (locator.equalsIgnoreCase(ABSOLUTE_PATH)) {
                    row.add(entryPath);
                } else if (locator.equalsIgnoreCase(PROJECT_PATH)) {
                    String projectPath;
                    try {
                        assert proj != null;
                        projectPath = Path.of(proj.getRootArchivePath()).relativize(Path.of(entryPath)).toString();
                    } catch (IllegalArgumentException e) {
                        // Not relative to project, likely a full path
                        projectPath = entryPath;
                    }
                    row.add(projectPath);
                } else {
                    row.add("");
                }
                row.add(_resource.getLabel());
                final List<String> fieldsAndTags = Lists.newArrayList();
                for (CatEntryMetafieldI meta : entry.getMetafields_metafield()) {
                    if (!meta.getName().equals(SIZE)) {
                        fieldsAndTags.add(meta.getName() + "=" + meta.getMetafield());
                    }
                }
                for (CatEntryTagI tag : entry.getTags_tag()) {
                    fieldsAndTags.add(tag.getTag());
                }
                row.add(Joiner.on(",").join(fieldsAndTags));
                row.add(entry.getFormat());
                row.add(entry.getContent());
                row.add(_resource.getXnatAbstractresourceId());
                if (includeFile) {
                    row.add(file);
                }
                row.add(entry.getDigest());
                catalogEntries.add(row.toArray());
            }
        }

        return catalogEntries;
    }

    @Nullable
    public static String getCatalogProject(CatCatalogBean cat) {
        String project = null;
        CatCatalogMetafieldI mf = getMetaFieldByName(cat, PROJECT);
        if (mf != null) {
            project = mf.getMetafield();
        }
        return project;
    }
    public static boolean setCatalogProject(CatCatalogBean cat, String project) {
        return setMetaFieldByName(cat, PROJECT, project);
    }

    public static String getCatalogEntrySizeString(CatEntryI entry) {
        String size = "";
        CatEntryMetafieldI mf = getMetaFieldByName(entry, SIZE);
        if (mf != null) {
            size = mf.getMetafield();
        }
        return size;
    }

    public static long getCatalogEntrySize(CatEntryI entry) {
        String sizeStr = getCatalogEntrySizeString(entry);
        return Long.parseLong(StringUtils.defaultIfBlank(sizeStr,"0"));
    }

    /**
     * Takes a size of a file or heap of memory in the form of a long and returns a formatted readable version in the
     * form of byte units. For example, 46 would become 46B, 1,024 would become 1KB, 1,048,576 would become 1MB, etc.
     *
     * @param size The size in bytes to be formatted.
     * @return A formatted string representing the byte size.
     */
    public static String formatSize(long size) {
        if (size < 1024) {
            return size + " B";
        }
        int exp = (int) (Math.log(size) / Math.log(1024));
        return "%.1f %sB".formatted(size / Math.pow(1024, exp), "KMGTPE".charAt(exp - 1));
    }

    /**
     * Formats an object's file statistics for display.
     *
     * @param label     The label of the object (session, scan, resource, etc.)
     * @param fileCount The number of files that compose the object.
     * @param rawSize   The size of the files that compose the object.
     * @return A formatted display of the file statistics.
     */
    @SuppressWarnings("unused")
    public static String formatFileStats(final String label, final long fileCount, final Object rawSize) {
        long size = 0;
        if (rawSize != null) {
            if (rawSize instanceof Integer integer) {
                size = integer;
            } else if (rawSize instanceof Long long1) {
                size = long1;
            }
        }
        if (label == null || label.equals("") || label.equalsIgnoreCase("total")) {
            return "%s in %s files".formatted(formatSize(size), fileCount);
        }
        return "%s: %s in %s files".formatted(label, formatSize(size), fileCount);
    }

    @SuppressWarnings("unused")
    public static Map<File, CatEntryI> getCatalogEntriesForFiles(final String rootPath,
                                                                 final XnatResourcecatalog catalog,
                                                                 final List<File> files,
                                                                 final String project) {
        final Map<File, CatEntryI> entries = new HashMap<>();

        CatalogData catalogData;
        try {
            catalogData = CatalogData.getOrCreate(rootPath, catalog, project);
        } catch (ServerException e) {
            log.error("Unable to locate or create catalog for resource {}", catalog.getXnatAbstractresourceId(), e);
            return entries;
        }

        final String parentPath = catalogData.catPath;
        for (final CatEntryI entry : catalogData.catBean.getEntries_entry()) {
            final File file = getFile(entry, parentPath, project);
            if (file != null && files.contains(file)) {
                entries.put(file, entry);
            }
        }
        return entries;
    }

    @Nullable
    public static CatCatalogMetafieldI getMetaFieldByName(CatCatalogBean cat, String name) {
        for (CatCatalogMetafieldI mf : cat.getMetafields_metafield()) {
            if (mf.getName().equals(name)) {
                return mf;
            }
        }
        return null;
    }

    @Nullable
    public static CatEntryMetafieldI getMetaFieldByName(CatEntryI entry, String name) {
        for (CatEntryMetafieldI mf : entry.getMetafields_metafield()) {
            if (mf.getName().equals(name)) {
                return mf;
            }
        }
        return null;
    }

    public static boolean setMetaFieldByName(CatCatalogBean cat, String name, String value) {
        CatCatalogMetafieldI mf = getMetaFieldByName(cat, name);
        if (mf == null) {
            mf = new CatCatalogMetafieldBean();
            mf.setName(name);
            mf.setMetafield(value);
            cat.addMetafields_metafield((CatCatalogMetafieldBean) mf);
            return true;
        } else {
            String currentValue;
            if ((currentValue = mf.getMetafield()) == null || !currentValue.equals(value)) {
                mf.setMetafield(value);
                return true;
            }
        }
        return false;
    }

    public static boolean setMetaFieldByName(CatEntryI entry, String name, String value) {
        CatEntryMetafieldI mf = getMetaFieldByName(entry, name);
        if (mf == null) {
            mf = new CatEntryMetafieldBean();
            mf.setName(name);
            mf.setMetafield(value);
            try {
                entry.addMetafields_metafield(mf);
                return true;
            } catch (Exception e) {
                log.error("Unable to set size metafield", e);
            }
        } else {
            if (!mf.getMetafield().equals(value)) {
                mf.setMetafield(value);
                return true;
            }
        }
        return false;
    }

    /**
     * Adds the {@link #RELATIVE_PATH relative path} and {@link #SIZE size} metafields to the submitted {@link CatEntryBean catalog entry bean}. Sets entry's cachePath to the relative path.
     *
     * @param entry    The catalog entry bean.
     * @param relative The relative path to the bean's associated resources.
     * @param size     The total size of the bean's associated resources.
     */
    public static void setCatEntryBeanMetafields(final CatEntryBean entry, final String relative, final String size) {
        entry.setCachepath(relative);
        setMetaFieldByName(entry, RELATIVE_PATH, relative);
        setMetaFieldByName(entry, SIZE, size);
    }

    /**
     * Refresh catalog bean and write catalog to file

     * @param catalogData           catalog data object
     * @param user                  user for transaction
     * @param resourceMap           map of resource metadata
     * @param now                   event for transaction
     * @param addUnreferencedFiles  add files present in directory but not in catalog
     * @param removeMissingFiles    remove catalog entries for files not present in directory
     * @param populateStats         update size and count on catalog resource object
     * @throws Exception            for issues writing the catalog file or saving the resource
     */
    public static void refreshAndWriteCatalog(final CatalogData catalogData,
                                              final UserI user,
                                              final XnatResourceInfoMap resourceMap,
                                              final EventMetaI now,
                                              final boolean addUnreferencedFiles,
                                              final boolean removeMissingFiles,
                                              final boolean populateStats) throws Exception {
        refreshAndWriteCatalog(catalogData, user, resourceMap, now, addUnreferencedFiles, removeMissingFiles,
                populateStats, getChecksumConfiguration());
    }

    /**
     * Refresh catalog bean and write catalog to file

     * @param catalogData           catalog data object
     * @param user                  user for transaction
     * @param resourceMap           map of resource metadata
     * @param now                   event for transaction
     * @param addUnreferencedFiles  add files present in directory but not in catalog
     * @param removeMissingFiles    remove catalog entries for files not present in directory
     * @param populateStats         update size and count on catalog resource object
     * @param checksums             compute checksums of files in catalog
     * @throws Exception            for issues writing the catalog file or saving the resource
     */
    public static void refreshAndWriteCatalog(final CatalogData catalogData,
                                              final UserI user,
                                              final XnatResourceInfoMap resourceMap,
                                              final EventMetaI now,
                                              final boolean addUnreferencedFiles,
                                              final boolean removeMissingFiles,
                                              final boolean populateStats,
                                              final boolean checksums) throws Exception {
        final Pair<Boolean, Map<String, Map<String, Integer>>> refreshInfo = CatalogUtils.refreshCatalog(user, catalogData, resourceMap, now, addUnreferencedFiles, removeMissingFiles, populateStats, checksums);
        if (refreshInfo.getLeft()) {
            final Map<String, Map<String, Integer>> auditSummary = refreshInfo.getRight();
            //checksums and auditSummary computed in CatalogUtils.refreshCatalog
            CatalogUtils.writeCatalogToFile(catalogData, false, auditSummary);
            if (populateStats && catalogData.catRes != null) {
                catalogData.catRes.save(user, false, false, now);
            }
        }
    }


    /**
     * Reviews the catalog directory and adds any files that aren't already referenced in the catalog,
     *  removes any that have been deleted, computes checksums, and updates catalog stats.
     *
     * @param catalogData           catalog data object
     * @param user                  user for transaction
     * @param eventMeta             event for transaction
     * @param addUnreferencedFiles  adds files not referenced in catalog
     * @param removeMissingFiles    removes files referenced in catalog but not on filesystem
     * @param populateStats         updates file count & size for catRes in XNAT db
     * @param checksums             computes/updates checksums
     * @return new Object[] { modified, auditSummary }     modified: true if cat modified and needs save
     *                                                     auditSummary: audit hashmap
     * @deprecated Use {@link #refreshCatalog(UserI, CatalogData, EventMetaI, boolean, boolean, boolean, boolean)} instead.
     */
    @Deprecated
    public static Object[] refreshCatalog(final CatalogData catalogData, final UserI user, final EventMetaI eventMeta,
                                          final boolean addUnreferencedFiles, final boolean removeMissingFiles,
                                          final boolean populateStats, final boolean checksums) {
        final Pair<Boolean, Map<String, Map<String, Integer>>> pair = refreshCatalog(user, catalogData, eventMeta, addUnreferencedFiles, removeMissingFiles, populateStats, checksums);
        return new Object[]{pair.getKey(), pair.getValue()};
    }

    /**
     * Reviews the catalog directory and adds any files that aren't already referenced in the catalog,
     *  removes any that have been deleted, computes checksums, and updates catalog stats.
     *
     * @param catalogData           catalog data object
     * @param user                  user for transaction
     * @param eventMeta             event for transaction
     * @param addUnreferencedFiles  adds files not referenced in catalog
     * @param removeMissingFiles    removes files referenced in catalog but not on filesystem
     * @param populateStats         updates file count & size for catRes in XNAT db
     * @return Pair with boolean set as true if the catalog was modified and needs to be saved. The map value contains info on the changes made.
     */
    public static Pair<Boolean, Map<String, Map<String, Integer>>> refreshCatalog(final UserI user,
                                                                                  final CatalogData catalogData,
                                                                                  final EventMetaI eventMeta,
                                                                                  final boolean addUnreferencedFiles,
                                                                                  final boolean removeMissingFiles,
                                                                                  final boolean populateStats) {
        boolean checksums = false;
        try {
            checksums = getChecksumConfiguration();
        } catch (ConfigServiceException e) {
            log.error("Unable to determine checksum configuration", e);
        }
        return refreshCatalog(user, catalogData, null, eventMeta, addUnreferencedFiles, removeMissingFiles,
                populateStats, checksums);
    }

    /**
     * Reviews the catalog directory and adds any files that aren't already referenced in the catalog,
     *  removes any that have been deleted, computes checksums, and updates catalog stats.
     *
     * @param catalogData           catalog data object
     * @param user                  user for transaction
     * @param eventMeta             event for transaction
     * @param addUnreferencedFiles  adds files not referenced in catalog
     * @param removeMissingFiles    removes files referenced in catalog but not on filesystem
     * @param populateStats         updates file count & size for catRes in XNAT db
     * @param checksums             computes/updates checksums
     * @return Pair with boolean set as true if the catalog was modified and needs to be saved. The map value contains info on the changes made.
     */
    public static Pair<Boolean, Map<String, Map<String, Integer>>> refreshCatalog(final UserI user, final CatalogData catalogData, final EventMetaI eventMeta,
                                                                                  final boolean addUnreferencedFiles, final boolean removeMissingFiles,
                                                                                  final boolean populateStats, final boolean checksums) {
        return refreshCatalog(user, catalogData, null, eventMeta, addUnreferencedFiles, removeMissingFiles, populateStats, checksums);
    }

    /**
     * Reviews the catalog directory and adds any files that aren't already referenced in the catalog,
     *  removes any that have been deleted, computes checksums, and updates catalog stats.
     *
     * @param catalogData           catalog data object
     * @param user                  user for transaction
     * @param eventMeta             event for transaction
     * @param addUnreferencedFiles  adds files not referenced in catalog
     * @param removeMissingFiles    removes files referenced in catalog but not on filesystem
     * @param populateStats         updates file count & size for catRes in XNAT db
     * @param checksums             computes/updates checksums
     * @return Pair with boolean set as true if the catalog was modified and needs saved. The map value contains info on the changes made.
     */
    public static Pair<Boolean, Map<String, Map<String, Integer>>> refreshCatalog(@SuppressWarnings("unused") final UserI user, final CatalogData catalogData, final XnatResourceInfoMap resources,
                                                                                  final EventMetaI eventMeta, final boolean addUnreferencedFiles, final boolean removeMissingFiles,
                                                                                  final boolean populateStats, final boolean checksums) {
        final Date now = eventMeta.getEventDate();
        final int eventId = eventMeta.getEventId().intValue();

        final AtomicInteger rtn = new AtomicInteger(0);
        final XnatResourceInfo info = XnatResourceInfo.builder().created(now).lastModified(now).eventId(eventId).build();

        //Needed for audit summary
        final AtomicInteger added = new AtomicInteger(0);
        final AtomicInteger modded = new AtomicInteger(0);

        //Build a hashmap so that instead of repeatedly looping through all the catalog entries,
        //comparing URI to our relative path, we can just do an O(1) lookup in our hashmap
        final Map<String, CatalogMapEntry> catalogMap = buildCatalogMap(catalogData);

        final Path catalogPath = Path.of(catalogData.catPath);
        try {
            Files.walkFileTree(catalogPath, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    boolean mod = false;
                    File f = file.toFile();
                    final String relative = catalogPath.relativize(file).toString();
                    final String format, content;
                    if (resources != null && resources.containsKey(relative)) {
                        format = resources.get(relative).getFormat();
                        content = resources.get(relative).getContent();
                    } else {
                        format = null;
                        content = null;
                    }

                    if (f.equals(catalogData.catFile)) {
                        //don't add the catalog xml
                        return FileVisitResult.CONTINUE;
                    }

                    //verify that there is only one catalog xml in this directory
                    //fail if more then one is present -- otherwise they will be merged.
                    if (f.getName().endsWith(".xml") && isCatalogFile(f)) {
                        log.error("Multiple catalog files - not refreshing");
                        rtn.set(-1);
                        return FileVisitResult.TERMINATE;
                    }

                    if (!XNAT_CATALOGABLE_FILE_FILTER.accept(f)) {
                        //ignore files XNAT doesn't track (e.g., lock files)
                        return FileVisitResult.CONTINUE;
                    }

                    //check if file exists in catalog already
                    if (catalogMap.containsKey(relative)) {
                        CatalogMapEntry mapEntry = catalogMap.get(relative);
                        mapEntry.entryExists = true; //mark that file exists
                        mod = updateExistingCatEntry(mapEntry.entry, null, relative, f.getName(), attrs.size(),
                                checksums ? getHash(f) : null, format, content, info, eventMeta);
                        if (mod) modded.getAndIncrement();
                    } else {
                        if (addUnreferencedFiles) {
                            //this used to be run as part of writeCatalogFile
                            String digest = checksums ? getHash(f) : null;

                            CatEntryBean entry = populateAndAddCatEntry(catalogData.catBean, relative, relative,
                                    f.getName(), attrs.size(), info, digest, format, content, null);
                            catalogMap.put(relative, new CatalogMapEntry(entry, catalogData.catBean, true));

                            mod = true;
                            added.getAndIncrement();
                        }
                    }

                    //if we traverse any file and add or modify its entry, set rtn=1
                    //if no file entries are modified during the whole walk, rtn will remain 0
                    if (mod) rtn.set(1);

                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    // Skip dirs that can't be traversed
                    log.error("Skipped: {} ({})", file, e.getMessage(), e);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException e) {
                    // Ignore and log errors traversing a dir
                    if (e != null) {
                        log.error("Error traversing: {} ({})", dir, e.getMessage(), e);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new AssertionError("Files.walkFileTree shouldn't throw IOException since we modified SimpleFileVisitor not to do so");
        }

        int rtn_val = rtn.get();
        if (rtn_val == -1) {
            //multiple catalog files
            return Pair.of(false, null);
        }

        //For resource stats
        final AtomicLong size = new AtomicLong(0);
        final AtomicInteger count = new AtomicInteger(0);
        final AtomicBoolean modified = new AtomicBoolean(rtn_val == 1);
        int nRemoved = 0;
        if (removeMissingFiles || populateStats) {
            for (CatalogMapEntry mapEntry : catalogMap.values()) {
                if (mapEntry.entryExists) {
                    if (populateStats) {
                        size.getAndAdd(getCatalogEntrySize(mapEntry.entry));
                        count.getAndIncrement();
                    }
                } else if (removeMissingFiles) {
                    //File wasn't visited, doesn't exist, remove from catalog
                    mapEntry.catalog.getEntries_entry().remove(mapEntry.entry);
                    modified.set(true);
                    nRemoved++;
                }
            }
        }

        //Add to auditSummary
        final Map<String, Map<String, Integer>> auditSummary = new HashMap<>();
        if (nRemoved > 0)
            addAuditEntry(auditSummary, eventId, now, ChangeSummaryBuilderA.REMOVED, nRemoved);
        final int nModified = modded.get();
        if (nModified > 0)
            addAuditEntry(auditSummary, eventId, now, ChangeSummaryBuilderA.MODIFIED, nModified);
        final int nAdded = added.get();
        if (nAdded > 0)
            addAuditEntry(auditSummary, eventId, now, ChangeSummaryBuilderA.ADDED, nAdded);

        //Update resource with new file count & size
        // This is going to implicitly removeMissingFiles, since file count & size attributes are computed
        // while walking the file tree. If removeMissingFiles isn't specified, file count & size
        // won't match the catalog xml. This has always been the case, since you can't compute file size for
        // a non-existent file. It used to implicitly addUnreferencedFiles, too (see populateStats method).
        if (populateStats && catalogData.catRes != null) {
            Integer c = count.get();
            Long s = size.get();
            if (!c.equals(catalogData.catRes.getFileCount())) {
                catalogData.catRes.setFileCount(c);
                modified.set(true);
            }

            if (!s.equals(catalogData.catRes.getFileSize())) {
                catalogData.catRes.setFileSize(s);
                modified.set(true);
            }
        }
        return Pair.of(modified.get(), auditSummary);
    }

    public static class CatalogMapEntry {
        public CatEntryI entry;
        public CatCatalogI catalog;
        public boolean entryExists;

        /**
         * Make CatalogMapEntry object
         * @param entry         the catalog entry
         * @param catalog       the catalog bean
         * @param entryExists   bool for existing on filesystem
         */
        public CatalogMapEntry(CatEntryI entry, CatCatalogI catalog, boolean entryExists) {
            this.entry = entry;
            this.catalog = catalog;
            this.entryExists = entryExists;
        }
    }

    /**
     * Map with key = path relative to catalog (or absolute path if absoluteLocalPathAsKey=T or URI if uriOnlyAsKey=T)
     * and value=CatalogMapEntry
     *
     * @param catalogData the catalog data object
     * @return map
     */
    public static Map<String, CatalogMapEntry> buildCatalogMap(CatalogData catalogData) {
        return buildCatalogMap(catalogData, false);
    }

    /**
     * Map with key = path relative to catalog (or absolute path if absoluteLocalPathAsKey=T or URI if uriOnlyAsKey=T)
     * and value=CatalogMapEntry
     *
     * @param catalogData the catalog data object
     * @param bothUriAndLocalPathAsKeys true if a given catalog entry should have 2 map entries if URI field is not a
     *                                  relative path (one for URI, one for relative path - or absolute path if
     *                                  absoluteLocalPathAsKey=true. This is useful when adding a new entry and wanting
     *                                  to confirm it doesn't already exist (by URI) and, provided not, that the relative
     *                                  path isn't already in use
     * @return map
     */
    public static Map<String, CatalogMapEntry> buildCatalogMap(CatalogData catalogData,
                                                               boolean bothUriAndLocalPathAsKeys) {
        return buildCatalogMap(catalogData.catBean, catalogData.catPath, catalogData.project, bothUriAndLocalPathAsKeys);
    }

    /**
     * Map with key = path relative to catalog (or absolute path if absoluteLocalPathAsKey=T or URI if uriOnlyAsKey=T)
     * and value=CatalogMapEntry
     *
     * @param cat the catalog bean
     * @param catPath the catalog parent path (path to dir containing catalog)
     * @param project the project
     * @param bothUriAndLocalPathAsKeys true if a given catalog entry should have 2 map entries if URI field is not a
     *                                  relative path (one for URI, one for relative path - or absolute path if
     *                                  absoluteLocalPathAsKey=true. This is useful when adding a new entry and wanting
     *                                  to confirm it doesn't already exist (by URI) and, provided not, that the relative
     *                                  path isn't already in use
     * @return map
     */
    private static Map<String, CatalogMapEntry> buildCatalogMap(CatCatalogI cat,
                                                                String catPath,
                                                                String project,
                                                                boolean bothUriAndLocalPathAsKeys) {

        Map<String, CatalogMapEntry> catalogMap = new HashMap<>();
        RemoteFilesService remoteFilesService = XDAT.getContextService().getBeanSafely(RemoteFilesService.class);
        for (CatCatalogI subset : cat.getSets_entryset()) {
            catalogMap.putAll(buildCatalogMap(subset, catPath, project, bothUriAndLocalPathAsKeys));
        }

        List<CatEntryI> entries = cat.getEntries_entry();
        for (CatEntryI entry : entries) {
            CatalogMapEntry mapEntry = new CatalogMapEntry(entry, cat, false);

            String uri = entry.getUri();
            if (FileUtils.IsUrl(uri, true)) {
                mapEntry.entryExists = remoteFilesService != null && remoteFilesService.canPullFile(uri, project);
            }

            // Determine the catalog-relative path on the filesystem.
            String relPath = getRelativePathForCatalogEntry(entry, catPath);
            if (bothUriAndLocalPathAsKeys && !uri.equals(relPath)) {
                catalogMap.put(uri, mapEntry);
            }
            catalogMap.put(relPath, mapEntry);
        }
        return catalogMap;
    }

    @SuppressWarnings("unused")
    public static void saveUpdatedCatalog(final CatalogData catalogData, Map<String, Map<String, Integer>> auditSummary,
                                          long catSize, int fileCount, final EventMetaI eventMeta, final UserI user)
            throws Exception {
        saveUpdatedCatalog(catalogData, auditSummary, catSize, fileCount, eventMeta, user, null, false);
    }

    public static void saveUpdatedCatalog(final CatalogData catalogData, Map<String, Map<String, Integer>> auditSummary,
                                          long catSize, int fileCount, final EventMetaI eventMeta, final UserI user,
                                          @Nullable final Map<CatEntryI, File> historyMap, final boolean removeFiles)
            throws Exception {

        writeCatalogToFile(catalogData, false, auditSummary);

        // Update resource stats
        assert catalogData.catRes != null;
        catalogData.catRes.setFileSize(catSize);
        catalogData.catRes.setFileCount(fileCount);
        catalogData.catRes.save(user, false, false, eventMeta);

        if (historyMap == null || historyMap.isEmpty()) {
            return;
        }

        CatalogData historyCatalogData = null;
        if (maintainFileHistory()) {
            historyCatalogData = new CatalogData(FileUtils.BuildHistoryFile(catalogData.catFile,
                    EventUtils.getTimestamp(eventMeta)), catalogData.project);
        }

        for (CatEntryI entry : historyMap.keySet()) {
            File file = historyMap.get(entry);

            if (historyCatalogData != null) {
                //move existing file to audit trail
                CatEntryBean newEntryBean = (CatEntryBean) ((CatEntryBean) entry).copy();
                if (file.exists()) {
                    final File newFile = FileUtils.MoveToHistory(file, EventUtils.getTimestamp(eventMeta));
                    newEntryBean.setUri(newFile.getAbsolutePath());
                }

                if (eventMeta != null) {
                    newEntryBean.setModifiedtime(eventMeta.getEventDate());
                    if (eventMeta.getEventId() != null) {
                        newEntryBean.setModifiedeventid(eventMeta.getEventId().toString());
                    }
                    if (eventMeta.getUser() != null) {
                        newEntryBean.setModifiedby(eventMeta.getUser().getUsername());
                    }
                }
                historyCatalogData.catBean.addEntries_entry(newEntryBean);
            }

            if (removeFiles) {
                if (!CatalogUtils.deleteFile(file, entry.getUri(), catalogData.project)) {
                    log.error("Error attempting to delete physical (and/or possibly remote) file {} " +
                            "for deleted catalog entry: {}", file.getAbsolutePath(), entry);
                }

                //if parent folder is empty, then delete folder
                if (FileUtils.CountFiles(file.getParentFile(), true) == 0) {
                    FileUtils.DeleteFile(file.getParentFile());
                }
            }
        }

        if (historyCatalogData != null) {
            writeCatalogToFile(historyCatalogData);
        }
    }


    public interface CatEntryFilterI {
        boolean accept(final CatEntryI entry);
    }

    public static CatEntryI getEntryByFilter(final CatCatalogI cat, final CatEntryFilterI filter) {
        CatEntryI e;
        for (CatCatalogI subset : cat.getSets_entryset()) {
            e = getEntryByFilter(subset, filter);
            if (e != null) return e;
        }

        for (CatEntryI entry : cat.getEntries_entry()) {
            try {
                if (filter.accept(entry)) {
                    return entry;
                }
            } catch (Exception exception) {
                log.error("Error occurred filtering catalog entry: {}", entry, exception);
            }
        }

        return null;
    }

    public static Collection<CatEntryI> getEntriesByFilter(final CatCatalogI cat, final CatEntryFilterI filter) {
        List<CatEntryI> entries = new ArrayList<>();

        for (CatCatalogI subset : cat.getSets_entryset()) {
            entries.addAll(getEntriesByFilter(subset, filter));
        }

        for (CatEntryI entry : cat.getEntries_entry()) {
            try {
                if (filter == null || filter.accept(entry)) {
                    entries.add(entry);
                }
            } catch (Exception exception) {
                log.error("Error occurred filtering catalog entry: {}", entry, exception);
            }
        }

        return entries;
    }

    @SuppressWarnings("unused")
    public static CatCatalogI getCatalogByFilter(final CatCatalogI cat) {
        CatCatalogI e;
        for (CatCatalogI subset : cat.getSets_entryset()) {
            e = getCatalogByFilter(subset);
            if (e != null) return e;
        }

        return null;
    }

    public static List<File> getFiles(CatCatalogI cat, String parentPath, @Nullable String project) {
        List<File> al = new ArrayList<>();
        for (CatCatalogI subset : cat.getSets_entryset()) {
            al.addAll(getFiles(subset, parentPath, project));
        }

        for (CatEntryI entry : cat.getEntries_entry()) {
            File f = getFile(entry, parentPath, project);

            if (f != null)
                al.add(f);
        }

        return al;
    }

    /**
     * Gets file from file system.  This method supports relative or absolute or URL paths in the CatEntryI. It also
     * supports files that are gzipped on the file system, but don't include .gz in the catalog URI (this used to be
     * very common).
     *
     * @param entry      Catalog Entry for file to be retrieved
     * @param parentPath Path to catalog file directory
     * @param project    The project
     * @return File object represented by CatEntryI
     */
    @Nullable
    public static File getFile(CatEntryI entry, String parentPath, @Nullable String project) {
        return getFile(entry, parentPath, project, null);
    }

    /**
     * Gets file from file system and put it in destParentPath.  This method supports relative or absolute or URL paths
     * in the CatEntryI. It also supports files that are gzipped on the file system, but don't include .gz in the
     * catalog URI (this used to be very common).
     *
     * @param entry             Catalog Entry for file to be retrieved
     * @param parentPath        Path to catalog file directory
     * @param project           The project
     * @param destParentPath    Path to catalog file directory desired output location
     * @return File object represented by CatEntryI, or null if there is none or its path leads outside of the
     *         catalog's folder (see {@link CatalogEntryPathInfo#isWithinCatalogFolder()})
     */
    @Nullable
    public static File getFile(CatEntryI entry,
                               String parentPath,
                               @Nullable String project,
                               @Nullable String destParentPath) {
        if (destParentPath == null) {
            destParentPath = parentPath;
        }

        CatalogEntryPathInfo info = new CatalogEntryPathInfo(entry, parentPath, destParentPath);
        if (!info.isWithinCatalogFolder()) {
            return null;
        }
        return getFileOnLocalFileSystem(info.entryPath, info.entryPathDest, project);
    }

    public static class CatalogEntryPathInfo {
        public String entryPath;            // may be full archive-local path or uri
        public String entryPathDest;        // full path to destination location
        public String catalogRelativePath;  // path relative to catalog

        private final boolean withinCatalogFolder;

        public CatalogEntryPathInfo(CatEntryI entry, String parentPath) {
            this(entry, parentPath, null);
        }

        public CatalogEntryPathInfo(CatEntryI entry, String parentPath, @Nullable String destParentPath) {
            destParentPath = StringUtils.defaultIfBlank(destParentPath, parentPath);

            String uri = entry.getUri();
            catalogRelativePath = getRelativePathForCatalogEntry(entry, parentPath);
            final boolean remote = FileUtils.IsUrl(uri, true);
            if (remote) {
                entryPath = uri;
            } else {
                entryPath = StringUtils.replace(FileUtils.AppendRootPath(parentPath, catalogRelativePath),
                        "\\", "/");
            }
            entryPathDest = StringUtils.replace(FileUtils.AppendRootPath(destParentPath, catalogRelativePath), "\\", "/");

            // A remote URL is left as it is. The local paths are kept to the catalog's folder and used with their
            // "." and ".." parts worked out, so the file that is read or deleted is the one that was checked.
            final String local = remote ? entryPath : getPathWithinCatalogFolder(parentPath, entryPath);
            final String dest  = getPathWithinCatalogFolder(destParentPath, entryPathDest);
            withinCatalogFolder = local != null && dest != null;
            if (withinCatalogFolder) {
                entryPath = local;
                entryPathDest = dest;
            } else {
                log.warn("The catalog entry with URI \"{}\" gives the path \"{}\", which leads outside of the catalog's folder {}. Its file is not used.", uri, catalogRelativePath, parentPath);
            }
        }

        /**
         * Tells whether the entry's file is inside the catalog's folder, where it can be read, replaced or deleted.
         * When it isn't, the paths are left as they were worked out and must not be used.
         *
         * @return <b>true</b> if the local path, and the path the file is put at, are inside the catalog's folder.
         */
        public boolean isWithinCatalogFolder() {
            return withinCatalogFolder;
        }
    }

    /**
     * Gets the path that a catalog entry gives for its file, with its "." and ".." parts worked out, if that path is
     * inside the catalog's folder.
     *
     * <p>The path is compared as it is written, without following links, so a file that a site or a pipeline keeps
     * elsewhere and links into the folder is inside it. A path that leads by another route to a file that really is
     * inside the folder is inside it too: an entry whose absolute URI was written with the real path of an archive
     * that XNAT reaches through a link gets an ID that starts with ".." from
     * {@link #formalizeCatalog(CatCatalogI, String, String, UserI, EventMetaI)}, which works out the ID from the URI as
     * it is written. The folder itself is not inside.</p>
     *
     * @param catalogFolder The catalog's folder.
     * @param path          The full path that the entry gives for its file.
     *
     * @return The path with its "." and ".." parts worked out, or null if it leads anywhere but inside the folder.
     */
    @Nullable
    public static String getPathWithinCatalogFolder(final String catalogFolder, final String path) {
        if (StringUtils.isAnyBlank(catalogFolder, path)) {
            return null;
        }
        try {
            final Path normalized = Path.of(path).normalize();
            final Path target     = normalized.toAbsolutePath().normalize();
            final Path folder     = Path.of(catalogFolder).toAbsolutePath().normalize();
            if (isBelow(target, folder)) {
                return normalized.toString();
            }
            final Path realFolder = folder.toRealPath();
            if (realFolder.getNameCount() > 0 && isBelow(realPathOf(target), realFolder)) {
                return normalized.toString();
            }
        } catch (IOException | RuntimeException e) {
            // A path that can't be worked out, or whose folder doesn't exist, isn't inside the folder by where it really
            // leads.
        }
        return null;
    }

    /**
     * Gets where a path really leads. A file that doesn't exist leads to where its folder really is: a catalog entry
     * may name a file without the ".gz" that its file has on disk, which is found when the file is read.
     */
    private static Path realPathOf(final Path path) throws IOException {
        try {
            return path.toRealPath();
        } catch (NoSuchFileException e) {
            final Path parent = path.getParent();
            if (parent == null || path.getFileName() == null) {
                throw e;
            }
            return parent.toRealPath().resolve(path.getFileName());
        }
    }

    private static boolean isBelow(final Path path, final Path folder) {
        return path.startsWith(folder) && !path.equals(folder);
    }

    public static Stats getFileStats(CatCatalogI cat, String parentPath, String project) {
        return new Stats(cat, parentPath, project);
    }

    public static class Stats {
        public int count;
        public long size;

        public Stats(CatCatalogI cat, String parentPath, String project) {
            count = 0;
            size = 0;
            for (final File f : getFiles(cat, parentPath, project)) {
                if (f != null && f.exists() && !f.getName().endsWith("catalog.xml")) {
                    count++;
                    size += f.length();
                }
            }
        }
    }

    public static Collection<CatEntryI> getEntriesByRegex(final CatCatalogI cat, String regex) {
        List<CatEntryI> entries = new ArrayList<>();
        for (CatCatalogI subset : cat.getSets_entryset()) {
            entries.addAll(getEntriesByRegex(subset, regex));
        }
        for (CatEntryI entry : cat.getEntries_entry()) {
            try {
                if (entry.getUri().matches(regex) || entry.getId().matches(regex) ||
                        entry.getCachepath().matches(regex)) {
                    entries.add(entry);
                }
            } catch (Exception exception) {
                log.error("Error occurred testing catalog entry: {}", entry, exception);
            }
        }
        return entries;
    }

    public static Collection<String> getURIs(CatCatalogI cat) {
        Collection<String> all = Lists.newArrayList();
        for (CatCatalogI subset : cat.getSets_entryset()) {
            all.addAll(getURIs(subset));
        }

        for (CatEntryI entry : cat.getEntries_entry()) {
            all.add(entry.getUri());
        }

        return all;
    }

    public static boolean checkEntryByURI(String content, String uri) {
        return StringUtils.contains(content,"URI=\"" + uri + "\"");
    }

    public static CatEntryI getEntryByURI(CatCatalogI cat, String name) {
        CatEntryI e;
        for (CatCatalogI subset : cat.getSets_entryset()) {
            e = getEntryByURI(subset, name);
            if (e != null) return e;
        }

        for (CatEntryI entry : cat.getEntries_entry()) {
            if (entry.getUri().equals(name)) {
                return entry;
            }
        }

        //do the decoded check after the basic match.  URLDecoder is horribly non-performant.
        final String decoded = URLDecoder.decode(name);
        if (decoded != null) {
            for (CatEntryI entry : cat.getEntries_entry()) {
                if ((entry.getUri().equals(decoded))) {
                    return entry;
                }
            }
        }

        return null;
    }

    @SuppressWarnings("unused")
    public static CatEntryI getEntryByName(CatCatalogI cat, String name) {
        CatEntryI e;
        for (CatCatalogI subset : cat.getSets_entryset()) {
            e = getEntryByName(subset, name);
            if (e != null) return e;
        }

        for (CatEntryI entry : cat.getEntries_entry()) {
            String decoded = URLDecoder.decode(name);
            if (entry.getName().equals(name) || entry.getName().equals(decoded)) {
                return entry;
            }
        }

        return null;
    }

    public static CatEntryI getEntryById(CatCatalogI cat, String name) {
        CatEntryI e;
        for (CatCatalogI subset : cat.getSets_entryset()) {
            e = getEntryById(subset, name);
            if (e != null) return e;
        }

        for (CatEntryI entry : cat.getEntries_entry()) {
            if (entry.getId().equals(name)) {
                return entry;
            }
        }

        return null;
    }

    public static CatEntryI getEntryByURIOrId(final CatCatalogBean catalogBean, final String filePath) {
        final CatEntryI entry = CatalogUtils.getEntryByURI(catalogBean, filePath);
        if (entry != null) {
            return entry;
        }
        return CatalogUtils.getEntryById(catalogBean, filePath);
    }

    public static CatDcmentryI getDCMEntryByUID(CatCatalogI cat, String uid) {
        CatDcmentryI e;
        for (CatCatalogI subset : cat.getSets_entryset()) {
            e = getDCMEntryByUID(subset, uid);
            if (e != null) return e;
        }

        for (CatEntryI entry : cat.getEntries_entry()) {
            if (entry instanceof CatDcmentryI dcmentryI && dcmentryI.getUid().equals(uid)) {
                return dcmentryI;
            }
        }

        return null;
    }

    @SuppressWarnings("unused")
    public static CatDcmentryI getDCMEntryByInstanceNumber(CatCatalogI cat, Integer num) {
        CatDcmentryI e;
        for (CatCatalogI subset : cat.getSets_entryset()) {
            e = getDCMEntryByInstanceNumber(subset, num);
            if (e != null) return e;
        }

        for (CatEntryI entry : cat.getEntries_entry()) {
            if (entry instanceof CatDcmentryI dcmentryI && dcmentryI.getInstancenumber().equals(num)) {
                return dcmentryI;
            }
        }

        return null;
    }

    /**
     * getFileOnLocalFileSystem will return the local file if it exists. If the uri is a URL, it will check
     * if any external filesystems have been configured via service and if so, try pulling the file from there.
     *
     * @param uri the uri
     * @param destPath any arbitrary local path for file, can be null
     * @param project the project or null if not known
     * @return File
     */
    @Nullable
    public static File getFileOnLocalFileSystem(String uri,
                                                @Nullable String destPath,
                                                @Nullable String project) {
        if (StringUtils.isBlank(destPath)) {
            if (FileUtils.IsUrl(uri, true)) {
                log.error("Cannot pull remote URI {} without a destination path", uri);
                return null;
            }
            destPath = uri;
        }

        File f = getFileOnLocalFileSystemOrig(destPath);
        if (f == null) {
            RemoteFilesService remoteFilesService = XDAT.getContextService().getBeanSafely(RemoteFilesService.class);
            if (remoteFilesService != null) {
                try {
                    f = remoteFilesService.pullFile(uri, destPath, project);
                } catch (FileNotFoundException e) {
                    log.error(e.getMessage(), e);
                    f = null;
                }
            }
        }
        return f;
    }

    /**
     * See {@link #getFileOnLocalFileSystem(String, String, String)}, destPath set to null
     */
    @SuppressWarnings("unused")
    public static File getFileOnLocalFileSystem(String fullPath) {
        return getFileOnLocalFileSystem(fullPath, null, null);
    }

    /**
     * Original implementation of getFileOnLocalFileSystem, returns java File object for fullPath string, appending gz if needed
     *
     * @param fullPath the path
     * @return java File object
     */
    public static File getFileOnLocalFileSystemOrig(String fullPath) {
        File f = new File(fullPath);
        if (!f.exists()) {
            if (!fullPath.endsWith(".gz")) {
                f = new File(fullPath + ".gz");
                if (!f.exists()) {
                    return null;
                }
            } else {
                return null;
            }
        }

        return f;
    }

    /**
     * Delete file locally and also at URL if provided.
     *
     * @param f       the file
     * @param url     the url or null
     * @param project the project
     * @return true if file deleted, false otherwise
     */
    public static boolean deleteFile(File f, @Nullable String url, @Nullable String project) {
        boolean success = !f.exists() || f.delete();
        return success & deleteRemoteFile(url, project);
    }

    /**
     * Delete remote file
     *
     * @param url     the url or null
     * @param project the project
     * @return true if remote file deleted or no remote file, false otherwise
     */
    public static boolean deleteRemoteFile(@Nullable String url, @Nullable String project) {
        RemoteFilesService remoteFilesService;
        if (StringUtils.isBlank(url) || !FileUtils.IsUrl(url, true) ||
                (remoteFilesService = XDAT.getContextService().getBeanSafely(RemoteFilesService.class)) == null) {
            return true;
        }
        return remoteFilesService.deleteFile(url, project);
    }

    public static boolean configureEntry(final CatEntryBean entry, @Nonnull final XnatResourceInfo info, boolean isNew) {
        boolean modified = false;
        if (info.getDescription() != null) {
            entry.setDescription(info.getDescription());
            modified = true;
        }
        if (info.getFormat() != null) {
            entry.setFormat(info.getFormat());
            modified = true;
        }
        if (info.getContent() != null) {
            entry.setContent(info.getContent());
            modified = true;
        }
        if (info.getTags().size() > 0) {
            for (final String tag : info.getTags()) {
                final CatEntryTagBean t = new CatEntryTagBean();
                t.setTag(tag);
                entry.addTags_tag(t);
            }
            modified = true;
        }
        if (!info.getMetadata().isEmpty()) {
            for (final Map.Entry<String, String> e : info.getMetadata().entrySet()) {
                final CatEntryMetafieldBean meta = new CatEntryMetafieldBean();
                meta.setName(e.getKey());
                meta.setMetafield(e.getValue());
                entry.addMetafields_metafield(meta);
            }
            modified = true;
        }

        if (isNew) {
            if (StringUtils.isNotBlank(info.getUsername()) && entry.getCreatedby() == null) {
                entry.setCreatedby(info.getUsername());
            }
            if (info.getCreated() != null && entry.getCreatedtime() == null) {
                entry.setCreatedtime(info.getCreated());
            }
            if (info.getEventId() != null && entry.getCreatedeventid() == null) {
                entry.setCreatedeventid(info.getEventId().toString());
            }
        }

        return modified;
    }

    public static boolean configureResource(final XnatResource resource, final XnatResourceInfo info, final UserI user) throws Exception {
        boolean modified = false;
        if (info.getDescription() != null) {
            resource.setDescription(info.getDescription());
            modified = true;
        }
        if (info.getFormat() != null) {
            resource.setFormat(info.getFormat());
            modified = true;
        }
        if (info.getContent() != null) {
            resource.setContent(info.getContent());
            modified = true;
        }
        if (info.getTags().size() > 0) {
            for (final String entry : info.getTags()) {
                final XnatAbstractresourceTag t = new XnatAbstractresourceTag(user);
                t.setTag(entry);
                resource.setTags_tag(t);
            }
            modified = true;
        }
        if (!info.getMetadata().isEmpty()) {
            for (final Map.Entry<String, String> entry : info.getMetadata().entrySet()) {
                final XnatAbstractresourceTag t = new XnatAbstractresourceTag(user);
                t.setTag(entry.getValue());
                t.setName(entry.getKey());
                resource.setTags_tag(t);
            }
            modified = true;
        }
        return modified;
    }

    /**
     * Upload {@code fileWriters} into the resource's catalog folder and register them in the catalog.
     * Implemented as: phase 0 fail-fast lock probe, phase 1 stage into a tmp sub-directory + pre-compute
     * {@link CatalogEntryAttributes}, phase 2 acquire the catalog lock (bounded retry) and atomically
     * rename + write catalog.
     *
     * @return file names skipped because they already existed and {@code overwrite} was false.
     * @throws ResourceBusyException if the catalog lock cannot be acquired after {@value #PHASE2_LOCK_ATTEMPTS}
     *         attempts of {@value #PHASE2_LOCK_TIMEOUT_SEC}s.
     */
    public static List<String> storeCatalogEntry(final List<? extends FileWriterWrapperI> fileWriters,
                                                 final String destination,
                                                 final XnatResourcecatalog catResource,
                                                 final XnatProjectdata proj,
                                                 final boolean extract,
                                                 final XnatResourceInfo info,
                                                 final boolean overwrite,
                                                 final EventMetaI ci) throws Exception {
        if (fileWriters == null || fileWriters.isEmpty()) {
            return Collections.emptyList();
        }

        final File catFile = getOrCreateCatalogFile(proj.getRootArchivePath(), catResource, proj.getId());

        // Phase 0 (fail-fast lock probe) intentionally disabled.
        //
        // Direct-to-Tomcat:  body is streamed lazily. When we reach this point only HTTP headers
        //                    and a few KB of socket buffer have been read; phase 0 here would
        //                    spare the client from minutes of upload on a busy catalog.
        // Behind nginx (or any reverse proxy with `proxy_request_buffering on`, the default):
        //                    nginx receives the ENTIRE request body to its own disk before
        //                    forwarding to Tomcat, so by the time storeCatalogEntry is invoked
        //                    the client has already paid the upload cost. Phase 0 would still
        //                    return early on the server side, but it cannot save the client's
        //                    time or bandwidth.
        //
        // Because production deployments usually run behind such a proxy and we don't currently
        // know the deployment topology, the probe is disabled. Re-enable once the topology is
        // confirmed direct (or when nginx is configured with `proxy_request_buffering off`).
        // failFastIfLocked(catFile);

        // tmp root MUST live under the catalog folder so ATOMIC_MOVE stays on the same mount.
        final Path tmpRoot = createTmpRoot(catFile.getParentFile().toPath());
        try {
            final List<StagedEntry> staged = stageUploads(fileWriters, destination, extract, tmpRoot);
            final List<String> duplicates = commitStagedEntries(staged, catFile, catResource, proj, overwrite, info, ci);
            deleteCommittedSources(staged, duplicates);
            return duplicates;
        } finally {
            deleteQuietly(tmpRoot.toFile());
        }
    }

    /**
     * A tmp-staged file paired with its pre-computed catalog metadata. {@code source} is set when the staged file was
     * copied from a stored file that the writer would normally have moved: that file is deleted only after the
     * catalog commit succeeded, and only if it hasn't changed since it was copied (see
     * {@link #deleteCommittedSources(List, List)}).
     */
    record StagedEntry(Path tmpFile, String instance, CatalogEntryAttributes attrs, StagedSource source) {}

    /**
     * The original of a staged copy: the stored file or directory it came from, the file that was copied and what that
     * file looked like when it was copied.
     */
    record StagedSource(StoredFile stored, Path original, SourceState state) {}

    /**
     * What a file looked like when it was copied: its identity on the file system (where the file system gives one),
     * its size and when it was last modified. A file that was replaced, or changed in place, no longer matches.
     */
    record SourceState(Object fileKey, long size, FileTime lastModified) {
        static SourceState of(final Path file) throws IOException {
            final BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            return new SourceState(attributes.fileKey(), attributes.size(), attributes.lastModifiedTime());
        }

        boolean matches(final Path file) {
            try {
                return equals(of(file));
            } catch (IOException e) {
                return false;
            }
        }
    }

    /**
     * Non-blocking lock probe to fail fast before any upload bytes are consumed.
     * Uses {@code tryLock(0, SECONDS)} rather than {@code tryFileLock()} directly so that the
     * inter-thread write lock is paired with the matching {@link ThreadAndProcessFileLock#unlock};
     * a bare {@code tryFileLock()} would leave {@code unlock()} throwing {@link IllegalMonitorStateException}.
     */
    private static void failFastIfLocked(final File catFile) throws ResourceBusyException, IOException {
        final ThreadAndProcessFileLock probe = ThreadAndProcessFileLock.getThreadAndProcessFileLock(catFile, false);
        try {
            try {
                probe.tryLock(0L, TimeUnit.SECONDS);
            } catch (IOException e) {
                throw new ResourceBusyException(catFile, e);
            }
            probe.unlock();
        } finally {
            ThreadAndProcessFileLock.removeThreadAndProcessFileLock(catFile);
        }
    }

    private static Path createTmpRoot(final Path destinationDir) throws IOException {
        Files.createDirectories(destinationDir);
        return Files.createTempDirectory(destinationDir, XNAT_TMP_UPLOAD_PREFIX);
    }

    /** Phase 1: write uploads to tmpRoot and pre-compute catalog metadata. No catalog read, no locks. */
    static List<StagedEntry> stageUploads(final List<? extends FileWriterWrapperI> fileWriters,
                                                  final String destination,
                                                  final boolean extract,
                                                  final Path tmpRoot) throws Exception {
        final List<StagedEntry> staged = new ArrayList<>();
        for (final FileWriterWrapperI fileWriter : fileWriters) {
            final String filename = FilenameUtils.getName(fileWriter.getName());
            if (extract && ZipUtils.isCompressedFile(filename)) {
                stageArchive(fileWriter, filename, tmpRoot, staged);
            } else {
                stageFile(fileWriter, filename, destination, tmpRoot, staged);
            }
        }
        return staged;
    }

    private static void stageArchive(final FileWriterWrapperI fileWriter,
                                     final String filename,
                                     final Path tmpRoot,
                                     final List<StagedEntry> staged) throws IOException {
        final Path archiveSub = Files.createTempDirectory(tmpRoot, "archive-");
        final List<File> extracted = new FileExtractor().extract(
                filename, fileWriter.getInputStream(), archiveSub, XNAT_CATALOGABLE_FILE_FILTER);
        for (final File file : extracted) {
            if (file.isDirectory() || !XNAT_CATALOGABLE_FILE_FILTER.accept(file)) {
                continue;
            }
            staged.add(stageOne(file.toPath(), relativeAsInstance(archiveSub.toFile(), file), null));
        }
    }

    private static void stageFile(final FileWriterWrapperI fileWriter,
                                  final String filename,
                                  final String destination,
                                  final Path tmpRoot,
                                  final List<StagedEntry> staged) throws Exception {
        final String instance = containedInstance(resolveInstance(fileWriter.getNestedPath(), destination, filename));
        final File tmpAsFile = stagingFile(tmpRoot, instance);
        if (tmpAsFile.exists()) {
            // Two of the files would be stored at the same path, e.g. files of the same name from different folders
            // when the destination keeps only the file name. Storing both would lose one of them.
            throw new ClientException(Status.CLIENT_ERROR_CONFLICT, "More than one of the files would be stored as " + instance + ".");
        }
        final Path tmpRootPath = tmpRoot.toAbsolutePath().normalize();
        for (Path parent = tmpAsFile.toPath().toAbsolutePath().normalize().getParent(); parent != null && parent.startsWith(tmpRootPath); parent = parent.getParent()) {
            if (Files.exists(parent) && !Files.isDirectory(parent)) {
                throw new ClientException(Status.CLIENT_ERROR_CONFLICT, "The file " + instance + " can't be stored: a folder in its path has the same path as another of the files.");
            }
        }
        Files.createDirectories(tmpAsFile.getParentFile().toPath());
        if (fileWriter instanceof StoredFile storedFile && storedFile.consumesSource()) {
            // Don't let staging consume a stored file (e.g. a quarantined file being approved): if the commit then
            // finds a duplicate, fails or can't get the lock, the staged copy is discarded and the original must
            // still be there. The original is deleted after a successful commit instead.
            final Map<Path, StagedSource> copies = stageCopyOf(storedFile, tmpAsFile);
            for (final Map.Entry<Path, StagedSource> copy : copies.entrySet()) {
                if (copy.getKey().equals(tmpAsFile.toPath())) {
                    staged.add(stageOne(copy.getKey(), instance, copy.getValue()));
                } else {
                    staged.add(stageOne(copy.getKey(), instance + "/" + relativeAsInstance(tmpAsFile, copy.getKey().toFile()), copy.getValue()));
                }
            }
            return;
        }

        fileWriter.write(tmpAsFile);
        if (tmpAsFile.isDirectory()) {
            // StoredFile (used by FileMover) may write a directory tree, not a single file.
            for (final File file : listFiles(tmpAsFile, XNAT_CATALOGABLE_FILE_FILTER, DirectoryFileFilter.DIRECTORY)) {
                staged.add(stageOne(file.toPath(), instance + "/" + relativeAsInstance(tmpAsFile, file), null));
            }
        } else {
            staged.add(stageOne(tmpAsFile.toPath(), instance, null));
        }
    }

    static final String OUTSIDE_RESOURCE_FOLDER = "A file's path leads outside of its resource's folder.";

    /**
     * Gets the path, relative to a resource's folder, that an uploaded file is saved at, with its "." and ".." parts
     * worked out. The path has to name something inside the folder: an absolute path, or one that leads out of the
     * folder or to the folder itself, is refused. A backslash in the path is a folder separator, as in a path from
     * Windows, so it is turned into a slash before the path is checked.
     *
     * @param instance The path the file is to be saved at, relative to the resource's folder.
     *
     * @return The path with its "." and ".." parts worked out.
     *
     * @throws ClientException With status 400 when the path is refused.
     */
    static String containedInstance(final String instance) throws ClientException {
        final Path path;
        try {
            path = Path.of(StringUtils.replaceChars(StringUtils.defaultString(instance), '\\', '/')).normalize();
        } catch (InvalidPathException e) {
            throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, OUTSIDE_RESOURCE_FOLDER);
        }
        if (path.isAbsolute() || path.toString().isEmpty() || path.startsWith("..")) {
            throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, OUTSIDE_RESOURCE_FOLDER);
        }
        return path.toString().replace('\\', '/');
    }

    /**
     * Gets the file an upload is written to before it is moved into the resource. It has to be inside the staging
     * folder, however its path is written.
     *
     * @param tmpRoot  The staging folder.
     * @param instance The path the file is to be saved at, relative to the resource's folder.
     *
     * @return The file in the staging folder.
     *
     * @throws ClientException With status 400 when the path leads outside of the staging folder.
     */
    static File stagingFile(final Path tmpRoot, final String instance) throws ClientException {
        try {
            return FileUtils.resolveWithin(tmpRoot.toFile(), instance);
        } catch (UnsafePathException e) {
            throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, OUTSIDE_RESOURCE_FOLDER);
        }
    }

    /**
     * Stages a stored file, or the files in a stored directory, by copying them, without removing them. The staged
     * files are independent copies: nothing written to an original afterwards reaches the stored file. Only a
     * directory's catalogable files are staged. Its other files, and any symbolic links, stay where they are. The links
     * are logged.
     *
     * @return Each staged copy, with the original it was copied from and what that original looked like.
     *
     * @throws ClientException With status 409 when an original changed while it was being copied, or 400 when the
     *                         stored file is itself a symbolic link.
     */
    private static Map<Path, StagedSource> stageCopyOf(final StoredFile storedFile, final File tmpAsFile) throws IOException, ClientException {
        final File stored = storedFile.getStored();
        if (!stored.exists()) {
            throw new FileNotFoundException(stored.getAbsolutePath());
        }
        if (Files.isSymbolicLink(stored.toPath())) {
            throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, "The file " + stored.getName() + " is a link, not a file, so it can't be stored.");
        }
        final Map<Path, StagedSource> copies = new LinkedHashMap<>();
        if (!stored.isDirectory()) {
            copies.put(tmpAsFile.toPath(), copyOne(storedFile, stored.toPath(), tmpAsFile.toPath()));
            return copies;
        }
        final Path root = stored.toPath();
        final List<Path> contents;
        try (final Stream<Path> walk = Files.walk(root)) {
            contents = walk.collect(Collectors.toList());
        }
        final List<Path> links = contents.stream().filter(Files::isSymbolicLink).collect(Collectors.toList());
        if (!links.isEmpty()) {
            log.warn("Didn't store {} symbolic link(s) in {}, which stay where they are: {}", links.size(), root, links);
        }
        final List<Path> files = contents.stream().filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && XNAT_CATALOGABLE_FILE_FILTER.accept(file.toFile())).collect(Collectors.toList());
        Files.createDirectories(tmpAsFile.toPath());
        for (final Path original : files) {
            final Path copy = tmpAsFile.toPath().resolve(root.relativize(original).toString());
            Files.createDirectories(copy.getParent());
            copies.put(copy, copyOne(storedFile, original, copy));
        }
        return copies;
    }

    private static StagedSource copyOne(final StoredFile storedFile, final Path original, final Path copy) throws IOException, ClientException {
        return copyOne(storedFile, original, copy, (from, to) -> Files.copy(from, to, StandardCopyOption.COPY_ATTRIBUTES));
    }

    /** Copies a file. A test can pass a copier that changes the original while it is being copied. */
    @FunctionalInterface
    interface FileCopier {
        void copy(Path from, Path to) throws IOException;
    }

    static StagedSource copyOne(final StoredFile storedFile, final Path original, final Path copy, final FileCopier copier) throws IOException, ClientException {
        final SourceState before = SourceState.of(original);
        copier.copy(original, copy);
        if (!before.matches(original)) {
            throw new ClientException(Status.CLIENT_ERROR_CONFLICT, "A file changed while it was being stored. Try again.");
        }
        return new StagedSource(storedFile, original, before);
    }

    /**
     * Checks that each of the paths leads to a place inside the folder, following any links already in it.
     *
     * @param folder    The resource's folder.
     * @param instances The paths, relative to the folder.
     *
     * @throws ClientException With status 400 when any path leads outside of the folder.
     */
    static void requireInsideFolder(final File folder, final Collection<String> instances) throws ClientException {
        for (final String instance : instances) {
            try {
                FileUtils.resolveWithin(folder, instance);
            } catch (UnsafePathException | InvalidPathException e) {
                throw new ClientException(Status.CLIENT_ERROR_BAD_REQUEST, OUTSIDE_RESOURCE_FOLDER);
            }
        }
    }

    /**
     * Deletes the originals of the files that were staged by copying, once their entries have been committed. A stored
     * file or directory with any entry reported as a duplicate (not committed) is kept whole, so it can be stored again
     * with overwrite.
     * <p>
     * A file isn't deleted if it was replaced or changed after it was copied. A folder of a stored directory is removed
     * only once everything in it is gone. Files that weren't stored, or that were added after the copy, are not removed,
     * and so neither are the folders they are in. Failure to delete is logged, not thrown: the catalog is already
     * committed.
     */
    static void deleteCommittedSources(final List<StagedEntry> staged, final List<String> duplicates) {
        final Set<String>                                skipped   = new HashSet<>(duplicates);
        final Map<StoredFile, Boolean>                   committed = new LinkedHashMap<>();
        final Map<StoredFile, List<StagedSource>>        originals = new LinkedHashMap<>();
        for (final StagedEntry entry : staged) {
            if (entry.source() != null) {
                committed.merge(entry.source().stored(), !skipped.contains(entry.instance()), Boolean::logicalAnd);
                originals.computeIfAbsent(entry.source().stored(), key -> new ArrayList<>()).add(entry.source());
            }
        }
        committed.forEach((stored, allCommitted) -> {
            if (!allCommitted) {
                return;
            }
            for (final StagedSource source : originals.get(stored)) {
                deleteIfUnchanged(source.original(), source.state());
            }
            if (stored.getStored().isDirectory()) {
                deleteEmptyFolders(stored.getStored().toPath());
            }
        });
    }

    /**
     * Deletes a file if it is still the file that was copied. A file that has changed is left alone. Otherwise it is
     * renamed to a name of its own and checked again, so a file put in its place at any point is never deleted; when
     * the renamed file turns out to be a different one after all, it is renamed back.
     */
    private static void deleteIfUnchanged(final Path original, final SourceState state) {
        if (!Files.exists(original, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (!state.matches(original)) {
            log.warn("Kept {}: it was replaced or changed after it was copied to the catalog", original);
            return;
        }
        // The name doesn't include the original's, which can already be as long as the file system allows.
        final Path claimed = original.resolveSibling(".xnat-delete-" + UUID.randomUUID());
        try {
            Files.move(original, claimed, StandardCopyOption.ATOMIC_MOVE);
        } catch (NoSuchFileException e) {
            return;
        } catch (IOException | UnsupportedOperationException e) {
            log.warn("Committed {} to the catalog, but couldn't move it aside to delete it: {}", original, e.getMessage());
            return;
        }
        if (state.matches(claimed)) {
            try {
                Files.delete(claimed);
            } catch (IOException e) {
                log.warn("Committed {} to the catalog, but couldn't delete it (left at {}): {}", original, claimed, e.getMessage());
            }
            return;
        }
        log.warn("Kept {}: it was replaced or changed after it was copied to the catalog", original);
        try {
            Files.move(claimed, original);
        } catch (FileAlreadyExistsException e) {
            log.warn("Couldn't put {} back because another file is there now; it was left at {}", original, claimed);
        } catch (IOException e) {
            log.warn("Couldn't put {} back; it was left at {}: {}", original, claimed, e.getMessage());
        }
    }

    /** Deletes the folders under and including a stored directory that are empty, deepest first. Links are kept. */
    private static void deleteEmptyFolders(final Path root) {
        final List<Path> folders;
        try (final Stream<Path> walk = Files.walk(root)) {
            folders = walk.filter(folder -> Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)).sorted(Comparator.reverseOrder()).collect(Collectors.toList());
        } catch (IOException e) {
            log.warn("Couldn't list the folders of {} to delete them: {}", root, e.getMessage());
            return;
        }
        for (final Path folder : folders) {
            try {
                Files.deleteIfExists(folder);
            } catch (DirectoryNotEmptyException ignored) {
                // Something that wasn't stored is still in it.
            } catch (IOException e) {
                log.warn("Couldn't delete the folder {}: {}", folder, e.getMessage());
            }
        }
    }

    private static String resolveInstance(final String nestedPath, final String destination, final String filename) {
        if (!StringUtils.isBlank(nestedPath)) {
            return makePath(nestedPath, filename);
        }
        if (StringUtils.isBlank(destination)) {
            return filename;
        }
        return destination.startsWith("/") ? destination.substring(1) : destination;
    }

    private static String relativeAsInstance(final File parent, final File child) {
        return FileUtils.RelativizePath(parent, child).replace('\\', '/');
    }

    private static StagedEntry stageOne(final Path tmpFile, final String instance, final StagedSource source) throws IOException {
        final File f = tmpFile.toFile();
        String md5 = null;
        try {
            // tmp file is exclusively owned by this thread - no lock needed when hashing.
            if (getChecksumConfiguration()) {
                md5 = getHash(f, false);
            }
        } catch (ConfigServiceException ignored) {
            // checksum config unavailable; store entry without MD5 (matches addOrUpdateEntry precedent)
        }
        final CatalogEntryAttributes attrs = new CatalogEntryAttributes(
                instance, f.getName(), f.length(), new Date(f.lastModified()), md5, null, null);
        return new StagedEntry(tmpFile, instance, attrs, source);
    }

    /**
     * Phase-2 lock acquire is bounded retry rather than a single long timeout: per-attempt log lines
     * surface contention to ops earlier, inter-attempt backoff avoids hot-racing on the dummy file
     * lock, and each attempt allocates a fresh dummy RAF channel that survives a stuck prior attempt.
     */
    private static final int  PHASE2_LOCK_ATTEMPTS    = 3;
    private static final long PHASE2_LOCK_TIMEOUT_SEC = 60L;
    private static final long PHASE2_LOCK_BACKOFF_MS  = 2_000L;

    /**
     * Phase 2: acquire the catalog lock (bounded retry), re-read the catalog, then for each staged
     * file skip-if-duplicate / moveToHistory / ATOMIC_MOVE / update catalog. Write catalog and release.
     *
     * @throws ResourceBusyException if the lock cannot be acquired after the configured retries.
     */
    private static List<String> commitStagedEntries(final List<StagedEntry> staged,
                                                    final File catFile,
                                                    final XnatResourcecatalog catResource,
                                                    final XnatProjectdata proj,
                                                    final boolean overwrite,
                                                    final XnatResourceInfo info,
                                                    final EventMetaI ci) throws Exception {
        for (int attempt = 1; attempt <= PHASE2_LOCK_ATTEMPTS; attempt++) {
            final ThreadAndProcessFileLock fl = ThreadAndProcessFileLock.getThreadAndProcessFileLock(catFile, false);
            try {
                try {
                    fl.tryLock(PHASE2_LOCK_TIMEOUT_SEC, TimeUnit.SECONDS);
                } catch (IOException e) {
                    log.warn("Catalog lock acquire attempt {}/{} timed out after {}s for {}",
                            attempt, PHASE2_LOCK_ATTEMPTS, PHASE2_LOCK_TIMEOUT_SEC, catFile);
                    if (attempt == PHASE2_LOCK_ATTEMPTS) {
                        throw new ResourceBusyException(catFile, e);
                    }
                    try {
                        Thread.sleep(PHASE2_LOCK_BACKOFF_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new ResourceBusyException(catFile, e);
                    }
                    continue;
                }
                try {
                    return doCommit(staged, catFile, catResource, proj, overwrite, info, ci);
                } finally {
                    fl.unlock();
                }
            } finally {
                ThreadAndProcessFileLock.removeThreadAndProcessFileLock(catFile);
            }
        }
        throw new AssertionError("unreachable - loop must return or throw");
    }

    /** Phase-2 body. Caller must hold the catalog lock. */
    private static List<String> doCommit(final List<StagedEntry> staged,
                                         final File catFile,
                                         final XnatResourcecatalog catResource,
                                         final XnatProjectdata proj,
                                         final boolean overwrite,
                                         final XnatResourceInfo info,
                                         final EventMetaI ci) throws Exception {
        final CatalogData catalogData = new CatalogData(catFile, catResource, proj.getId());
        final Map<String, CatalogMapEntry> catalogMap = buildCatalogMap(catalogData);
        final Path destinationDir = catFile.getParentFile().toPath();
        final List<String> duplicates = new ArrayList<>();

        // Every file has to land inside the resource's folder, links included, so all are checked before any is moved.
        requireInsideFolder(destinationDir.toFile(), staged.stream().map(StagedEntry::instance).collect(Collectors.toList()));

        for (final StagedEntry s : staged) {
            final File saveTo = destinationDir.resolve(s.instance()).toFile();
            final boolean saveToExists = saveTo.exists();

            if (saveToExists && !overwrite) {
                duplicates.add(s.instance());
                continue;
            }
            if (saveToExists && saveTo.isFile() && !XNAT_CATALOGABLE_FILE_FILTER.accept(saveTo)) {
                throw new Exception("XNAT cannot catalog " + saveTo.getName());
            }

            final CatalogMapEntry mapEntry = catalogMap.get(s.instance());
            if (saveToExists && mapEntry != null && mapEntry.entry instanceof CatEntryBean bean) {
                CatalogUtils.moveToHistory(catFile, catalogData.project, saveTo, bean, ci);
            }

            final File saveToParent = saveTo.getParentFile();
            if (saveToParent != null && !saveToParent.exists() && !saveToParent.mkdirs()) {
                throw new Exception("Failed to create required directory: " + saveToParent.getAbsolutePath());
            }

            Files.move(s.tmpFile(), saveTo.toPath(), StandardCopyOption.ATOMIC_MOVE);

            if (mapEntry == null) {
                populateAndAddCatEntry(catalogData.catBean, null, s.attrs(), info);
            } else {
                updateExistingCatEntry(mapEntry.entry, null, s.attrs(), info, ci);
            }
        }

        writeCatalogToFile(catalogData);
        return duplicates;
    }

    private static String makePath(String nestedPath, String name) {
        String separator = nestedPath.contains("\\") ? "\\" : "/";
        StringBuilder path = new StringBuilder(nestedPath);
        if (!nestedPath.endsWith(separator)) {
            path.append(separator);
        }
        return path.append(name).toString();
    }

    public static CatCatalogMetafieldI getAuditField(CatCatalogI cat) {
        CatCatalogMetafieldI field = null;
        for (CatCatalogMetafieldI mf : cat.getMetafields_metafield()) {
            if ("AUDIT".equals(mf.getName())) {
                field = mf;
                break;
            }
        }

        if (field == null) {
            field = new CatCatalogMetafieldBean();
            field.setName("AUDIT");
            try {
                cat.addMetafields_metafield(field);
            } catch (Exception ignored) {
            }
        }
        return field;
    }

    public static void refreshAuditSummary(CatCatalogI cat, Map<String, Map<String, Integer>> auditSummary) {
        CatCatalogMetafieldI field = getAuditField(cat);
        if (auditSummary == null) {
            //TODO right now, this removes any "deleted" audit entries, perhaps it should build off of any existing audit tag
            //rebuild from each catalog entry
            auditSummary = buildAuditSummary(cat);
            field.setMetafield(convertAuditToString(auditSummary));
        } else {
            String prev_audit = StringUtils.defaultIfBlank(field.getMetafield(),"");
            String cur_audit = convertAuditToString(auditSummary);
            if (!prev_audit.isEmpty() && !cur_audit.isEmpty()) {
                prev_audit+="|";
            }
            field.setMetafield(prev_audit + cur_audit);
        }
    }

    public static Map<String, Map<String, Integer>> retrieveAuditSummary(CatCatalogI cat) {
        if (cat == null) return new HashMap<>();
        CatCatalogMetafieldI field = null;
        for (CatCatalogMetafieldI mf : cat.getMetafields_metafield()) {
            if ("AUDIT".equals(mf.getName())) {
                field = mf;
                break;
            }
        }

        if (field != null) {
            return convertAuditToMap(field.getMetafield());
        } else {
            return buildAuditSummary(cat);
        }

    }

    public static void addAuditEntry(Map<String, Map<String, Integer>> summary, String key, String action, Integer i) {
        if (!summary.containsKey(key)) {
            summary.put(key, new HashMap<>());
        }

        if (!summary.get(key).containsKey(action)) {
            summary.get(key).put(action, 0);
        }

        summary.get(key).put(action, summary.get(key).get(action) + i);
    }

    public static void addAuditEntry(Map<String, Map<String, Integer>> summary, Integer eventId, Object d, String action, Integer i) {
        String key = eventId + ":" + d;
        addAuditEntry(summary, key, action, i);
    }

    /**
     * Deprecated: use {@link #writeCatalogToFile(CatalogData)}
     * @param xml the catalog bean
     * @param dest the file destination
     * @param project the project
     * @throws Exception for errors
     */
    @Deprecated
    public static void writeCatalogToFile(CatCatalogI xml, File dest, String project) throws Exception {
        try {
            writeCatalogToFile(xml, dest, project, getChecksumConfiguration());
        } catch (ConfigServiceException exception) {
            throw new Exception("Error attempting to retrieve checksum configuration", exception);
        }
    }

    /**
     * Deprecated: use {@link #writeCatalogToFile(CatalogData, boolean)}
     * @param xml the catalog bean
     * @param dest the file destination
     * @param project the project
     * @param calculateChecksums compute checksums or skip?
     * @throws Exception for errors
     * @deprecated Use {@link #writeCatalogToFile(CatalogData, boolean)} instead.
     */
    @Deprecated
    public static void writeCatalogToFile(CatCatalogI xml, File dest, String project, boolean calculateChecksums) throws Exception {
        writeCatalogToFile(xml, dest, project, calculateChecksums, null);
    }

    /**
     * This method is deprecated.
     * @param xml the catalog bean
     * @param dest the file destination
     * @param project the project
     * @param calculateChecksums compute checksums or skip?
     * @param auditSummary the audit summary map
     * @throws Exception for errors
     * @deprecated Use {@link #writeCatalogToFile(CatalogData, boolean, Map)} instead.
     */
    @Deprecated
    public static void writeCatalogToFile(CatCatalogI xml, File dest, String project, boolean calculateChecksums,
                                          Map<String, Map<String, Integer>> auditSummary) throws Exception {
        writeCatalogToFile(xml, dest, project, calculateChecksums, auditSummary, null);
    }

    /**
     * This method is deprecated.
     * @param xml the catalog bean
     * @param dest the file destination
     * @param project the project
     * @param calculateChecksums compute checksums or skip?
     * @param auditSummary the audit summary map
     * @param previousCatalogChecksum the checksum of the catalog when it was read, so that it isn't incorrectly overwritten
     * @throws Exception for errors
     * @deprecated Use {@link #writeCatalogToFile(CatalogData, boolean, Map)} instead.
     */
    @Deprecated
    public static void writeCatalogToFile(CatCatalogI xml, File dest, String project, boolean calculateChecksums,
                                          Map<String, Map<String, Integer>> auditSummary,
                                          @Nullable String previousCatalogChecksum) throws Exception {
        if (!(xml instanceof CatCatalogBean)) {
            throw new Exception("Expected catalog bean to be CatCatalogBean: " + xml);
        }
        CatalogData catalogData = new CatalogData((CatCatalogBean) xml, dest, project, previousCatalogChecksum);
        writeCatalogToFile(catalogData, calculateChecksums, auditSummary);
    }

    /**
     * @param catalogData the catalog data
     * @throws Exception for errors
     */
    public static void writeCatalogToFile(CatalogData catalogData) throws Exception {
        try {
            writeCatalogToFile(catalogData, getChecksumConfiguration());
        } catch (ConfigServiceException exception) {
            throw new Exception("Error attempting to retrieve checksum configuration", exception);
        }
    }

    /**
     * @param catalogData the catalog data
     * @param calculateChecksums compute checksums or skip?
     * @throws Exception for errors
     */
    public static void writeCatalogToFile(CatalogData catalogData, boolean calculateChecksums) throws Exception {
        writeCatalogToFile(catalogData, calculateChecksums, null);
    }

    /**
     * @param catalogData the catalog data
     * @param calculateChecksums compute checksums or skip?
     * @param auditSummary the audit summary map
     * @throws Exception for errors
     */
    public static void writeCatalogToFile(CatalogData catalogData, boolean calculateChecksums,
                                          Map<String, Map<String, Integer>> auditSummary) throws Exception {
        prepareCatalogForWrite(catalogData, calculateChecksums, auditSummary);

        ThreadAndProcessFileLock fl = null;
        try {
            fl = ThreadAndProcessFileLock.getThreadAndProcessFileLock(catalogData.catFile, false);
            fl.tryLock(10L, TimeUnit.SECONDS);
            //log.trace("{} writer start: {}", System.currentTimeMillis(), fl.toString());
            try {
                // Now that we have the lock, let's be sure no one changed the file contents since we last read it
                if (catalogData.catFile.exists() &&
                        !getHash(catalogData.catFile, false).equals(catalogData.catFileChecksum)) {
                    throw new ConcurrentModificationException("Another thread or process modified " +
                            catalogData.catFile + " since I last read it or I don't have a previous checksum to compare. " +
                            "To avoid overwriting changes, I'm throwing an exception.");
                }
                writeCatalogBytes(catalogData);
            } finally {
                fl.unlock();
                //log.trace("{} writer finish: {}", System.currentTimeMillis(), fl.toString());
            }
        } catch (Exception e) {
            log.error("Error writing catalog file {}", catalogData.catFile, e);
            throw e;
        } finally {
            // Only release our reference if we actually obtained one, otherwise we'd decrement another accessor's
            if (fl != null) {
                ThreadAndProcessFileLock.removeThreadAndProcessFileLock(catalogData.catFile);
            }
        }
    }

    /**
     * Reads a catalog, lets {@code change} alter it and, when {@code change} returns true, writes it back, all under
     * one exclusive lock on the catalog file. The archive does this for every catalog of a freshly archived session
     * ({@code PrearcUtils.cleanupScans}). Holding the exclusive lock from the read to the write takes one lock-file
     * cycle, and no writer can slip in between, so the write needs no checksum comparison with what was read. The
     * catalog file is created if it does not exist, as {@link CatalogData#getOrCreate} would.
     *
     * @param catFile            The catalog file.
     * @param catRes             The catalog resource, if known.
     * @param project            The project, if known.
     * @param calculateChecksums Whether to compute entry checksums before writing.
     * @param change             Alters the loaded catalog; returns whether it must be written.
     *
     * @return Whether the catalog was written.
     */
    public static boolean updateCatalog(final File catFile, @Nullable final XnatResourcecatalog catRes, @Nullable final String project,
                                        final boolean calculateChecksums, final Predicate<CatalogData> change) throws Exception {
        ThreadAndProcessFileLock fl = null;
        try {
            fl = ThreadAndProcessFileLock.getThreadAndProcessFileLock(catFile, false);
            fl.tryLock(2L, TimeUnit.MINUTES);   // as long as the read path waits for its lock
            try {
                final CatalogData catalogData = new CatalogData(catFile, catRes, project, null, true, true);
                if (!change.test(catalogData)) {
                    return false;
                }
                prepareCatalogForWrite(catalogData, calculateChecksums, null);
                writeCatalogBytes(catalogData);
                return true;
            } finally {
                fl.unlock();
            }
        } catch (Exception e) {
            log.error("Error updating catalog file {}", catFile, e);
            throw e;
        } finally {
            // Only release our reference if we actually obtained one, otherwise we'd decrement another accessor's
            if (fl != null) {
                ThreadAndProcessFileLock.removeThreadAndProcessFileLock(catFile);
            }
        }
    }

    /**
     * As {@link #updateCatalog(File, XnatResourcecatalog, String, boolean, Predicate)}, locating the catalog file
     * from the resource as {@link CatalogData#getOrCreate(String, XnatResourcecatalogI, String)} does.
     */
    public static boolean updateCatalog(final String rootPath, final XnatResourcecatalogI resource, @Nullable final String project,
                                        final boolean calculateChecksums, final Predicate<CatalogData> change) throws Exception {
        return updateCatalog(getOrCreateCatalogFile(rootPath, resource, project),
                             resource instanceof XnatResourcecatalog xr ? xr : null, project, calculateChecksums, change);
    }

    private static void prepareCatalogForWrite(final CatalogData catalogData, final boolean calculateChecksums,
                                               @Nullable final Map<String, Map<String, Integer>> auditSummary) throws IOException {
        File catPathFile;
        if (!(catPathFile = new File(catalogData.catPath)).exists() && !catPathFile.mkdirs()) {
            throw new IOException("Failed to create required directory: " + catalogData.catPath);
        }

        if (calculateChecksums) {
            CatalogUtils.calculateResourceChecksums(catalogData);
        }

        refreshAuditSummary(catalogData.catBean, auditSummary);
    }

    /**
     * Renders the catalog, writes the bytes and records their checksum. The caller holds the write lock. Rendering
     * first leaves the file untouched if rendering fails, and checksumming the bytes in hand costs no second read
     * of the file just written.
     */
    private static void writeCatalogBytes(final CatalogData catalogData) throws Exception {
        final ByteArrayOutputStream rendered = new ByteArrayOutputStream();
        final OutputStreamWriter    fw       = new OutputStreamWriter(rendered);
        catalogData.catBean.toXML(fw);
        fw.flush();
        final byte[] bytes = rendered.toByteArray();
        Files.write(catalogData.catFile.toPath(), bytes);
        // update checksum after we write so this catalogData object will allow a future write
        catalogData.catFileChecksum = DigestUtils.md5Hex(bytes);
    }

    @Nonnull
    /**
     * Locates a resource's catalog file without touching the filesystem beyond existence checks: the plain catalog
     * if present, otherwise its gzipped copy, otherwise null. Read-only callers use this instead of
     * {@link #getOrCreateCatalogFile}, which creates a missing catalog and unzips a gzipped one in place.
     */
    @Nullable
    public static File findCatalogFile(String rootPath, XnatResourcecatalogI resource) {
        final String fullPath = catalogPath(rootPath, resource);
        final File plain = new File(fullPath);
        if (plain.exists()) {
            return plain;
        }
        final File gzipped = new File(fullPath + ".gz");
        return gzipped.exists() ? gzipped : null;
    }

    private static String catalogPath(String rootPath, XnatResourcecatalogI resource) {
        String fullPath = getFullPath(rootPath, resource);
        if (fullPath.endsWith("\\")) {
            fullPath = fullPath.substring(0, fullPath.length() - 1);
        }
        if (fullPath.endsWith("/")) {
            fullPath = fullPath.substring(0, fullPath.length() - 1);
        }
        return fullPath;
    }

    public static File getOrCreateCatalogFile(String rootPath, XnatResourcecatalogI resource, @Nullable String project)
            throws ServerException {
        final String fullPath = catalogPath(rootPath, resource);

        File f = new File(fullPath);
        if (f.exists()) {
            return f;
        }

        f = new File(fullPath + ".gz");
        if (f.exists()) {
            try {
                FileUtils.GUnzipFiles(f);
            } catch (IOException e) {
                throw new ServerException(e);
            }
            return getOrCreateCatalogFile(rootPath, resource, project);
        }

        f = new File(fullPath);
        try {
            XnatResourcecatalog catRes = (resource instanceof XnatResourcecatalog xr) ?
                    xr : null;
            String catId = resource.getLabel() != null ? resource.getLabel() :
                    Long.toString(Calendar.getInstance().getTimeInMillis());
            CatalogData catalogData = new CatalogData(f, catRes, project, catId);
            writeCatalogToFile(catalogData);
            return catalogData.catFile;
        } catch (IOException e) {
            log.error("Error writing to the folder: {}", f.getParentFile().getAbsolutePath(), e);
            throw new ServerException(e);
        } catch (Exception e) {
            log.error("Error creating the folder: {}", f.getParentFile().getAbsolutePath(), e);
            throw new ServerException(e);
        }
    }

    /**
     * Deprecated use {@link #getOrCreateCatalogFile} with appropriate exception handling
     * @param project  the project
     * @param rootPath the root path
     * @param resource the resource
     * @return the catalog file
     */
    @Nullable
    @Deprecated
    public static File getCatalogFile(final String project, final String rootPath, final XnatResourcecatalogI resource) {
        try {
            return getOrCreateCatalogFile(rootPath, resource, project);
        } catch (ServerException e) {
            log.error(e.getMessage(), e);
            return null;
        }
    }

    /**
     * Deprecated use {@link #getOrCreateCatalogFile} with appropriate exception handling
     * @param rootPath the root path
     * @param resource the resource
     * @return the catalog file
     */
    @Nullable
    @Deprecated
    public static File getCatalogFile(final String rootPath, final XnatResourcecatalogI resource) {
        try {
            return getOrCreateCatalogFile(rootPath, resource, null);
        } catch (ServerException e) {
            log.error(e.getMessage(), e);
            return null;
        }
    }

    /**
     * Deprecated use {@link CatalogUtils.CatalogData} object with appropriate exception handling
     * @param catalogFile   the catalog file
     * @param project       the project
     * @return the catalog bean
     */
    @Nullable
    @Deprecated
    public static CatCatalogBean getCatalog(File catalogFile, @Nullable String project) {
        try {
            CatalogData catalogData = new CatalogData(catalogFile, project,false);
            return catalogData.catBean;
        } catch (Exception e) {
            log.error(e.getMessage(), e);
            return null;
        }
    }

    /**
     * Deprecated should use {@link CatalogUtils.CatalogData#getOrCreate(String, XnatResourcecatalogI, String)} with
     * appropriate exception handling
     *
     * Parses catalog xml for resource and returns the Bean object.  Returns null if not found.
     *
     * @param rootPath The root path for the catalog.
     * @param resource The resource catalog.
     * @param project   The project
     * @return The initialized catalog bean.
     */
    @Deprecated
    public static CatCatalogBean getCatalog(String rootPath, XnatResourcecatalogI resource, String project) {
        File catalogFile = null;
        try {
            catalogFile = CatalogUtils.getCatalogFile(project, rootPath, resource);
            if (catalogFile == null) {
                throw new FileNotFoundException();
            }
            if (catalogFile.getName().endsWith(".gz")) {
                FileUtils.GUnzipFiles(catalogFile);
                catalogFile = CatalogUtils.getCatalogFile(project, rootPath, resource);
            }
        } catch (FileNotFoundException exception) {
            log.error("Couldn't find file: {}", catalogFile, exception);
        } catch (IOException exception) {
            log.error("Error occurred reading file: {}", catalogFile, exception);
        } catch (Exception exception) {
            log.error("Unknown exception reading file at: {}", rootPath, exception);
        }

        return catalogFile != null ? getCatalog(catalogFile, project) : null;
    }

    /**
     * Deprecated should use {@link CatalogUtils.CatalogData#getOrCreateAndClean(String, XnatResourcecatalogI, boolean, String)}
     * with appropriate exception handling
     *
     * @param project  The project
     * @param rootPath The root path for the catalog.
     * @param resource The resource catalog.
     * @param includeFullPaths T to set CATALOG_LOCATION metafield
     * @return the catalog bean
     */
    @Deprecated
    public static CatCatalogBean getCleanCatalog(String project, String rootPath, XnatResourcecatalogI resource, boolean includeFullPaths) {
        return getCleanCatalog(project, rootPath, resource, includeFullPaths, null, null);
    }

    /**
     * Deprecated should use {@link CatalogUtils.CatalogData#getOrCreateAndClean(String, XnatResourcecatalogI, boolean, String, UserI, EventMetaI)} with appropriate exception handling
     *
     *
     * @param project  The project
     * @param rootPath The root path for the catalog.
     * @param resource The resource catalog.
     * @param includeFullPaths T to set CATALOG_LOCATION metafield
     * @param user the user
     * @param c the event
     * @return the catalog bean
     */
    @Deprecated
    public static CatCatalogBean getCleanCatalog(String project, String rootPath, XnatResourcecatalogI resource,
                                                 boolean includeFullPaths, UserI user, EventMetaI c) {
        File catalogFile = handleCatalogFile(project, rootPath, resource);
        CatCatalogBean cat = getCatalog(catalogFile, project);

        if (cat != null && catalogFile != null) {
            String parentPath = catalogFile.getParent();
            formalizeCatalog(cat, parentPath, project, user, c);
            if (includeFullPaths) {
                CatCatalogMetafieldBean mf = new CatCatalogMetafieldBean();
                mf.setName("CATALOG_LOCATION");
                mf.setMetafield(parentPath);
                cat.addMetafields_metafield(mf);
            }
            return cat;
        }

        return null;
    }

    /**
     * Reviews existing catalog and adds any missing fields
     *
     * @param cat     Catalog entry to be cleaned
     * @param catPath Path to catalog file (used to access files with relative paths).
     * @param project The project
     * @param user    User in operation
     * @param now     Corresponding event
     * @return true if catalog was modified, otherwise false
     */
    public static boolean formalizeCatalog(final CatCatalogI cat, final String catPath, final String project, UserI user, EventMetaI now) {
        return formalizeCatalog(cat, catPath, project, user, now, false, false);
        // Default to false for checksums for now.  Maybe it should use the default setting for the server.
        // But, this runs every time a catalog xml is loaded.  So, it will get re-run over and over.
        // Not sure we want to add that amount of processing.
    }

    /**
     * Reviews existing catalog and adds any missing fields
     *
     * @param cat                Catalog entry to be cleaned
     * @param catPath            Path to catalog file (used to access files with relative paths).
     * @param project            The project
     * @param user               User in operation
     * @param now                Corresponding event
     * @param createChecksums    Boolean whether or not to generate checksums (if missing)
     * @param removeMissingFiles Boolean whether or not to delete references to missing files
     * @return true if catalog was modified, otherwise false
     */
    public static boolean formalizeCatalog(final CatCatalogI cat, final String catPath, final String project, UserI user, EventMetaI now, boolean createChecksums, boolean removeMissingFiles) {
        return formalizeCatalog(cat, catPath, project,"", user, now, createChecksums, removeMissingFiles);
    }

    public static String getFullPath(String rootPath, XnatResourcecatalogI resource) {
        return StringUtils.appendIfMissing(RegExUtils.replaceAll(StringUtils.replace(FileUtils.AppendRootPath(rootPath, resource.getUri()), "\\", "/"), "/{2,}", "/"), "/");
    }

    @SuppressWarnings("unused")
    public boolean modifyEntry(final CatCatalogI cat, final CatEntryI oldEntry, final CatEntryI newEntry) {
        final List<CatEntryI>     entries = cat.getEntries_entry();
        final Optional<CatEntryI> current       = entries.stream().filter(entry -> StringUtils.equals(entry.getUri(), oldEntry.getUri())).findAny();
        if (current.isPresent()) {
            entries.remove(current.get());
            entries.add(newEntry);
            return true;
        }
        return cat.getSets_entryset().stream().anyMatch(entrySet -> modifyEntry(entrySet, oldEntry, newEntry));
    }

    public static List<File> findHistoricalCatFiles(File catFile) {
        final List<File> files = new ArrayList<>();

        final File historyDir = FileUtils.BuildHistoryParentFile(catFile);

        final String name = catFile.getName();

        final FilenameFilter filter = (arg0, arg1) -> (arg1.equals(name));

        if (historyDir.exists()) {
            final File[] historyFiles = historyDir.listFiles();
            if (historyFiles != null) {
                for (File d : historyFiles) {
                    if (d.isDirectory()) {
                        final File[] matched = d.listFiles(filter);
                        if (matched != null && matched.length > 0) {
                            files.addAll(Arrays.asList(matched));
                        }
                    }
                }
            }
        }

        return files;
    }

    public static boolean removeEntry(CatCatalogI cat, CatEntryI entry) {
        for (int i = 0; i < cat.getEntries_entry().size(); i++) {
            CatEntryI e = cat.getEntries_entry().get(i);
            if (e.getUri().equals(entry.getUri())) {
                cat.getEntries_entry().remove(i);
                return true;
            }
        }

        for (CatCatalogI subset : cat.getSets_entryset()) {
            if (removeEntry(subset, entry)) {
                return true;
            }
        }

        return false;
    }

    public static Boolean maintainFileHistory() {
        if (_maintainFileHistory == null) {
            _maintainFileHistory = new AtomicBoolean(XDAT.getBoolSiteConfigurationProperty("maintainFileHistory", false));
        }
        return _maintainFileHistory.get();
    }

    /**
     * Removes the file from the resource catalog. If {@link CatalogUtils#maintainFileHistory()} is <pre>true</pre>, the
     * file is moved to a folder in the system history cache and this method returns a reference to the destination file.
     * If {@link CatalogUtils#maintainFileHistory()} is <pre>false</pre>, the file is deleted and an empty optional is
     * returned.
     *
     * @param catFile    The catalog file
     * @param project    The project containing the catalog and file
     * @param fileToMove The file to move to history
     * @param entry      The catalog entry for the file to be moved/deleted
     * @param ci         The event object
     *
     * @return Returns the file from the history folder if file history is maintained, an empty optional otherwise.
     *
     * @throws Exception When an error occurs at some point in the operation
     */
    public static Optional<File> moveToHistory(File catFile, String project, File fileToMove, CatEntryBean entry, EventMetaI ci) throws Exception {
        //move existing file to audit trail
        if (CatalogUtils.maintainFileHistory()) {
            final File newFile = FileUtils.MoveToHistory(fileToMove, EventUtils.getTimestamp(ci));
            addCatHistoryEntry(catFile, project, newFile.getAbsolutePath(), entry, ci);
            return Optional.of(newFile);
        }
        Files.delete(fileToMove.toPath());
        return Optional.empty();
    }

    public static Optional<File> copyToHistory(File catFile, String project, File f, CatEntryBean entry, EventMetaI ci) throws Exception {
        //move existing file to audit trail
        if (CatalogUtils.maintainFileHistory()) {
            final File newFile = FileUtils.CopyToHistory(f, EventUtils.getTimestamp(ci));
            addCatHistoryEntry(catFile, project, newFile.getAbsolutePath(), entry, ci);
            return Optional.of(newFile);
        }
        return Optional.empty();
    }

    public static void addCatHistoryEntry(File catFile, String project, String f, CatEntryBean entry, EventMetaI ci)
            throws Exception {
        //move existing file to audit trail
        CatEntryBean newEntryBean = (CatEntryBean) entry.copy();
        newEntryBean.setUri(f);
        if (ci != null) {
            newEntryBean.setModifiedtime(ci.getEventDate());
            if (ci.getEventId() != null) {
                newEntryBean.setModifiedeventid(ci.getEventId().toString());
            }
            if (ci.getUser() != null) {
                newEntryBean.setModifiedby(ci.getUser().getUsername());
            }
        }

        CatalogData catalogData = new CatalogData(FileUtils.BuildHistoryFile(catFile, EventUtils.getTimestamp(ci)), project);
        catalogData.catBean.addEntries_entry(newEntryBean);

        CatalogUtils.writeCatalogToFile(catalogData);
    }

    public static XFTTable populateTable(XFTTable table, UserI user, XnatProjectdata proj, boolean cacheFileStats) {
        XFTTable newTable = new XFTTable();
        String[] fields = {"xnat_abstractresource_id", "label", "element_name", "category", "cat_id", "cat_desc", "file_count", "file_size", "tags", "content", "format"};
        newTable.initTable(fields);
        table.resetRowCursor();
        while (table.hasMoreRows()) {
            Object[] old = table.nextRow();
            Object[] _new = new Object[11];
            log.debug("Found resource with ID: {}({})", old[0], old[1]);
            _new[0] = old[0];
            _new[1] = old[1];
            _new[2] = old[2];
            _new[3] = old[3];
            _new[4] = old[4];
            _new[5] = old[5];

            XnatAbstractresource res = XnatAbstractresource.getXnatAbstractresourcesByXnatAbstractresourceId(old[0], user, false);
            if (res == null) {
                log.warn("User {} tried to get an abstract resource for the ID {}, but that was null.",
                        user.getUsername(), old[0]);
                continue;
            }

            if (cacheFileStats) {
                if (res.getFileCount() == null) {
                    res.setFileCount(res.getCount(proj.getRootArchivePath()));
                }
                if (res.getFileSize() == null) {
                    res.setFileSize(res.getSize(proj.getRootArchivePath()));
                }
                try {
                    res.save(user, true, false, null);
                } catch (Exception exception) {
                    if (res instanceof XnatResourcecatalog) {
                        log.error("Failed to save updates to resource catalog: {}", res.getLabel(), exception);
                    } else {
                        log.error("Failed to save updates to abstract resource: {}", res.getXnatAbstractresourceId(), exception);
                    }
                }
            }

            _new[6] = res.getFileCount();
            _new[7] = res.getFileSize();
            _new[8] = res.getTagString();
            _new[9] = res.getContent();
            _new[10] = res.getFormat();

            newTable.rows().add(_new);
        }

        return newTable;
    }

    public static boolean populateStats(XnatAbstractresource abstractResource, String rootPath) {
        Integer c = abstractResource.getCount(rootPath);
        Long s = abstractResource.getSize(rootPath);

        boolean modified = false;

        if (!c.equals(abstractResource.getFileCount())) {
            abstractResource.setFileCount(c);
            modified = true;
        }

        if (!s.equals(abstractResource.getFileSize())) {
            abstractResource.setFileSize(s);
            modified = true;
        }

        return modified;
    }

    public static CatEntryBean populateAndAddCatEntry(CatCatalogBean cat, String uri, String id, String filename,
                                                      long size, XnatResourceInfo info) {
        return populateAndAddCatEntry(cat, uri, id, filename, size, info, null);
    }

    public static CatEntryBean populateAndAddCatEntry(CatCatalogBean cat, String uri, String id, String filename,
                                                      long size, XnatResourceInfo info, @Nullable String digest) {
        return populateAndAddCatEntry(cat, uri, id, filename, size, info, digest, null, null, null);
    }

    public static CatEntryBean populateAndAddCatEntry(CatCatalogBean cat, String uri, String id, String filename,
                                                      long size, XnatResourceInfo info, @Nullable String digest,
                                                      @Nullable String format, @Nullable String content,
                                                      @Nullable String cachePath) {
        CatEntryBean newEntry = new CatEntryBean();
        newEntry.setUri(uri);
        newEntry.setName(filename);
        newEntry.setId(id);
        newEntry.setCachepath(StringUtils.defaultIfBlank(cachePath, id));
        if (StringUtils.isNotBlank(digest)) {
            newEntry.setDigest(digest);
        }
        if (StringUtils.isNotBlank(format)) {
            newEntry.setFormat(format);
        }
        if (StringUtils.isNotBlank(content)) {
            newEntry.setContent(content);
        }
        setMetaFieldByName(newEntry, SIZE, Long.toString(size));
        configureEntry(newEntry, info, true);
        cat.addEntries_entry(newEntry);
        return newEntry;
    }

    @SuppressWarnings("unused")
    public static CatEntryBean populateAndAddCatEntry(final CatCatalogBean cat,
                                                      @Nullable final String uri,
                                                      final CatalogEntryAttributes attr,
                                                      final XnatResourceInfo info) {
        return populateAndAddCatEntry(cat, StringUtils.defaultIfBlank(uri, attr.relativePath), attr.relativePath, attr.name, attr.size, info, attr.md5, attr.format, attr.content, attr.relativePath);
    }

    public static void addOrUpdateEntry(CatalogData catalogData, @Nullable CatEntryI entry, String uri,
                                        String relativePath, File f, XnatResourceInfo info, EventMetaI ci) {
        if (entry == null) {
            populateAndAddCatEntry(catalogData.catBean, uri, relativePath, f.getName(), f.length(), info);
        } else {
            String digest = null;
            try {
                digest = getChecksumConfiguration() ? getHash(f) : null;
            } catch (ConfigServiceException e) {
                // Ignore
            }
            updateExistingCatEntry(entry, uri, relativePath, f.getName(), f.length(), digest, null, null, info, ci);
        }
    }

    @SuppressWarnings({"unused", "RedundantSuppression"})
    public static boolean updateExistingCatEntry(final CatEntryI entry,
                                                 @Nullable String uri,
                                                 final CatalogEntryAttributes attr,
                                                 final EventMetaI eventMeta) {
        return updateExistingCatEntry(entry, uri, attr, null, eventMeta);
    }

    public static boolean updateExistingCatEntry(final CatEntryI entry,
                                                 @Nullable String uri,
                                                 final CatalogEntryAttributes attr,
                                                 @Nullable final XnatResourceInfo info,
                                                 final EventMetaI eventMeta) {
        return updateExistingCatEntry(entry, StringUtils.defaultIfBlank(uri, attr.relativePath),
                attr.relativePath, attr.name, attr.size, attr.md5, attr.format, attr.content, info, eventMeta);
    }

    public static boolean updateExistingCatEntry(CatEntryI entry, File f, String relativePath,
                                                 final EventMetaI eventMeta) {
        String digest = null;
        try {
            if (getChecksumConfiguration()) {
                digest = getHash(f);
            }
        } catch (ConfigServiceException ignored) {
            //Ignore
        }
        return updateExistingCatEntry(entry, relativePath, relativePath, f.getName(), f.length(), digest, null, null,
                null, eventMeta);
    }

    public static boolean updateExistingCatEntry(CatEntryI entry, @Nullable String uri, String relativePath, String name,
                                                 @Nullable Long fileSize, @Nullable String digest, @Nullable String format,
                                                 @Nullable String content, @Nullable XnatResourceInfo info, final EventMetaI eventMeta) {

        boolean mod = false;

        String origUri = entry.getUri();
        if (StringUtils.isNotBlank(uri) && !uri.equals(origUri)) {
            entry.setUri(uri);
            if (FileUtils.IsUrl(origUri) && getMetaFieldByName(entry, ORIG_URI) == null) {
                setMetaFieldByName(entry, ORIG_URI, origUri);
            }
            mod = true;
        }

        //logic mimics CatalogUtils.formalizeCatalog(cat, catFile.getParent(), user, now, checksums, removeMissingFiles);
        //older catalog files might have missing entries?
        UserI user = eventMeta.getUser();
        Date now = eventMeta.getEventDate();
        Integer eventId = eventMeta.getEventId() != null ? eventMeta.getEventId().intValue() : null;

        if (entry.getCreatedby() == null && user != null) {
            entry.setCreatedby(user.getUsername());
            mod = true;
        }
        if (entry.getCreatedtime() == null) {
            if (entry instanceof CatEntryBean bean) {
                // This method throws illegal arg exception on CatEntryBean objects
                bean.setCreatedtime(now);
            } else {
                entry.setCreatedtime(now);
            }
            mod = true;
        }
        if (entry.getCreatedeventid() == null && eventId != null) {
            entry.setCreatedeventid(eventId);
            mod = true;
        }
        if (!relativePath.equals(entry.getId())) {
            entry.setId(relativePath);
            mod = true;
        }
        if (!relativePath.equals(entry.getCachepath())) {
            entry.setCachepath(relativePath);
            mod = true;
        }
        if (!name.equals(entry.getName())) {
            entry.setName(name);
            mod = true;
        }

        //Set size
        if (fileSize != null && setMetaFieldByName(entry, SIZE, Long.toString(fileSize))) {
            mod = true;
        }

        //this used to be run as part of writeCatalogFile
        //however, that code didn't update checksums if they'd changed
        if (StringUtils.isNotBlank(digest) && !digest.equals(entry.getDigest())) {
            entry.setDigest(digest);
            mod = true;
        }

        // CatDcmentryBeans fail to set format correctly because it's not in their xml
        if (entry.getClass().equals(CatDcmentryBean.class)) {
            entry.setFormat("DICOM");
            mod = true;
        } else {
            if (UNSET_STRING.equals(format)) {
                mod = StringUtils.isNotEmpty(entry.getFormat());
                entry.setFormat(null);
            } else if (StringUtils.isNotBlank(format) && !StringUtils.equals(format, entry.getFormat())) {
                entry.setFormat(format);
                mod = true;
            }
        }

        if (UNSET_STRING.equals(content)) {
            mod = StringUtils.isNotEmpty(entry.getContent());
            entry.setContent(null);
        } else if (StringUtils.isNotBlank(content) && !StringUtils.equals(content, entry.getContent())) {
            entry.setContent(content);
            mod = true;
        }

        if (info != null && entry instanceof CatEntryBean bean) {
            mod |= configureEntry(bean, info, false);
        }

        if (mod) {
            updateModificationEvent(entry, eventMeta);
        }

        return mod;
    }

    /**
     * Update catalog entry with modification event details
     * @param entry catalog entry to update
     * @param eventMeta the modification event object
     */
    public static void updateModificationEvent(final CatEntryI entry, final EventMetaI eventMeta) {
        final UserI user = eventMeta.getUser();
        final Date now = eventMeta.getEventDate();
        final Integer eventId = eventMeta.getEventId() != null ? eventMeta.getEventId().intValue() : null;

        if (eventId != null) {
            entry.setModifiedeventid(eventId);
        }
        if (user != null) {
            entry.setModifiedby(user.getUsername());
        }
        if (entry instanceof CatEntryBean bean) {
            // Generic method throws illegal arg exception on CatEntryBean objects
            bean.setModifiedtime(now);
        } else {
            entry.setModifiedtime(now);
        }
    }

    public static Collection<CatEntryI> findCatEntriesWithinPath(String path,
                                                                 CatalogData catalogData) {

        final Map<String, CatalogMapEntry> catalogMapByRelPath = buildCatalogMap(catalogData);

        Collection<CatEntryI> entries = new ArrayList<>();

        String regex = null;
        if (path.endsWith("*")) {
            regex = path.replaceAll("\\*$", ".*");
        }

        for (String key : catalogMapByRelPath.keySet()) {
            CatEntryI entry = catalogMapByRelPath.get(key).entry;
            if (key.equals(path) || isFolder(path, entry ) || (regex != null && key.matches(regex))) {
                entries.add(entry);
            }
        }

        return entries;
    }

    private static boolean isFolder(final String path, final CatEntryI catEntry) {
        final String uri = catEntry.getUri();
        if (FileUtils.IsUrl(uri, true) ) {
            return false;
        }
        File fileAtUri = new File(uri);
        String parentOfUri = fileAtUri.getParent();
        if (parentOfUri != null && parentOfUri.equals(path)) {
            return true;
        }
        return false;
    }

    private static String convertAuditToString(Map<String, Map<String, Integer>> summary) {
        StringBuilder sb = new StringBuilder();
        int counter1 = 0;
        for (Map.Entry<String, Map<String, Integer>> entry : summary.entrySet()) {
            if (counter1++ > 0) sb.append("|");
            sb.append(entry.getKey()).append("=");
            int counter2 = 0;
            for (Map.Entry<String, Integer> sub : entry.getValue().entrySet()) {
                if (counter2++ > 0) sb.append(";");
                sb.append(sub.getKey()).append(":").append(sub.getValue());
            }

        }
        return sb.toString();
    }

    private static Map<String, Map<String, Integer>> convertAuditToMap(final String audit) {
        Map<String, Map<String, Integer>> summary = new HashMap<>();
        for (final String changeSet : audit.split("\\|")) {
            final String[] split1 = changeSet.split("=");
            if (split1.length > 1) {
                final String key = split1[0];
                final Map<String, Integer> counts = new HashMap<>();
                for (final String operation : split1[1].split(";")) {
                    final String[] entry = operation.split(":");
                    counts.put(entry[0], Integer.valueOf(entry[1]));
                }
                summary.put(key, counts);
            }
        }
        return summary;
    }

    private static Map<String, Map<String, Integer>> buildAuditSummary(CatCatalogI cat) {
        Map<String, Map<String, Integer>> summary = new HashMap<>();
        buildAuditSummary(cat, summary);
        return summary;
    }

    private static void buildAuditSummary(CatCatalogI cat, Map<String, Map<String, Integer>> summary) {
        for (CatCatalogI subSet : cat.getSets_entryset()) {
            buildAuditSummary(subSet, summary);
        }

        for (CatEntryI entry : cat.getEntries_entry()) {
            if (entry.getCreatedeventid() != null) {
                addAuditEntry(summary, entry.getCreatedeventid(), entry.getCreatedtime(), ChangeSummaryBuilderA.ADDED, 1);
            }

            if (entry.getModifiedtime() != null) {
                addAuditEntry(summary, entry.getModifiedeventid(), entry.getModifiedtime(), ChangeSummaryBuilderA.MODIFIED, 1);
            }
        }
    }

    @Nullable
    private static File handleCatalogFile(String project, final String rootPath, final XnatResourcecatalogI resource) {
        CatalogData catalogData;
        try {
            catalogData = CatalogData.getOrCreate(rootPath, resource, project);
        } catch (ServerException e) {
            log.error("Error reading catalog for resource {}", resource.getXnatAbstractresourceId(), e);
            return null;
        }
        return catalogData.catFile;
    }

    /**
     *
     * THIS HAS BEEN DEPRECATED BY {@link #refreshCatalog}
     *
     * Reviews the catalog directory and adds any files that aren't already referenced in the catalog.
     *
     * @param catFile  path to catalog xml file
     * @param cat      content of catalog xml file
     * @param user     user for transaction
     * @param event_id event id for transaction
     * @return true if the cat was modified (and needs to be saved).
     */
    @Deprecated
    public static boolean addUnreferencedFiles(final File catFile, final CatCatalogI cat, @SuppressWarnings("unused") final UserI user, final Number event_id) {
        //list of all files in the catalog folder
        final Collection<File> files = listFiles(catFile.getParentFile(), null, true);

        //verify that there is only one catalog xml in this directory
        //fail if more then one is present -- otherwise they will be merged.
        for (final File f : files) {
            if (!f.equals(catFile)) {
                if (f.getName().endsWith(".xml") && isCatalogFile(f)) {
                    return false;
                }
            }
        }

        final String content;
        try {
            content = org.apache.commons.io.FileUtils.readFileToString(catFile);
        } catch (IOException e) {
            log.error("Failed reading the catalog file {} while trying to add entries for the following files: {}", catFile.getAbsolutePath(), files.stream().map(File::getPath).collect(Collectors.joining(", ")), e);
            return false;
        }

        //URI object for the catalog folder (used to generate relative file paths)
        final URI              catFolderURI = catFile.getParentFile().toURI();
        final Date             now          = Calendar.getInstance().getTime();
        final AtomicBoolean    modified     = new AtomicBoolean();
        final XnatResourceInfo info         = XnatResourceInfo.builder().created(now).lastModified(now).eventId(event_id).build();
        for (final File file : files) {
            if (!file.equals(catFile) && XNAT_CATALOGABLE_FILE_FILTER.accept(file)) {//don't add the catalog xml or other files XNAT wont catalog
                //relative path is used to compare to existing catalog entries, and add it if its missing.  entry paths are relative to the location of the catalog file.
                final String relative = catFolderURI.relativize(file.toURI()).getPath();
                if (!checkEntryByURI(content, relative)) {
                    populateAndAddCatEntry((CatCatalogBean) cat, relative, relative, file.getName(), file.length(), info);
                    modified.set(true);
                }
            }
        }

        return modified.get();
    }

    public static boolean isCatalogFile(final File f) {
        if (f.getName().endsWith("_catalog.xml")) {
            return true;
        }
        try {
            if (org.apache.commons.io.FileUtils.readFileToString(f, Charset.defaultCharset()).contains("<cat:Catalog")) {
                return true;
            }
        } catch (IOException e) {
            // Do nothing for now
        }
        return false;
    }

    /**
     * Reviews the catalog directory and returns any files that aren't already referenced in the catalogs in that folder.
     *
     * @param catFolder path to catalog xml folder
     * @param project   the project
     * @return true if the cat was modified (and needs to be saved).
     */
    public static List<String> getUnreferencedFiles(final File catFolder, final String project) {
        final List<String> unreferenced = Lists.newArrayList();

        //list of all files in the catalog folder
        final String[] files = catFolder.list();

        //identify the catalog XMLs in this folder
        final List<CatCatalogI> catalogs = Lists.newArrayList();
        if (files != null) {
            for (final String filename : files) {
                if (filename.endsWith(".xml")) {
                    File f = new File(catFolder, filename);
                    if (isCatalogFile(f)) {
                        CatCatalogI cat = CatalogUtils.getCatalog(f, project);
                        if (cat != null) {
                            catalogs.add(cat);
                        }
                    }
                }
            }
        }

        Collection<String> cataloged = new TreeSet<>();
        for (CatCatalogI cat : catalogs) {
            cataloged.addAll(getURIs(cat));
        }

        if (files != null) {
            for (final String f : files) {
                if (XNAT_CATALOGABLE_FILE_FILTER.accept(new File(f))) {
                    if (!cataloged.remove(f)) {
                        unreferenced.add(f);
                    }
                }
            }
        }

        return unreferenced;
    }

    private static boolean formalizeCatalog(final CatCatalogI cat, final String catPath, final String project, String header, UserI user, EventMetaI now, final boolean createChecksum, final boolean removeMissingFiles) {
        boolean modified = false;

        for (CatCatalogI subSet : cat.getSets_entryset()) {
            if (formalizeCatalog(subSet, catPath, project, FileUtils.AppendSlash(header,"") + subSet.getId(), user, now, createChecksum, removeMissingFiles)) {
                modified = true;
            }
        }

        List<CatEntryI> toRemove = Lists.newArrayList();

        for (CatEntryI entry : cat.getEntries_entry()) {
            if (entry.getCreatedby() == null && user != null) {
                entry.setCreatedby(user.getUsername());
                modified = true;
            }
            if (entry.getCreatedtime() == null && now != null) {
                ((CatEntryBean) entry).setCreatedtime(now.getEventDate());
                modified = true;
            }
            if (entry.getCreatedeventid() == null && now != null && now.getEventId() != null) {
                ((CatEntryBean) entry).setCreatedeventid(now.getEventId().toString());
                modified = true;
            }

            if (createChecksum) {
                if (setChecksum(entry, catPath, project)) {
                    modified = true;
                }
            }

            if (removeMissingFiles) {
                File f = getFile(entry, catPath, project);
                if (f == null) {
                    toRemove.add(entry);
                    modified = true;
                }
            }

            if (StringUtils.isEmpty(entry.getId())) {
                entry.setId(getRelativePathForCatalogEntry(entry, catPath));
                modified = true;
            }

            if (entry.getClass().equals(CatDcmentryBean.class)) {
                // CatDcmentryBeans fail to set format correctly because it's not in their xml
                entry.setFormat("DICOM");
            }
        }

        if (!toRemove.isEmpty()) {
            cat.getEntries_entry().removeAll(toRemove);
        }

        return modified;
    }

    private static NamedParameterJdbcTemplate getNamedParameterJdbcTemplateInstance() {
        _jdbcTemplate.compareAndSet(null, XDAT.getNamedParameterJdbcTemplate());
        return _jdbcTemplate.get();
    }

    public static Optional<File> getFirstMatchingFile(final List<XnatAbstractresourceI> resources, final String resourceName, final String rootProject, final CatEntryFilterI filter) throws ServerException {
        for(final XnatAbstractresourceI resource : resources) {
            if (org.apache.commons.lang.StringUtils.equals(resourceName, resource.getLabel())) {
                final Optional<CatalogUtils.CatalogData> catalogUtils = CatalogUtils.CatalogData.get((XnatResourcecatalog) resource, rootProject);
                if (catalogUtils.isPresent()) {
                    final Optional<CatEntryI> first = CatalogUtils.getEntriesByFilter(catalogUtils.get().catBean,filter).stream().findFirst();
                    if(first.isPresent()){
                        return Optional.ofNullable(CatalogUtils.getFile(first.get(), catalogUtils.get().catFile.getParent(), rootProject));
                    }
                }
                break;
            }
        }
        return Optional.empty();
    }

    public static final String RELATIVE_PATH = "RELATIVE_PATH";
    public static final String SIZE          = "SIZE";
    public static final String PROJECT       = "PROJECT";
    public static final String ORIG_URI      = "ORIG_URI";

    private static final String PREMATURE_EOF = "Premature end of file";
    private static final String UNSET_STRING  = "NULL";

    private static       AtomicBoolean                               _maintainFileHistory = null;
    private static       AtomicBoolean                               _checksumConfig      = null;
    private static final AtomicReference<NamedParameterJdbcTemplate> _jdbcTemplate        = new AtomicReference<>(null);

    // Previous query was less efficient for targeted query, i.e. with the WHERE clause, which is what this query uses.
    // For an aggregate query on resources, use the query from earlier revisions of this code.
    @SuppressWarnings({"SqlNoDataSourceInspection", "SqlResolve"})
    private static final String QUERY_PROJECT_FROM_RESOURCE = "SELECT " +
                                                              "    a.xnat_abstractresource_id, " +
                                                              "    CASE " +
                                                              "        WHEN xpr.xnat_projectdata_id IS NOT NULL        THEN xpr.xnat_projectdata_id " +
                                                              "        WHEN xsr.xnat_subjectdata_id IS NOT NULL        THEN (SELECT project FROM xnat_subjectdata WHERE id = xsr.xnat_subjectdata_id) " +
                                                              "        WHEN xer.xnat_experimentdata_id IS NOT NULL     THEN (SELECT project FROM xnat_experimentdata WHERE id = xer.xnat_experimentdata_id) " +
                                                              "        WHEN xis.xnat_imagescandata_id IS NOT NULL      THEN (SELECT project FROM xnat_experimentdata WHERE id = xis.image_session_id) " +
                                                              "        WHEN iair.xnat_imageassessordata_id IS NOT NULL THEN (SELECT project FROM xnat_experimentdata WHERE id = iair.xnat_imageassessordata_id) " +
                                                              "        WHEN iaor.xnat_imageassessordata_id IS NOT NULL THEN (SELECT project FROM xnat_experimentdata WHERE id = iaor.xnat_imageassessordata_id) " +
                                                              "    END AS project, " +
                                                              "    r.uri " +
                                                              "FROM " +
                                                              "    xnat_abstractresource a " +
                                                              "        LEFT JOIN xnat_resource r ON a.xnat_abstractresource_id = r.xnat_abstractresource_id " +
                                                              "        LEFT JOIN xnat_projectdata_resource xpr ON a.xnat_abstractresource_id = xpr.xnat_abstractresource_xnat_abstractresource_id " +
                                                              "        LEFT JOIN xnat_subjectdata_resource xsr ON a.xnat_abstractresource_id = xsr.xnat_abstractresource_xnat_abstractresource_id " +
                                                              "        LEFT JOIN xnat_experimentdata_resource xer ON a.xnat_abstractresource_id = xer.xnat_abstractresource_xnat_abstractresource_id " +
                                                              "        LEFT JOIN xnat_imagescandata xis ON a.xnat_imagescandata_xnat_imagescandata_id = xis.xnat_imagescandata_id " +
                                                              "        LEFT JOIN img_assessor_in_resource iair ON a.xnat_abstractresource_id = iair.xnat_abstractresource_xnat_abstractresource_id " +
                                                              "        LEFT JOIN img_assessor_out_resource iaor ON a.xnat_abstractresource_id = iaor.xnat_abstractresource_xnat_abstractresource_id " +
                                                              "WHERE " +
                                                              "    a.xnat_abstractresource_id = :abstractResourceId";
}
