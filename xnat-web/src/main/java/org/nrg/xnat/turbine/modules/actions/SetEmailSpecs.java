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
import org.nrg.xnat.turbine.utils.PageEmailSetting;

public class SetEmailSpecs extends AdminAction {

    /* (non-Javadoc)
     * @see org.apache.turbine.modules.actions.VelocitySecureAction#doPerform(org.apache.turbine.util.RunData, org.apache.velocity.context.Context)
     */
    @Override
    public void doPerform(RunData data, Context context) throws Exception {
        // Read the Page/Search Emails answer from the request itself: once saved, the item also holds stored values.
        final Boolean pageEmail = PageEmailSetting.submitted(data.getParameters().getString(PageEmailSetting.FIELD));
        XFTItem item = PopulateItem.Populate(data,"arc:ArchiveSpecification",true).getItem();
        item.setUser(TurbineUtils.getUser(data));
        final ArcArchivespecification arcSpec = new ArcArchivespecification(item);
        ArcSpecManager.save(arcSpec, newEventInstance(data, EventUtils.CATEGORY.SIDE_ADMIN, "Modified email specifications."));
        PageEmailSetting.apply(pageEmail, XDAT.getNotificationsPreferences());
    }

}
