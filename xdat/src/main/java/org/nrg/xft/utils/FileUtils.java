/*
 * core: org.nrg.xft.utils.FileUtils
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */
package org.nrg.xft.utils;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.io.input.BOMInputStream;
import org.apache.commons.lang.StringEscapeUtils;
import org.apache.commons.lang3.StringUtils;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.turbine.utils.CSVUtils;
import org.nrg.xft.XFTTool;
import org.nrg.xft.exception.InvalidValueException;
import org.nrg.xft.exception.XFTInitException;
import org.springframework.util.ResourceUtils;

import java.io.*;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.annotation.Nullable;

@SuppressWarnings({"RedundantThrows", "DuplicateThrows"})
@Slf4j
public  class FileUtils {
    private static final String                  TSDIR_SECONDS_FORMAT         = "yyyyMMdd_HHmmss";
    private static final String                  TSDIR_MILLISECONDS_FORMAT    = "yyyyMMdd_HHmmssSSS";
    // SimpleDateFormat is not thread-safe, and these format timestamps for concurrent requests, so each thread keeps one.
    private static final ThreadLocal<DateFormat> TSDIR_SECONDS_FORMATTER      = ThreadLocal.withInitial(() -> new SimpleDateFormat(TSDIR_SECONDS_FORMAT));
    private static final ThreadLocal<DateFormat> TSDIR_MILLISECONDS_FORMATTER = ThreadLocal.withInitial(() -> new SimpleDateFormat(TSDIR_MILLISECONDS_FORMAT));

    public static final int LARGE_DOWNLOAD = 1000 * 1024;
    public static final int SMALL_DOWNLOAD = 8 * 1024;

    /**
     * Reads the contents of the specified file.
     *
     * @param path The path to the file to read
     *
     * @return The contents of the file
     *
     * @throws IOException When an error occurs reading the file.
     *
     * @deprecated Use methods from Apache Commons IO like <b>IOUtils.read()</b>, <b>IOUtils.readLines()</b>, or similar.
     */
    @Deprecated
    @SuppressWarnings("unused")
    public static String ReadFromFile(final String path) throws IOException {
        return ReadFromFile(new File(path));
    }

