/*
 * core: org.nrg.xdat.security.helpers.EmailRecipientsTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.security.helpers;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.preferences.SiteConfigPreferences;
import org.nrg.xft.security.UserI;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks which addresses a user may send a message to from XNAT's pages.
 */
public class EmailRecipientsTest {
    private static final String      SENDER     = "someone@example.org";
    private static final Set<String> REGISTERED = new HashSet<>(Arrays.asList(SENDER, "another@example.org", "third@example.org"));
    private static final Predicate<String> IS_REGISTERED = REGISTERED::contains;

    @Test
    public void addressesAreSplitAtCommasAndSpaces() {
        assertThat(EmailRecipients.split("another@example.org, third@example.org  fourth@example.org,fifth@example.org", null, ""))
                .containsExactly("another@example.org", "third@example.org", "fourth@example.org", "fifth@example.org");
        assertThat(EmailRecipients.split((String) null)).isEmpty();
    }

    @Test
    public void theAddressesOfRegisteredUsersAreAccepted() {
        assertThat(refusal(Arrays.asList("another@example.org", "third@example.org"))).isEmpty();
    }

    @Test
    public void anAddressThatIsNotARegisteredUsersIsRefused() {
        assertThat(refusal(Arrays.asList("another@example.org", "nobody@example.org"))).contains(EmailRecipients.NOT_USERS_ADDRESSES);
    }

    @Test
    public void moreThanTheMostAddressesIsRefused() {
        assertThat(refusal(registered(EmailRecipients.MAX_RECIPIENTS))).isEmpty();
        assertThat(refusal(registered(EmailRecipients.MAX_RECIPIENTS + 1))).contains(EmailRecipients.TOO_MANY_ADDRESSES);
    }

    @Test
    public void theSendersOwnAddressIsNotCounted() {
        final List<String> addresses = registered(EmailRecipients.MAX_RECIPIENTS);
        addresses.add("SOMEONE@example.org");
        assertThat(refusal(addresses)).isEmpty();
    }

    @Test
    public void anAddressCountsAsOftenAsItIsGiven() {
        // The message goes to each address as it is given, so a repeat counts again, the sender's own after its first.
        assertThat(refusal(new ArrayList<>(Collections.nCopies(EmailRecipients.MAX_RECIPIENTS, "another@example.org")))).isEmpty();
        assertThat(refusal(new ArrayList<>(Collections.nCopies(EmailRecipients.MAX_RECIPIENTS + 1, "another@example.org")))).contains(EmailRecipients.TOO_MANY_ADDRESSES);

        final List<String> repeatedInCapitals = registered(EmailRecipients.MAX_RECIPIENTS);
        repeatedInCapitals.add(repeatedInCapitals.getFirst().toUpperCase());
        assertThat(refusal(repeatedInCapitals)).contains(EmailRecipients.TOO_MANY_ADDRESSES);

        final List<String> ownGivenTwice = registered(EmailRecipients.MAX_RECIPIENTS);
        ownGivenTwice.add(SENDER);
        ownGivenTwice.add("SOMEONE@example.org");
        assertThat(refusal(ownGivenTwice)).contains(EmailRecipients.TOO_MANY_ADDRESSES);

        assertThat(refusal(new ArrayList<>(Collections.nCopies(EmailRecipients.MAX_RECIPIENTS + 1, SENDER)))).isEmpty();
        assertThat(refusal(new ArrayList<>(Collections.nCopies(EmailRecipients.MAX_RECIPIENTS + 2, SENDER)))).contains(EmailRecipients.TOO_MANY_ADDRESSES);
    }

    @Test
    public void aSiteAdministratorMaySendToAnyAddress() {
        final List<String> addresses = new ArrayList<>(Collections.singletonList("nobody@example.org"));
        addresses.addAll(registered(EmailRecipients.MAX_RECIPIENTS + 1));
        assertThat(EmailRecipients.refusal(SENDER, true, addresses, address -> false)).isEmpty();
    }

    @Test
    public void theGuestAccountSendsNothing() {
        final UserI guest = mock(UserI.class);
        when(guest.isGuest()).thenReturn(true);
        assertThat(EmailRecipients.refusal(guest, Collections.singletonList("another@example.org"))).contains(EmailRecipients.LOG_IN);
        assertThat(EmailRecipients.refusal(null, Collections.singletonList("another@example.org"))).contains(EmailRecipients.LOG_IN);
    }

