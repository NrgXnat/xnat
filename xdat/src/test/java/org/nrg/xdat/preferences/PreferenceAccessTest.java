package org.nrg.xdat.preferences;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.nrg.xdat.configuration.mocks.MockUser;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xft.security.UserI;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringJUnit4ClassRunner;

import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.AssertionsForInterfaceTypes.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

@RunWith(SpringJUnit4ClassRunner.class)
@ContextConfiguration(classes = PreferenceAccessTestConfig.class)
public class PreferenceAccessTest {
    private static final List<String> PUBLIC_PREFS        = Arrays.asList("publicOne", "publicTwo", "publicThree");
    private static final List<String> AUTHENTICATED_PREFS = Arrays.asList("authenticatedOne", "authenticatedTwo", "authenticatedThree");
    private static final List<String> ADMIN_PREFS         = Arrays.asList("adminOne", "adminTwo", "adminThree");

    private static final List<String> ALL_PREFS           = Stream.of(ADMIN_PREFS, AUTHENTICATED_PREFS, PUBLIC_PREFS).flatMap(List::stream).collect(Collectors.toList());

    private AbstractJsonBasedPreferenceAccess _access;
    private UserI                             _admin;
    private UserI                             _authenticated;
    private UserI                             _guest;
    // Stands in for the role tables, which Roles.isSiteAdmin(UserI) reads on every call.
    private MockedStatic<Roles>               _roles;

    @Autowired
    public void setPreferenceAccess(final PreferenceAccess testPreferenceAccess) {
        _access = (AbstractJsonBasedPreferenceAccess) testPreferenceAccess;
    }

    @Before
    public void setup() {
        final MockUser admin = new MockUser();
        admin.setUsername("admin");
        admin.setAuthorities(Users.AUTHORITIES_ADMIN);
        _admin = admin;

        final MockUser authenticated = new MockUser();
        authenticated.setUsername("authenticated");
        authenticated.setAuthorities(Users.AUTHORITIES_USER);
        _authenticated = authenticated;

        final MockUser guest = new MockUser();
        guest.setUsername("guest");
        guest.setAuthorities(Users.AUTHORITIES_ANONYMOUS);
        _guest = guest;

        _roles = mockStatic(Roles.class);
        _roles.when(() -> Roles.isSiteAdmin(same(_admin))).thenReturn(true);
    }

    @After
    public void tearDown() {
        _roles.close();
    }

    @Test
    public void testSiteConfigAccess() {
        final List<Boolean> adminAccesses = Stream.concat(ADMIN_PREFS.stream(), Stream.concat(AUTHENTICATED_PREFS.stream(), PUBLIC_PREFS.stream())).map(pref -> _access.canRead(_admin, pref)).collect(Collectors.toList());
        assertThat(adminAccesses).isNotNull().isNotEmpty().hasSize(9).containsOnly(Boolean.TRUE);
        final List<Boolean> authenticatedAccesses = Stream.concat(ADMIN_PREFS.stream(), Stream.concat(AUTHENTICATED_PREFS.stream(), PUBLIC_PREFS.stream())).map(pref -> _access.canRead(_authenticated, pref)).collect(Collectors.toList());
        assertThat(authenticatedAccesses).isNotNull().isNotEmpty().hasSize(9).containsExactly(Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
        final List<Boolean> guestAccesses = Stream.concat(ADMIN_PREFS.stream(), Stream.concat(AUTHENTICATED_PREFS.stream(), PUBLIC_PREFS.stream())).map(pref -> _access.canRead(_guest, pref)).collect(Collectors.toList());
        assertThat(guestAccesses).isNotNull().isNotEmpty().hasSize(9).containsExactly(Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
    }

    /**
     * The account lost the Administrator role after sign-in: the authorities cached on the user object still say
     * admin, the role tables don't.
     */
    @Test
    public void testDemotedAdminReadsOnlyAuthenticatedPreferences() {
        _roles.when(() -> Roles.isSiteAdmin(same(_admin))).thenReturn(false);
        assertThat(ALL_PREFS.stream().map(pref -> _access.canRead(_admin, pref)).collect(Collectors.toList()))
                .containsExactly(Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
    }

    /**
     * The account gained the Administrator role after sign-in: the cached authorities still say user.
     */
    @Test
    public void testPromotedUserReadsAllPreferences() {
        _roles.when(() -> Roles.isSiteAdmin(same(_authenticated))).thenReturn(true);
        assertThat(ALL_PREFS.stream().map(pref -> _access.canRead(_authenticated, pref)).collect(Collectors.toList())).hasSize(9).containsOnly(Boolean.TRUE);
    }

    @Test
    public void testReadablePreferencesChecksRoleTablesOnce() {
        final Predicate<String> admin = _access.readablePreferences(_admin);
        assertThat(ALL_PREFS.stream().filter(admin).collect(Collectors.toList())).containsExactlyElementsOf(ALL_PREFS);
        _roles.verify(() -> Roles.isSiteAdmin(same(_admin)), times(1));

        final Predicate<String> authenticated = _access.readablePreferences(_authenticated);
        assertThat(ALL_PREFS.stream().filter(authenticated).collect(Collectors.toList())).containsExactlyElementsOf(Stream.concat(AUTHENTICATED_PREFS.stream(), PUBLIC_PREFS.stream()).collect(Collectors.toList()));
        _roles.verify(() -> Roles.isSiteAdmin(same(_authenticated)), times(1));
    }

    @Test
    public void testGuestNeverChecksRoleTables() {
        final Predicate<String> guest = _access.readablePreferences(_guest);
        assertThat(ALL_PREFS.stream().filter(guest).collect(Collectors.toList())).containsExactlyElementsOf(PUBLIC_PREFS);
        _roles.verify(() -> Roles.isSiteAdmin(any(UserI.class)), never());
    }
}
