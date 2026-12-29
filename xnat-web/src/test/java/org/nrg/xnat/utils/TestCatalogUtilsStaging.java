/*
 * web: org.nrg.xnat.utils.TestCatalogUtilsStaging
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.utils;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.After;
import org.junit.Before;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.Mockito;
import org.nrg.action.ClientException;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.om.XnatResourcecatalog;
import org.nrg.xnat.helpers.file.StoredFile;
import org.nrg.xnat.helpers.resource.XnatResourceInfo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Staging must not consume stored files: a stored file the writer would move (e.g. a file being moved in from another
 * location) has to survive until its catalog entry is committed, so a duplicate, a failed commit or a lock timeout
 * doesn't lose it.
 */
public class TestCatalogUtilsStaging {
    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private File   sourceDir;
    private Path   tmpRoot;
    private Object savedChecksumConfig;
    private Object savedFileHistory;
    private Object savedLockPreferences;

    @Before
    public void setUp() throws Exception {
        sourceDir = temporaryFolder.newFolder("source");
        tmpRoot   = temporaryFolder.newFolder("catalog", "xnat_tmp_upload").toPath();
        // Staging computes checksums when enabled; seed the cached setting so no site configuration is needed.
        savedChecksumConfig = cachedSetting("_checksumConfig").get(null);
        cachedSetting("_checksumConfig").set(null, new AtomicBoolean(true));
        // Overwritten archive files are deleted, not moved to the history folder.
        savedFileHistory = cachedSetting("_maintainFileHistory").get(null);
        cachedSetting("_maintainFileHistory").set(null, new AtomicBoolean(false));
        // Writing a catalog takes a file lock under the site cache path. Another test in the same JVM can leave the
        // lock's cached preferences set to a mock with no cache path, so give it a writable one here.
        final SiteConfigPreferences lockPreferences = Mockito.mock(SiteConfigPreferences.class);
        Mockito.when(lockPreferences.getCachePath()).thenReturn(temporaryFolder.newFolder("cache").getAbsolutePath());
        savedLockPreferences = lockSetting("PREFERENCES").get(null);
        lockSetting("PREFERENCES").set(null, lockPreferences);
    }

    @After
    public void tearDown() throws Exception {
        cachedSetting("_checksumConfig").set(null, savedChecksumConfig);
        cachedSetting("_maintainFileHistory").set(null, savedFileHistory);
        lockSetting("PREFERENCES").set(null, savedLockPreferences);
    }

    private static Field lockSetting(final String name) throws NoSuchFieldException {
        final Field field = ThreadAndProcessFileLock.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Field cachedSetting(final String name) throws NoSuchFieldException {
        final Field field = CatalogUtils.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    @Test
    public void stagingAMovableStoredFileKeepsTheOriginal() throws Exception {
        final File original = write(new File(sourceDir, "tmp.txt"), "NEW CONTENT");

        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(original, false));

        assertThat(original).exists().hasContent("NEW CONTENT");
        assertThat(staged).singleElement().satisfies(entry -> {
            assertThat(entry.instance()).isEqualTo("tmp.txt");
            assertThat(entry.tmpFile()).exists().hasContent("NEW CONTENT");
            assertThat(entry.source()).isNotNull();
        });
    }

    @Test
    public void aDuplicateLeavesTheOriginalInPlace() throws Exception {
        final File original = write(new File(sourceDir, "tmp.txt"), "NEW CONTENT");
        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(original, false));

        CatalogUtils.deleteCommittedSources(staged, List.of("tmp.txt"));

        assertThat(original).exists().hasContent("NEW CONTENT");
    }

    @Test
    public void aCommittedEntryDeletesTheOriginal() throws Exception {
        final File original = write(new File(sourceDir, "tmp.txt"), "NEW CONTENT");
        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(original, false));

        CatalogUtils.deleteCommittedSources(staged, Collections.emptyList());

