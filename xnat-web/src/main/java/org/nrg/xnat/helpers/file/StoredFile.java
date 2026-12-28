/*
 * web: org.nrg.xnat.helpers.file.StoredFile
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.helpers.file;

import org.apache.commons.io.FileUtils;
import org.nrg.xnat.restlet.util.FileWriterWrapperI;

import java.io.*;

public class StoredFile implements FileWriterWrapperI, Serializable {
    @Serial
    private static final long serialVersionUID = 43L;
    private final File stored;
    private final boolean overwrite;
    private final String nestedPath;
    private final boolean isReference;
	
	public StoredFile(final File f, final boolean allowOverwrite){
		stored=f;
		this.overwrite=allowOverwrite;
        this.nestedPath = null;
        this.isReference = false;
	}
	
    public StoredFile(final File f, final boolean allowOverwrite, final String nestedPath, final boolean isReference) {
		stored=f;
		this.overwrite=allowOverwrite;
        this.nestedPath = nestedPath;
        this.isReference = isReference;
	}

    @Override
	public void write(File f) throws IOException {
		if(f.isDirectory()||stored.isDirectory()){
			if (isReference) {
				org.nrg.xft.utils.FileUtils.MoveDir(stored, f, overwrite);
		    }else{
                org.nrg.xft.utils.FileUtils.CopyDir(stored, f, overwrite);
            }
		} else if (isReference) {
			org.nrg.xft.utils.FileUtils.CopyFile(stored, f, overwrite);
		} else {
			org.nrg.xft.utils.FileUtils.MoveFile(stored, f, overwrite);
		}
	}
	
    @Override
	public String getName() {
		return stored.getName();
	}
	
    @Override
    public String getNestedPath() {
        return nestedPath;
    }

    @Override
	public InputStream getInputStream() throws IOException {
		return new FileInputStream(stored);
	}

	public File getStored() {
		return stored;
	}

	/**
	 * Indicates whether {@link #write(File)} removes the stored file or directory, i.e. whether it moves rather than
	 * copies. Callers that stage the content somewhere first can use this to copy instead and delete the stored
	 * content only once it has been committed.
	 *
	 * @return true if {@link #write(File)} moves the stored content.
	 */
	public boolean consumesSource() {
		return stored.isDirectory() ? isReference : !isReference;
	}

	@Override
	public void delete() {
		if(stored.exists()) {
            FileUtils.deleteQuietly(stored);
        }
	}
	
	@Override
	public UPLOAD_TYPE getType() {
		return UPLOAD_TYPE.OTHER;
	}
}
