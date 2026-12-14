/*
 * core: org.nrg.xft.utils.FileUtilsRealPathTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.utils;

import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests the check on a full server path that came from a request. The check keeps a path out of some places, except
 * for some folders inside them, and lets it go anywhere else.
 */
public class FileUtilsRealPathTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private File       xnat;
    private File       otherScan;
    private File       ownBuild;
    private File       ownOutput;
    private File       otherOutput;
    private File       settings;
    private File       staged;
    private List<File> allowed;
    private List<File> refused;

    @Before
    public void setUp() throws Exception {
        xnat        = temporary.newFolder("xnat");
        otherScan   = write("xnat", "archive", "OTHER", "arc001", "scan.dcm");
        write("xnat", "archive", "PROJECT", "arc001", "scan.dcm");
        ownOutput   = write("xnat", "build", "PROJECT", "run1", "out.nii");
        otherOutput = write("xnat", "build", "OTHER", "run1", "out.nii");
        settings    = write("xnat", "home", "config", "site.properties");
        staged      = write("staging", "session1", "scan.dcm");
        ownBuild    = new File(xnat, "build/PROJECT");
        allowed     = Collections.singletonList(ownBuild);
        refused     = Arrays.asList(new File(xnat, "archive"), new File(xnat, "build"), new File(xnat, "home"));
    }

    @Test
    public void aFileOrFolderOutsideOfTheRefusedPlacesMayBeRead() {
        assertThat(clear(staged)).isTrue();
        assertThat(clear(staged.getParentFile())).isTrue();
        assertThat(clear(new File(temporary.getRoot(), "staging"))).isTrue();
    }

    @Test
    public void aRefusedPlaceMayNotBeRead() {
        assertThat(clear(otherScan)).isFalse();
        assertThat(clear(new File(xnat, "archive/OTHER"))).isFalse();
        // The project's own archive too: only its build folder is open.
        assertThat(clear(new File(xnat, "archive/PROJECT/arc001/scan.dcm"))).isFalse();
        assertThat(clear(otherOutput)).isFalse();
        assertThat(clear(new File(xnat, "build"))).isFalse();
        assertThat(clear(settings)).isFalse();
    }

    @Test
    public void anAllowedFolderInsideARefusedPlaceMayBeRead() {
        assertThat(clear(ownOutput)).isTrue();
        assertThat(clear(ownOutput.getParentFile())).isTrue();
        assertThat(clear(ownBuild)).isTrue();
    }

    @Test
    public void aFolderThatHoldsARefusedPlaceMayNotBeRead() {
        // Naming the folder that holds the archive would read the archive.
        assertThat(clear(xnat)).isFalse();
        assertThat(clear(temporary.getRoot())).isFalse();
    }

    @Test
    public void climbingOutOfAFolderIsJudgedByWhereItLeads() {
        assertThat(clear(new File(staged.getParentFile(), "../../xnat/archive/OTHER/arc001/scan.dcm"))).isFalse();
        assertThat(clear(new File(ownBuild, "../OTHER/run1/out.nii"))).isFalse();
        assertThat(clear(new File(staged.getParentFile(), "../session1/scan.dcm"))).isTrue();
    }

    @Test
    public void aFolderWithTheSamePrefixIsNotInside() throws Exception {
        // .../xnat/build and .../xnat/build2 share a prefix as text, and only one of them is refused.
        assertThat(clear(write("xnat", "build2", "run1", "out.nii"))).isTrue();
    }

    @Test
    public void aLinkIsJudgedByWhereItLeads() throws Exception {
        assertThat(clear(link(new File(temporary.getRoot(), "staging/link.dcm"), otherScan))).isFalse();
        assertThat(clear(link(new File(temporary.getRoot(), "staging/archive-link"), new File(xnat, "archive/OTHER")))).isFalse();
    }

    @Test
    public void aLinkInsideAFolderMayNotLeadIntoARefusedPlace() throws Exception {
        final File session2 = write("staging", "session2", "scan.dcm").getParentFile();
        link(new File(session2, "more"), new File(xnat, "archive/OTHER"));
        assertThat(clear(session2)).isFalse();

        final File session3 = write("staging", "session3", "scan.dcm").getParentFile();
        link(new File(session3, "more.dcm"), otherScan);
        assertThat(clear(session3)).isFalse();

        // A link to the folder that holds the refused places.
        final File session4 = write("staging", "session4", "scan.dcm").getParentFile();
        link(new File(session4, "up"), xnat);
        assertThat(clear(session4)).isFalse();
    }

    @Test
    public void aPathWrittenThroughARefusedFolderIsRefusedWhereverItLeads() throws Exception {
        // A site may move an old part of the archive to another disk and leave a link in its place. Named through
        // the archive, it is still the archive.
        final File moved = write("elsewhere", "cold", "arc002", "scan.dcm");
        link(new File(xnat, "archive/OTHER/arc002"), moved.getParentFile());

        assertThat(clear(new File(xnat, "archive/OTHER/arc002/scan.dcm"))).isFalse();
        // Where it really is isn't one of the places, so it is as open as the rest of the server.
        assertThat(clear(moved)).isTrue();
    }

    @Test
    public void linksInAnAllowedFolderAreFollowedAsBefore() throws Exception {
        // A pipeline may link its inputs into its build folder and store the whole folder.
        final File run2 = write("xnat", "build", "PROJECT", "run2", "out.nii").getParentFile();
        link(new File(run2, "input"), new File(xnat, "archive/PROJECT/arc001"));

        assertThat(clear(run2)).isTrue();
    }

    @Test
    public void aLinkToAnAllowedFolderMayBeRead() throws Exception {
        final File toBuild = link(new File(temporary.getRoot(), "staging/to-build"), ownOutput.getParentFile());
        assertThat(clear(toBuild)).isTrue();

        final File session5 = write("staging", "session5", "scan.dcm").getParentFile();
        link(new File(session5, "to-build"), ownOutput.getParentFile());
        assertThat(clear(session5)).isTrue();
    }

    @Test
    public void aSingleFileCanBeRefused() throws Exception {
        final File       refusedFile  = write("etc", "site.conf");
        final File       neighbour    = write("etc", "other.conf");
        final List<File> withTheFile = new ArrayList<>(refused);
        withTheFile.add(refusedFile);

        assertThat(FileUtils.isRealPathClearOf(refusedFile, allowed, withTheFile)).isFalse();
        assertThat(FileUtils.isRealPathClearOf(refusedFile.getParentFile(), allowed, withTheFile)).isFalse();
        assertThat(FileUtils.isRealPathClearOf(neighbour, allowed, withTheFile)).isTrue();
    }

    @Test
    public void aLoopOfLinksComesToAnEnd() throws Exception {
        final File loop = write("staging", "loop", "scan.dcm").getParentFile();
        link(new File(loop, "self"), loop);

        assertThat(clear(loop)).isTrue();
    }

    @Test
    public void whatIsNotThereMayNeverBeRead() {
        // A missing path gets the same answer as a refused one, so the check doesn't tell a caller which paths exist.
        assertThat(clear(new File(staged.getParentFile(), "missing.dcm"))).isFalse();
        assertThat(clear(new File("/no/such/folder/file"))).isFalse();
        assertThat(clear(null)).isFalse();
    }

    @Test
    public void aPlaceThatLeadsToTheRootOfTheServerIsLeftOut() throws Exception {
        // A link in one of the refused folders that leads to the root must not refuse the whole server.
        final File toRoot = link(new File(xnat, "home/root"), new File("/"));
        final List<File> withTheLink = new ArrayList<>(refused);
        withTheLink.add(toRoot);

        assertThat(FileUtils.isRealPathClearOf(staged, allowed, withTheLink)).isTrue();
        assertThat(FileUtils.isRealPathClearOf(otherScan, allowed, withTheLink)).isFalse();
    }

    @Test
    public void placesAndFoldersThatAreNotThereChangeNothing() {
        final Collection<File> missing = Arrays.asList(null, new File(temporary.getRoot(), "missing"));

        assertThat(FileUtils.isRealPathClearOf(staged, missing, missing)).isTrue();
        assertThat(FileUtils.isRealPathClearOf(staged, null, null)).isTrue();
        assertThat(FileUtils.isRealPathClearOf(otherScan, missing, refused)).isFalse();
    }

    private boolean clear(final File file) {
        return FileUtils.isRealPathClearOf(file, allowed, refused);
    }

    private File write(final String... parts) throws IOException {
        final File file = new File(temporary.getRoot(), String.join(File.separator, parts));
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), new byte[]{1});
        return file;
    }

    private static File link(final File link, final File target) {
        try {
            Files.createDirectories(link.getParentFile().toPath());
            Files.createSymbolicLink(link.toPath(), target.toPath());
        } catch (UnsupportedOperationException | IOException e) {
            Assume.assumeNoException("This file system has no symbolic links", e);
        }
        return link;
    }
}
