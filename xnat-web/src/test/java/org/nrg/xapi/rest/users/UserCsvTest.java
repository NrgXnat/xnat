package org.nrg.xapi.rest.users;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xapi.exceptions.InsufficientPrivilegesException;
import org.nrg.xapi.model.users.User;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xft.security.UserI;
import org.springframework.mock.web.MockHttpServletRequest;
import org.nrg.xapi.rest.XapiRequestMapping;
import org.nrg.xdat.security.helpers.AccessLevel;

import javax.servlet.http.HttpServletResponse;
import java.io.StringReader;
import java.util.*;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

public class UserCsvTest {
    @Test
    public void exportRequiresSiteAdmin() throws Exception {
        final AccessLevel level = UsersApi.class.getMethod("exportUsers", boolean.class, HttpServletResponse.class)
                .getAnnotation(XapiRequestMapping.class).restrictTo();
        assertEquals(AccessLevel.Admin, level);
        final UserI user = mock(UserI.class);
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/xapi/users/export/csv");
        try (MockedStatic<Roles> roles = mockStatic(Roles.class)) {
            final org.nrg.xapi.authorization.XapiAuthorization authorization = level.getAuthClass().getDeclaredConstructor().newInstance();
            roles.when(() -> Roles.isSiteAdmin(user)).thenReturn(false);
            assertThrows(InsufficientPrivilegesException.class, () -> authorization.check(level, null, user, request));
            roles.when(() -> Roles.isSiteAdmin(user)).thenReturn(true);
            authorization.check(level, null, user, request);
        }
    }

    @Test
    public void filtersDisabledAndEscapesSpreadsheetCells() throws Exception {
        final User active = new User();
        active.setUsername("+login");
        active.setFirstName("=a,\"b\"\r\nc");
        active.setLastName("-name");
        active.setEmail("@mail");
        active.setEnabled(true);
        active.setVerified(false);
        active.setLastModified(new Date(0));
        final User disabled = new User();
        disabled.setUsername("disabled");
        disabled.setEnabled(false);

        for (final boolean includeDisabled : new boolean[]{false, true}) {
            final StringBuilder output = new StringBuilder();
            UserCsv.write(output, Arrays.asList(active, disabled),
                    Collections.singletonMap("Admin", Collections.singleton("+login")), includeDisabled);
            final List<CSVRecord> rows = CSVFormat.RFC4180.parse(new StringReader(output.toString())).getRecords();
            assertEquals(includeDisabled ? 3 : 2, rows.size());
            assertEquals("username", rows.get(0).get(0));
            assertEquals(Arrays.asList("'+login", "'=a,\"b\"\r\nc", "'-name", "'@mail", "true", "false",
                    "Admin", "", "1970-01-01T00:00:00Z"), rows.get(1).toList());
            if (includeDisabled) {
                assertEquals("disabled", rows.get(2).get(0));
            }
        }
    }
}
