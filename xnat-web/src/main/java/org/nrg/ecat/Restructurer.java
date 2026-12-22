/*
 * PrearcImporter: org.nrg.ecat.Restructurer
 * XNAT http://www.xnat.org
 * Copyright (c) 2017, Washington University School of Medicine
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */
package org.nrg.ecat;

import org.apache.tools.ant.Project;
import org.apache.tools.ant.taskdefs.Move;
import org.nrg.AbstractRestructurer;
import org.nrg.attr.Utils;
import org.nrg.framework.status.LoggerStatusReporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.util.*;

/**
 * Converts an arbitrary arrangement of ECAT files into a
 * directory structure we like.
 *
 * @author Kevin A. Archie &lt;karchie@wustl.edu&gt;
 */
public final class Restructurer extends AbstractRestructurer {
    private final static String MULTIPLE_FILES = "(selected files)";

    private static final Logger log = LoggerFactory.getLogger(Restructurer.class);

    private final Collection<File> sessionDirs = new LinkedHashSet<>();

    private final File[]     infiles;
    private final File       outdir;
    private final Variable[] sessionNameVars;
    private final String     sessionNameFormat;
    private final Project    project;
    private final File       tempDirectory;
    private int scanNumber = 1;

    /**
     * Converts an arbitrary arrangement of ECAT files into a directory structure we like.
     * Each session will be placed into its own directory, named after the session name.
     * The session name is constructed from the given ECAT variables, according to the
     * given name format.  The ith item in the format string is the ith ECAT variable
     * in the array.
     *
     * @param infiles           ECAT files and directories containing ECAT files to be reorganized
     * @param outdir            Directory into which reorganized files will be placed
     * @param sessionNameVars   ECAT variables used to identify session
     * @param sessionNameFormat Format string for making session IDs from ECAT variables
     */
    public Restructurer(final File[] infiles, final File outdir, final Variable[] sessionNameVars, final String sessionNameFormat) {
        this(infiles, outdir, sessionNameVars, sessionNameFormat, new File(System.getProperty("java.io.tmpdir")));
    }

    /**
     * As {@link #Restructurer(File[], File, Variable[], String)}, with the directory uploads are unpacked under given
     * rather than taken from java.io.tmpdir.
     *
     * @param tempDirectory The directory uploads are unpacked under: cleanup never deletes it or climbs past it
     */
    Restructurer(final File[] infiles, final File outdir, final Variable[] sessionNameVars, final String sessionNameFormat, final File tempDirectory) {
        super(log);

        if (sessionNameVars == null || sessionNameVars.length < 1) {
            throw new IllegalArgumentException("must specify at least one session-defining ECAT variable");
        }
        if (outdir.exists() && !outdir.isDirectory()) {
            throw new IllegalArgumentException(outdir + " is not a directory");
        }

        this.infiles = infiles;
        this.outdir = outdir;
        this.sessionNameVars = sessionNameVars;
        this.sessionNameFormat = sessionNameFormat;
        this.tempDirectory = tempDirectory;
        project = new Project();
        project.setBaseDir(outdir);
    }

    public Restructurer(final File infile, final File outdir,
                        final Variable[] sessionNameVars, final String sessionNameFormat) {
        this(new File[]{infile}, outdir, sessionNameVars, sessionNameFormat);
    }

    /**
     * Set the scan index of the next scan.
     *
     * @param n scan index
     * @return this
     */
    @SuppressWarnings("UnusedReturnValue")
    public Restructurer setScanNumber(final int n) {
        scanNumber = n;
        return this;
    }