    @Test
    public void aUsersAddressesAreLookedUpAmongTheSitesUsers() {
        withStoredAddresses(REGISTERED, sender -> {
            assertThat(EmailRecipients.refusal(sender, Collections.singletonList("another@example.org"))).isEmpty();
            assertThat(EmailRecipients.refusal(sender, Collections.singletonList("nobody@example.org"))).contains(EmailRecipients.NOT_USERS_ADDRESSES);
        });
    }

    @Test
    public void aUsersAddressIsFoundWhateverItsCapitalsAndHowTheAccountStoresIt() {
        // The registration page stores an address with the spaces around it, and XML-escaped.
        final Set<String> stored = new HashSet<>(Arrays.asList(SENDER, "Jane.Doe@Example.org", " spaced@example.org ", "o&apos;brien@example.org"));
        withStoredAddresses(stored, sender -> {
            for (final String address : new String[]{"jane.doe@example.org", "JANE.DOE@EXAMPLE.ORG", "spaced@example.org", "O'Brien@example.org"}) {
                assertThat(EmailRecipients.refusal(sender, Collections.singletonList(address))).as(address).isEmpty();
            }
            assertThat(EmailRecipients.refusal(sender, Collections.singletonList("jane.doe@example.com"))).contains(EmailRecipients.NOT_USERS_ADDRESSES);
        });
    }

    @Test
    public void theAddressIsBoundIntoTheLookupNotWrittenIntoIt() {
        withStoredAddresses(REGISTERED, sender -> {
            EmailRecipients.refusal(sender, Collections.singletonList("o'brien@example.org"));
            final ArgumentCaptor<String>             sql        = ArgumentCaptor.forClass(String.class);
            final ArgumentCaptor<SqlParameterSource> parameters = ArgumentCaptor.forClass(SqlParameterSource.class);
            verify(_jdbc).queryForObject(sql.capture(), parameters.capture(), eq(Boolean.class));
            assertThat(sql.getValue()).contains(":address", ":escaped").doesNotContain("brien");
            assertThat(parameters.getValue().getValue("address")).isEqualTo("o'brien@example.org");
            assertThat(parameters.getValue().getValue("escaped")).isEqualTo("o&apos;brien@example.org");
            assertThat(parameters.getValue().getValue("verificationRequired")).isEqualTo(true);
        });
    }

    @Test
    public void onASiteThatRequiresEmailVerificationOnlyTheAddressOfAnAccountThatCouldLogInIsAccepted() {
        // The registration page saves an account, enabled or not, before its address is verified.
        withAccounts(true, sender -> {
            for (final String address : Arrays.asList("enabled.verified@example.org", "no.flags@example.org")) {
                assertThat(EmailRecipients.refusal(sender, Collections.singletonList(address))).as(address).isEmpty();
            }
            for (final String address : Arrays.asList("enabled.unverified@example.org", "disabled.verified@example.org", "disabled.unverified@example.org")) {
                assertThat(EmailRecipients.refusal(sender, Collections.singletonList(address))).as(address).contains(EmailRecipients.NOT_USERS_ADDRESSES);
            }
        }, ACCOUNTS);
    }

    @Test
    public void onASiteThatDoesNotRequireEmailVerificationTheAddressOfAnEnabledAccountIsAccepted() {
        withAccounts(false, sender -> {
            for (final String address : Arrays.asList("enabled.verified@example.org", "enabled.unverified@example.org", "no.flags@example.org")) {
                assertThat(EmailRecipients.refusal(sender, Collections.singletonList(address))).as(address).isEmpty();
            }
            for (final String address : Arrays.asList("disabled.verified@example.org", "disabled.unverified@example.org")) {
                assertThat(EmailRecipients.refusal(sender, Collections.singletonList(address))).as(address).contains(EmailRecipients.NOT_USERS_ADDRESSES);
            }
        }, ACCOUNTS);
    }

    @Test
    public void theDatabaseLookupFindsAnAddressWhateverItsCapitalsAndHowTheAccountStoresIt() {
        withAccounts(true, sender -> {
            for (final String address : Arrays.asList("jane.doe@example.org", "JANE.DOE@EXAMPLE.ORG", "spaced@example.org", "O'Brien@example.org")) {
                assertThat(EmailRecipients.refusal(sender, Collections.singletonList(address))).as(address).isEmpty();
            }
            assertThat(EmailRecipients.refusal(sender, Collections.singletonList("jane.doe@example.com"))).contains(EmailRecipients.NOT_USERS_ADDRESSES);
        }, new Account("jdoe", "Jane.Doe@Example.org", 1, 1), new Account("spaced", " spaced@example.org ", 1, 1), new Account("obrien", "o&apos;brien@example.org", 1, 1));
    }

