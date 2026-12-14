/*
 * core: org.nrg.xdat.security.AuthenticatorAliasTokenTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.security;

import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.security.user.exceptions.UserNotFoundException;
import org.nrg.xdat.services.AliasTokenService;
import org.nrg.xft.security.UserI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests that {@link Authenticator} checks an alias token's secret before it returns the token's owner.
 */
public class AuthenticatorAliasTokenTest {
    private static final String ALIAS  = "4e0f5a3c-9d1b-4c7e-8a2f-6b1d0c9e8f7a";
    private static final String SECRET = "the-real-secret";

    private final AliasTokenService tokens = mock(AliasTokenService.class);
    private final UserI             owner  = mock(UserI.class);
    private       Authenticator     authenticator;

    @Before
    public void setUp() {
        authenticator = spy(new Authenticator());
        doReturn(tokens).when(authenticator).getAliasTokenService();
        when(tokens.validateToken(ALIAS, SECRET)).thenReturn("owner");
        when(owner.isEnabled()).thenReturn(true);
    }

    @Test
    public void theAliasAndItsSecretAuthenticateAsTheOwner() throws Exception {
        try (final MockedStatic<Users> users = usersWithOwner()) {
            assertThat(authenticator.authenticate(new Authenticator.Credentials(ALIAS, SECRET))).isSameAs(owner);
        }
    }

    @Test
    public void theAliasWithAWrongSecretAuthenticatesNobody() throws Exception {
        try (final MockedStatic<Users> users = usersWithOwner()) {
            assertThat(authenticator.authenticate(new Authenticator.Credentials(ALIAS, "not-the-secret"))).isNull();
        }
    }

    @Test
    public void theAliasWithNoSecretAuthenticatesNobody() throws Exception {
        try (final MockedStatic<Users> users = usersWithOwner()) {
            assertThat(authenticator.authenticate(new Authenticator.Credentials(ALIAS, null))).isNull();
            assertThat(authenticator.authenticate(new Authenticator.Credentials(ALIAS, ""))).isNull();
        }
    }

    @Test
    public void theTokenIsNeverLookedUpByAliasAlone() throws Exception {
        try (final MockedStatic<Users> users = usersWithOwner()) {
            authenticator.authenticate(new Authenticator.Credentials(ALIAS, "not-the-secret"));
            authenticator.authenticate(new Authenticator.Credentials(ALIAS, SECRET));
        }
        verify(tokens, never()).locateToken(anyString());
    }

    @Test
    public void aTokenWhoseOwnerIsDisabledAuthenticatesNobody() throws Exception {
        when(owner.isEnabled()).thenReturn(false);
        try (final MockedStatic<Users> users = usersWithOwner()) {
            assertThat(authenticator.authenticate(new Authenticator.Credentials(ALIAS, SECRET))).isNull();
        }
    }

    @Test
    public void anAliasThatNamesNoTokenAuthenticatesNobody() throws Exception {
        final String unknown = "00000000-0000-4000-8000-000000000000";
        try (final MockedStatic<Users> users = usersWithOwner()) {
            users.when(() -> Users.getUser(unknown)).thenThrow(new UserNotFoundException(unknown));
            assertThat(authenticator.authenticate(new Authenticator.Credentials(unknown, SECRET))).isNull();
        }
    }

    @Test
    public void aUsernameAndPasswordStillAuthenticate() throws Exception {
        final UserI someone = mock(UserI.class);
        try (final MockedStatic<Users> users = mockStatic(Users.class)) {
            users.when(() -> Users.getUser("someone")).thenReturn(someone);
            users.when(() -> Users.authenticate(any(UserI.class), any(Authenticator.Credentials.class))).thenReturn(true);

            assertThat(authenticator.authenticate(new Authenticator.Credentials("someone", "password"))).isSameAs(someone);
        }
        verify(tokens, never()).validateToken(anyString(), anyString());
    }

    @Test
    public void aWrongPasswordForAUsernameIsNotRetriedAsAToken() throws Exception {
        final UserI someone = mock(UserI.class);
        try (final MockedStatic<Users> users = mockStatic(Users.class)) {
            users.when(() -> Users.getUser("someone")).thenReturn(someone);
            users.when(() -> Users.authenticate(any(UserI.class), any(Authenticator.Credentials.class))).thenReturn(false);

            assertThat(authenticator.authenticate(new Authenticator.Credentials("someone", "wrong"))).isNull();
        }
        verify(tokens, never()).validateToken(anyString(), anyString());
    }

    /**
     * No account is named by the alias, as in a real system, and the token belongs to another account.
     */
    private MockedStatic<Users> usersWithOwner() {
        final MockedStatic<Users> users = mockStatic(Users.class);
        users.when(() -> Users.getUser(ALIAS)).thenThrow(new UserNotFoundException(ALIAS));
        users.when(() -> Users.getUser("owner")).thenReturn(owner);
        return users;
    }
}
