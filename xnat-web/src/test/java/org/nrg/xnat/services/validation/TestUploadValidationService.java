/*
 * web: org.nrg.xnat.services.validation.TestUploadValidationService
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.services.validation;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.nrg.xnat.preferences.UploadValidationPreferences;
import org.nrg.xnat.preferences.UploadValidationPreferences.FilesWithoutExtension;
import org.nrg.xnat.services.validation.UploadValidationService.Settings;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.nrg.xnat.preferences.UploadValidationPreferences.FilesWithoutExtension.ALLOW;
import static org.nrg.xnat.preferences.UploadValidationPreferences.FilesWithoutExtension.DENY;
import static org.nrg.xnat.preferences.UploadValidationPreferences.FilesWithoutExtension.INSPECT;

/** CNN-56: the checks made on files uploaded to resources, with the default allowlists. */
public class TestUploadValidationService {
    private static final List<String> DEFAULT_EXTENSIONS    = parseList(UploadValidationPreferences.DEFAULT_ALLOWED_FILE_EXTENSIONS);
    private static final List<String> DEFAULT_CONTENT_TYPES = parseList(UploadValidationPreferences.DEFAULT_ALLOWED_CONTENT_TYPES);

    private static final byte[] EICAR       = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] TEXT        = "Some notes about the scan.\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] HTML        = "<html><body><script>alert(1)</script></body></html>".getBytes(StandardCharsets.UTF_8);
    private static final byte[] SHELL       = "#!/bin/sh\necho hi\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PDF         = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] PE          = windowsExecutable();
    private static final byte[] DICOM       = dicom();
    private static final byte[] RAW_DICOM   = {0x08, 0x00, 0x05, 0x00, 0x0a, 0, 0, 0, 'I', 'S', 'O', '_', 'I', 'R', ' ', '1', '0', '0'};
    private static final byte[] NIFTI       = nifti();
    private static final byte[] UNKNOWN_BIN = {0x12, 0x34, (byte) 0xfe, 0x01, 0x00, (byte) 0x99, 0x7f, 0x10};

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void acceptsTheDefaultResearchAndDocumentTypes() throws Exception {
        final Settings settings = defaults();
        accepts(settings, "image.dcm", "application/dicom", DICOM);
        accepts(settings, "image.IMA", null, DICOM);
        accepts(settings, "raw-implicit.dcm", "application/octet-stream", RAW_DICOM);
        accepts(settings, "brain.nii", null, NIFTI);
        accepts(settings, "brain.hdr", null, NIFTI);
        accepts(settings, "brain.img", null, UNKNOWN_BIN);
        accepts(settings, "brain.nii.gz", "application/gzip", gzip(NIFTI));
        accepts(settings, "brain.mgz", null, gzip(UNKNOWN_BIN));
        accepts(settings, "brain.mgh", null, UNKNOWN_BIN);
        accepts(settings, "scan.rec", null, UNKNOWN_BIN);
        accepts(settings, "scan.par", "text/plain", TEXT);
        accepts(settings, "results.mat", null, matlab());
        accepts(settings, "dwi.bval", null, "0 1000 1000\n".getBytes(StandardCharsets.UTF_8));
        accepts(settings, "notes.txt", "text/plain; charset=UTF-8", TEXT);
        accepts(settings, "data.csv", "text/csv", "id,age\n1,34\n".getBytes(StandardCharsets.UTF_8));
        accepts(settings, "data.csv", "application/vnd.ms-excel", "id,age\n1,34\n".getBytes(StandardCharsets.UTF_8));
        accepts(settings, "sidecar.json", "application/json", "{\"RepetitionTime\": 2.0}".getBytes(StandardCharsets.UTF_8));
        accepts(settings, "meta.xml", "text/xml", "<?xml version=\"1.0\"?><root/>".getBytes(StandardCharsets.UTF_8));
        accepts(settings, "readme.md", null, "# Title\n".getBytes(StandardCharsets.UTF_8));
        accepts(settings, "report.pdf", "application/pdf", PDF);
        accepts(settings, "paper.docx", null, ooxml("word/document.xml", "wordprocessingml.document.main+xml"));
        accepts(settings, "sheet.xlsx", null, ooxml("xl/workbook.xml", "spreadsheetml.sheet.main+xml"));
        accepts(settings, "old.doc", "application/msword", oleCompoundFile());
        accepts(settings, "pic.png", "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 0x0d, 'I', 'H', 'D', 'R'});
        accepts(settings, "pic.jpg", "image/jpeg", new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0, 0, 0x10, 'J', 'F', 'I', 'F', 0});
        accepts(settings, "pic.bmp", null, new byte[]{'B', 'M', 0x3e, 0, 0, 0, 0, 0, 0, 0, 0x3e, 0, 0, 0, 0x28, 0});
        accepts(settings, "archive.zip", "application/x-zip-compressed", zip("a.txt", TEXT));
        accepts(settings, "archive.tgz", null, gzip(new byte[512]));
        accepts(settings, "archive.tar", "application/x-tar", tar());
        accepts(settings, "empty.txt", "text/plain", new byte[0]);
    }

    @Test
    public void refusesExtensionsNotOnTheAllowlist() throws Exception {
        final Settings settings = defaults();
        refuses(settings, "eicar.com", "application/octet-stream", EICAR, "files ending in .com are not allowed");
        refuses(settings, "setup.exe", null, PE, "files ending in .exe are not allowed");
        refuses(settings, "run.sh", "text/plain", SHELL, "files ending in .sh are not allowed");
        refuses(settings, "page.html", "text/html", HTML, "files ending in .html are not allowed");
        refuses(settings, "pic.svg", "image/svg+xml", HTML, "files ending in .svg are not allowed");
        refuses(settings, "shell.jsp", null, TEXT, "files ending in .jsp are not allowed");
        refuses(settings, ".htaccess", null, TEXT, "files ending in .htaccess are not allowed");
        refuses(settings, "trailing.", null, TEXT, "files ending in . are not allowed");
    }

    @Test
    public void extensionsAreMatchedWithoutRegardToCaseOrPath() throws Exception {
        final Settings settings = defaults();
        accepts(settings, "REPORT.PDF", null, PDF);
        accepts(settings, "C:\\Users\\someone\\scan.DCM", null, DICOM);
        refuses(settings, "dir/sub/setup.EXE", null, PE, "\"setup.EXE\"");
    }

    @Test
    public void allowlistEntriesCanNameDoubleExtensionsAndCarryALeadingDot() throws Exception {
        final Settings settings = new Settings(true, true, List.of(".nii.gz", " TXT "), DEFAULT_CONTENT_TYPES, ALLOW);
        accepts(settings, "brain.nii.gz", null, gzip(NIFTI));
        accepts(settings, "notes.txt", null, TEXT);
        refuses(settings, "archive.tar.gz", null, gzip(new byte[512]), "files ending in .gz are not allowed");
    }

    @Test
    public void refusesADeclaredContentTypeNotOnTheAllowlist() throws Exception {
        final Settings settings = defaults();
        refuses(settings, "report.pdf", "application/x-msdownload", PDF, "it was sent as application/x-msdownload");
        refuses(settings, "notes.txt", "TEXT/HTML; charset=UTF-8", TEXT, "it was sent as text/html");
    }

    @Test
    public void ignoresDeclaredContentTypesThatSayNothingAboutTheFile() throws Exception {
        final Settings settings = defaults();
        for (final String declared : Arrays.asList(null, "", "application/octet-stream", "application/x-www-form-urlencoded", "multipart/form-data", "*/*", "application/*", "text/*")) {
            accepts(settings, "notes.txt", declared, TEXT);
        }
    }

    @Test
    public void headerInspectionRefusesContentThatIsNotWhatItsNameClaims() throws Exception {
        final Settings settings = defaults();
        refuses(settings, "report.pdf", "application/pdf", PE, "its content is application/x-msdownload");
        refuses(settings, "image.dcm", null, elfExecutable(), "its content is application/x-elf");
        refuses(settings, "notes.txt", "text/plain", HTML, "its content is text/html");
        refuses(settings, "notes.txt", "text/plain", SHELL, "its content is application/x-sh");
        refuses(settings, "picture.png", "image/png", HTML, "its content is text/html");
    }

    @Test
    public void headerInspectionCanBeTurnedOff() throws Exception {
        final Settings settings = new Settings(true, false, DEFAULT_EXTENSIONS, DEFAULT_CONTENT_TYPES, ALLOW);
        accepts(settings, "report.pdf", "application/pdf", PE);
        accepts(settings, "notes.txt", "text/plain", HTML);
        refuses(settings, "setup.exe", null, PE, "files ending in .exe are not allowed");
        refuses(settings, "report.pdf", "application/x-msdownload", PDF, "it was sent as application/x-msdownload");
    }

    @Test
    public void eicarAsPlainTextPassesTheseChecks() throws Exception {
        // These checks are about file types, not malware: the EICAR signature is plain text, so as a .txt file it is
        // accepted. Detecting it is the job of antivirus scanning.
        accepts(defaults(), "eicar.txt", "text/plain", EICAR);
    }

    @Test
    public void filesWithoutAnExtensionAreAllowedByDefaultAndInspectedWhenInspectionIsOn() throws Exception {
        final Settings settings = defaults();
        assertThat(settings.filesWithoutExtension()).isEqualTo(ALLOW);
        accepts(settings, "notes", null, TEXT);
        accepts(settings, "noext-dicom", null, DICOM);
        accepts(settings, "raw-implicit", null, RAW_DICOM);
        refuses(settings, "noext-exe", null, PE, "its content is application/x-msdownload");
        refuses(settings, "noext-page", null, HTML, "its content is text/html");
    }

    @Test
    public void allowedFilesWithoutAnExtensionAreNotInspectedWhenInspectionIsOff() throws Exception {
        final Settings settings = new Settings(true, false, DEFAULT_EXTENSIONS, DEFAULT_CONTENT_TYPES, ALLOW);
        accepts(settings, "noext-exe", null, PE);
    }

    @Test
    public void filesWithoutAnExtensionCanBeInspectedWhenInspectionIsOff() throws Exception {
        final Settings settings = new Settings(true, false, DEFAULT_EXTENSIONS, DEFAULT_CONTENT_TYPES, INSPECT);
        accepts(settings, "notes", null, TEXT);
        accepts(settings, "noext-dicom", null, DICOM);
        refuses(settings, "noext-exe", null, PE, "its content is application/x-msdownload");
        // Files with an extension are still not inspected.
        accepts(settings, "report.pdf", null, PE);
    }

    @Test
    public void inspectingFilesWithoutAnExtensionIsTheSameAsAllowingThemWhenInspectionIsOn() throws Exception {
        final Settings allow   = defaults();
        final Settings inspect = new Settings(true, true, DEFAULT_EXTENSIONS, DEFAULT_CONTENT_TYPES, INSPECT);
        for (final Settings settings : List.of(allow, inspect)) {
            accepts(settings, "notes", null, TEXT);
            refuses(settings, "noext-exe", null, PE, "its content is application/x-msdownload");
        }
    }

    @Test
    public void filesWithoutAnExtensionCanBeRefused() throws Exception {
        for (final boolean inspectHeaders : new boolean[]{true, false}) {
            final Settings settings = new Settings(true, inspectHeaders, DEFAULT_EXTENSIONS, DEFAULT_CONTENT_TYPES, DENY);
            refuses(settings, "notes", null, TEXT, "files without an extension are not allowed");
            accepts(settings, "notes.txt", null, TEXT);
        }
    }

    @Test
    public void aNameEndingInDigitsHasNoExtension() throws Exception {
        assertThat(UploadValidationService.hasExtension("1.2.840.113619.2.55.3.604688119")).isFalse();
        assertThat(UploadValidationService.hasExtension("i12345.mrdc.1")).isFalse();
        assertThat(UploadValidationService.hasExtension("notes")).isFalse();
        assertThat(UploadValidationService.hasExtension("scan.dcm")).isTrue();
        assertThat(UploadValidationService.hasExtension("trailing.")).isTrue();
        accepts(defaults(), "1.2.840.113619.2.55.3.604688119", null, DICOM);
        refuses(new Settings(true, true, DEFAULT_EXTENSIONS, DEFAULT_CONTENT_TYPES, DENY), "1.2.840.113619.2.55.3.604688119", null, DICOM, "files without an extension are not allowed");
    }

    @Test
    public void contentTypeEntriesCanUseWildcards() throws Exception {
        final Settings imagesOnly = new Settings(true, true, DEFAULT_EXTENSIONS, List.of("image/*"), ALLOW);
        accepts(imagesOnly, "pic.png", "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 0x0d, 'I', 'H', 'D', 'R'});
        refuses(imagesOnly, "report.pdf", "application/pdf", PDF, "it was sent as application/pdf");

        final Settings everything = new Settings(true, true, DEFAULT_EXTENSIONS, List.of("*"), ALLOW);
        accepts(everything, "notes.txt", "text/html", HTML);
    }

    @Test
    public void nothingIsCheckedWhenValidationIsOff() throws Exception {
        final Settings settings = new Settings(false, true, DEFAULT_EXTENSIONS, DEFAULT_CONTENT_TYPES, DENY);
        accepts(settings, "setup.exe", "application/x-msdownload", PE);
        accepts(settings, "noext", null, PE);
    }

    @Test
    public void refusalsAreUnsupportedMediaTypeAndNameTheFile() throws Exception {
        assertThatThrownBy(() -> check(defaults(), "eicar.com", null, EICAR))
                .isInstanceOfSatisfying(UploadRejectedException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(415);
                    assertThat(e.getFileName()).isEqualTo("eicar.com");
                });
    }

    private static Settings defaults() {
        return new Settings(true, true, DEFAULT_EXTENSIONS, DEFAULT_CONTENT_TYPES, FilesWithoutExtension.ALLOW);
    }

    private void accepts(final Settings settings, final String name, final String declared, final byte[] content) {
        assertThatCode(() -> check(settings, name, declared, content)).as("%s sent as %s", name, declared).doesNotThrowAnyException();
    }

    private void refuses(final Settings settings, final String name, final String declared, final byte[] content, final String reason) {
        assertThatThrownBy(() -> check(settings, name, declared, content)).as("%s sent as %s", name, declared)
                                                                          .isInstanceOf(UploadRejectedException.class)
                                                                          .hasMessageContaining(reason);
    }

    private void check(final Settings settings, final String name, final String declared, final byte[] content) throws IOException, UploadRejectedException {
        final Path file = Files.write(folder.newFolder().toPath().resolve("staged"), content);
        UploadValidationService.validate(settings, name, declared, file);
    }

    private static List<String> parseList(final String value) {
        return Arrays.stream(value.replaceAll("[\\[\\]']", "").split(",")).map(String::trim).toList();
    }

    private static byte[] windowsExecutable() {
        final byte[] bytes = new byte[512];
        bytes[0] = 'M';
        bytes[1] = 'Z';
        bytes[0x3c] = (byte) 0x80;
        bytes[0x80] = 'P';
        bytes[0x81] = 'E';
        return bytes;
    }

    private static byte[] elfExecutable() {
        final byte[] bytes = new byte[64];
        bytes[0] = 0x7f;
        bytes[1] = 'E';
        bytes[2] = 'L';
        bytes[3] = 'F';
        bytes[4] = 2;
        bytes[5] = 1;
        bytes[6] = 1;
        return bytes;
    }

    private static byte[] dicom() {
        final byte[] bytes = new byte[200];
        bytes[128] = 'D';
        bytes[129] = 'I';
        bytes[130] = 'C';
        bytes[131] = 'M';
        return bytes;
    }

    private static byte[] nifti() {
        final byte[] bytes = new byte[352];
        bytes[0] = 0x5c;
        bytes[1] = 0x01;
        bytes[344] = 'n';
        bytes[345] = '+';
        bytes[346] = '1';
        return bytes;
    }

    private static byte[] matlab() {
        final byte[] bytes  = new byte[128];
        final byte[] header = "MATLAB 5.0 MAT-file, Platform: GLNXA64".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(header, 0, bytes, 0, header.length);
        bytes[126] = 'I';
        bytes[127] = 'M';
        return bytes;
    }

    private static byte[] oleCompoundFile() {
        final byte[] bytes = new byte[512];
        System.arraycopy(new byte[]{(byte) 0xd0, (byte) 0xcf, 0x11, (byte) 0xe0, (byte) 0xa1, (byte) 0xb1, 0x1a, (byte) 0xe1}, 0, bytes, 0, 8);
        return bytes;
    }

    private static byte[] tar() {
        final byte[] bytes = new byte[1024];
        final byte[] name  = "a.txt".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(name, 0, bytes, 0, name.length);
        final byte[] magic = "ustar\u000000".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, bytes, 257, magic.length);
        return bytes;
    }

    private static byte[] gzip(final byte[] bytes) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (final GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(bytes);
        }
        return out.toByteArray();
    }

    private static byte[] zip(final String name, final byte[] bytes) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (final ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(bytes);
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    private static byte[] ooxml(final String part, final String subtype) throws IOException {
        return zip("[Content_Types].xml", ("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Override PartName=\"/" + part
                                           + "\" ContentType=\"application/vnd.openxmlformats-officedocument." + subtype + "\"/></Types>").getBytes(StandardCharsets.UTF_8));
    }
}