    /*
     * (non-Javadoc)
     * @see java.lang.Runnable#run()
     */
    @SuppressWarnings("ResultOfMethodCallIgnored")
    public void run() {
        if (0 == infiles.length) {
            return;
        }

        final Object masterObj = (1 == infiles.length) ? infiles[0] : MULTIPLE_FILES;
        publishStatus(masterObj, "looking for ECAT files");

        if (!outdir.exists()) {
            outdir.mkdirs();
        }

        // Find all ECAT files in the indir and organize them by session
        final FileSet                 eset     = new FileSet(infiles, Arrays.asList(sessionNameVars));
        final List<MatrixDataFile>    efiles   = eset.getFiles();
        final Map<String, List<File>> sessions = new HashMap<>();

        publishStatus(masterObj, "found " + efiles.size() + " ECAT files");

        ECATFILE:
        for (final MatrixDataFile ef : efiles) {
            // Verify that the session-defining variables have exactly one value in this file
            final Map<Variable, Set<Object>> sessionValues = new HashMap<>();
            for (final SortedMap<Variable, ?> scanValues : ef.getScanValues()) {
                for (final Map.Entry<Variable, ?> me : scanValues.entrySet()) {
                    if (!sessionValues.containsKey(me.getKey())) {
                        sessionValues.put(me.getKey(), new HashSet<>());
                    }
                    sessionValues.get(me.getKey()).add(me.getValue());
                }
            }
            for (final Map.Entry<Variable, Set<Object>> me : sessionValues.entrySet()) {
                if (me.getValue().size() > 1) {
                    publishStatus(masterObj, "Skipping reorganization for " + ef.getFile());
                    publishFailure(ef.getFile(), ef.getFile().getName()
                                                 + " has multiple values for session variable "
                                                 + me.getKey() + ": " + me.getValue());
                    continue ECATFILE;
                }
            }

            // Determine the session name for this file.
            final Object[] sessionValueArray = new Object[sessionNameVars.length];
            for (int j = 0; j < sessionNameVars.length; j++) {
                assert sessionValues.containsKey(sessionNameVars[j]);
                assert sessionValues.get(sessionNameVars[j]).size() == 1;
                sessionValueArray[j] = sessionValues.get(sessionNameVars[j]).toArray()[0];
            }
            final String session = String.format(sessionNameFormat, sessionValueArray).replaceAll("[\\W]", "_");

            // Add this file to the appropriate session.
            if (!sessions.containsKey(session)) {
                sessions.put(session, new ArrayList<File>());
                publishStatus(masterObj, "found ECAT session " + session);
            }
            sessions.get(session).add(ef.getFile());
        }

        // Now create a directory for each session and move the files.
        for (final Map.Entry<String, List<File>> me : sessions.entrySet()) {
            // Construct a unique directory pathname for this study
            final File sessionDir = Utils.getUnique(outdir, me.getKey());
            final File scansDir   = new File(sessionDir, SCANS_DIR);
            scansDir.mkdirs();
            if (!scansDir.isDirectory()) {
                publishFailure(sessionDir, "Unable to create images directory " + scansDir);
                continue;
            }

            assert !sessionDirs.contains(sessionDir);
            sessionDirs.add(sessionDir);

            for (final File infile : me.getValue()) {
                // Create a scan directory.
                final File scanDir = new File(scansDir, Integer.toString(scanNumber++));
                final File ecatDir = new File(scanDir, "ECAT");
                ecatDir.mkdirs();
                // Construct a unique name for the file in the study directory.
                final File outfile  = Utils.getUnique(ecatDir, infile.getName(), ".v");
                final Move moveTask = new Move();
                moveTask.setProject(project);
                moveTask.setFile(infile);
                moveTask.setTofile(outfile);
                moveTask.execute();
                if (!outfile.exists()) {
                    publishWarning(infiles, "Unable to rename " + infile + " to " + outfile);
                }

                // If moving this file left parent directories empty, delete them.
                deleteEmptyParents(infile.getParentFile(), floorFor(infile));
            }
        }

        // Remove any remaining empty directories within the inputs, and then any parents that leaves empty.
        for (final File infile : infiles) {
            pruneEmptyDirectories(infile);
            if (!infile.exists() && !Files.isSymbolicLink(infile.toPath())) {
                deleteEmptyParents(infile.getAbsoluteFile().getParentFile(), floorFor(infile));
            }
        }

        publishSuccess(masterObj, "done finding ECAT");
    }

    /**
     * Deletes the directory a file was moved out of if that left it empty, then each parent the deletion leaves empty,
     * up to but not including {@code floor}, and stops at the first directory that still holds something.
     * <p>
     * Under the temp directory the floor is the temp directory itself, so the walk can go above the inputs: an upload
     * is often unpacked into a folder below the one that was passed in, and the folders it leaves empty go too. The
     * temp directory is never deleted. Elsewhere the floor keeps the walk within the inputs (see {@link #floorFor}).
     * <p>
     * Nothing is deleted if any directory between {@code directory} and the floor is a symbolic link:
     * {@code File.delete()} removes a link whatever its target holds, and walking up through a link would delete
     * directories outside it. Nothing is deleted either when a path can't be resolved, or the walk doesn't reach the
     * floor. Directories are compared by their canonical (physical) paths, so a temp directory reached through a
     * symbolic link is still recognized.
     *
     * @param directory The directory a file was just moved out of
     * @param floor     The directory the walk must stop at, from {@link #floorFor(File)}, or null to delete nothing
     */
    private void deleteEmptyParents(final File directory, final File floor) {
        final Path floorPath = canonicalPath(floor);
        final Path tempPath  = canonicalPath(tempDirectory);
        if (directory == null || floorPath == null || tempPath == null) {
            return;
        }
        // Check the whole path down from the floor before deleting anything.
        final Path       floorAsGiven = floor.toPath().toAbsolutePath().normalize();
        final List<Path> emptiable    = new ArrayList<>();
        for (Path current = directory.toPath().toAbsolutePath().normalize(); ; current = current.getParent()) {
            if (current == null) {
                log.debug("Not removing empty directories above {}: {} is not on its path", directory, floor);
                return;
            }
            if (current.equals(floorAsGiven)) {
                break;
            }
            if (Files.isSymbolicLink(current)) {
                log.debug("Not removing empty directories above {}: {} is a symbolic link", directory, current);
                return;
            }
            final Path physical = canonicalPath(current.toFile());
            if (physical == null) {
                return;
            }
            if (physical.equals(floorPath) || physical.equals(tempPath)) {
                break;
            }
            if (!physical.startsWith(floorPath)) {
                log.debug("Not removing empty directories above {}: {} is not under {}", directory, current, floor);
                return;
            }
            emptiable.add(current);
        }
        for (final Path current : emptiable) {
            if (!isEmptyDirectory(current)) {
                return;
            }
            try {
                Files.delete(current);
            } catch (IOException e) {
                log.warn("Unable to remove the empty directory {}", current, e);
                return;
            }
        }
    }

