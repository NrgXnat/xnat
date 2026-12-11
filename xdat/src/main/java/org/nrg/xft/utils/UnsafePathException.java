/*
 * core: org.nrg.xft.utils.UnsafePathException
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xft.utils;

import java.io.IOException;

/**
 * Thrown when a path or file name taken from a request would put a file outside the folder it belongs in. The message
 * never includes a server path, because callers pass it back to the client.
 */
public class UnsafePathException extends IOException {
    public UnsafePathException(final String message) {
        super(message);
    }
}