    /**
     * Reads the contents of the specified file.
     *
     * @param file The file to read
     *
     * @return The contents of the file
     *
     * @throws IOException When an error occurs reading the file.
     *
     * @deprecated Use methods from Apache Commons IO like <b>IOUtils.read()</b>, <b>IOUtils.readLines()</b>, or similar.
     */
    @Deprecated
    public static String ReadFromFile(final File file) throws IOException {
        try (final FileInputStream stream = new FileInputStream(file)) {
            final FileChannel      channel = stream.getChannel();
            final MappedByteBuffer buffer  = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size());
            return Charset.defaultCharset().decode(buffer).toString();
        }
    }

    /**
     * Writes the content to the specified file.
     *
     * @param content  The content to be written
     * @param filePath The path to the file to be written
     *
     * @deprecated Use methods from Apache Commons IO like <b>IOUtils.write()</b>, <b>IOUtils.writeLines()</b>, or similar.
     */
    @Deprecated
	public static void OutputToFile(String content, String filePath)
	{
        File             _outFile;
        FileOutputStream _outFileStream;
        PrintWriter      _outPrintWriter;

        _outFile = new File(filePath);

        if (!_outFile.getParentFile().exists()) {
            _outFile.getParentFile().mkdirs();
        }

		try
		{
            _outFileStream = new FileOutputStream(_outFile);
        }  // end try
		catch ( IOException except )
		{
            log.error("FileUtils::OutputToFile", except);
            return;
        }  // end catch
        // Instantiate and chain the PrintWriter
        _outPrintWriter = new PrintWriter(_outFileStream);

        _outPrintWriter.println(content);
        _outPrintWriter.flush();

        _outPrintWriter.close();

		try
		{
            _outFileStream.close();
		}
		catch ( IOException except )
		{
            log.error("FileUtils::OutputToFile", except);
        }
    }

    /**
     * Writes the content to the specified file, overwriting the existing content if <b>append</b> is <b>false</b> and
     * appending to the existing content if <b>append</b> is <b>true</b>.
     *
     * @param content  The content to be written
     * @param filePath The path to the file to be written
     *
     * @deprecated Use methods from Apache Commons IO like <b>IOUtils.write()</b>, <b>IOUtils.writeLines()</b>, or similar.
     */
    @Deprecated
	public static void OutputToFile(String content, String filePath,boolean append)
	{
        File             _outFile;
        FileOutputStream _outFileStream;
        PrintWriter      _outPrintWriter;

        _outFile = new File(filePath);

		try
		{
            _outFileStream = new FileOutputStream(_outFile, append);
        }  // end try
		catch ( IOException except )
		{
            log.error("FileUtils::OutputToFile", except);
            return;
        }  // end catch
        // Instantiate and chain the PrintWriter
        _outPrintWriter = new PrintWriter(_outFileStream);

        _outPrintWriter.println(content);
        _outPrintWriter.flush();

        _outPrintWriter.close();

		try
		{
            _outFileStream.close();
		}
		catch ( IOException except )
		{
            log.error("FileUtils::OutputToFile", except);
        }
    }

    public static final FileFilter isDirectory = File::isDirectory;

    /**
     * Creates a formatted timestamp for the current time using the {@link #TSDIR_MILLISECONDS_FORMAT} specification.
     *
     * @return The formatted timestamp
     */
    public static String getMsTimestamp() {
        return getMsTimestamp(new Date());
    }

    /**
     * Creates a formatted timestamp for the specified date/time using the {@link #TSDIR_MILLISECONDS_FORMAT}
     * specification.
     *
     * @param date The date to be formatted.
     *
     * @return The formatted timestamp
     */
    public static String getMsTimestamp(final Date date) {
        return TSDIR_MILLISECONDS_FORMATTER.get().format(date);
    }

    @SuppressWarnings("deprecation")
    public static String GetContents(File f)
    {
        try {
            FileInputStream in  = new FileInputStream(f);
            DataInputStream dis = new DataInputStream(in);
            StringBuilder   sb  = new StringBuilder();
            while (dis.available() !=0)
            {
                // Print file line to screen
                sb.append(dis.readLine()).append("\n");
            }

            dis.close();

            return sb.toString();
        } catch (Exception e) {
            log.error("", e);
            return "";
        }
    }

	public static void OutputToSubFolder(String folder, String file, String content) throws XFTInitException
	{
        String local = XFTTool.GetSettingsLocation() + folder + File.separator;
        File   f     = new File(local);
		if (! f.exists())
		{
            f.mkdir();
        }

        OutputToFile(content, XFTTool.GetSettingsLocation() + folder + File.separator + file);
    }

	public static boolean SearchFolderForChild(File folder, String folderName) {
		if (!folder.exists()) {
		    return false;
        }
        final String[] children = folder.list();
        return children != null && Arrays.stream(children).anyMatch(Pattern.compile(folderName).asPredicate());
    }

	public static Properties GetPropertiesFromFile(File file) throws IOException
	{
        Properties  props   = new Properties();
        InputStream propsIn = new FileInputStream(file);
        props.load(propsIn);

        return props;
    }

    public static void WriteContents(File f,OutputStream out)
    {
        try {
            FileInputStream in = new FileInputStream(f);
            while (in.available() !=0)
            {
                // Print file line to stream
                out.write(in.read());
            }

            in.close();

            out.close();
        } catch (Exception e) {
            log.error("", e);
        }
    }

    public static void OutputToFile(InputStream in,File f)
    {
        try {
            FileOutputStream out = new FileOutputStream(f);
            while (in.available() !=0)
            {
                // Print file line to stream
                out.write(in.read());
            }

            in.close();

            out.close();
        } catch (Exception e) {
            log.error("", e);
        }
    }

    public static List<Integer> getCharContent(File f)
    {
        try {
            FileInputStream in  = new FileInputStream(f);
            DataInputStream dis = new DataInputStream(in);
            List<Integer>   sb  = new ArrayList<>();
            while (dis.available() !=0)
            {
                // Print file line to screen
                sb.add(dis.read());
            }

            dis.close();

            return sb;
        } catch (Exception e) {
            log.error("", e);
            return null;
        }
    }

	public static String RemoveRootPath(String path,String rootPath)
	{
	    if (rootPath==null || rootPath.equals(""))
	    {
            return path;
        } else {

	        if (path.startsWith(rootPath))
	        {
                path = path.substring(rootPath.length());

		        if (path.startsWith("\\") || path.startsWith("/"))
		        {
                    path = path.substring(1);
                }
            }

            return path;
        }
    }

	/**
	 * Prepend root path to local path if local isn't absolute or URL-like
	 *
	 * (Updated to recognize any URL-like path as absolute)
	 *
	 * @param root      root path to prepend
	 * @param local     local path
	 * @return full path
	 */
	public static String AppendRootPath(@Nullable String root, String local)
	{
		if (StringUtils.isEmpty(root)) {
			return local;
		} else {
			if (IsAbsolutePath(local)) {
				return local;
			}
			while (local.startsWith("\\") || local.startsWith("/")) {
				local = local.substring(1);
			}
			root = FileUtils.AppendSlash(root, "");
			return root + local;
		}
	}

	/**
	 * Append trailing slash to first argument. If empty, return null
	 * @param root string to which we append the slash
	 * @return root with string appended or null
	 */
	public static String AppendSlash(@Nullable String root)
	{
    	return AppendSlash(root, null);
	}

	/**
	 * Append trailing slash to first argument. If empty, return second argument
	 * @param root string to which we append the slash
	 * @param dflt string we return if root is empty
	 * @return root with string appended or dflt
	 */
	public static String AppendSlash(@Nullable String root, @Nullable String dflt)
	{
		if (StringUtils.isEmpty(root)) {
			return dflt;
		} else {
			if (!root.endsWith("/") && !root.endsWith("\\")){
				root += File.separator;
			}
			return root;
		}
    }

	/**
	 * Is path URL-like? (*://)
	 *
	 * @param path 	path to test
	 * @return T/F
	 */
	public static boolean IsUrl(String path)
	{
		return IsUrl(path, false);
	}

	/**
	 * Is path URL-like? (*://)
	 *
	 * @param path			the path
	 * @param remoteOnly	if true, will exclude file:// paths
	 * @return T/F
	 */
	public static boolean IsUrl(String path, boolean remoteOnly)
	{
		if (remoteOnly) {
			return (path.matches("^[A-Za-z0-9]+://.*") || ResourceUtils.isUrl(path)) && !path.startsWith("file://");
		} else {
			return path.matches("^[A-Za-z0-9]+://.*") || ResourceUtils.isUrl(path);
		}
	}

	/**
	 * Is path absolute or URL-like (*://)?
	 *
	 * Updated to recognize any URL-like path as absolute, not just http, https, file, srb protocols
	 *
	 * @param path	path to test
	 * @return true if absolute or URL-like, false if local
	 */
	public static boolean IsAbsolutePath(String path)
	{
		if (IsUrl(path)) {
			return true;
		}
		if (File.separator.equals("/")) {
			return path.startsWith("/");
		} else {
			return (path.contains(":\\") || path.contains(":/"));
		}
	}
	
    public static String RemoveAbsoluteCharacters(String p) {
        if (p.contains(":\\")) {
            p = p.substring(p.indexOf(":\\") + 2);
        }

        if (p.contains(":/")) {
            p = p.substring(p.indexOf(":/") + 2);
        }

        while (p.startsWith("/")) {
            p = p.substring(1);
        }

        while (p.startsWith("\\")) {
            p = p.substring(1);
        }

        return p;
    }

    /**
     * Determines whether the given relative path, once resolved against <b>destinationDir</b>, remains a canonical
     * descendant of that directory -- e.g. a path containing {@code ../} segments or that is itself absolute may
     * resolve outside of <b>destinationDir</b> entirely.
     *
     * <p>This is typically used to validate the entry names found in an uploaded archive (zip, tar, etc.) before any
     * of the archive's contents are extracted to disk.</p>
     *
     * @param destinationDir The directory the relative path is expected to resolve within.
     * @param relativePath   The relative path to validate, e.g. an entry name taken from an archive.
     *
     * @return {@code true} if the canonical path of <b>relativePath</b>, resolved against <b>destinationDir</b>, is
     *         located within the canonical path of <b>destinationDir</b>; {@code false} if it resolves outside of
     *         the destination directory.
     *
     * @throws IOException When an error occurs resolving the canonical path of either file.
     */
    public static boolean isCanonicalPath(final File destinationDir, final String relativePath) throws IOException {
        final String destinationCanonical = destinationDir.getCanonicalPath();
        final String targetCanonical      = new File(destinationDir, relativePath).getCanonicalPath();
        return targetCanonical.equals(destinationCanonical) || targetCanonical.startsWith(destinationCanonical + File.separator);
    }

    /**
     * Tells whether a file or folder that exists can be read without reaching into any of some places.
     *
     * <p>{@link #resolveWithin(File, String)} is for a name that is joined to a folder. This is for a full path
     * that somebody else supplied, naming something on the server to read, where some places hold what that person
     * must not get at and the rest of the server doesn't matter. Paths are resolved to their real paths, which
     * follows every symbolic link and removes every <code>..</code>, and are then compared part by part, so
     * <code>/data/build2</code> is not inside <code>/data/build</code>. A folder counts as inside itself.</p>
     *
     * <ul>
     *     <li>A path that leads into an allowed folder may be read, together with anything a link inside it leads
     *     to. An allowed folder may be inside a refused one, as one project's folder is inside the folder that
     *     holds every project's.</li>
     *     <li>Otherwise the path may not be in a refused place, either where it really leads or as it is written,
     *     and a folder may not hold one: naming the folder that holds the archive would read the archive. Going by
     *     the written path as well keeps out a path through a refused folder that holds a link to somewhere
     *     else.</li>
     *     <li>Below a folder, every file and folder is judged the same way by where it really leads, so a link
     *     can't lead into a refused place either. Links are followed as a recursive listing follows them.</li>
     * </ul>
     *
     * @param file    The file or folder to test.
     * @param allowed Folders that may be read even when they are inside a refused place.
     * @param refused Folders, and single files, that may not be read. Those that don't exist are left out.
     *
     * @return <b>true</b> if the file or folder exists and nothing it leads to is in a refused place, apart from what
     *         is in an allowed folder. A path that doesn't exist, or can't be resolved, may never be read.
     */
    public static boolean isRealPathClearOf(final File file, final Collection<File> allowed, final Collection<File> refused) {
        final Path real = realPathOf(file);
        if (real == null) {
            return false;
        }
        final List<Path> allowedFolders = realFoldersOf(allowed);
        if (isWithinAny(real, allowedFolders)) {
            return true;
        }
        final List<Path> refusedPlaces = outermost(refusedPlacesOf(refused));
        final Path       written       = file.getAbsoluteFile().toPath().normalize();
        if (reachesInto(real, allowedFolders, refusedPlaces) || reachesInto(written, allowedFolders, refusedPlaces)) {
            return false;
        }
        if (!Files.isDirectory(real)) {
            return true;
        }
        final AtomicBoolean reachesRefusedPlace = new AtomicBoolean();
        try {
            Files.walkFileTree(real, EnumSet.of(FileVisitOption.FOLLOW_LINKS), Integer.MAX_VALUE, new SimpleFileVisitor<Path>() {
                @Override
                public FileVisitResult preVisitDirectory(final Path folder, final BasicFileAttributes attributes) {
                    final Path target = realPathOf(folder.toFile());
                    if (target == null || isWithinAny(target, allowedFolders)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return judge(target);
                }

                @Override
                public FileVisitResult visitFile(final Path path, final BasicFileAttributes attributes) {
                    final Path target = realPathOf(path.toFile());
                    return target == null ? FileVisitResult.CONTINUE : judge(target);
                }

                @Override
                public FileVisitResult visitFileFailed(final Path path, final IOException exception) {
                    // A loop of links, or something that can't be read: nothing gets read from there.
                    return FileVisitResult.CONTINUE;
                }

                private FileVisitResult judge(final Path target) {
                    if (reachesInto(target, allowedFolders, refusedPlaces)) {
                        reachesRefusedPlace.set(true);
                        return FileVisitResult.TERMINATE;
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return !reachesRefusedPlace.get();
    }

    /**
     * Tells whether a real path is in a refused place, or is a folder that holds one, unless it is in an allowed
     * folder.
     */
    private static boolean reachesInto(final Path real, final List<Path> allowedFolders, final List<Path> refusedPlaces) {
        if (isWithinAny(real, allowedFolders)) {
            return false;
        }
        if (isWithinAny(real, refusedPlaces)) {
            return true;
        }
        if (Files.isDirectory(real)) {
            for (final Path place : refusedPlaces) {
                if (place.startsWith(real) && !isWithinAny(place, allowedFolders)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isWithinAny(final Path real, final List<Path> places) {
        for (final Path place : places) {
            if (real.startsWith(place)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Gets each refused place that exists both as it is written and where it really leads, which differ when a
     * link is on the way. A place that leads to the root of a file system is left out: a mistake must not refuse the
     * whole server.
     */
    private static List<Path> refusedPlacesOf(final Collection<File> refused) {
        final List<Path> places = new ArrayList<>();
        if (refused != null) {
            for (final File place : refused) {
                final Path real = realPathOf(place);
                if (real != null && real.getNameCount() > 0) {
                    places.add(real);
                    places.add(place.getAbsoluteFile().toPath().normalize());
                }
            }
        }
        return places;
    }

    /**
     * Leaves out each path that is inside another one in the list, which changes nothing about what is inside any
     * of them and keeps the list short when it holds a folder for every project.
     */
    private static List<Path> outermost(final List<Path> paths) {
        final List<Path> sorted = new ArrayList<>(paths);
        sorted.sort(Comparator.comparingInt(Path::getNameCount));
        final List<Path> outermost = new ArrayList<>();
        for (final Path path : sorted) {
            if (!isWithinAny(path, outermost)) {
                outermost.add(path);
            }
        }
        return outermost;
    }

    /**
     * Resolves folders to their real paths, leaving out what isn't there, isn't a folder or can't be resolved.
     */
    private static List<Path> realFoldersOf(final Collection<File> folders) {
        final List<Path> paths = new ArrayList<>();
        if (folders != null) {
            for (final File folder : folders) {
                final Path real = realPathOf(folder);
                if (real != null && Files.isDirectory(real)) {
                    paths.add(real);
                }
            }
        }
        return paths;
    }

    @Nullable
    private static Path realPathOf(final File file) {
        if (file == null) {
            return null;
        }
        try {
            return file.toPath().toRealPath();
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /**
     * Resolves a path that came from a request against a folder, and refuses it if the result is anywhere but inside
     * that folder.
     *
     * <p>Use this wherever a name or path from a URL, a parameter or an uploaded file's name decides where a file is
     * read, written, moved or deleted. A name such as <b>../../x</b> would otherwise climb out of the folder.</p>
     *
     * <p>The path is joined to the folder the way {@link File#File(File, String)} joins it and its <b>.</b> and
     * <b>..</b> parts are taken out. The result has to be inside the folder as written. Then the longest part of it
     * that exists is resolved to its real path, following every symbolic link, and that has to be inside the
     * folder's real path too. So a link inside the folder that leads outside it is refused, wherever it is in the
     * path, and so is a link that leads to nothing, since where it leads can't be checked.</p>
     *
     * @param root         The folder the path has to stay inside.
     * @param relativePath The path from the request, relative to the folder.
     *
     * @return The file the path names, which is the folder itself or something inside it. It is the absolute path
     *         without its <b>.</b> and <b>..</b> parts, which is the path that was checked.
     *
     * @throws UnsafePathException When the path is null, holds a NUL character, or resolves outside the folder.
     */
    public static File resolveWithin(final File root, final String relativePath) throws UnsafePathException {
        if (relativePath == null || relativePath.indexOf('\0') >= 0) {
            throw new UnsafePathException("The path is not valid.");
        }
        final Path folder;
        final Path path;
        try {
            folder = root.getAbsoluteFile().toPath().normalize();
            path = new File(root, relativePath).getAbsoluteFile().toPath().normalize();
        } catch (InvalidPathException e) {
            throw new UnsafePathException("The path is not valid.");
        }
        if (!path.startsWith(folder)) {
            throw new UnsafePathException("The path leads outside of the folder it has to stay in.");
        }
        try {
            if (!realPathOfExistingPart(path).startsWith(realPathOfExistingPart(folder))) {
                throw new UnsafePathException("The path leads outside of the folder it has to stay in.");
            }
        } catch (IOException e) {
            throw new UnsafePathException("The path could not be resolved.");
        }
        return path.toFile();
    }

    /**
     * Gets where a path without <b>.</b> or <b>..</b> parts really leads: the real path of the longest part of it
     * that exists, with the rest added on. That part is found without following a link at its end, and then the link
     * is followed, so a link that leads to nothing can't be resolved.
     */
    private static Path realPathOfExistingPart(final Path path) throws IOException {
        Path existing = path;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) {
            existing = existing.getParent();
        }
        return existing == null ? path : existing.toRealPath().resolve(existing.relativize(path));
    }

    /**
     * Resolves a path that a catalog file gives for one of its entries against the catalog's folder, and refuses it if,
     * as written, it climbs out of that folder.
     *
     * <p>Unlike {@link #resolveWithin(File, String)} this does not follow symbolic links: a site or a pipeline may keep a
     * resource's files on other storage and link them into the resource folder, and those files are served as before.
     * The path itself may not leave the folder through <b>..</b> parts. It is joined to the folder the way
     * {@link File#File(File, String)} joins it, so a path that starts with a slash still names something inside the
     * folder.</p>
     *
     * @param root         The catalog's folder.
     * @param relativePath The path from the catalog entry.
     *
     * @return The file the path names, which is the folder itself or something inside it.
     *
     * @throws UnsafePathException When the path is null, holds a NUL character, or climbs out of the folder.
     */
    public static File resolveWithinAsWritten(final File root, final String relativePath) throws UnsafePathException {
        if (relativePath == null || relativePath.indexOf('\0') >= 0) {
            throw new UnsafePathException("The path is not valid.");
        }
        final File file = new File(root, relativePath);
        try {
            final java.nio.file.Path folder = root.toPath().toAbsolutePath().normalize();
            if (!file.toPath().toAbsolutePath().normalize().startsWith(folder)) {
                throw new UnsafePathException("The path leads outside of the folder it has to stay in.");
            }
        } catch (java.nio.file.InvalidPathException e) {
            throw new UnsafePathException("The path is not valid.");
        }
        return file;
    }

    /**
     * Clears the executable permission bit (for owner, group, and other) on the given file, if the underlying file
     * system supports it. Intended for files extracted from an archive (zip/tar/etc.): the extracted copy should not
     * carry over any executable permission recorded in the archive's own metadata. Never call this on a directory --
     * clearing its execute bit would make it untraversable.
     *
     * @param file The (regular) file to strip the executable permission from.
     */
    public static void clearExecutable(final File file) {
        if (!file.setExecutable(false, false)) {
            log.warn("Unable to clear the executable permission on {} (the file system may not support permission bits, or the process may lack permission to change them).", file.getAbsolutePath());
        }
    }

	public static File CreateTempFolder(String prefix,File directory) throws IOException
	{
        File tempFile = File.createTempFile(prefix, "", directory);
	    if (!tempFile.delete())
            throw new IOException();
	    if (!tempFile.mkdir())
            throw new IOException();
        return tempFile;
    }

    /**
     * Reads the contents of the specified file and returns the contents in a list of strings.
     *
     * @param file The file to be read.
     *
     * @return A list of strings (one string for each line in the file)
     */
    public static List<String> FileLinesToArrayList(final File file) throws FileNotFoundException, IOException {
        // BOMInputStream detects byte-order marks in encoded text and removes them to return plain text.
        try (final InputStream input = new BOMInputStream(new FileInputStream(file))) {
            return IOUtils.readLines(input, Charset.defaultCharset());
        }
    }


    public static List<List<String>> CSVFileToArrayList(final File file) throws FileNotFoundException, IOException {
        return FileLinesToArrayList(file).stream().map(XftStringUtils::CommaDelimitedStringToArrayList).collect(Collectors.toList());
    }

    /**
     * Reads the contents of the specified file and returns the contents in a list of rows and columns.
     *
     * @param file The file to be read.
     *
     * @return A list rows and columns of strings (one string for each column in the file)
     */
    public static List<List<String>> csvFileToArrayListUsingApacheCommons(final File file) throws FileNotFoundException, IOException {
        try (final Reader in = new FileReader(file)) {
            return StreamSupport.stream(CSVUtils.DEFAULT_FORMAT.parse(in).spliterator(), false)
                    .map(CSVRecord::toList)
                    .collect(Collectors.toList());
        }
    }

    public static int CountFiles(File src, boolean stopAt1) {
        if (!src.isDirectory()) {
            return 1;
        }
        if (stopAt1) {
            return HasFiles(src) ? 1 : 0;
        }
        int count = 0;
        try (Stream<Path> stream = Files.walk(src.toPath())) {
            count += stream
                .filter(file -> !Files.isDirectory(file))
                .count();
        } catch (IOException e) {
            // Don't throw checked exceptions to match previous signature
            throw new RuntimeException(e);
        }
        return count;
    }

    public static boolean HasFiles(File src) {
        if (!src.isDirectory()) {
            return true;
        }
        try (final Stream<Path> stream = Files.walk(src.toPath())) {
            return stream.anyMatch(file -> !Files.isDirectory(file));
        } catch (IOException e) {
            // Don't throw checked exceptions to match previous signature
            throw new RuntimeException(e);
        }
    }

    /**
     * Return a List of duplicate Files
     *
     * @param src
     * @param dest
     * @param filter
     *
     * @return Returns a list of the files that match in the specified files/directories
     *
     * @throws FileNotFoundException
     * @throws IOException
     */
    public static List<File> CompareDirectories(File src, File dest, FileFilter filter) throws FileNotFoundException, IOException {
        final List<File> match = new ArrayList<>();
        final File[]     files = src.listFiles();
        if (files != null) {
            for (final File f : files) {
                final File dF = (new File(dest, f.getName()));
                if (f.isDirectory())
                {
                    match.addAll(CompareDirectories(f, dF, filter));
                } else if (filter == null || filter.accept(src)) {
                    if (dF.exists()) {
                        match.add(dF);
                    }
                }
            }
        }
        return match;
    }


    /**
     * Return the first duplicate File found
     *
     * @param source      The source to check for files.
     * @param destination The destination to check for files.
     * @param filter      The filter to apply when checking for files (may be null).
     *
     * @return Returns the first file that matches in the specified files/directories
     */
    public static File FindFirstMatch(final File source, final File destination, final FileFilter filter){
        final Path sourcePath = source.toPath();
        final Path destPath = destination.toPath();
        try (Stream<Path> entries = Files.walk(sourcePath)) {
            Path path = entries.filter(file -> !Files.isDirectory(file) &&
                    (filter == null || filter.accept(file.toFile())) &&
                    Files.exists(destPath.resolve(sourcePath.relativize(file))))
                    .findFirst().orElse(null);
            return path != null ? path.toFile() : null;
        } catch (IOException e) {
            // Don't throw checked exceptions to match previous signature
            throw new RuntimeException(e);
        }
    }

    public static void CopyDir(File src, File dest, boolean overwrite) throws FileNotFoundException, IOException {
        CopyDir(src, dest, overwrite, null);
    }

    public static void CopyDir(File src, File dest, boolean overwrite, FileFilter filter) throws FileNotFoundException, IOException {
        if (!overwrite) {
            final File match = FindFirstMatch(src, dest, filter);
            if (match != null) {
                throw new IOException(match.getName() + " already exists.");
            }
        }

        CopyDirImpl(src, dest, overwrite, filter);
    }

    private static void CopyDirImpl(File src, File dest, boolean overwrite, FileFilter filter) throws FileNotFoundException, IOException {
	    if (!dest.exists())
	    {
            dest.mkdirs();
        }

        final File[] files = src.listFiles();
        if (files != null) {
            for (final File file : files) {
                final File dChild = new File(dest, file.getName());
                if (filter == null || filter.accept(dChild)) {
                    if (file.isDirectory()) {
                        CopyDirImpl(file, dChild, overwrite, filter);
                    } else {
                        CopyFile(file, dChild, overwrite);
                    }
                }
            }
        }
    }

    public static void CopyFile(File src, File dest, boolean overwrite) throws FileNotFoundException, IOException {
        if (dest.exists() && !overwrite) {
            return;
        }

        org.apache.commons.io.FileUtils.copyFile(src, dest);
    }

    public static void MoveDir(File src, File dest, boolean overwrite) throws FileNotFoundException, IOException {
        MoveDir(src, dest, overwrite, null);
    }

    public static void MoveDir(File src, File dest, boolean overwrite, FileFilter filter) throws FileNotFoundException, IOException {
        MoveDir(src, dest, overwrite, filter, new DefaultFileHandler());
    }

    public static void MoveDir(File src, File dest, boolean overwrite, FileFilter filter, FileHandlerI handler) throws FileNotFoundException, IOException {
        if (!overwrite) {
            final File match = FindFirstMatch(src, dest, filter);
            if (match != null) {
                throw new IOException(match.getName() + " already exists.");
            }
        }

        MoveDirImpl(src, dest, overwrite, filter, handler);
    }

    private static void MoveDirImpl(final File src, final File dest, final boolean overwrite, final FileFilter filter, final FileHandlerI handler) throws FileNotFoundException, IOException {
        boolean moved = false;

        if (!dest.exists()) {
            try {
                moved = src.renameTo(dest);
            } catch (Throwable e) {
                log.error("", e);
            }
        }

        if (!moved) {
            if (!dest.exists()) {
                if (!dest.mkdirs() && !dest.exists()) {
                    log.error("Failed to create the destination folder {} when trying to move \"{}\" to \"{}\". This isn't an exception, so I don't know what went wrong, but probably more stuff will fail later.", dest.getAbsolutePath(), src.getAbsolutePath(), dest.getAbsolutePath());
                }
            }
            if (src != null && src.exists()) {
                final File[] files = src.listFiles();
                if (files != null) {
                    for (final File file : files) {
                        final File dChild = new File(dest, file.getName());
                        if (filter == null || filter.accept(dChild)) {
                            if (file.isDirectory()) {
                                MoveDirImpl(file, dChild, overwrite, filter, handler);
                            } else {
                                try {
                                    MoveFile(file, dChild, overwrite, handler);
                                } catch (FileNotFoundException e) {
                                    log.warn("", e);
                                }
                            }
                        }
                    }
                }

                final File[] recheck = src.listFiles();
                if (recheck == null || recheck.length == 0) {
                    src.delete();
                }
            }
        }
    }

    public static void MoveFile(File src, File dest, boolean overwrite, boolean deleteDIR, FileHandlerI handler) throws FileNotFoundException, IOException {
        boolean moved = false;

        if (!src.exists()) {
            throw new FileNotFoundException(src.getAbsolutePath());
        }

        if (!dest.exists()) {
            try {
                final File destDir = dest.getParentFile();
                if (!destDir.mkdirs() && !destDir.exists()) {
                    log.error("Failed to create the destination folder {} when trying to move \"{}\" to \"{}\". This isn't an exception, so I don't know what went wrong, but probably more stuff will fail later.", destDir.getAbsolutePath(), src.getAbsolutePath(), dest.getAbsolutePath());
                } else {
                    moved = src.renameTo(dest);
                }
            } catch (Throwable e) {
                log.error("", e);
            }
        } else if (!overwrite) {
            return;
        } else {
            if (handler != null) {
                handler.handle(dest);
            } else {
                dest.delete();
            }
        }

        if (!moved) {
            if (dest.exists()) {
                org.apache.commons.io.FileUtils.forceDelete(dest);
            }
            org.apache.commons.io.FileUtils.moveFile(src, dest);
        }

        if (deleteDIR) {
            CleanEmptyDirectories(src.getParentFile());
        }
    }

    public static void MoveFile(File src, File dest, boolean overwrite, boolean deleteDIR) throws FileNotFoundException, IOException {
        MoveFile(src, dest, overwrite, deleteDIR, null);
    }

    public static void MoveFile(File src, File dest, boolean overwrite, FileHandlerI handler) throws FileNotFoundException, IOException {
        MoveFile(src, dest, overwrite, false, handler);
    }

    public static void MoveFile(File src, File dest, boolean overwrite) throws FileNotFoundException, IOException {
        MoveFile(src, dest, overwrite, false, null);
    }

    public interface FileHandlerI {
        boolean handle(File f);
    }

    public static class DefaultFileHandler implements FileHandlerI {
        public boolean handle(File f) {
            return f.delete();
        }
    }

    public static void CleanEmptyDirectories(File level1) throws FileNotFoundException, IOException {
		if(!level1.isDirectory())return;
		if(FileUtils.HasFiles(level1))return;
        File level2 = null;
        File level3 = null;

        if (level1.getParentFile() != null) {
			if(!FileUtils.HasFiles(level1.getParentFile()))
                level2 = level1.getParentFile();
            }

        if (level2 != null && level2.getParentFile() != null) {
			if(!FileUtils.HasFiles(level2.getParentFile()))
                level3 = level2.getParentFile();
            }

        if (level3 != null && level3.getParentFile() != null) {
            if (!FileUtils.HasFiles(level3.getParentFile())) {
                FileUtils.DeleteFile(level3.getParentFile());
                return;
            }
        }

        if (level2 != null && level2.getParentFile() != null) {
            if (!FileUtils.HasFiles(level2.getParentFile())) {
                FileUtils.DeleteFile(level2.getParentFile());
                return;
            }
        }

        if (level1.getParentFile() != null) {
            if (!FileUtils.HasFiles(level1.getParentFile())) {
                FileUtils.DeleteFile(level1.getParentFile());
                return;
            }
        }

        if (!FileUtils.HasFiles(level1)) {
            FileUtils.DeleteFile(level1);
        }
    }

    /**
     * Populates list of files which do not match.
     *
     * @param src
     * @param dest
     *
     * @return Returns a list of String messages about mismatches between the specified files/directories
     *
     * @throws FileNotFoundException
     * @throws IOException
     */
    public static List<String> CompareFile(File src, File dest) throws FileNotFoundException, IOException {
        return CompareFile(src, dest, null);
    }

    /**
     * Populates list of files which do not match.
     *
     * @param src
     * @param dest
     *
     * @return Returns a list of String messages about mismatches between the specified files/directories
     *
     * @throws FileNotFoundException
     * @throws IOException
     */
    public static List<String> CompareFile(File src, File dest, List<String> al) throws FileNotFoundException, IOException {
        if (al == null) {
            al = new ArrayList<>();
        }
        if (src.exists() && dest.exists()) {

            if (src.isDirectory() && dest.isDirectory()) {
                final File[] files = src.listFiles();
                if (files != null) {
                    for (final File file : files) {
                        String file_name = file.getName();
                        String destPath  = dest.getAbsolutePath();
                        if (!destPath.endsWith(File.separator)) {
                            destPath += File.separator;
                        }
                        CompareFile(file, new File(destPath + file_name), al);
                    }
                }
            } else if (src.isDirectory()) {
                al.add(dest.getCanonicalPath() + ": Is a file");
            } else if (dest.isDirectory()) {
                al.add(dest.getCanonicalPath() + ": Is a directory");
            } else {
                if (src.length() != dest.length()) {
                    al.add(dest.getCanonicalPath() + ": Size mismatch " + src.length() + ":" + dest.length());
                }
            }
        } else {
            if (!src.exists() && !dest.exists())
            {

            } else if (!src.exists()) {
                al.add(dest.getAbsolutePath() + ": extra file");
            } else {
                al.add(dest.getAbsolutePath() + ": does not exist");
            }
        }

        return al;
    }

    public static void GUnzipFiles(final File file) throws FileNotFoundException, IOException {
        if (!file.exists()) {
            throw new FileNotFoundException(file.getAbsolutePath());
        }
        if (file.isDirectory()) {
            final File[] files = file.listFiles();
            if (files != null) {
                for (final File child : files) {
                    GUnzipFiles(child);
                }
            }
        } else if (file.getName().endsWith(".gz")) {
            try (final InputStream in = new GZIPInputStream(new FileInputStream(file));
                 final FileOutputStream out = new FileOutputStream(new File(file.getParent(), FilenameUtils.removeExtension(file.getName())))) {
                IOUtils.copy(in, out);
            }
            file.delete();
        }
    }

    public static void GZIPFiles(final File file) throws java.io.FileNotFoundException, java.io.IOException {
        if (!file.exists()) {
            throw new FileNotFoundException(file.getAbsolutePath());
        }
        if (file.isDirectory()) {
            final File[] files = file.listFiles();
            if (files != null) {
                for (final File child : files) {
                    GZIPFiles(child);
                }
            }
        } else if (!file.getName().endsWith(".gz")) {
            try (final FileInputStream in = new java.io.FileInputStream(file);
                 final GZIPOutputStream out = new GZIPOutputStream(new FileOutputStream(new File(file.getParent(), file.getName() + ".gz")))) {
                IOUtils.copy(in, out);
            }
            file.delete();
        }
    }

    public static void DeleteFile(final File file) {
        log.debug("Got request to delete file {}", file);
        if (!org.apache.commons.io.FileUtils.deleteQuietly(file)) {
            logFailedToDelete(file);
        }
    }

    public static String renameWTimestamp(final String name) {
        return renameWTimestamp(name, new Date());
    }

    public static String renameWTimestamp(final String name, final Date date) {
        return name + "_" + getMsTimestamp(date);
    }

    public static String getTimestamp(final Date date) {
        return TSDIR_SECONDS_FORMATTER.get().format(date);
    }

    public static String BuildRootHistoryPath() {
        // XDAT.getSiteConfigPreferences() throws an uncaught NullPointerException if Spring isn't fully up (e.g.
        // running outside the web application entirely, as in unit tests, or during startup) -- fall back to the
        // JVM's default temp directory in that case, the same way ZipUtils#getXnatCachePath does, rather than
        // letting a routine overwrite-during-extraction call blow up with an unrelated NPE.
        String cache = null;
        try {
            cache = XDAT.getSiteConfigPreferences().getCachePath();
        } catch (final Exception e) {
            log.debug("Unable to determine the XNAT cache path (the site configuration may not be available yet); falling back to the default temp directory for the history root.", e);
        }
        if (StringUtils.isBlank(cache)) {
            cache = System.getProperty("java.io.tmpdir", "/tmp");
        }
        return StringUtils.appendIfMissing(cache, File.separator) + ".history/";
    }

    public static File BuildHistoryParentFile(File f) {
        return new File(AppendSlash(BuildRootHistoryPath()) + AppendSlash(RemoveAbsoluteCharacters(f.getParentFile().getAbsolutePath())));
    }

    public static File BuildHistoryFile(final File f, String timestamp) throws FileNotFoundException, IOException {
        return new File(BuildHistoryParentFile(f), (StringUtils.isBlank(timestamp) ? "" : AppendSlash(timestamp)) + f.getName());
    }

    public static File MoveToHistory(final File file, final String timestamp) throws FileNotFoundException, IOException {
        final File dest = BuildHistoryFile(file, timestamp);
		if(file.isDirectory()) {
            FileUtils.MoveDir(file, dest, true);
        } else {
            FileUtils.MoveFile(file, dest, true);
        }
        return dest;
    }

    public static File CopyToHistory(final File f, String timestamp) throws FileNotFoundException, IOException {
        final File dest = BuildHistoryFile(f, timestamp);

		if(f.isDirectory())
            FileUtils.CopyDir(f, dest, true);
		else
            FileUtils.CopyFile(f, dest, true);

        return dest;
    }

    public static void MoveToCache(final File file) throws FileNotFoundException, IOException {
        MoveToCache(file, null);
    }

    public static void MoveToCache(final File file, final String timestamp) throws FileNotFoundException, IOException {
        if (XDAT.getBoolSiteConfigurationProperty("backupDeletedToCache", false)) {
            final Path   cacheRoot   = Path.of(StringUtils.defaultIfBlank(XDAT.getSiteConfigPreferences().getCachePath(), "/cache"), "DELETED");
            final Path   filePath    = file.toPath().toAbsolutePath();
            final Path   subpath     = filePath.getRoot().relativize(filePath);
            final Path   destination = (StringUtils.isNotBlank(timestamp) ? cacheRoot.resolve(timestamp.replace("_", "/")) : getUniqueCacheFolder(cacheRoot, getMsTimestamp())).resolve(subpath);
            if (file.isDirectory()) {
                FileUtils.MoveDir(file, destination.toFile(), true);
            } else {
                FileUtils.MoveFile(file, destination.toFile(), true);
            }
        } else if (file.isDirectory()) {
            org.apache.commons.io.FileUtils.deleteDirectory(file);
        } else {
            file.delete();
        }
    }

    public static String RelativizePath(File parent, File child) {
        if (child.getAbsolutePath().startsWith(parent.getAbsolutePath())) {
            return child.getAbsolutePath().substring(parent.getAbsolutePath().length() + 1);
        }

        final StringBuilder path = new StringBuilder(child.getName());
        File temp = child;
        while (temp.getParentFile() != null) {
            if (temp.getParentFile().getName().equals(parent.getName())) {
                break;
            } else {
                temp = temp.getParentFile();
                path.insert(0, temp.getName() + "/");
            }
        }
        return path.toString();
    }

    public static void ValidateUriAgainstRoot(String s1, String root, String message) throws InvalidValueException {
        final URI rootU;
        try {
            rootU = new URI(root);
        } catch (URISyntaxException e) {
            log.error("The archive path is not a valid URI: " + root, e);
            return;
        }

        if (s1.contains("\\")) {
            s1 = s1.replace('\\', '/');
        }

        log.debug("Validating URI \"{}\" against root URI \"{}\"", s1, rootU);
        ValidateUriAgainstRoot(s1, rootU, message);

        if (FileUtils.IsAbsolutePath(s1)) {
            try {
                new URI(s1).normalize();
            } catch (URISyntaxException e) {
                log.error("Expected Path: " + s1);
                log.error("Current Path: " + root);
                log.error("", e);
                throw new InvalidValueException("Invalid URI: " + s1 + "\nCheck for occurrences of non-standard characters.");
            }
        }
    }

    public static void ValidateUriAgainstRoot(String s1, URI root, String message) throws InvalidValueException {
        URI u;
        if (FileUtils.IsAbsolutePath(s1)) {
            try {
                u = new URI(s1).normalize();
            } catch (URISyntaxException e) {
                log.error("", e);
                throw new InvalidValueException("Invalid URI: " + s1 + "\nCheck for occurrences of non-standard characters.");
            }

            final URI rootU = root.normalize();
            log.debug("Validating URI \"{}\" against root URI \"{}\"", u, rootU);
            final URI relativized = rootU.relativize(u);
            if (relativized.equals(u)) {
                log.error("Testing URI \"{}\" against normalized root URI \"{}\" gives relative path from root is \"{}\", apparently that's not good enough", u, rootU, relativized);
                throw new InvalidValueException(message);
            }
        }
    }

    public static void deleteQuietly(File src) {
        if (src.exists()) {
            org.apache.commons.io.FileUtils.deleteQuietly(src);
        }
    }

    public static void deleteDirQuietly(File s) {
        if (s.exists()) {
            try {
                org.apache.commons.io.FileUtils.deleteDirectory(s);
            } catch (IOException ignored) {
            }
        }
    }

    /**
     * Creates a function that maps files from the root folder specified in <pre>origin</pre> to the root folder specified
     * in <pre>destination</pre>. Any files that aren't located under <pre>origin</pre> are not modified. This method
     * converts the incoming file parameters to paths then uses {@link #fileRootMapper(Path, Path)} to generate the
     * function.
     *
     * @param origin      The origin root folder.
     * @param destination The destination root folder.
     *
     * @return A function that can be used to map a stream of files from one root folder to another.
     * @see #fileRootMapper(Path, Path)
     */
    public static Function<File, File> fileRootMapper(final File origin, final File destination) {
        return fileRootMapper(origin.toPath(), destination.toPath());
    }

    /**
     * Creates a function that maps files from the root folder specified in <pre>origin</pre> to the root folder specified
     * in <pre>destination</pre>. Any files that aren't located under <pre>origin</pre> are not modified.
     *
     * @param origin      The origin root folder.
     * @param destination The destination root folder.
     *
     * @return A function that can be used to map a stream of files from one root folder to another.
     * @see #fileRootMapper(Path, Path)
     */
    public static Function<File, File> fileRootMapper(final Path origin, final Path destination) {
        return path -> path.toPath().startsWith(origin) ? destination.resolve(origin.relativize(path.toPath())).toFile() : path;
    }

    /**
     * Creates a function that maps files from the root folder specified in <pre>origin</pre> to the root folder specified
     * in <pre>destination</pre>. Any files that aren't located under <pre>origin</pre> are not modified. This method
     * converts the incoming file parameters to paths then uses {@link #fileRootMapper(Path, Path)} to generate the
     * function.
     *
     * @param origin      The origin root folder.
     * @param destination The destination root folder.
     *
     * @return A function that can be used to map a stream of files from one root folder to another.
     * @see #fileRootMapper(Path, Path)
     */
    public static Function<Path, Path> pathRootMapper(final File origin, final File destination) {
        return pathRootMapper(origin.toPath(), destination.toPath());
    }

    /**
     * Creates a function that maps files from the root folder specified in <pre>origin</pre> to the root folder specified
     * in <pre>destination</pre>. Any files that aren't located under <pre>origin</pre> are not modified.
     *
     * @param origin      The origin root folder.
     * @param destination The destination root folder.
     *
     * @return A function that can be used to map a stream of files from one root folder to another.
     * @see #fileRootMapper(Path, Path)
     */
    public static Function<Path, Path> pathRootMapper(final Path origin, final Path destination) {
        return path -> path.startsWith(origin) ? destination.resolve(origin.relativize(path)) : path;
    }

    private static void logFailedToDelete(final File f) {
        if (log.isDebugEnabled()) {
            final StringBuilder       buffer = new StringBuilder("Failed to delete: ").append(f.getAbsolutePath()).append("\n");
            final StackTraceElement[] layers = Thread.currentThread().getStackTrace();
            for (final StackTraceElement layer : layers) {
                final String present = layer.toString();
                // Filter out the getStackTrace call and call to this method...
                if (!present.contains("getStackTrace") && !present.contains("logFailedToDelete")) {
                    buffer.append("   at ").append(layer).append("\n");
                }
            }
            log.warn(buffer.toString());
        } else {
            log.warn("Failed to delete: {}", f.getAbsolutePath());
        }
    }

    private static Path getUniqueCacheFolder(final Path root, final String timestamp) {
        final String converted = timestamp.replace("_", "/");
        final Path defaultFolder = root.resolve(converted);
        if (!defaultFolder.toFile().exists()) {
            return defaultFolder;
        }
        final AtomicInteger index = new AtomicInteger(1);
        while (true) {
            final Path indexed = root.resolve(converted + "-" + index.getAndIncrement());
            if (!indexed.toFile().exists()) {
                return indexed;
            }
        }
    }
}
