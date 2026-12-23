/*
 * web: org.nrg.xnat.turbine.utils.PageEmailSetting
 * XNAT http://www.xnat.org
 * Copyright (c) 2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xnat.turbine.utils;

import org.apache.commons.lang3.StringUtils;
import org.nrg.xdat.preferences.NotificationsPreferences;

/**
 * Connects the "Page/Search Emails" question on Administer, Set Email Settings to the preference the mail code reads.
 *
 * The page saves {@code arc:ArchiveSpecification/emailSpecifications/page_email}, but the code that emails a listing
 * or report ({@code EmailCustomSearch}, {@code EmailAction}, {@code EmailReportAction}) decides whether to copy the
 * site administrator from {@link NotificationsPreferences#getCopyAdminOnPageEmails()}. Nothing moved one to the other,
 * so the answer on the page had no effect. The preference is the one that counts: the page shows it and saving the
 * page sets it.
 */
public final class PageEmailSetting {
    /** The form field the page submits. */
    public static final String FIELD = "arc:ArchiveSpecification/emailSpecifications/page_email";

    private PageEmailSetting() {
    }

    /**
     * The answer to show on the page.
     *
     * @param preferences The notification preferences, which may be null while the site starts.
     *
     * @return The preference, or true (its default) when there are no preferences.
     */
    public static boolean shown(final NotificationsPreferences preferences) {
        return preferences == null || preferences.getCopyAdminOnPageEmails();
    }

    /**
     * Reads a submitted answer the way the page sends it: "1" or "0", or "true" or "false".
     *
     * @param value The submitted value, which may be null.
     *
     * @return The answer, or null when none was given or it can't be read.
     */
    public static Boolean submitted(final String value) {
        final String answer = StringUtils.trimToEmpty(value);
        if (StringUtils.equalsAnyIgnoreCase(answer, "1", "true")) {
            return true;
        }
        if (StringUtils.equalsAnyIgnoreCase(answer, "0", "false")) {
            return false;
        }
        return null;
    }

    /**
     * Sets the preference to the submitted answer. No answer leaves the preference alone.
     *
     * @param answer      The submitted answer, or null.
     * @param preferences The notification preferences, which may be null while the site starts.
     */
    public static void apply(final Boolean answer, final NotificationsPreferences preferences) {
        if (answer != null && preferences != null && answer != preferences.getCopyAdminOnPageEmails()) {
            preferences.setCopyAdminOnPageEmails(answer);
        }
    }
}
