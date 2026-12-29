/*
 * web: org.nrg.xnat.services.validation.UploadValidationService
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.services.validation;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FilenameUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.tika.config.TikaConfig;
import org.apache.tika.detect.Detector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.mime.MediaType;
import org.nrg.xnat.preferences.UploadValidationPreferences;
import org.nrg.xnat.preferences.UploadValidationPreferences.FilesWithoutExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Checks a file uploaded to a resource before XNAT stores it, following {@link UploadValidationPreferences}:
 *
 * <ul>
 *     <li>The file's extension must be on the allowlist. A file with no extension follows
 *     {@link UploadValidationPreferences#getFilesWithoutExtension()} instead.</li>
 *     <li>The content type the client declared for the file, when it declared a specific one, must be on the
 *     allowlist.</li>
 *     <li>When the file is inspected, the content type found from its bytes must be on the allowlist. Content whose
 *     type can't be identified, as with many raw imaging formats, passes: inspection refuses content it recognizes
 *     as a type that isn't allowed, such as an executable or a script, whatever the file is called.</li>
 * </ul>
 *
 * Inspection uses the file name as a hint, so a document gets its specific type rather than that of its container,
 * but the file's bytes win when they disagree with the name.
 */
@Service
@Slf4j
public class UploadValidationService {
    /**
     * Declared content types that say nothing about the file: clients send these when they don't know the type, or
     * for the request as a whole rather than the file.
     */
    private static final Set<String> UNINFORMATIVE_CONTENT_TYPES = Set.of("application/octet-stream", "application/x-www-form-urlencoded",
                                                                          "multipart/form-data", "*/*", "application/*", "text/*");

    /** The type inspection finds for content it can't identify. */
    private static final String UNIDENTIFIED_CONTENT_TYPE = MediaType.OCTET_STREAM.toString();

    /**
     * The settings for one check.
     *
     * @param enabled               Whether uploads are validated at all.
     * @param inspectHeaders        Whether every file's content is inspected.
     * @param allowedExtensions     Extensions accepted, without the leading dot.
     * @param allowedContentTypes   Content types accepted. An entry can be <code>type/*</code>, or <code>*</code> for
     *                              every type.
     * @param filesWithoutExtension What happens to a file with no extension.
     */
    public record Settings(boolean enabled, boolean inspectHeaders, Collection<String> allowedExtensions,
                           Collection<String> allowedContentTypes, FilesWithoutExtension filesWithoutExtension) {
        public Settings {
            allowedExtensions = normalize(allowedExtensions, true);
            allowedContentTypes = normalize(allowedContentTypes, false);
            filesWithoutExtension = Objects.requireNonNullElse(filesWithoutExtension, FilesWithoutExtension.ALLOW);
        }

        private static Set<String> normalize(final Collection<String> entries, final boolean extensions) {
            if (entries == null) {
                return Set.of();
            }
            return entries.stream()
                          .filter(StringUtils::isNotBlank)
                          .map(entry -> entry.trim().toLowerCase(Locale.ROOT))
                          .map(entry -> extensions ? StringUtils.removeStart(entry, ".") : entry)
                          .collect(Collectors.toUnmodifiableSet());
        }
    }

    @Autowired
    public UploadValidationService(final UploadValidationPreferences preferences) {
        _preferences = preferences;
    }

    /**
     * Checks an uploaded file against the current upload validation preferences.
     *
     * @param fileName            The file's name as uploaded. Only the last part of a path is used.
     * @param declaredContentType The content type the client declared for the file, or null when it declared none,
     *                            as for a file taken out of an uploaded archive.
     * @param file                The uploaded file, already written to a staging location.
     *
     * @throws UploadRejectedException When the file fails a check.
     */
    public void validate(final String fileName, @Nullable final String declaredContentType, final Path file) throws UploadRejectedException {
        validate(currentSettings(), fileName, declaredContentType, file);
    }

    /**
     * Gets whether uploads are validated at all, so a caller can skip work it only does for validation.
     *
     * @return Whether upload validation is enabled.
     */
    public boolean isEnabled() {
        return _preferences.getUploadValidationEnabled();
    }