        assertThat(original).doesNotExist();
    }

    @Test
    public void discardingTheStageDoesNotTouchTheOriginal() throws Exception {
        final File original = write(new File(sourceDir, "tmp.txt"), "NEW CONTENT");
        stage(new StoredFile(original, false));

        org.apache.commons.io.FileUtils.deleteDirectory(tmpRoot.toFile());

        assertThat(original).exists().hasContent("NEW CONTENT");
    }

    @Test
    public void aReferenceStoredFileIsCopiedAndNeverDeleted() throws Exception {
        final File original = write(new File(sourceDir, "ref.txt"), "REFERENCED");
        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(original, false, null, true));

        assertThat(staged).singleElement().satisfies(entry -> assertThat(entry.source()).isNull());
        CatalogUtils.deleteCommittedSources(staged, Collections.emptyList());

        assertThat(original).exists().hasContent("REFERENCED");
        // A kept original must not share its content with the staged (and later archived) file.
        Files.writeString(staged.get(0).tmpFile(), "CHANGED", StandardCharsets.UTF_8);
        assertThat(original).hasContent("REFERENCED");
    }

    @Test
    public void aDirectoryIsDeletedOnlyWhenNoneOfItsEntriesWasADuplicate() throws Exception {
        final File dir = new File(sourceDir, "dir");
        write(new File(dir, "a.txt"), "A");
        write(new File(dir, "sub/b.txt"), "B");
        // Directories are moved by write() only when flagged as a reference.
        final StoredFile storedDir = new StoredFile(dir, false, null, true);
        assertThat(storedDir.consumesSource()).isTrue();

        final List<CatalogUtils.StagedEntry> staged = stage(storedDir);
        assertThat(staged).extracting(CatalogUtils.StagedEntry::instance).containsExactlyInAnyOrder("dir/a.txt", "dir/sub/b.txt");
        assertThat(dir).exists();

        CatalogUtils.deleteCommittedSources(staged, List.of("dir/sub/b.txt"));
        assertThat(new File(dir, "a.txt")).exists();
        assertThat(new File(dir, "sub/b.txt")).exists();

        CatalogUtils.deleteCommittedSources(staged, Collections.emptyList());
        assertThat(dir).doesNotExist();
    }

    @Test
    public void theStagedCopyIsIndependentOfTheOriginal() throws Exception {
        final File original = write(new File(sourceDir, "tmp.txt"), "NEW CONTENT");
        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(original, false));

        Files.writeString(original.toPath(), "WRITTEN LATER", StandardCharsets.UTF_8);

        assertThat(staged.get(0).tmpFile()).hasContent("NEW CONTENT");
    }

    @Test
    public void aFileReplacedAfterStagingIsNotDeleted() throws Exception {
        final File original = write(new File(sourceDir, "tmp.txt"), "APPROVED");
        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(original, false));

        // Another upload replaces the file between staging and cleanup.
        Files.delete(original.toPath());
        write(original, "UPLOADED LATER");
        CatalogUtils.deleteCommittedSources(staged, Collections.emptyList());

        assertThat(original).exists().hasContent("UPLOADED LATER");
        assertThat(sourceDir.list()).containsExactly("tmp.txt");
    }

    @Test
    public void aFileChangedInPlaceAfterStagingIsNotDeleted() throws Exception {
        final File original = write(new File(sourceDir, "tmp.txt"), "APPROVED");
        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(original, false));

        Files.writeString(original.toPath(), "APPROVED, THEN CHANGED", StandardCharsets.UTF_8);
        CatalogUtils.deleteCommittedSources(staged, Collections.emptyList());

        assertThat(original).exists().hasContent("APPROVED, THEN CHANGED");
    }

    @Test
    public void aFileAddedToAStoredDirectoryAfterStagingIsKept() throws Exception {
        final File dir = new File(sourceDir, "dir");
        write(new File(dir, "a.txt"), "A");
        write(new File(dir, "sub/b.txt"), "B");
        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(dir, false, null, true));

        final File added = write(new File(dir, "sub/added.txt"), "ADDED LATER");
        CatalogUtils.deleteCommittedSources(staged, Collections.emptyList());

        assertThat(new File(dir, "a.txt")).doesNotExist();
        assertThat(new File(dir, "sub/b.txt")).doesNotExist();
        assertThat(added).exists().hasContent("ADDED LATER");
    }

    @Test
    public void twoFilesForTheSamePathAreRefused() throws Exception {
        final File first  = write(new File(sourceDir, "a/x.txt"), "FIRST");
        final File second = write(new File(sourceDir, "b/x.txt"), "SECOND");

        assertThatThrownBy(() -> CatalogUtils.stageUploads(List.of(new StoredFile(first, true), new StoredFile(second, true)), null, false, tmpRoot))
                .isInstanceOfSatisfying(ClientException.class, e -> {
                    assertThat(e.getStatus().getCode()).isEqualTo(409);
                    assertThat(e.getMessage()).contains("x.txt");
                });
        assertThat(first).hasContent("FIRST");
        assertThat(second).hasContent("SECOND");
    }

    @Test
    public void aFileAndAFolderAtTheSamePathAreRefused() throws Exception {
        final File file   = write(new File(sourceDir, "foo"), "FILE");
        final File folder = new File(sourceDir, "other/foo");
        write(new File(folder, "bar.txt"), "BAR");

        for (final List<StoredFile> files : List.of(List.of(new StoredFile(file, true), new StoredFile(folder, true, null, true)),
                                                    List.of(new StoredFile(folder, true, null, true), new StoredFile(file, true)))) {
            org.apache.commons.io.FileUtils.cleanDirectory(tmpRoot.toFile());
            assertThatThrownBy(() -> CatalogUtils.stageUploads(files, null, false, tmpRoot))
                    .isInstanceOfSatisfying(ClientException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(409));
        }
        assertThatThrownBy(() -> CatalogUtils.stageUploads(List.of(new StoredFile(file, true, "a", false), new StoredFile(file, true, "a/foo", false)), null, false, tmpRoot))
                .isInstanceOfSatisfying(ClientException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(409));
        assertThat(file).hasContent("FILE");
    }

    @Test
    public void aFileWithALongNameIsDeletedAfterTheCommit() throws Exception {
        final File original = write(new File(sourceDir, "a".repeat(250) + ".txt"), "CONTENT");
        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(original, false));

        CatalogUtils.deleteCommittedSources(staged, Collections.emptyList());

        assertThat(sourceDir.list()).isEmpty();
    }

    @Test
    public void onlyADirectorysCatalogableFilesAreStoredAndDeleted() throws Exception {
        final File outside = write(temporaryFolder.newFile("outside.txt"), "OUTSIDE");
        final File dir     = new File(sourceDir, "dir");
        final File file    = write(new File(dir, "a.txt"), "A");
        final File ignored = write(new File(dir, "resource_catalog.xml"), "CATALOG");
        final Path link    = Files.createSymbolicLink(dir.toPath().resolve("link.txt"), outside.toPath());

        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(dir, false, null, true));

        assertThat(staged).extracting(CatalogUtils.StagedEntry::instance).containsExactly("dir/a.txt");
        CatalogUtils.deleteCommittedSources(staged, Collections.emptyList());
        assertThat(file).doesNotExist();
        assertThat(ignored).exists();
        assertThat(Files.isSymbolicLink(link)).isTrue();
        assertThat(outside).hasContent("OUTSIDE");
    }

    @Test
    public void aLinkToAFolderInAStoredDirectoryIsKept() throws Exception {
        final File outside = temporaryFolder.newFolder("outside");
        final File kept    = write(new File(outside, "kept.txt"), "OUTSIDE");
        final File empty   = temporaryFolder.newFolder("empty");
        final File dir     = new File(sourceDir, "dir");
        final File file    = write(new File(dir, "sub/a.txt"), "A");
        final Path link    = Files.createSymbolicLink(dir.toPath().resolve("link"), outside.toPath());
        final Path toEmpty = Files.createSymbolicLink(dir.toPath().resolve("sub/link"), empty.toPath());

        final List<CatalogUtils.StagedEntry> staged = stage(new StoredFile(dir, false, null, true));

        assertThat(staged).extracting(CatalogUtils.StagedEntry::instance).containsExactly("dir/sub/a.txt");
        CatalogUtils.deleteCommittedSources(staged, Collections.emptyList());
        assertThat(file).doesNotExist();
        assertThat(Files.isSymbolicLink(link)).isTrue();
        assertThat(Files.isSymbolicLink(toEmpty)).isTrue();
        assertThat(kept).hasContent("OUTSIDE");
        assertThat(empty).exists();
    }

    @Test
    public void aFileThatChangesWhileItIsCopiedIsRefusedAndKept() throws Exception {
        final File original = write(new File(sourceDir, "tmp.txt"), "BEFORE");
        final Path copy     = tmpRoot.resolve("tmp.txt");

        assertThatThrownBy(() -> CatalogUtils.copyOne(new StoredFile(original, false), original.toPath(), copy, (from, to) -> {
            Files.copy(from, to);
            Files.writeString(from, "CHANGED DURING THE COPY", StandardCharsets.UTF_8);
        })).isInstanceOfSatisfying(ClientException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(409));

        assertThat(original).exists().hasContent("CHANGED DURING THE COPY");
    }

    @Test
    public void aLinkIsRefused() throws Exception {
        final File outside = write(temporaryFolder.newFile("outside.txt"), "OUTSIDE");
        final Path link    = Files.createSymbolicLink(sourceDir.toPath().resolve("link.txt"), outside.toPath());

        assertThatThrownBy(() -> stage(new StoredFile(link.toFile(), false)))
                .isInstanceOfSatisfying(ClientException.class, e -> assertThat(e.getStatus().getCode()).isEqualTo(400));
        assertThat(outside).hasContent("OUTSIDE");
    }

    @Test
    public void storingADuplicateKeepsTheOriginalUntilItIsStoredWithOverwrite() throws Exception {
        final File archived = write(new File(resourceFolder(), "tmp.txt"), "ARCHIVED");
        final File original = write(new File(sourceDir, "tmp.txt"), "NEW CONTENT");

        final List<String> refused = store(new StoredFile(original, false), false);

        assertThat(refused).containsExactly("tmp.txt");
        assertThat(archived).hasContent("ARCHIVED");
        assertThat(original).exists().hasContent("NEW CONTENT");

        final List<String> again = store(new StoredFile(original, true), true);

        assertThat(again).isEmpty();
        assertThat(archived).hasContent("NEW CONTENT");
        assertThat(original).doesNotExist();
        assertThat(Files.readString(catalogFile().toPath())).contains("tmp.txt");
        // The stored file doesn't share its content with anything left in the source folder.
        assertThat(sourceDir.list()).isEmpty();
    }

    @Test
    public void aFailedCommitKeepsTheOriginal() throws Exception {
        // A file where the destination needs a folder makes the commit fail after staging.
        write(new File(resourceFolder(), "sub"), "IN THE WAY");
        final File original = write(new File(sourceDir, "x.txt"), "NEW CONTENT");

        assertThatThrownBy(() -> CatalogUtils.storeCatalogEntry(List.of(new StoredFile(original, true)), "sub/x.txt", resource(), project(), false, Mockito.mock(XnatResourceInfo.class), true, null))
                .isInstanceOf(java.nio.file.FileSystemException.class).hasMessageContaining("Not a directory");

        assertThat(original).exists().hasContent("NEW CONTENT");
    }

    @Test
    public void aMissingStoredFileFailsStaging() {
        final File missing = new File(sourceDir, "missing.txt");

        assertThatThrownBy(() -> stage(new StoredFile(missing, false))).isInstanceOf(java.io.FileNotFoundException.class);
    }

    private List<String> store(final StoredFile storedFile, final boolean overwrite) throws Exception {
        return CatalogUtils.storeCatalogEntry(List.of(storedFile), null, resource(), project(), false, Mockito.mock(XnatResourceInfo.class), overwrite, null);
    }

    private File archiveRoot() {
        return new File(temporaryFolder.getRoot(), "archive");
    }

    private File resourceFolder() {
        return new File(archiveRoot(), "RESOURCES/files");
    }

    private File catalogFile() {
        return new File(resourceFolder(), "files_catalog.xml");
    }

    private XnatProjectdata project() {
        final XnatProjectdata project = Mockito.mock(XnatProjectdata.class);
        Mockito.when(project.getRootArchivePath()).thenReturn(archiveRoot().getAbsolutePath() + File.separator);
        Mockito.when(project.getId()).thenReturn("PROJ");
        return project;
    }

    private XnatResourcecatalog resource() {
        final XnatResourcecatalog resource = Mockito.mock(XnatResourcecatalog.class);
        Mockito.when(resource.getUri()).thenReturn("RESOURCES/files/files_catalog.xml");
        Mockito.when(resource.getLabel()).thenReturn("files");
        return resource;
    }

    private List<CatalogUtils.StagedEntry> stage(final StoredFile storedFile) throws Exception {
        return CatalogUtils.stageUploads(Collections.singletonList(storedFile), null, false, tmpRoot);
    }

    private static File write(final File file, final String content) throws Exception {
        Files.createDirectories(file.getParentFile().toPath());
        Files.writeString(file.toPath(), content, StandardCharsets.UTF_8);
        return file;
    }
}
