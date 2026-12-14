/*
 * core: org.nrg.xdat.security.DisabledAccountSaveTest
 * XNAT http://www.xnat.org
 * Copyright (c) 2005-2026, Washington University School of Medicine and Howard Hughes Medical Institute
 * All Rights Reserved
 *
 * Released under the Simplified BSD.
 */

package org.nrg.xdat.security;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;
import org.nrg.framework.services.ContextService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xdat.security.helpers.Users;
import org.nrg.xdat.services.AliasTokenService;
import org.nrg.xft.event.EventMetaI;
import org.nrg.xft.schema.XFTManager;
import org.nrg.xft.security.UserI;
import org.nrg.xft.utils.SaveItemHelper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks that a save which switches an account from enabled to disabled deactivates the account's alias tokens and
 * ends its sessions, through both branches of {@link XDATUserMgmtServiceImpl#save} that can disable an account.
 */
public class DisabledAccountSaveTest {
    private static final String LOGIN    = "someone";
    private static final String PASSWORD = "stored-password-hash";

    private final AliasTokenService       tokens   = mock(AliasTokenService.class);
    private final SessionRegistry         registry = new SessionRegistryImpl();
    private final EventMetaI              event    = mock(EventMetaI.class);
    private final XDATUser                stored   = account(LOGIN, true);
    private final XDATUserMgmtServiceImpl service  = new XDATUserMgmtServiceImpl(mock(NamedParameterJdbcTemplate.class));

    private MockedStatic<XDAT>           xdat;
    private MockedStatic<Users>          users;
    private MockedStatic<Roles>          roles;
    private MockedStatic<SaveItemHelper> saveItemHelper;

    @Before
    public void setUp() {
        registry.registerNewSession("theirs", principal(LOGIN));
        registry.registerNewSession("another", principal("someone-else"));

        final ContextService context = mock(ContextService.class);
        when(context.getBean(AliasTokenService.class)).thenReturn(tokens);
        when(context.getBeanSafely(SessionRegistry.class)).thenReturn(registry);
        xdat = mockStatic(XDAT.class);
        xdat.when(XDAT::getContextService).thenReturn(context);

        // The account as the database holds it is enabled. None of these saves changes its password.
        users = mockStatic(Users.class);
        users.when(() -> Users.getUser(LOGIN)).thenReturn(stored);
        users.when(() -> Users.getUpdatedPassword(any(UserI.class), any(UserI.class))).thenReturn(PASSWORD);

        roles          = mockStatic(Roles.class);
        saveItemHelper = mockStatic(SaveItemHelper.class);
    }

    @After
    public void tearDown() {
        saveItemHelper.close();
        roles.close();
        users.close();
        xdat.close();
    }

    @Test
    public void anAdministratorDisablingAnAccountEndsItsSessionsAndTokens() throws Exception {
        final XDATUser admin    = account("admin", true);
        final XDATUser disabled = account(LOGIN, false);
        roles.when(() -> Roles.isSiteAdmin(admin)).thenReturn(true);

        service.save(disabled, admin, false, event);

        // The administrator's branch saves the submitted account as it is.
        saveItemHelper.verify(() -> SaveItemHelper.authorizedSave(disabled, admin, false, false, event));
        assertTheAccountsAccessEnded();
    }

    @Test
    public void anAccountDisabledAsItselfEndsItsSessionsAndTokens() throws Exception {
        // The inactivity job disables an account by saving it as the account itself, which is not an administrator,
        // so the save takes the branch for an account that edits its own details. The job also clears verified.
        final XDATUser disabled = account(LOGIN, false);
        when(disabled.isVerified()).thenReturn(false);

        try (final MockedStatic<XFTManager> xft = mockStatic(XFTManager.class);
             final MockedConstruction<XDATUser> copies = mockConstruction(XDATUser.class)) {
            service.save(disabled, disabled, false, event);

            // That branch saves a copy that holds only the fields an account may change on itself.
            final XDATUser copy = copies.constructed().get(0);
            saveItemHelper.verify(() -> SaveItemHelper.authorizedSave(copy, disabled, false, false, event));
        }
        assertTheAccountsAccessEnded();
    }

    @Test
    public void savingAnAccountThatStaysEnabledEndsNothing() throws Exception {
        final XDATUser admin   = account("admin", true);
        final XDATUser enabled = account(LOGIN, true);
        roles.when(() -> Roles.isSiteAdmin(admin)).thenReturn(true);

        service.save(enabled, admin, false, event);

        saveItemHelper.verify(() -> SaveItemHelper.authorizedSave(enabled, admin, false, false, event));
        verify(tokens, never()).deactivateAllTokensForUser(anyString());
        assertThat(registry.getSessionInformation("theirs").isExpired()).isFalse();
    }

    private void assertTheAccountsAccessEnded() {
        verify(tokens).deactivateAllTokensForUser(LOGIN);
        assertThat(registry.getSessionInformation("theirs").isExpired()).isTrue();
        assertThat(registry.getSessionInformation("another").isExpired()).isFalse();
    }

    /**
     * An account as the database holds it, or as a caller hands it to the save.
     */
    private static XDATUser account(final String login, final boolean enabled) {
        final XDATUser account = mock(XDATUser.class);
        when(account.getLogin()).thenReturn(login);
        when(account.isEnabled()).thenReturn(enabled);
        when(account.isVerified()).thenReturn(true);
        when(account.getPassword()).thenReturn(PASSWORD);
        return account;
    }

    private static UserI principal(final String username) {
        final UserI principal = mock(UserI.class);
        when(principal.getUsername()).thenReturn(username);
        return principal;
    }
}
