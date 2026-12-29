/*
 * web: org.nrg.xnat.services.validation.UploadRejectedException
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.services.validation;

import lombok.Getter;
import org.nrg.action.ClientException;
import org.restlet.data.Status;

import java.io.Serial;

/**
 * Thrown when an uploaded file fails upload validation. Nothing from the upload is stored. The message says which
 * file was refused and why, in terms the person who uploaded it can act on.
 */
@Getter
public class UploadRejectedException extends ClientException {
    @Serial
    private static final long serialVersionUID = 1;

    private final String fileName;

    public UploadRejectedException(final String fileName, final String message) {
        super(Status.CLIENT_ERROR_UNSUPPORTED_MEDIA_TYPE, message);
        this.fileName = fileName;
    }
}
