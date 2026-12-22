/*
 * web: org.nrg.xnat.restlet.extensions.TriageResourcePaths
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.restlet.extensions;

import org.apache.commons.lang3.StringUtils;
import org.nrg.xdat.turbine.utils.TurbineUtils;

import java.io.File;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * Resolves the quarantined resource and file a triage request names, and decides who may read them.
 *
 * <p>A quarantined resource is a directory under {@code <project>/resources}, and its files sit under its
 * {@code files} directory, beside a {@code .manifest} that records who uploaded them. The request's path parts are
 * taken from the URL, so each is decoded here and anything that leaves the resource, or names the manifest, is
 * refused.
 */
final class TriageResourcePaths {
    static final String RESOURCES = "resources";
    static final String FILES     = "files";
    static final String MANIFEST  = ".manifest";

    private TriageResourcePaths() {
    }

    /**
     * Decodes a path part of a triage URL. The restlet hands URL attributes over XML-escaped, so they are unescaped
     * first; then percent escapes are decoded. A literal {@code +} stays a plus sign, as it does in a URL path.
     *
     * @param part the path part as the request carries it.
     *
     * @return the decoded part, or null when it is null or not a valid escape sequence.
     */
    static String decode(final String part) {
        if (part == null) {
            return null;
        }
        try {
            return URLDecoder.decode(TurbineUtils.unescapeParam(part).replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Finds the quarantined resource directory a request names.
     *
     * @param projectPath the project's triage directory.
     * @param resource    the resource name from the URL, still encoded.
     *
     * @return the resource directory, or null when the name is not a single path segment directly under the
     *         project's {@code resources} directory, or no such directory exists.
     */
    static File resourceDirectory(final String projectPath, final String resource) {
        final String name = decode(resource);
        if (StringUtils.isBlank(name) || StringUtils.containsAny(name, '/', '\\', '\0') || ".".equals(name) || "..".equals(name)) {
            return null;
        }
        try {
            final Path resources = Path.of(projectPath, RESOURCES).toRealPath();
            final Path directory = resources.resolve(name);
            if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory)) {
                return null;
            }
            final Path real = directory.toRealPath();
            return resources.equals(real.getParent()) ? real.toFile() : null;
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    /**
     * Finds a file in a quarantined resource.
     *
     * @param resourceDirectory the resource directory, as {@link #resourceDirectory(String, String)} returned it.
     * @param file              the file's path relative to the resource's {@code files} directory, still encoded.
     *                          It may name a file in a subdirectory.
     *
     * @return the file, or null when it doesn't exist, isn't a regular file, is the manifest, or resolves (through
     *         {@code ..} or a symbolic link) to anywhere outside the resource's {@code files} directory.
     */
    static File resolveFile(final File resourceDirectory, final String file) {
        final String relative = decode(file);
        if (resourceDirectory == null || StringUtils.isBlank(relative) || relative.indexOf('\0') >= 0) {
            return null;
        }
        try {
            final Path files     = resourceDirectory.toPath().resolve(FILES).toRealPath();
            final Path requested = files.resolve(relative).normalize();
            if (!requested.startsWith(files) || !Files.isRegularFile(requested)) {
                return null;
            }
            final Path real = requested.toRealPath();
            if (!real.startsWith(files) || real.equals(files) || MANIFEST.equals(real.getFileName().toString())) {
                return null;
            }
            return real.toFile();
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    /**
     * Whether a user may read a quarantined resource: one who holds the project's QuarantineReview feature may read
     * any, and anyone else only those they uploaded.
     *
     * @param username        the user asking.
     * @param canReviewProject whether the user holds QuarantineReview for the project.
     * @param uploader        the uploader the resource's manifest records, or null when it records none.
     *
     * @return whether the user may read the resource's files.
     */
    static boolean mayRead(final String username, final boolean canReviewProject, final String uploader) {
        return canReviewProject || (StringUtils.isNotBlank(username) && StringUtils.equals(username, uploader));
    }
}
