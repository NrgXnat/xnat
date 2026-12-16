/*
 * core: org.nrg.xdat.security.DisabledAccountSessionsTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.security;

import org.junit.Test;
import org.nrg.xft.security.UserI;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Checks that disabling an account ends the sessions it has open.
 */
public class DisabledAccountSessionsTest {
    @Test
    public void everySessionOfTheAccountIsExpired() {
        final SessionRegistry registry = new SessionRegistryImpl();
        // Each login makes its own user object, so one account can be in the registry as more than one principal.
        registry.registerNewSession("first", user("alice"));
        registry.registerNewSession("second", user("alice"));

        assertThat(XDATUserMgmtServiceImpl.expireSessions(registry, "alice")).isEqualTo(2);

        assertThat(registry.getSessionInformation("first").isExpired()).isTrue();
        assertThat(registry.getSessionInformation("second").isExpired()).isTrue();
    }

    @Test
    public void theSessionsOfOtherAccountsAreLeftAlone() {
        final SessionRegistry registry = new SessionRegistryImpl();
        registry.registerNewSession("hers", user("alice"));
        registry.registerNewSession("his", user("bob"));
        registry.registerNewSession("similar", user("alice2"));

        assertThat(XDATUserMgmtServiceImpl.expireSessions(registry, "alice")).isEqualTo(1);

        assertThat(registry.getSessionInformation("his").isExpired()).isFalse();
        assertThat(registry.getSessionInformation("similar").isExpired()).isFalse();
    }

    @Test
    public void aPrincipalHeldAsAPlainNameIsMatchedToo() {
        final SessionRegistry registry = new SessionRegistryImpl();
        registry.registerNewSession("named", "alice");

        assertThat(XDATUserMgmtServiceImpl.expireSessions(registry, "alice")).isEqualTo(1);
        assertThat(registry.getSessionInformation("named").isExpired()).isTrue();
    }

    @Test
    public void anAccountWithNoSessionsIsNotAnError() {
        final SessionRegistry registry = new SessionRegistryImpl();
        registry.registerNewSession("his", user("bob"));

        assertThat(XDATUserMgmtServiceImpl.expireSessions(registry, "alice")).isZero();
        assertThat(registry.getSessionInformation("his").isExpired()).isFalse();
    }

    private static UserI user(final String username) {
        final UserI user = mock(UserI.class);
        when(user.getUsername()).thenReturn(username);
        return user;
    }
}
