/*
 * web: org.nrg.xnat.helpers.resource.direct.ResourceModifierA
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.helpers.resource.direct;

import org.apache.commons.lang3.StringUtils;
import org.nrg.xdat.model.XnatAbstractresourceI;
import org.nrg.xdat.om.XnatAbstractresource;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.om.XnatResource;
import org.nrg.xdat.om.XnatResourcecatalog;
import org.nrg.xdat.om.base.BaseXnatExperimentdata.UnknownPrimaryProjectException;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.security.UserI;
import org.nrg.xft.utils.SaveItemHelper;
import org.nrg.xnat.exceptions.InvalidArchiveStructure;
import org.nrg.xnat.helpers.resource.XnatResourceInfo;
import org.nrg.xft.utils.zip.UnsafeArchiveException;
import org.nrg.xnat.services.validation.UploadRejectedException;
import org.nrg.xnat.restlet.util.FileWriterWrapperI;
import org.nrg.xnat.utils.CatalogUtils;

import java.io.File;
import java.io.Serial;
import java.io.Serializable;
import java.util.*;

/**
 * @author timo
 */
public abstract class ResourceModifierA implements Serializable {
    @Serial
    private static final long serialVersionUID = 42L;
    final boolean overwrite;
    final UserI user;
    final EventMetaI ci;

    public ResourceModifierA(final boolean overwrite, final UserI user, final EventMetaI ci) {
        this.overwrite = overwrite;
        this.user = user;
        this.ci = ci;
    }

    public static class UpdateMeta implements EventMetaI, Serializable {
        @Serial
        private static final long serialVersionUID = 42L;
        final EventMetaI i;
        final boolean update;
        public UpdateMeta(EventMetaI i, boolean update) {
            this.i = i;
            this.update = update;
        }

        @Override
        public String getMessage() {
            return i.getMessage();
        }

        @Override
        public Date getEventDate() {
            return i.getEventDate();
        }

        @Override
        public String getTimestamp() {
            return i.getTimestamp();
        }

        @Override
        public UserI getUser() {
            return i.getUser();
        }

        @Override
        public Number getEventId() {
            return i.getEventId();
        }

        public boolean getUpdate() {
            return update;
        }

    }

    public abstract XnatProjectdata getProject();

    public abstract boolean addResource(final XnatResource resource, final String type, final UserI user) throws Exception;

    public String getRootPath() {
        return getProject().getRootArchivePath();
    }

    public List<String> addFile(final List<? extends FileWriterWrapperI> writers, final Object resourceIdentifier, final String type, final String filepath, final XnatResourceInfo info, final boolean extract) throws Exception {
        if (writers == null || writers.size() == 0) {
            return Collections.emptyList();
        }

        XnatAbstractresource abst = (XnatAbstractresource) getResourceByIdentifier(resourceIdentifier, type);

        boolean isNew = false;
        boolean metadataModified = false;
        if (abst == null) {
            isNew = true;
            //new resource
            abst = new XnatResourcecatalog(user);

            if (resourceIdentifier != null) {
                abst.setLabel(resourceIdentifier.toString());
            }
            abst.setFileCount(0);
            abst.setFileSize(0);

            createCatalog((XnatResourcecatalog) abst, info);
        } else {
            if (!(abst instanceof XnatResourcecatalog)) {
                throw new Exception("Conflict:Non-catalog resource already exits.");
            }
            metadataModified = CatalogUtils.configureResource((XnatResourcecatalog) abst, info, user);
        }

        boolean rejected = false;
        try {
            return new ArrayList<>(CatalogUtils.storeCatalogEntry(writers, filepath, (XnatResourcecatalog) abst, getProject(), extract, info, overwrite, ci));
        } catch (final UnsafeArchiveException | UploadRejectedException e) {
            // The upload was deliberately rejected, not a
            // genuine storage failure -- nothing was actually stored, so persisting/creating the resource below
            // would leave behind an empty catalog entry for an upload that never happened.
            rejected = true;
            throw e;
        } finally {
            if (!rejected) {
                boolean needsUpdate = !(ci instanceof UpdateMeta) || ((UpdateMeta) ci).getUpdate();
                if (needsUpdate || isNew) {
                    CatalogUtils.populateStats(abst, null);
                }
                if (isNew) {
                    addResource((XnatResourcecatalog) abst, type, user);
                } else if (needsUpdate || metadataModified) {
                    SaveItemHelper.authorizedSave(abst, user, false, false, ci);
                }
            }
        }
    }

    public XnatAbstractresourceI getResourceByIdentifier(final Object resourceIdentifier, final String type) {
        if (resourceIdentifier == null) {
            return null;
        }

        XnatAbstractresourceI resource = null;

        if (resourceIdentifier instanceof Integer integer) {
            resource = getResourceById(integer, type);
        }

        if (resource != null) {
            return resource;
        }

        resource = getResourceByLabel(resourceIdentifier.toString(), type);

        if (resource != null) {
            return resource;
        }

        if (StringUtils.isNumeric(resourceIdentifier.toString())) {
            resource = getResourceById(Integer.valueOf(resourceIdentifier.toString()), type);
        }

        return resource;
    }

    protected static String getDefaultUID() {
        java.text.SimpleDateFormat formatter = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss");
        return formatter.format(Calendar.getInstance().getTime());
    }

    protected abstract String buildDestinationPath() throws InvalidArchiveStructure, UnknownPrimaryProjectException;

    protected abstract XnatAbstractresourceI getResourceById(final Integer i, final String type);

    protected abstract XnatAbstractresourceI getResourceByLabel(final String lbl, final String type);

    private boolean createCatalog(XnatResourcecatalog resource, XnatResourceInfo info) throws Exception {
        CatalogUtils.configureResource(resource, info, user);

        final String destPath = this.buildDestinationPath();

        String catId = resource.getLabel() != null ? resource.getLabel() : getDefaultUID();

        File saveTo = new File(new File(destPath, catId), catId + "_catalog.xml");

        CatalogUtils.CatalogData catalogData = new CatalogUtils.CatalogData(saveTo, resource, null, catId);

        CatalogUtils.writeCatalogToFile(catalogData);

        resource.setUri(saveTo.getAbsolutePath());

        return true;
    }
}