    /**
     * Checks an uploaded file against the given settings.
     *
     * @param settings            The settings to check against.
     * @param fileName            The file's name as uploaded. Only the last part of a path is used.
     * @param declaredContentType The content type the client declared for the file, or null when it declared none.
     * @param file                The uploaded file, already written to a staging location.
     *
     * @throws UploadRejectedException When the file fails a check.
     */
    public static void validate(final Settings settings, final String fileName, @Nullable final String declaredContentType, final Path file) throws UploadRejectedException {
        if (!settings.enabled()) {
            return;
        }

        final String name = StringUtils.defaultString(FilenameUtils.getName(fileName));
        final String lower = name.toLowerCase(Locale.ROOT);

        final boolean inspect;
        if (hasExtension(lower)) {
            if (settings.allowedExtensions().stream().noneMatch(extension -> lower.endsWith("." + extension))) {
                throw new UploadRejectedException(name, "The file \"" + name + "\" was not stored: files ending in ." + StringUtils.substringAfterLast(lower, ".") + " are not allowed.");
            }
            inspect = settings.inspectHeaders();
        } else {
            inspect = switch (settings.filesWithoutExtension()) {
                case DENY -> throw new UploadRejectedException(name, "The file \"" + name + "\" was not stored: files without an extension are not allowed.");
                case INSPECT -> true;
                case ALLOW -> settings.inspectHeaders();
            };
        }

        final String declared = baseType(declaredContentType);
        if (declared != null && !UNINFORMATIVE_CONTENT_TYPES.contains(declared) && !isAllowedContentType(settings, declared)) {
            throw new UploadRejectedException(name, "The file \"" + name + "\" was not stored: it was sent as " + declared + ", which is not allowed.");
        }

        if (inspect) {
            final String detected = detect(name, file);
            if (!UNIDENTIFIED_CONTENT_TYPE.equals(detected) && !isAllowedContentType(settings, detected)) {
                throw new UploadRejectedException(name, "The file \"" + name + "\" was not stored: its content is " + detected + ", which is not allowed.");
            }
        }
    }

    /**
     * Gets whether a lower-case file name has an extension. A name ending in a part that's only digits, like a DICOM
     * UID, has none. A name ending in a dot has an empty extension, which no allowlist entry matches.
     */
    static boolean hasExtension(final String lower) {
        final int dot = lower.lastIndexOf('.');
        if (dot < 0) {
            return false;
        }
        final String last = lower.substring(dot + 1);
        return last.isEmpty() || !StringUtils.isNumeric(last);
    }

    private static boolean isAllowedContentType(final Settings settings, final String type) {
        final Collection<String> allowed = settings.allowedContentTypes();
        return allowed.contains("*") || allowed.contains(type) || allowed.contains(StringUtils.substringBefore(type, "/") + "/*");
    }

    /** Gets the lower-case type and subtype of a content type, without parameters such as charset, or null if there's none. */
    @Nullable
    private static String baseType(@Nullable final String contentType) {
        final String base = StringUtils.trimToNull(StringUtils.substringBefore(contentType, ";"));
        return base == null ? null : base.toLowerCase(Locale.ROOT);
    }

    private static String detect(final String name, final Path file) throws UploadRejectedException {
        final Metadata metadata = new Metadata();
        metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, name);
        try (final TikaInputStream input = TikaInputStream.get(file)) {
            return Objects.requireNonNullElse(baseType(DETECTOR.detect(input, metadata).toString()), UNIDENTIFIED_CONTENT_TYPE);
        } catch (IOException e) {
            log.warn("Couldn't read the uploaded file {} at {} to inspect its content", name, file, e);
            throw new UploadRejectedException(name, "The file \"" + name + "\" was not stored: its content could not be inspected.");
        }
    }

    private Settings currentSettings() {
        final List<String> extensions = _preferences.getAllowedFileExtensions();
        final List<String> contentTypes = _preferences.getAllowedContentTypes();
        return new Settings(_preferences.getUploadValidationEnabled(), _preferences.getFileHeaderInspectionEnabled(), extensions, contentTypes, _preferences.getFilesWithoutExtension());
    }

    private static final Detector DETECTOR = TikaConfig.getDefaultConfig().getDetector();

    private final UploadValidationPreferences _preferences;
}
