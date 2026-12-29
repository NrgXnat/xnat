/*
 * web: org.nrg.xnat.preferences.UploadValidationPreferences
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.preferences;

import lombok.extern.slf4j.Slf4j;
import org.nrg.framework.annotations.XnatMixIn;
import org.nrg.framework.beans.ProxiedBeanMixIn;
import org.nrg.framework.configuration.ConfigPaths;
import org.nrg.framework.services.NrgEventServiceI;
import org.nrg.framework.utilities.OrderedProperties;
import org.nrg.prefs.annotations.NrgPreference;
import org.nrg.prefs.annotations.NrgPreferenceBean;
import org.nrg.prefs.exceptions.InvalidPreferenceName;
import org.nrg.prefs.services.NrgPreferenceService;
import org.nrg.xdat.preferences.EventTriggeringAbstractPreferenceBean;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.Serial;
import java.util.List;

/**
 * Controls the checks XNAT makes on files uploaded to resources before it stores them: the file's extension, the
 * content type the client declared for it, and the content type found from the file's own bytes.
 */
@SuppressWarnings("unused")
@NrgPreferenceBean(toolId = UploadValidationPreferences.TOOL_ID,
                   toolName = "XNAT Upload Validation Preferences",
                   description = "Controls which uploaded files XNAT accepts into resources.")
@XnatMixIn(ProxiedBeanMixIn.class)
@Slf4j
public class UploadValidationPreferences extends EventTriggeringAbstractPreferenceBean {
    @Serial
    private static final long serialVersionUID = 1;

    public static final String TOOL_ID                        = "uploadValidation";
    public static final String UPLOAD_VALIDATION_ENABLED      = "uploadValidationEnabled";
    public static final String FILE_HEADER_INSPECTION_ENABLED = "fileHeaderInspectionEnabled";
    public static final String ALLOWED_FILE_EXTENSIONS        = "allowedFileExtensions";
    public static final String ALLOWED_CONTENT_TYPES          = "allowedContentTypes";
    public static final String FILES_WITHOUT_EXTENSION        = "filesWithoutExtension";

    /**
     * Extensions accepted by default: imaging and research data formats, documents, images and archives. Entries are
     * matched against the end of the file name, so an entry can name a double extension such as <code>nii.gz</code>.
     */
    public static final String DEFAULT_ALLOWED_FILE_EXTENSIONS = "['dcm', 'dicom', 'ima', 'nii', 'hdr', 'img', 'mgz', 'mgh', 'par', 'rec', 'mat', "
                                                                 + "'bval', 'bvec', 'json', 'csv', 'tsv', 'txt', 'xml', 'md', "
                                                                 + "'pdf', 'rtf', 'doc', 'docx', 'xls', 'xlsx', 'ppt', 'pptx', 'odt', 'ods', 'odp', "
                                                                 + "'png', 'jpg', 'jpeg', 'gif', 'bmp', 'tif', 'tiff', "
                                                                 + "'zip', 'gz', 'tgz', 'tar', 'bz2']";

    /**
     * Content types accepted by default. These cover both the types clients declare for the default extensions and
     * the types found by inspecting such files, which are not always the same: Windows browsers, for example, send
     * <code>application/x-zip-compressed</code> for a zip file.
     */
    public static final String DEFAULT_ALLOWED_CONTENT_TYPES = "['text/plain', 'text/csv', 'text/tab-separated-values', 'text/markdown', 'text/x-markdown', "
                                                               + "'text/xml', 'application/xml', 'application/json', 'application/pdf', 'application/rtf', 'text/rtf', "
                                                               + "'application/dicom', 'application/x-matlab-data', 'application/envi.hdr', "
                                                               + "'image/png', 'image/jpeg', 'image/gif', 'image/bmp', 'image/x-ms-bmp', 'image/tiff', "
                                                               + "'application/zip', 'application/x-zip-compressed', 'application/gzip', 'application/x-gzip', "
                                                               + "'application/x-tar', 'application/x-gtar', 'application/x-compressed-tar', 'application/x-bzip2', 'application/x-bzip', "
                                                               + "'application/msword', 'application/vnd.ms-excel', 'application/vnd.ms-powerpoint', "
                                                               + "'application/vnd.openxmlformats-officedocument.wordprocessingml.document', "
                                                               + "'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', "
                                                               + "'application/vnd.openxmlformats-officedocument.presentationml.presentation', "
                                                               + "'application/vnd.oasis.opendocument.text', 'application/vnd.oasis.opendocument.spreadsheet', "
                                                               + "'application/vnd.oasis.opendocument.presentation']";

