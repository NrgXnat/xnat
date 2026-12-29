/*
 * web: org.nrg.xapi.rest.settings.UploadValidationApi
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xapi.rest.settings;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.ApiResponse;
import io.swagger.annotations.ApiResponses;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.BooleanUtils;
import org.apache.commons.lang3.StringUtils;
import org.nrg.framework.annotations.XapiRestController;
import org.nrg.xapi.exceptions.DataFormatException;
import org.nrg.xapi.exceptions.NoContentException;
import org.nrg.xapi.rest.AbstractXapiRestController;
import org.nrg.xapi.rest.XapiRequestMapping;
import org.nrg.xdat.security.services.RoleHolder;
import org.nrg.xdat.security.services.UserManagementServiceI;
import org.nrg.xnat.preferences.UploadValidationPreferences;
import org.nrg.xnat.preferences.UploadValidationPreferences.FilesWithoutExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.nrg.xdat.security.helpers.AccessLevel.Admin;
import static org.nrg.xnat.preferences.UploadValidationPreferences.*;
import static org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED_VALUE;
import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;
import static org.springframework.web.bind.annotation.RequestMethod.GET;
import static org.springframework.web.bind.annotation.RequestMethod.POST;

@Api("Upload Validation Preferences API")
@XapiRestController
@RequestMapping(value = "/uploadValidation")
@Slf4j
public class UploadValidationApi extends AbstractXapiRestController {
    @Autowired
    public UploadValidationApi(final UserManagementServiceI userManagementService, final RoleHolder roleHolder, final UploadValidationPreferences preferences) {
        super(userManagementService, roleHolder);
        _preferences = preferences;
    }

    @ApiOperation(value = "Returns the upload validation preferences.", response = Map.class)
    @ApiResponses({@ApiResponse(code = 200, message = "Upload validation preferences successfully retrieved."),
                   @ApiResponse(code = 401, message = "Must be authenticated to access the XNAT REST API."),
                   @ApiResponse(code = 403, message = "Insufficient privileges to retrieve the upload validation preferences."),
                   @ApiResponse(code = 500, message = "An unexpected error occurred.")})
    @XapiRequestMapping(produces = APPLICATION_JSON_VALUE, method = GET, restrictTo = Admin)
    public Map<String, Object> getUploadValidationPreferences() {
        final Map<String, Object> preferences = new LinkedHashMap<>();
        preferences.put(UPLOAD_VALIDATION_ENABLED, _preferences.getUploadValidationEnabled());
        preferences.put(FILE_HEADER_INSPECTION_ENABLED, _preferences.getFileHeaderInspectionEnabled());
        preferences.put(ALLOWED_FILE_EXTENSIONS, _preferences.getAllowedFileExtensions());
        preferences.put(ALLOWED_CONTENT_TYPES, _preferences.getAllowedContentTypes());
        preferences.put(FILES_WITHOUT_EXTENSION, _preferences.getFilesWithoutExtension().name());
        return preferences;
    }

    @ApiOperation(value = "Sets upload validation preferences.", notes = "Sets the preferences in the map and leaves the rest as they are. Lists can be sent as arrays or as comma-separated strings.")
    @ApiResponses({@ApiResponse(code = 200, message = "Upload validation preferences successfully set."),
                   @ApiResponse(code = 400, message = "A preference name or value isn't valid. No preferences were set."),
                   @ApiResponse(code = 401, message = "Must be authenticated to access the XNAT REST API."),
                   @ApiResponse(code = 403, message = "Not authorized to set upload validation preferences."),
                   @ApiResponse(code = 500, message = "An unexpected error occurred.")})
    @XapiRequestMapping(consumes = {APPLICATION_FORM_URLENCODED_VALUE, APPLICATION_JSON_VALUE}, method = POST, restrictTo = Admin)
    public void setUploadValidationPreferences(@ApiParam(value = "The upload validation preferences to set.", required = true) @RequestBody final Map<String, Object> preferences) throws NoContentException, DataFormatException {
        if (preferences.isEmpty()) {
            throw new NoContentException("You must specify one or more upload validation preferences to set.");
        }

        // Every value is checked before any is set, so a bad value leaves all of the preferences as they were.
        final Boolean               enabled         = preferences.containsKey(UPLOAD_VALIDATION_ENABLED) ? toBoolean(UPLOAD_VALIDATION_ENABLED, preferences.get(UPLOAD_VALIDATION_ENABLED)) : null;
        final Boolean               inspection      = preferences.containsKey(FILE_HEADER_INSPECTION_ENABLED) ? toBoolean(FILE_HEADER_INSPECTION_ENABLED, preferences.get(FILE_HEADER_INSPECTION_ENABLED)) : null;
        final List<String>          extensions      = preferences.containsKey(ALLOWED_FILE_EXTENSIONS) ? toList(preferences.get(ALLOWED_FILE_EXTENSIONS)) : null;
        final List<String>          contentTypes    = preferences.containsKey(ALLOWED_CONTENT_TYPES) ? toList(preferences.get(ALLOWED_CONTENT_TYPES)) : null;
        final FilesWithoutExtension withoutExtension = preferences.containsKey(FILES_WITHOUT_EXTENSION) ? toFilesWithoutExtension(preferences.get(FILES_WITHOUT_EXTENSION)) : null;
        for (final String name : preferences.keySet()) {
            if (!List.of(UPLOAD_VALIDATION_ENABLED, FILE_HEADER_INSPECTION_ENABLED, ALLOWED_FILE_EXTENSIONS, ALLOWED_CONTENT_TYPES, FILES_WITHOUT_EXTENSION).contains(name)) {
                throw new DataFormatException("There is no upload validation preference named " + name + ".");
            }
        }

        final String username = getSessionUser().getUsername();
        if (enabled != null) {
            _preferences.setUploadValidationEnabled(enabled);
            log.info("User {} set upload validation {}", username, enabled ? "on" : "off");
        }
        if (inspection != null) {
            _preferences.setFileHeaderInspectionEnabled(inspection);
            log.info("User {} set file header inspection {}", username, inspection ? "on" : "off");
        }
        if (extensions != null) {
            _preferences.setAllowedFileExtensions(extensions);
            log.info("User {} set the allowed file extensions to {}", username, extensions);
        }
        if (contentTypes != null) {
            _preferences.setAllowedContentTypes(contentTypes);
            log.info("User {} set the allowed content types to {}", username, contentTypes);
        }
        if (withoutExtension != null) {
            _preferences.setFilesWithoutExtension(withoutExtension);
            log.info("User {} set the handling of files without an extension to {}", username, withoutExtension);
        }
    }

    private static boolean toBoolean(final String name, final Object value) throws DataFormatException {
        if (value instanceof Boolean bool) {
            return bool;
        }
        final Boolean parsed = value == null ? null : BooleanUtils.toBooleanObject(value.toString().trim());
        if (parsed == null) {
            throw new DataFormatException("The preference " + name + " must be true or false.");
        }
        return parsed;
    }

    private static List<String> toList(final Object value) {
        final Collection<?> items = value instanceof Collection<?> collection ? collection : Arrays.asList(StringUtils.defaultString(value == null ? null : value.toString()).split(","));
        return items.stream().filter(item -> item != null && StringUtils.isNotBlank(item.toString())).map(item -> item.toString().trim()).toList();
    }

    private static FilesWithoutExtension toFilesWithoutExtension(final Object value) throws DataFormatException {
        try {
            return FilesWithoutExtension.valueOf(StringUtils.trimToEmpty(value == null ? null : value.toString()).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new DataFormatException("The preference " + FILES_WITHOUT_EXTENSION + " must be one of " + Arrays.toString(FilesWithoutExtension.values()) + ".");
        }
    }

    private final UploadValidationPreferences _preferences;
}
