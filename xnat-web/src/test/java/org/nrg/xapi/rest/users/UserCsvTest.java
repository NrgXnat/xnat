package org.nrg.xapi.rest.users;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xapi.authorization.XapiAuthorization;
import org.nrg.xapi.exceptions.InsufficientPrivilegesException;
import org.nrg.xapi.exceptions.NotAuthenticatedException;
import org.nrg.xapi.model.users.User;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xapi.rest.XapiRequestMapping;
import org.nrg.xdat.security.helpers.AccessLevel;
import org.nrg.xdat.security.services.RoleHolder;
import org.nrg.xft.security.UserI;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.servlet.http.HttpServletResponse;
import java.io.StringReader;
import java.util.*;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

public class UserCsvTest {
    @Test
    public void exportRequiresSiteAdmin() throws Exception {
        final AccessLevel level = UsersApi.class.getMethod("exportUsers", boolean.class, HttpServletResponse.class)
                .getAnnotation(XapiRequestMapping.class).restrictTo();
        assertEquals(AccessLevel.Admin, level);
        final UserI user = mock(UserI.class);
        final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/xapi/users/export/csv");
        try (MockedStatic<Roles> roles = mockStatic(Roles.class)) {
            final XapiAuthorization authorization = level.getAuthClass().getDeclaredConstructor().newInstance();
            when(user.isGuest()).thenReturn(true);
            assertThrows(NotAuthenticatedException.class, () -> authorization.check(level, null, user, request));
            when(user.isGuest()).thenReturn(false);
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
            final List<CSVRecord> rows = CSVFormat.RFC4180.parse(new StringReader(output.substring(1))).getRecords();
            assertEquals(includeDisabled ? 3 : 2, rows.size());
            assertEquals("username", rows.get(0).get(0));
            assertEquals(Arrays.asList("'+login", "'=a,\"b\"\r\nc", "'-name", "'@mail", "true", "false",
                    "Admin", "", "1970-01-01T00:00:00Z"), rows.get(1).toList());
            if (includeDisabled) {
                assertEquals("disabled", rows.get(2).get(0));
            }
        }
    }

    @Test
    public void handlesMissingFlagsAndRolesAndProtectsLeadingControls() throws Exception {
        final User user = new User();
        user.setUsername("reviewer");
        user.setFirstName("\ttext");
        user.setLastName("\rtext");
        user.setEmail("  =formula");
        final Map<String, Collection<String>> roles = new LinkedHashMap<>();
        roles.put("Reviewer", Arrays.asList(null, "reviewer"));
        roles.put(null, Collections.singleton("reviewer"));
        roles.put("Missing", null);
        roles.put("Admin", Collections.singleton("reviewer"));

        final StringBuilder output = new StringBuilder();
        assertEquals(0, UserCsv.write(output, Collections.singletonList(user), roles, false));
        output.setLength(0);
        assertEquals(1, UserCsv.write(output, Collections.singletonList(user), roles, true));
        final CSVRecord row = CSVFormat.RFC4180.parse(new StringReader(output.substring(1))).getRecords().get(1);
        assertEquals(Arrays.asList("reviewer", "'\ttext", "'\rtext", "'  =formula", "", "", "Admin, Reviewer", "", ""), row.toList());
    }

    @Test
    public void exportsUtf8AttachmentOnlyAfterQueriesSucceed() throws Exception {
        final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        final RoleHolder roles = mock(RoleHolder.class);
        final UserI admin = mock(UserI.class);
        when(admin.getUsername()).thenReturn("admin");
        final UsersApi api = new UsersApi(null, null, roles, null, null, null, jdbc, null, null, null, null) {
            @Override
            protected UserI getSessionUser() {
                return admin;
            }
        };
        final User enabled = new User();
        enabled.setUsername("Renée");
        enabled.setEnabled(true);
        final User disabled = new User();
        disabled.setUsername("disabled");
        disabled.setEnabled(false);
        try (MockedStatic<User> profiles = mockStatic(User.class)) {
            profiles.when(() -> User.getAllUsers(jdbc)).thenReturn(Arrays.asList(enabled, disabled));
            when(roles.getRolesAndUsers()).thenThrow(new IllegalStateException("query failed")).thenReturn(Collections.emptyMap());
            final HttpServletResponse failed = mock(HttpServletResponse.class);
            assertThrows(IllegalStateException.class, () -> api.exportUsers(false, failed));
            verifyNoInteractions(failed);

            for (final boolean includeDisabled : new boolean[]{false, true}) {
                final MockHttpServletResponse response = new MockHttpServletResponse();
                api.exportUsers(includeDisabled, response);
                assertEquals("text/csv;charset=UTF-8", response.getContentType());
                assertEquals("attachment; filename=\"users.csv\"", response.getHeader("Content-Disposition"));
                assertEquals("no-store", response.getHeader("Cache-Control"));
                final String csv = response.getContentAsString();
                assertEquals('\uFEFF', csv.charAt(0));
                final List<CSVRecord> rows = CSVFormat.RFC4180.parse(new StringReader(csv.substring(1))).getRecords();
                assertEquals(includeDisabled ? 3 : 2, rows.size());
                assertEquals("Renée", rows.get(1).get(0));
                if (includeDisabled) {
                    assertEquals("disabled", rows.get(2).get(0));
                }
            }
        }
    }
}