    /**
     * What happens to a file whose name has no extension. A name whose last part is only digits, like the UID that
     * names many DICOM files, counts as having no extension.
     */
    public enum FilesWithoutExtension {
        /** Accepted. Their content is inspected only when file header inspection is on for every file. */
        ALLOW,
        /** Accepted when inspecting their content finds an allowed type, even when file header inspection is off. */
        INSPECT,
        /** Refused. */
        DENY
    }

    @Autowired
    public UploadValidationPreferences(final NrgPreferenceService preferenceService, final NrgEventServiceI eventService, final ConfigPaths configPaths, final OrderedProperties initPrefs) {
        super(preferenceService, eventService, configPaths, initPrefs);
    }

    @NrgPreference(defaultValue = "true")
    public boolean getUploadValidationEnabled() {
        return getBooleanValue(UPLOAD_VALIDATION_ENABLED);
    }

    public void setUploadValidationEnabled(final boolean uploadValidationEnabled) {
        try {
            setBooleanValue(uploadValidationEnabled, UPLOAD_VALIDATION_ENABLED);
        } catch (InvalidPreferenceName e) {
            log.error("Invalid preference name '{}': something is very wrong here.", UPLOAD_VALIDATION_ENABLED, e);
        }
    }

    @NrgPreference(defaultValue = "true")
    public boolean getFileHeaderInspectionEnabled() {
        return getBooleanValue(FILE_HEADER_INSPECTION_ENABLED);
    }

    public void setFileHeaderInspectionEnabled(final boolean fileHeaderInspectionEnabled) {
        try {
            setBooleanValue(fileHeaderInspectionEnabled, FILE_HEADER_INSPECTION_ENABLED);
        } catch (InvalidPreferenceName e) {
            log.error("Invalid preference name '{}': something is very wrong here.", FILE_HEADER_INSPECTION_ENABLED, e);
        }
    }

    @NrgPreference(defaultValue = DEFAULT_ALLOWED_FILE_EXTENSIONS)
    public List<String> getAllowedFileExtensions() {
        return getListValue(ALLOWED_FILE_EXTENSIONS);
    }

    public void setAllowedFileExtensions(final List<String> allowedFileExtensions) {
        try {
            setListValue(ALLOWED_FILE_EXTENSIONS, allowedFileExtensions);
        } catch (InvalidPreferenceName e) {
            log.error("Invalid preference name '{}': something is very wrong here.", ALLOWED_FILE_EXTENSIONS, e);
        }
    }

    @NrgPreference(defaultValue = DEFAULT_ALLOWED_CONTENT_TYPES)
    public List<String> getAllowedContentTypes() {
        return getListValue(ALLOWED_CONTENT_TYPES);
    }

    public void setAllowedContentTypes(final List<String> allowedContentTypes) {
        try {
            setListValue(ALLOWED_CONTENT_TYPES, allowedContentTypes);
        } catch (InvalidPreferenceName e) {
            log.error("Invalid preference name '{}': something is very wrong here.", ALLOWED_CONTENT_TYPES, e);
        }
    }

    @NrgPreference(defaultValue = "ALLOW")
    public FilesWithoutExtension getFilesWithoutExtension() {
        return getEnumValue(FilesWithoutExtension.class, FILES_WITHOUT_EXTENSION);
    }

    public void setFilesWithoutExtension(final FilesWithoutExtension filesWithoutExtension) {
        try {
            setEnumValue(filesWithoutExtension, FILES_WITHOUT_EXTENSION);
        } catch (InvalidPreferenceName e) {
            log.error("Invalid preference name '{}': something is very wrong here.", FILES_WITHOUT_EXTENSION, e);
        }
    }
}