    /**
     * Runs a test as a user who isn't a site administrator, with the site's accounts in a database that the lookup
     * runs its query against, on a site that does or doesn't require email verification.
     */
    private static void withAccounts(final boolean verificationRequired, final Consumer<UserI> test, final Account... accounts) {
        final SingleConnectionDataSource dataSource = new SingleConnectionDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL", true);
        try {
            final NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(dataSource);
            jdbc.getJdbcTemplate().execute("CREATE TABLE xdat_user (login VARCHAR(255), email VARCHAR(255), enabled INTEGER, verified INTEGER)");
            for (final Account account : accounts) {
                jdbc.getJdbcTemplate().update("INSERT INTO xdat_user (login, email, enabled, verified) VALUES (?, ?, ?, ?)", account.login(), account.email(), account.enabled(), account.verified());
            }
            final SiteConfigPreferences preferences = preferences(verificationRequired);
            final UserI sender = mock(UserI.class);
            when(sender.getEmail()).thenReturn(SENDER);
            try (final MockedStatic<Roles> roles = mockStatic(Roles.class);
                 final MockedStatic<XDAT> xdat = mockStatic(XDAT.class)) {
                roles.when(() -> Roles.isSiteAdmin(any(UserI.class))).thenReturn(false);
                xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(jdbc);
                xdat.when(XDAT::getSiteConfigPreferences).thenReturn(preferences);
                test.accept(sender);
            }
        } finally {
            dataSource.destroy();
        }
    }

    private static SiteConfigPreferences preferences(final boolean verificationRequired) {
        final SiteConfigPreferences preferences = mock(SiteConfigPreferences.class);
        when(preferences.getEmailVerification()).thenReturn(verificationRequired);
        return preferences;
    }

    private record Account(String login, String email, Integer enabled, Integer verified) {
    }

    private static final Account[] ACCOUNTS = {new Account("verified", "enabled.verified@example.org", 1, 1),
                                                new Account("unverified", "enabled.unverified@example.org", 1, 0),
                                                new Account("disabled", "disabled.verified@example.org", 0, 1),
                                                new Account("pending", "disabled.unverified@example.org", 0, 0),
                                                new Account("noflags", "no.flags@example.org", null, null)};

    /**
     * Runs a test as a user who isn't a site administrator, on a site whose accounts store these addresses. The
     * database lookup is stood in for: an address matches a stored one whatever their capitals and the spaces around
     * the stored one, as typed or XML-escaped. The exact-match lookup used before is stood in for too, so that the old
     * code fails these tests on what they check.
     */
    private void withStoredAddresses(final Set<String> stored, final Consumer<UserI> test) {
        final SiteConfigPreferences preferences = preferences(true);
        final UserI sender = mock(UserI.class);
        when(sender.getEmail()).thenReturn(SENDER);
        _jdbc = mock(NamedParameterJdbcTemplate.class);
        when(_jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Boolean.class))).thenAnswer(invocation -> {
            final SqlParameterSource parameters = invocation.getArgument(1);
            return stored.stream().map(String::trim).anyMatch(address -> address.equalsIgnoreCase((String) parameters.getValue("address")) || address.equalsIgnoreCase((String) parameters.getValue("escaped")));
        });
        try (final MockedStatic<Roles> roles = mockStatic(Roles.class);
             final MockedStatic<Users> users = mockStatic(Users.class);
             final MockedStatic<XDAT> xdat = mockStatic(XDAT.class)) {
            roles.when(() -> Roles.isSiteAdmin(any(UserI.class))).thenReturn(false);
            users.when(() -> Users.getUsersByEmail(anyString())).thenAnswer(invocation -> stored.contains(invocation.<String>getArgument(0)) ? Collections.singletonList(mock(UserI.class)) : Collections.emptyList());
            xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(_jdbc);
            xdat.when(XDAT::getSiteConfigPreferences).thenReturn(preferences);
            test.accept(sender);
        }
    }

    private NamedParameterJdbcTemplate _jdbc;

    private static Optional<String> refusal(final List<String> addresses) {
        return EmailRecipients.refusal(SENDER, false, addresses, address -> IS_REGISTERED.test(address) || address.startsWith("user"));
    }

    /**
     * Makes that many addresses of registered users.
     */
    private static List<String> registered(final int count) {
        final List<String> addresses = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            addresses.add("user" + i + "@example.org");
        }
        return addresses;
    }
}
