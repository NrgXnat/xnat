package org.nrg.xapi.rest.users;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.nrg.xapi.model.users.User;

import java.io.IOException;
import java.util.*;

final class UserCsv {
    private UserCsv() {}

    static void write(final Appendable output, final List<User> users,
                      final Map<String, Collection<String>> roleMap, final boolean includeDisabled) throws IOException {
        final Map<String, Set<String>> roles = new HashMap<>();
        roleMap.forEach((role, names) -> names.forEach(name ->
                roles.computeIfAbsent(name, key -> new TreeSet<>()).add(role)));

        final CSVPrinter csv = new CSVPrinter(output, CSVFormat.RFC4180);
        csv.printRecord("username", "firstName", "lastName", "email", "enabled", "verified", "roles",
                        "lastSuccessfulLogin", "lastModified");
        for (final User user : users) {
            if (includeDisabled || Boolean.TRUE.equals(user.getEnabled())) {
                csv.printRecord(safe(user.getUsername()), safe(user.getFirstName()), safe(user.getLastName()),
                                safe(user.getEmail()), user.getEnabled(), user.getVerified(),
                                safe(String.join(", ", roles.getOrDefault(user.getUsername(), Collections.emptySet()))),
                                timestamp(user.getLastSuccessfulLogin()), timestamp(user.getLastModified()));
            }
        }
        csv.flush();
    }

    private static String timestamp(final Date date) {
        return date == null ? "" : date.toInstant().toString();
    }

    private static String safe(final String value) {
        if (value == null) {
            return "";
        }
        final String trimmed = value.trim();
        return !trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0 ? "'" + value : value;
    }
}
