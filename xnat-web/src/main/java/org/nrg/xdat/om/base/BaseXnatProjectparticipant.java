/*
 * xnat-data-models: org.nrg.xdat.om.base.BaseXnatProjectparticipant
 * XNAT http://www.xnat.org
 * Copyright (c) 2017, Washington University School of Medicine
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */
package org.nrg.xdat.om.base;

import org.nrg.xdat.model.XnatProjectdataI;
import org.nrg.xdat.om.XnatProjectdata;
import org.nrg.xdat.om.base.auto.AutoXnatProjectparticipant;
import org.nrg.xft.ItemI;
import org.nrg.xft.XFTTable;
import org.nrg.xft.exception.DBPoolException;
import org.nrg.xft.security.UserI;

import java.io.Serial;
import java.sql.SQLException;
import java.util.Hashtable;

/**
 * @author XDAT
 *
 */
@SuppressWarnings({"unchecked","rawtypes"})
public abstract class BaseXnatProjectparticipant extends AutoXnatProjectparticipant {

    @Serial
    private static final long serialVersionUID = 1;

	public BaseXnatProjectparticipant(ItemI item)
	{
		super(item);
	}

	public BaseXnatProjectparticipant(UserI user)
	{
		super(user);
	}

	/**
	 * Checks the label before the share is saved. The requests that share an item save this object on its own, so
	 * the check on the item it belongs to does not see it. The stored label it is compared with is the one the
	 * subject this share belongs to has in the share's project. A share not yet tied to a subject is treated as new.
	 */
	@Override
	public void preSave() throws Exception {
		super.preSave();
		BaseXnatSubjectdata.checkShareLabelIfChanged(getSubjectId(), getProject(), getLabel());
	}

	/*
	 * @deprecated Use BaseXnatProjectparticipant(UserI user)
	 **/
	public BaseXnatProjectparticipant()
	{}

	public BaseXnatProjectparticipant(Hashtable properties, UserI user)
	{
		super(properties,user);
	}

    private String name = null;
    private String description = null;
    private String secondaryID = null;
    private boolean initd = false;

    public void loadProjectDetails(){
        if (!initd)
        {
            initd=true;
            try {
                XFTTable table = XFTTable.Execute("SELECT name,description,secondary_ID FROM xnat_projectData WHERE ID ='" + this.getProject() + "';", this.getDBName(), null);

                if (table.size()>0)
                {
                    Object[] row = (Object[])table.rows().getFirst();
                    name = (String)row[0];
                    description = (String)row[1];
                    secondaryID = (String)row[2];
                }
            } catch (SQLException e) {
                logger.error("",e);
            } catch (DBPoolException e) {
                logger.error("",e);
            }
        }
    }

    public XnatProjectdataI getProjectData(){
        return XnatProjectdata.getXnatProjectdatasById(this.getProject(), this.getUser(), false);
    }

    /**
     * @return the description
     */
    public String getProjectDescription() {
        loadProjectDetails();
        return description;
    }

    /**
     * @return the name
     */
    public String getProjectName() {
        loadProjectDetails();
        return name;
    }

    /**
     * @return the secondaryID
     */
    public String getProjectSecondaryID() {
        loadProjectDetails();
        return secondaryID;
    }



    /**
     * @return the secondaryID
     */
    public String getProjectDisplayID() {
        loadProjectDetails();
        if (secondaryID!=null){
            return secondaryID;
        }else{
           return getProject();
        }
    }
}
