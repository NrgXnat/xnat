package org.nrg.xapi.rest.users;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.nrg.xapi.model.users.User;

import java.io.IOException;
import java.util.*;

final class UserCsv {
    private UserCsv() {}

    static int write(final Appendable output, final List<User> users,
                     final Map<String, Collection<String>> roleMap, final boolean includeDisabled) throws IOException {
        final Map<String, Set<String>> roles = new HashMap<>();
        roleMap.forEach((role, names) -> {
            if (role != null && names != null) {
                for (final String name : names) {
                    if (name != null) {
                        roles.computeIfAbsent(name, key -> new TreeSet<>()).add(role);
                    }
                }
            }
        });

        // Excel uses the BOM to recognize UTF-8 when opening a CSV directly.
        output.append('\uFEFF');
        int count = 0;
        final CSVPrinter csv = new CSVPrinter(output, CSVFormat.RFC4180);
        csv.printRecord("username", "firstName", "lastName", "email", "enabled", "verified", "roles",
                        "lastSuccessfulLogin", "lastModified");
        for (final User user : users) {
            if (includeDisabled || Boolean.TRUE.equals(user.getEnabled())) {
                csv.printRecord(safe(user.getUsername()), safe(user.getFirstName()), safe(user.getLastName()),
                                safe(user.getEmail()), user.getEnabled(), user.getVerified(),
                                safe(String.join(", ", roles.getOrDefault(user.getUsername(), Collections.emptySet()))),
                                timestamp(user.getLastSuccessfulLogin()), timestamp(user.getLastModified()));
                count++;
            }
        }
        csv.flush();
        return count;
    }

    private static String timestamp(final Date date) {
        return date == null ? "" : date.toInstant().toString();
    }

    private static String safe(final String value) {
        if (value == null) {
            return "";
        }
        if (value.startsWith("\t") || value.startsWith("\r")) {
            return "'" + value;
        }
        final String trimmed = value.stripLeading();
        return !trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0 ? "'" + value : value;
    }
}
