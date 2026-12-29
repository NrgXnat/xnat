/*
 * web: org.nrg.xnat.utils.TestCatalogUtilsUploadValidation
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.utils;

import org.apache.commons.io.FileUtils;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xnat.helpers.file.StoredFile;
import org.nrg.xnat.preferences.UploadValidationPreferences;
import org.nrg.xnat.preferences.UploadValidationPreferences.FilesWithoutExtension;
import org.nrg.xnat.restlet.util.FileWriterWrapperI;
import org.nrg.xnat.services.validation.UploadRejectedException;
import org.nrg.xnat.services.validation.UploadValidationService;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** CNN-56: uploads to a resource are checked while staged, by the name they will be stored under. */
public class TestCatalogUtilsUploadValidation {
    private static final byte[] TEXT = "Some notes about the scan.\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PDF  = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n".getBytes(StandardCharsets.ISO_8859_1);

    private static Object _savedChecksumConfig;
    private static Object _savedSiteConfigPreferences;
    private static Path   _cacheFolder;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    // Staging computes checksums when they're configured, and extracting an archive buffers it under the site's cache
    // folder; both read the site configuration. Without XNAT's services running, stand-ins take its place, so that
    // the tests don't depend on what other tests in the same JVM left behind.
    @BeforeClass
    public static void setUpSiteConfiguration() throws ReflectiveOperationException, IOException {
        final Field checksums = checksumConfigField();
        _savedChecksumConfig = checksums.get(null);
        checksums.set(null, new AtomicBoolean(false));

        _cacheFolder = Files.createTempDirectory("upload-validation-cache-");
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.getCachePath()).thenReturn(_cacheFolder.toString());
        final Field siteConfig = siteConfigPreferencesField();
        _savedSiteConfigPreferences = siteConfig.get(null);
        siteConfig.set(null, preferences);
    }

    @AfterClass
    public static void restoreSiteConfiguration() throws ReflectiveOperationException {
        checksumConfigField().set(null, _savedChecksumConfig);
        siteConfigPreferencesField().set(null, _savedSiteConfigPreferences);
        FileUtils.deleteQuietly(_cacheFolder.toFile());
    }

    @Test
    public void allowedFilesAreStaged() throws Exception {
        final List<CatalogUtils.StagedEntry> staged = stage(validator(true), null, false, new Upload("notes.txt", "text/plain", TEXT), new Upload("report.pdf", "application/pdf", PDF));
        assertThat(staged).extracting(CatalogUtils.StagedEntry::instance).containsExactly("notes.txt", "report.pdf");
    }

    @Test
    public void aRefusedFileStopsTheWholeUpload() {
        assertThatThrownBy(() -> stage(validator(true), null, false, new Upload("notes.txt", "text/plain", TEXT), new Upload("eicar.com", "application/octet-stream", TEXT)))
                .isInstanceOf(UploadRejectedException.class)
                .hasMessageContaining("\"eicar.com\"");
    }

    @Test
    public void filesAreCheckedByTheNameTheyWillBeStoredUnder() {
        // The path in the URL names the stored file, whatever the uploaded file was called.
        assertThatThrownBy(() -> stage(validator(true), "sub/evil.exe", false, new Upload("notes.txt", "text/plain", TEXT)))
                .isInstanceOf(UploadRejectedException.class)
                .hasMessageContaining("\"evil.exe\"");
    }

    @Test
    public void theDeclaredContentTypeIsChecked() {
        assertThatThrownBy(() -> stage(validator(true), null, false, new Upload("report.pdf", "application/x-msdownload", PDF)))
                .isInstanceOf(UploadRejectedException.class)
                .hasMessageContaining("it was sent as application/x-msdownload");
    }

    @Test
    public void eachFileExtractedFromAnArchiveIsChecked() throws Exception {
        final byte[] archive = zip("data/notes.txt", TEXT, "data/eicar.com", TEXT);
        assertThatThrownBy(() -> stage(validator(true), null, true, new Upload("upload.zip", "application/zip", archive)))
                .isInstanceOf(UploadRejectedException.class)
                .hasMessageContaining("\"eicar.com\"");

        final List<CatalogUtils.StagedEntry> staged = stage(validator(true), null, true, new Upload("upload.zip", "application/zip", zip("data/notes.txt", TEXT, "data/report.pdf", PDF)));
        assertThat(staged).extracting(CatalogUtils.StagedEntry::instance).containsExactlyInAnyOrder("data/notes.txt", "data/report.pdf");
    }

    @Test
    public void anArchiveThatIsNotExtractedIsCheckedAsOneFile() throws Exception {
        final List<CatalogUtils.StagedEntry> staged = stage(validator(true), null, false, new Upload("upload.zip", "application/zip", zip("eicar.com", TEXT)));
        assertThat(staged).extracting(CatalogUtils.StagedEntry::instance).containsExactly("upload.zip");
    }

    @Test
    public void nothingIsCheckedWhenValidationIsOff() throws Exception {
        final List<CatalogUtils.StagedEntry> staged = stage(validator(false), null, false, new Upload("eicar.com", "application/octet-stream", TEXT));
        assertThat(staged).extracting(CatalogUtils.StagedEntry::instance).containsExactly("eicar.com");
    }

    @Test
    public void nothingIsCheckedWithoutAValidationService() throws Exception {
        final List<CatalogUtils.StagedEntry> staged = stage(null, null, false, new Upload("eicar.com", "application/octet-stream", TEXT));
        assertThat(staged).extracting(CatalogUtils.StagedEntry::instance).containsExactly("eicar.com");
    }

    @Test
    public void filesUploadedByReferenceAreNotChecked() throws Exception {
        final File outputs = folder.newFolder("outputs");
        final File label   = new File(outputs, "lh.cortex.label");
        final File archive = new File(outputs, "qc.zip");
        Files.write(label.toPath(), TEXT);
        Files.write(archive.toPath(), zip("qc/index.html", "<html><body>QC</body></html>"));

        final List<CatalogUtils.StagedEntry> staged = stage(validator(true), null, true, new StoredFile(label, true, "", true), new StoredFile(archive, true, "", true));
        assertThat(staged).extracting(CatalogUtils.StagedEntry::instance).containsExactlyInAnyOrder("lh.cortex.label", "qc/index.html");
    }

    @Test
    public void storedFilesThatAreNotReferencesAreChecked() throws Exception {
        final File label = folder.newFile("lh.cortex.label");
        Files.write(label.toPath(), TEXT);
        assertThatThrownBy(() -> stage(validator(true), null, false, new StoredFile(label, true)))
                .isInstanceOf(UploadRejectedException.class)
                .hasMessageContaining("\"lh.cortex.label\"");
    }

    private List<CatalogUtils.StagedEntry> stage(final UploadValidationService validator, final String destination, final boolean extract, final FileWriterWrapperI... uploads) throws Exception {
        final Path tmpRoot = folder.newFolder().toPath();
        return CatalogUtils.stageUploads(Arrays.asList(uploads), destination, extract, tmpRoot, validator);
    }

    private static UploadValidationService validator(final boolean enabled) {
        final UploadValidationPreferences preferences = mock(UploadValidationPreferences.class);
        when(preferences.getUploadValidationEnabled()).thenReturn(enabled);
        when(preferences.getFileHeaderInspectionEnabled()).thenReturn(true);
        when(preferences.getAllowedFileExtensions()).thenReturn(parseList(UploadValidationPreferences.DEFAULT_ALLOWED_FILE_EXTENSIONS));
        when(preferences.getAllowedContentTypes()).thenReturn(parseList(UploadValidationPreferences.DEFAULT_ALLOWED_CONTENT_TYPES));
        when(preferences.getFilesWithoutExtension()).thenReturn(FilesWithoutExtension.ALLOW);
        return new UploadValidationService(preferences);
    }

    private static List<String> parseList(final String value) {
        return Arrays.stream(value.replaceAll("[\\[\\]']", "").split(",")).map(String::trim).toList();
    }

    private static Field siteConfigPreferencesField() throws NoSuchFieldException {
        final Field field = XDAT.class.getDeclaredField("_siteConfigPreferences");
        field.setAccessible(true);
        return field;
    }

    private static Field checksumConfigField() throws NoSuchFieldException {
        final Field field = CatalogUtils.class.getDeclaredField("_checksumConfig");
        field.setAccessible(true);
        return field;
    }

    private static byte[] zip(final String... namesAndContents) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (final ZipOutputStream zip = new ZipOutputStream(out)) {
            for (int index = 0; index < namesAndContents.length; index += 2) {
                zip.putNextEntry(new ZipEntry(namesAndContents[index]));
                zip.write(namesAndContents[index + 1].getBytes(StandardCharsets.ISO_8859_1));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private static byte[] zip(final String name1, final byte[] content1, final String name2, final byte[] content2) throws IOException {
        return zip(name1, new String(content1, StandardCharsets.ISO_8859_1), name2, new String(content2, StandardCharsets.ISO_8859_1));
    }

    private static byte[] zip(final String name, final byte[] content) throws IOException {
        return zip(name, new String(content, StandardCharsets.ISO_8859_1));
    }

    /** An upload held in memory, with the name and content type a client gave it. */
    private record Upload(String name, String contentType, byte[] content) implements FileWriterWrapperI {
        @Override
        public void write(final File file) throws IOException {
            Files.write(file.toPath(), content);
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getNestedPath() {
            return null;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(content);
        }

        @Override
        public void delete() {
        }

        @Override
        public UPLOAD_TYPE getType() {
            return UPLOAD_TYPE.INBODY;
        }

        @Override
        public String getContentType() {
            return contentType;
        }
    }
}
