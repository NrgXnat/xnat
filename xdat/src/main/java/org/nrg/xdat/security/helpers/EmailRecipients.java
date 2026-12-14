/*
 * core: org.nrg.xdat.security.helpers.EmailRecipients
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.security.helpers;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.text.StringEscapeUtils;
import org.nrg.xdat.XDAT;
import org.nrg.xft.security.UserI;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Checks the addresses that a user asks XNAT to send a message to from its pages, as when sharing a search or a
 * report. A user who has logged in may send a message to the addresses of the site's registered users, and to at most
 * {@link #MAX_RECIPIENTS} of them at a time. A site administrator may send to any address, as the Send Email page
 * does. The guest account sends no messages.
 * <p>
 * An address counts as a registered user's whatever its capitals, and however the account stores it: the registration
 * page saves an address with the spaces around it and with characters such as an apostrophe XML-escaped. It counts
 * only for an account that could log in: one that is enabled and, where the site requires email verification,
 * verified. The registration page saves an account before its address is verified, so an address that no one has
 * verified doesn't count on such a site. As at login, a missing flag counts as set.
 */
public final class EmailRecipients {
    /**
     * The most addresses a user who isn't a site administrator may send one message to, counting each address as often
     * as it is given, apart from the first time their own is given.
     */
    public static final int MAX_RECIPIENTS = 20;

    public static final String LOG_IN              = "Log in to send email.";
    public static final String NOT_USERS_ADDRESSES = "Messages can only be sent to the email addresses of this site's registered users.";
    public static final String TOO_MANY_ADDRESSES  = "A message can be sent to at most " + MAX_RECIPIENTS + " addresses at a time.";

    // Users.getUsersByEmail() finds an address only as it is stored, capitals, spaces and escaping included.
    private static final String QUERY_IS_USERS_ADDRESS = "SELECT EXISTS (SELECT 1 FROM xdat_user WHERE LOWER(TRIM(email)) IN (LOWER(:address), LOWER(:escaped)) AND COALESCE(enabled, 1) = 1 AND (COALESCE(verified, 1) = 1 OR NOT :verificationRequired))";

    private EmailRecipients() {
    }

    /**
     * Splits each value into addresses at commas and spaces, the way the email forms ask for them to be separated.
     *
     * @param values The values. Any of them may be null.
     *
     * @return The addresses, in order.
     */
    public static List<String> split(final String... values) {
        return Arrays.stream(values)
                     .filter(Objects::nonNull)
                     .flatMap(value -> Arrays.stream(StringUtils.split(value, ", ")))
                     .collect(Collectors.toList());
    }

    /**
     * Says why the sender may not send a message to these addresses.
     *
     * @param sender    The user who sends the message.
     * @param addresses The addresses the message goes to.
     *
     * @return The reason, which names none of the addresses, or nothing if the message may be sent.
     */
    public static Optional<String> refusal(final UserI sender, final Collection<String> addresses) {
        if (sender == null || sender.isGuest()) {
            return Optional.of(LOG_IN);
        }
        return refusal(sender.getEmail(), Roles.isSiteAdmin(sender), addresses, EmailRecipients::isUsersAddress);
    }

    static Optional<String> refusal(final String sendersAddress, final boolean siteAdmin, final Collection<String> addresses, final Predicate<String> isUsersAddress) {
        if (siteAdmin) {
            return Optional.empty();
        }
        // The message goes to each address as often as it is given, so each one counts that often. The sender's own
        // address is always accepted, and the first time it is given isn't counted: the email actions copy the sender
        // in. Each other address is looked up once, whatever its capitals.
        final Map<String, String> others  = new LinkedHashMap<>();
        boolean                   ownSeen = false;
        int                       counted = 0;
        for (final String address : addresses) {
            if (StringUtils.equalsIgnoreCase(address, sendersAddress)) {
                if (!ownSeen) {
                    ownSeen = true;
                    continue;
                }
            } else {
                others.putIfAbsent(address.toLowerCase(Locale.ROOT), address);
            }
            counted++;
        }
        if (counted > MAX_RECIPIENTS) {
            return Optional.of(TOO_MANY_ADDRESSES);
        }
        return others.values().stream().allMatch(isUsersAddress) ? Optional.empty() : Optional.of(NOT_USERS_ADDRESSES);
    }

    private static boolean isUsersAddress(final String address) {
        final MapSqlParameterSource parameters = new MapSqlParameterSource("address", address).addValue("escaped", StringEscapeUtils.escapeXml11(address))
                                                                                              .addValue("verificationRequired", XDAT.getSiteConfigPreferences().getEmailVerification());
        return Boolean.TRUE.equals(XDAT.getNamedParameterJdbcTemplate().queryForObject(QUERY_IS_USERS_ADDRESS, parameters, Boolean.class));
    }
}
