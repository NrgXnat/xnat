/*
 * web: org.nrg.xnat.turbine.modules.actions.SetEmailSpecs
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2017, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine.modules.actions;

import org.apache.turbine.util.RunData;
import org.apache.velocity.context.Context;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.om.ArcArchivespecification;
import org.nrg.xdat.turbine.modules.actions.AdminAction;
import org.nrg.xdat.turbine.utils.PopulateItem;
import org.nrg.xdat.turbine.utils.TurbineUtils;
import org.nrg.xft.XFTItem;
import org.nrg.xft.event.EventUtils;
import org.nrg.xnat.turbine.utils.ArcSpecManager;
import org.nrg.xnat.turbine.utils.NewUserEmailSetting;

public class SetEmailSpecs extends AdminAction {

    /* (non-Javadoc)
     * @see org.apache.turbine.modules.actions.VelocitySecureAction#doPerform(org.apache.turbine.util.RunData, org.apache.velocity.context.Context)
     */
    @Override
    public void doPerform(RunData data, Context context) throws Exception {
        // Read the New User Registration answer from the request itself: once saved, the item also holds stored values.
        // The preference set below is what counts. The answer still goes into the archive specification with the rest of
        // the form, but nothing reads it there. The raw parameter is fine here: only yes or no is taken from it.
        final Boolean newUserRegistration = NewUserEmailSetting.submitted(data.getParameters().getString(NewUserEmailSetting.FIELD));
        XFTItem item = PopulateItem.Populate(data,"arc:ArchiveSpecification",true).getItem();
        item.setUser(TurbineUtils.getUser(data));
        ArcSpecManager.save(new ArcArchivespecification(item), newEventInstance(data, EventUtils.CATEGORY.SIDE_ADMIN, "Modified email specifications."));
        NewUserEmailSetting.apply(newUserRegistration, XDAT.getNotificationsPreferences());
    }

}
