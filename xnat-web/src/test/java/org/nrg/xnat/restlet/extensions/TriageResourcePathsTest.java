/*
 * web: org.nrg.xnat.restlet.extensions.TriageResourcePathsTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.extensions;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Which quarantined files a triage request may reach, and who may read them. The layout is the one quarantine
 * writes: {@code <project>/resources/<resource>/files/...}, with the manifest in {@code files}.
 */
public class TriageResourcePathsTest {
    private static final String RESOURCE = "upload_20261217";

    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    private String project;
    private File   resource;
    private Path   files;

    @Before
    public void setUp() throws IOException {
        final File projectDir = temporaryFolder.newFolder("projects", "PROJ1");
        project  = projectDir.getPath();
        resource = new File(projectDir, "resources/" + RESOURCE);
        files    = resource.toPath().resolve("files");
        Files.createDirectories(files.resolve("sub"));
        write(files.resolve(".manifest"), "{\"properties\":[{\"user\":\"uploader\"}]}");
        write(files.resolve("scan.dcm"), "dicom");
        write(files.resolve("sub/nested.dcm"), "nested");
        write(files.resolve("a#b c+d.dcm"), "odd name");
        write(files.resolve("it's.dcm"), "apostrophe");
        // Outside this resource: another resource, and a file beside the project.
        Files.createDirectories(projectDir.toPath().resolve("resources/other/files"));
        write(projectDir.toPath().resolve("resources/other/files/theirs.dcm"), "someone else's");
        write(projectDir.toPath().resolve("secret.txt"), "outside");
    }

    @Test
    public void findsTheResourceByItsName() throws IOException {
        assertEquals(resource.getCanonicalFile(), TriageResourcePaths.resourceDirectory(project, RESOURCE));
    }

    @Test
    public void refusesAResourceNameThatIsNotOneSegmentUnderResources() {
        for (final String name : new String[]{"..", ".", "%2E%2E", "other%2F..", "other/files", "..%2Fresources%2Fother", "", "missing"}) {
            assertNull(name, TriageResourcePaths.resourceDirectory(project, name));
        }
    }

    @Test
    public void refusesAResourceThatIsASymbolicLink() throws IOException {
        final Path link = Path.of(project, "resources", "linked");
        assumeTrue(createSymbolicLink(link, Path.of(project, "resources", "other")));
        assertNull(TriageResourcePaths.resourceDirectory(project, "linked"));
    }

    @Test
    public void resolvesAFileAtTheTopOfTheResource() throws IOException {
        assertEquals(files.resolve("scan.dcm").toRealPath().toFile(), resolve("scan.dcm"));
    }

    @Test
    public void resolvesANestedFile() throws IOException {
        assertEquals(files.resolve("sub/nested.dcm").toRealPath().toFile(), resolve("sub/nested.dcm"));
        assertEquals(files.resolve("sub/nested.dcm").toRealPath().toFile(), resolve("sub%2Fnested.dcm"));
    }

    @Test
    public void decodesNamesWithReservedCharacters() throws IOException {
        final File odd = files.resolve("a#b c+d.dcm").toRealPath().toFile();
        // As the Review dialog encodes it, and with a literal plus, which is not a space in a path.
        assertEquals(odd, resolve("a%23b%20c%2Bd.dcm"));
        assertEquals(odd, resolve("a%23b%20c+d.dcm"));
        // The restlet hands URL attributes over XML-escaped.
        final File apostrophe = files.resolve("it's.dcm").toRealPath().toFile();
        assertEquals(apostrophe, resolve("it%27s.dcm"));
        assertEquals(apostrophe, resolve("it&apos;s.dcm"));
    }

    @Test
    public void refusesTheManifest() {
        assertNull(resolve(".manifest"));
        assertNull(resolve("sub/..%2F.manifest"));
        assertNull(resolve("%2Emanifest"));
    }

    @Test
    public void refusesAPathThatLeavesTheResourceFiles() {
        for (final String path : new String[]{"../../other/files/theirs.dcm", "..%2F..%2Fother%2Ffiles%2Ftheirs.dcm",
                                              "%2E%2E/%2E%2E/%2E%2E/%2E%2E/secret.txt", "../files/../../../secret.txt",
                                              files.getParent().getParent().getParent().resolve("secret.txt").toString(),
                                              "sub", ".", "", "%", "scan.dcm%00"}) {
            assertNull(path, resolve(path));
        }
    }

    @Test
    public void refusesASymbolicLinkOutOfTheResource() throws IOException {
        assumeTrue(createSymbolicLink(files.resolve("escape.dcm"), Path.of(project, "secret.txt")));
        assumeTrue(createSymbolicLink(files.resolve("escape-dir"), Path.of(project, "resources", "other", "files")));
        assertNull(resolve("escape.dcm"));
        assertNull(resolve("escape-dir/theirs.dcm"));
    }

    @Test
    public void followsASymbolicLinkThatStaysInTheResource() throws IOException {
        assumeTrue(createSymbolicLink(files.resolve("alias.dcm"), files.resolve("scan.dcm")));
        assertEquals(files.resolve("scan.dcm").toRealPath().toFile(), resolve("alias.dcm"));
    }

    @Test
    public void refusesAFileWhenTheResourceIsUnknown() {
        assertNull(TriageResourcePaths.resolveFile(null, "scan.dcm"));
    }

    @Test
    public void theUploaderMayRead() {
        assertTrue(TriageResourcePaths.mayRead("uploader", false, "uploader"));
    }

    @Test
    public void aQuarantineReviewerMayReadAnyResource() {
        assertTrue(TriageResourcePaths.mayRead("reviewer", true, "uploader"));
        assertTrue(TriageResourcePaths.mayRead("reviewer", true, null));
    }

    @Test
    public void aProjectReaderWhoIsNotTheUploaderMayNot() {
        assertFalse(TriageResourcePaths.mayRead("reader", false, "uploader"));
        assertFalse(TriageResourcePaths.mayRead("reader", false, null));
        assertFalse(TriageResourcePaths.mayRead("reader", false, ""));
    }

    @Test
    public void aBlankUserMatchesNoUploader() {
        assertFalse(TriageResourcePaths.mayRead("", false, ""));
        assertFalse(TriageResourcePaths.mayRead(null, false, null));
    }

    private File resolve(final String path) {
        return TriageResourcePaths.resolveFile(TriageResourcePaths.resourceDirectory(project, RESOURCE), path);
    }

    private static void write(final Path path, final String content) throws IOException {
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean createSymbolicLink(final Path link, final Path target) {
        try {
            Files.createSymbolicLink(link, target);
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            return false;
        }
    }
}
