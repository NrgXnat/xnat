/*
 * web: org.nrg.xnat.turbine.utils.NewUserEmailSetting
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
 * Connects the "New User Registration" question on Administer, Set Email Settings to the preference the mail code reads.
 *
 * The page saves {@code arc:ArchiveSpecification/emailSpecifications/new_user_registration}, but nothing read it: the
 * email verification and Welcome messages sent to a new user ({@code AdminUtils}) always copied the site
 * administrator. They now follow {@link NotificationsPreferences#getCopyAdminOnNewUserEmails()}, which defaults to
 * true, as before. The preference is the one that counts: the page shows it and saving the page sets it.
 */
public final class NewUserEmailSetting {
    /** The form field the page submits. */
    public static final String FIELD = "arc:ArchiveSpecification/emailSpecifications/new_user_registration";

    private NewUserEmailSetting() {
    }

    /**
     * The answer to show on the page.
     *
     * @param preferences The notification preferences, which may be null while the site starts.
     *
     * @return The preference, or true (its default) when there are no preferences.
     */
    public static boolean shown(final NotificationsPreferences preferences) {
        return preferences == null || preferences.getCopyAdminOnNewUserEmails();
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
        if (answer != null && preferences != null && answer != preferences.getCopyAdminOnNewUserEmails()) {
            preferences.setCopyAdminOnNewUserEmails(answer);
        }
    }
}
