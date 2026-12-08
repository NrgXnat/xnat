/*
 * web: org.nrg.xnat.restlet.resources.files.FileListReferenceTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.resources.files;

import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.mockito.MockedStatic;
import org.nrg.framework.configuration.ConfigPaths;
import org.nrg.framework.services.ContextService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.model.ArcPathinfoI;
import org.nrg.xdat.model.ArcProjectI;
import org.nrg.xdat.om.ArcArchivespecification;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xdat.security.helpers.Permissions;
import org.nrg.xft.security.UserI;
import org.nrg.xft.utils.FileUtils;
import org.nrg.xnat.turbine.utils.ArcSpecManager;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * Checks where an upload by reference may read from when the caller is not a site administrator. XNAT's own folders
 * and XNAT's and the server's settings are out of bounds, except for the build and inbox folders of the projects the
 * resource belongs to that the caller can edit. The rest of the server is open, so that scripts that store files from
 * folders of their own keep working.
 */
public class FileListReferenceTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void theBuildFoldersAreThoseOfTheProjects() throws Exception {
        final File first  = temporary.newFolder("build", "FIRST");
        final File second = temporary.newFolder("build", "SECOND");

        assertThat(FileList.buildFolders(project(first.getPath() + "/"), project(second.getPath()))).containsExactly(first, second);
    }

    @Test
    public void nullsAndRepeatsAreLeftOut() throws Exception {
        final File build = temporary.newFolder("build", "PROJECT");

        // The project in the URL and the primary project of the item are usually the same project.
        assertThat(FileList.buildFolders(project(build.getPath()), null, project(build.getPath()))).containsExactly(build);
        assertThat(FileList.buildFolders()).isEmpty();
        assertThat(FileList.buildFolders((XnatProjectdata[]) null)).isEmpty();
    }

    @Test
    public void aPathThatCouldMeanTheWholeServerIsLeftOut() {
        assertThat(FileList.buildFolders(project(null), project(""), project("  "), project("/"), project("build/PROJECT"), project("."))).isEmpty();
        assertThat(FileList.places(Arrays.asList(null, "", "/", "archive", "."), Collections.singletonList("/"), Collections.singletonList("relative/home"))).isEmpty();
    }

    @Test
    public void aProjectWhoseSettingsCannotBeReadIsLeftOut() throws Exception {
        final File            build  = temporary.newFolder("build", "PROJECT");
        final XnatProjectdata broken = mock(XnatProjectdata.class);
        when(broken.getBuildPath()).thenThrow(new IllegalStateException("No archive specification"));

        assertThat(FileList.buildFolders(broken, project(build.getPath()))).containsExactly(build);
    }

    @Test
    public void theProjectFoldersAreTheBuildAndInboxFolders() throws Exception {
        final File build = temporary.newFolder("build", "PROJECT");
        final File inbox = temporary.newFolder("inbox");

        assertThat(FileList.projectFolders(inbox.getPath(), project(build.getPath(), "PROJECT"))).containsExactly(build, new File(inbox, "PROJECT"));
        // An ID that could climb out of the inbox, or none at all, adds no inbox folder.
        assertThat(FileList.projectFolders(inbox.getPath(), project(null, ".."), project(null, "A/B"), project(null, " "))).isEmpty();
        // Without an inbox, the build folders are all there is.
        assertThat(FileList.projectFolders("", project(build.getPath(), "PROJECT"))).containsExactly(build);
        assertThat(FileList.projectFolders("/", project(build.getPath(), "PROJECT"))).containsExactly(build);
    }

    @Test
    public void onlyTheProjectsTheUserCanEditAreOpen() throws Exception {
        final File build  = temporary.newFolder("xnat", "build");
        final File inbox  = temporary.newFolder("xnat", "inbox");
        final File mine   = temporary.newFolder("xnat", "build", "MINE");
        final File other  = temporary.newFolder("xnat", "build", "OTHER");
        final File output = write("xnat", "build", "MINE", "20261124", "scan.nii");
        final File shared = write("xnat", "build", "OTHER", "20261124", "scan.nii");
        final UserI user  = mock(UserI.class);

        final XnatProjectdata editable = project(mine.getPath(), "MINE");
        final XnatProjectdata readable = project(other.getPath(), "OTHER");

        try (final MockedStatic<Permissions> permissions = mockStatic(Permissions.class)) {
            permissions.when(() -> Permissions.canEditProject(user, "MINE")).thenReturn(true);
            permissions.when(() -> Permissions.canEditProject(user, "OTHER")).thenReturn(false);

            // The project in the URL, which the user only has to be able to read, then the primary projects of the
            // parent and of the item.
            final XnatProjectdata[] projects = FileList.editableProjects(user, readable, editable, editable);
            assertThat(projects).containsExactly(editable, editable);
            assertThat(FileList.editableProjects(user, readable, null, null)).isEmpty();

            final List<File> open   = FileList.projectFolders(inbox.getPath(), projects);
            final List<File> closed = FileList.places(Arrays.asList(build.getPath(), inbox.getPath()), Collections.<String>emptyList(), Collections.<String>emptyList());
            assertThat(open).containsExactly(mine, new File(inbox, "MINE"));
            assertThat(FileUtils.isRealPathClearOf(output, open, closed)).isTrue();
            assertThat(FileUtils.isRealPathClearOf(shared, open, closed)).isFalse();
        }
    }

    @Test
    public void theDataFoldersAndTheLinksInThemAreRefused() throws Exception {
        final File archive = temporary.newFolder("xnat", "archive");
        temporary.newFolder("xnat", "archive", "PROJECT");
        final File moved = temporary.newFolder("disk2", "BIG");
        final File link  = link(new File(archive, "BIG"), moved);

        // A project's folder that is a link leads to where that project's files really are.
        assertThat(FileList.places(Collections.singletonList(archive.getPath()), Collections.<String>emptyList(), Collections.<String>emptyList())).containsExactlyInAnyOrder(archive, link);
    }

    @Test
    public void aProjectsOwnFolderCountsOnlyWhenItIsOutsideTheDataFolders() throws Exception {
        final File archive = temporary.newFolder("xnat", "archive");
        final File inside  = temporary.newFolder("xnat", "archive", "PROJECT", "custom");
        final File outside = temporary.newFolder("disk2", "PROJECT", "archive");

        assertThat(FileList.places(Collections.singletonList(archive.getPath()), Arrays.asList(inside.getPath(), outside.getPath()), Collections.<String>emptyList())).containsExactly(archive, outside);
    }

    @Test
    public void aLinkInXnatsOrTomcatsFoldersIsRefusedToo() throws Exception {
        // Tomcat's logs are often a link to somewhere under /var/log.
        final File tomcat = temporary.newFolder("tomcat");
        final File logs   = link(new File(tomcat, "logs"), temporary.newFolder("var", "log", "tomcat"));

        assertThat(FileList.places(Collections.<String>emptyList(), Collections.<String>emptyList(), Collections.singletonList(tomcat.getPath()))).containsExactly(tomcat, logs);
    }

    @Test
    public void theHiddenEntriesOfAHomeFolderAreFound() throws Exception {
        final File home = temporary.newFolder("home");
        temporary.newFolder("home", ".config");
        temporary.newFolder("home", "staging");
        Files.write(new File(home, ".profile").toPath(), new byte[]{1});

        assertThat(FileList.hiddenEntriesOf(home.getPath())).containsExactlyInAnyOrder(new File(home, ".config").getPath(), new File(home, ".profile").getPath());
        assertThat(FileList.hiddenEntriesOf(new File(home, "missing").getPath())).isEmpty();
        assertThat(FileList.hiddenEntriesOf("/")).isEmpty();
        assertThat(FileList.hiddenEntriesOf(null)).isEmpty();
    }

    @Test
    public void xnatsSettingsAreWhereThePlacesComeFrom() throws Exception {
        final File archive = temporary.newFolder("xnat", "archive");
        final File build   = temporary.newFolder("xnat", "build");
        final File inbox   = temporary.newFolder("xnat", "inbox");
        final File custom  = temporary.newFolder("disk2", "PROJECT");
        final File home    = temporary.newFolder("xnat", "home");
        final File config  = temporary.newFolder("xnat", "home", "config");

        final ArcPathinfoI paths = mock(ArcPathinfoI.class);
        when(paths.getArchivepath()).thenReturn(custom.getPath());
        final ArcProjectI project = mock(ArcProjectI.class);
        when(project.getPaths()).thenReturn(paths);
        final ArcArchivespecification specification = mock(ArcArchivespecification.class);
        when(specification.getGlobalArchivePath()).thenReturn(archive.getPath());
        when(specification.getGlobalBuildPath()).thenReturn(build.getPath());
        doReturn(Collections.singletonList(project)).when(specification).getProjects_project();
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.getInboxPath()).thenReturn(inbox.getPath());
        final ContextService context = mock(ContextService.class);
        when(context.getBeanSafely("xnatHome", Path.class)).thenReturn(home.toPath());
        when(context.getBeanSafely(ConfigPaths.class)).thenReturn(new ConfigPaths(Collections.singletonList(config.toPath())));

        try (final MockedStatic<ArcSpecManager> arcSpecManager = mockStatic(ArcSpecManager.class);
             final MockedStatic<XDAT> xdat = mockStatic(XDAT.class)) {
            arcSpecManager.when(ArcSpecManager::GetInstance).thenReturn(specification);
            xdat.when(XDAT::getSiteConfigPreferences).thenReturn(preferences);
            xdat.when(XDAT::getContextService).thenReturn(context);

            assertThat(FileList.findXnatPlaces()).contains(archive, build, inbox, custom, home, config, new File("/etc"), new File("/proc"), new File("/sys"), new File("/dev"), new File("/var/log"), new File("/run/secrets"), new File("/var/run/secrets"), new File("/mnt/secrets-store"), new File("/vault/secrets"));
        }
    }

    @Test
    public void withoutXnatsSettingsTheServersOwnPlacesAreStillRefused() {
        try (final MockedStatic<ArcSpecManager> arcSpecManager = mockStatic(ArcSpecManager.class);
             final MockedStatic<XDAT> xdat = mockStatic(XDAT.class)) {
            arcSpecManager.when(ArcSpecManager::GetInstance).thenThrow(new IllegalStateException("No archive specification"));

            assertThat(FileList.findXnatPlaces()).contains(new File("/etc"), new File("/proc"), new File("/sys"), new File("/dev"));
        }
    }

    @Test
    public void whatAnUploadByReferenceMayReadFrom() throws Exception {
        final File archive  = temporary.newFolder("xnat", "archive");
        final File build    = temporary.newFolder("xnat", "build");
        final File inbox    = temporary.newFolder("xnat", "inbox");
        final File home     = temporary.newFolder("xnat", "home");
        final File output   = write("xnat", "build", "PROJECT", "20261124", "scan.nii");
        final File waiting  = write("xnat", "inbox", "PROJECT", "session", "scan.dcm");
        final File other    = write("xnat", "build", "OTHER", "20261124", "scan.nii");
        final File stored   = write("xnat", "archive", "OTHER", "arc001", "scan.dcm");
        final File settings = write("xnat", "home", "config", "site.properties");
        final File staged   = write("staging", "session", "scan.dcm");

        final List<File> open   = FileList.projectFolders(inbox.getPath(), project(new File(build, "PROJECT").getPath(), "PROJECT"));
        final List<File> closed = FileList.places(Arrays.asList(archive.getPath(), build.getPath(), inbox.getPath()), Collections.<String>emptyList(), Collections.singletonList(home.getPath()));

        assertThat(FileUtils.isRealPathClearOf(output, open, closed)).isTrue();
        assertThat(FileUtils.isRealPathClearOf(waiting, open, closed)).isTrue();
        assertThat(FileUtils.isRealPathClearOf(staged, open, closed)).isTrue();
        assertThat(FileUtils.isRealPathClearOf(other, open, closed)).isFalse();
        assertThat(FileUtils.isRealPathClearOf(stored, open, closed)).isFalse();
        assertThat(FileUtils.isRealPathClearOf(settings, open, closed)).isFalse();
        assertThat(FileUtils.isRealPathClearOf(new File(output.getParentFile(), "../../OTHER/20261124/scan.nii"), open, closed)).isFalse();
    }

    private File write(final String... parts) throws IOException {
        final File file = new File(temporary.getRoot(), String.join(File.separator, parts));
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), new byte[]{1});
        return file;
    }

    private static File link(final File link, final File target) {
        try {
            Files.createSymbolicLink(link.toPath(), target.toPath());
        } catch (UnsupportedOperationException | IOException e) {
            Assume.assumeNoException("This file system has no symbolic links", e);
        }
        return link;
    }

    private static XnatProjectdata project(final String buildPath) {
        return project(buildPath, null);
    }

    private static XnatProjectdata project(final String buildPath, final String id) {
        final XnatProjectdata project = mock(XnatProjectdata.class);
        when(project.getBuildPath()).thenReturn(buildPath);
        when(project.getId()).thenReturn(id);
        return project;
    }
}