    /**
     * Deletes the empty directories in the tree under {@code root}, deepest first, and {@code root} itself if that
     * leaves it empty. It never follows a symlink, so nothing outside the tree is touched and no link is deleted, and
     * it never deletes the temp directory. A symlinked or plain-file root is left alone. A directory that can't be read
     * or deleted is logged and skipped, and the rest of the tree is still pruned.
     *
     * @param root An input that may be a directory
     */
    private void pruneEmptyDirectories(final File root) {
        final Path start = root.toPath();
        if (Files.isSymbolicLink(start) || !Files.isDirectory(start, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        final Path tempPath = canonicalPath(tempDirectory);
        if (tempPath == null) {
            return;
        }
        try {
            // Without FOLLOW_LINKS a symlink is visited as a file, never entered.
            Files.walkFileTree(start, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult visitFileFailed(final Path file, final IOException failure) {
                    log.warn("Unable to read {} while removing empty directories under {}", file, root, failure);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(final Path dir, final IOException failure) {
                    if (failure != null) {
                        log.warn("Unable to read {} while removing empty directories under {}", dir, root, failure);
                        return FileVisitResult.CONTINUE;
                    }
                    final Path physical = canonicalPath(dir.toFile());
                    if (physical != null && !physical.equals(tempPath) && isEmptyDirectory(dir)) {
                        try {
                            Files.delete(dir);
                        } catch (IOException e) {
                            log.warn("Unable to remove the empty directory {}", dir, e);
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.warn("Unable to remove the empty directories under {}", root, e);
        }
    }

    /**
     * The directory that cleaning up after {@code file} must stop at. Under the temp directory, where uploads are
     * unpacked, that is the temp directory itself, whichever input the file came from. Elsewhere the cleanup stays
     * within what the caller passed in: a directory input may be removed once it is empty, but not its parent, and the
     * directory holding a file that was passed in directly is kept.
     *
     * @param file A file that was moved out of one of the inputs, or an input
     *
     * @return The directory the cleanup stops at, or null when a path can't be resolved
     */
    private File floorFor(final File file) {
        final Path physical = canonicalPath(file);
        final Path tempPath = canonicalPath(tempDirectory);
        if (physical == null || tempPath == null) {
            return null;
        }
        if (physical.startsWith(tempPath)) {
            return tempDirectory;
        }
        final Path path = absolute(file);
        for (final File infile : infiles) {
            final Path input = absolute(infile);
            if (path.startsWith(input) && !path.equals(input)) {
                final File parent = input.toFile().getParentFile();
                return parent != null ? parent : input.toFile();
            }
        }
        return file.getAbsoluteFile().getParentFile();
    }

    private static boolean isEmptyDirectory(final Path directory) {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (final DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            return !entries.iterator().hasNext();
        } catch (IOException e) {
            log.warn("Unable to read the directory {}", directory, e);
            return false;
        }
    }

    private static Path absolute(final File file) {
        return file.toPath().toAbsolutePath().normalize();
    }

    /**
     * The canonical (physical) path of a file, or null, logged, when it can't be resolved: callers then delete nothing.
     */
    private static Path canonicalPath(final File file) {
        if (file == null) {
            return null;
        }
        try {
            return file.getCanonicalFile().toPath();
        } catch (IOException | InvalidPathException e) {
            log.warn("Unable to resolve {}; leaving its directories in place", file, e);
            return null;
        }
    }

    /*
     * (non-Javadoc)
     * @see org.nrg.Restructurer#getSessions()
     */
    public Collection<File> getSessions() {
        return sessionDirs;
    }

    /**
     * Restructure using PATIENT_ID as the session identifier.
     *
     * @param args First argument is the pathname of the destination directory. Successive arguments are path names to
     *             be restructured.
     */
    public static void main(final String[] args) {
        final Variable[] sessionVars   = {Variable.PATIENT_ID};
        final String     sessionFormat = "%1$s";

        final File destination = new File(args[0]);
        for (int i = 1; i < args.length; i++) {
            final Restructurer r = new Restructurer(new File(args[i]), destination, sessionVars, sessionFormat);
            r.addStatusListener(new LoggerStatusReporter(Restructurer.class));
            r.run();
            System.out.println("Sessions found in " + args[i] + ": " + r.getSessions());
        }
    }
}
