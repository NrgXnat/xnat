package org.nrg.xdat.security;

import com.google.common.collect.ImmutableMap;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.MockedStatic;
import org.nrg.framework.services.ContextService;
import org.nrg.xdat.XDAT;
import org.nrg.xdat.entities.UserRole;
import org.nrg.xdat.security.helpers.Roles;
import org.nrg.xdat.security.services.RoleHolder;
import org.nrg.xdat.services.UserRoleService;
import org.nrg.xft.ItemI;
import org.nrg.xft.XFT;
import org.nrg.xft.event.XftItemEvent;
import org.nrg.xft.event.persist.PersistentWorkflowI;
import org.nrg.xft.event.persist.PersistentWorkflowUtils;
import org.nrg.xft.utils.SaveItemHelper;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.nrg.xdat.security.helpers.Roles.OPERATION_DELETE_ROLE;
import static org.nrg.xft.event.XftItemEventI.OPERATION;

public class TestXDATUserDeleteRole {
    private static final String USERNAME = "jdoe";
    private static final String ROLE     = "DataManager";

    private MockedStatic<XDAT>                    _xdat;
    private MockedStatic<PersistentWorkflowUtils> _workflows;
    private MockedStatic<SaveItemHelper>          _saveItemHelper;
    private ContextService                        _contextService;
    private UserRoleService                       _userRoleService;
    private XDATUser                              _admin;

    @Before
    public void setUp() {
        _userRoleService = mock(UserRoleService.class);
        _contextService = mock(ContextService.class);
        when(_contextService.getBean(UserRoleService.class)).thenReturn(_userRoleService);

        _xdat = mockStatic(XDAT.class);
        _xdat.when(XDAT::getContextService).thenReturn(_contextService);

        _workflows = mockStatic(PersistentWorkflowUtils.class);
        _workflows.when(() -> PersistentWorkflowUtils.getOrCreateWorkflowData(isNull(), any(), anyString(), any(), any(), any()))
                  .thenReturn(mock(PersistentWorkflowI.class));

        _saveItemHelper = mockStatic(SaveItemHelper.class);

        _admin = mock(XDATUser.class);
        when(_admin.isSiteAdmin()).thenReturn(true);
        when(_admin.getUsername()).thenReturn("admin");
    }

    @After
    public void tearDown() {
        if (_saveItemHelper != null) {
            _saveItemHelper.close();
        }
        if (_workflows != null) {
            _workflows.close();
        }
        if (_xdat != null) {
            _xdat.close();
        }
    }

    @Test
    public void deletesARoleHeldInBothStoresFromBoth() throws Exception {
        final XDATUser user = userWithXftRole(ROLE);
        final UserRole userRole = mock(UserRole.class);
        when(_userRoleService.findUserRole(USERNAME, ROLE)).thenReturn(userRole);

        assertThat(user.deleteRole(_admin, ROLE)).isTrue();

        _saveItemHelper.verify(() -> SaveItemHelper.unauthorizedRemoveChild(any(), eq("xdat:user/assigned_roles/assigned_role"), any(), eq(_admin), any()));
        verify(_userRoleService).delete(userRole);
        verifyOneUpdateEvent();
    }

    @Test
    public void deletesARoleHeldOnlyInTheXftStore() throws Exception {
        final XDATUser user = userWithXftRole(ROLE);

        assertThat(user.deleteRole(_admin, ROLE)).isTrue();

        _saveItemHelper.verify(() -> SaveItemHelper.unauthorizedRemoveChild(any(), eq("xdat:user/assigned_roles/assigned_role"), any(), eq(_admin), any()));
        verify(_userRoleService, never()).delete(any());
        verifyOneUpdateEvent();
    }

    @Test
    public void firesTheUpdateEventWhenOnlyTheXftDeleteSucceeds() throws Exception {
        final XDATUser user = userWithXftRole(ROLE);
        final UserRole userRole = mock(UserRole.class);
        when(_userRoleService.findUserRole(USERNAME, ROLE)).thenReturn(userRole);
        doThrow(new RuntimeException("database unavailable")).when(_userRoleService).delete(userRole);

        assertThatThrownBy(() -> user.deleteRole(_admin, ROLE)).hasMessage("database unavailable");

        _saveItemHelper.verify(() -> SaveItemHelper.unauthorizedRemoveChild(any(), eq("xdat:user/assigned_roles/assigned_role"), any(), eq(_admin), any()));
        verifyOneUpdateEvent();
    }

    @Test
    public void deletesARoleHeldOnlyInTheUserRoleStore() throws Exception {
        final XDATUser user = userWithXftRole(null);
        final UserRole userRole = mock(UserRole.class);
        when(_userRoleService.findUserRole(USERNAME, ROLE)).thenReturn(userRole);

        assertThat(user.deleteRole(_admin, ROLE)).isTrue();

        verify(_userRoleService).delete(userRole);
        verifyOneUpdateEvent();
    }

    @Test
    public void reportsNoChangeForARoleTheUserDoesNotHold() throws Exception {
        final XDATUser user = userWithXftRole(null);

        assertThat(user.deleteRole(_admin, ROLE)).isFalse();

        _xdat.verify(() -> XDAT.triggerUserIEvent(anyString(), anyString(), any()), never());
    }

    @Test
    public void refusesToRemoveTheLastAdministrator() throws Exception {
        final XDATUser user = userWithXftRole(UserRole.ROLE_ADMINISTRATOR);
        final UserRole userRole = mock(UserRole.class);
        when(_userRoleService.findUserRole(USERNAME, UserRole.ROLE_ADMINISTRATOR)).thenReturn(userRole);
        administrators(USERNAME);

        assertThatThrownBy(() -> user.deleteRole(_admin, UserRole.ROLE_ADMINISTRATOR)).isInstanceOf(IllegalArgumentException.class);

        _saveItemHelper.verify(() -> SaveItemHelper.unauthorizedRemoveChild(any(), any(), any(), any(), any()), never());
        verify(_userRoleService, never()).delete(any());
        _xdat.verify(() -> XDAT.triggerUserIEvent(anyString(), anyString(), any()), never());
    }

    @Test
    public void removesTheAdministratorRoleWhenAnotherAdministratorRemains() throws Exception {
        final XDATUser user = userWithXftRole(UserRole.ROLE_ADMINISTRATOR);
        final UserRole userRole = mock(UserRole.class);
        when(_userRoleService.findUserRole(USERNAME, UserRole.ROLE_ADMINISTRATOR)).thenReturn(userRole);
        administrators(USERNAME, "admin");

        assertThat(user.deleteRole(_admin, UserRole.ROLE_ADMINISTRATOR)).isTrue();

        _saveItemHelper.verify(() -> SaveItemHelper.unauthorizedRemoveChild(any(), eq("xdat:user/assigned_roles/assigned_role"), any(), eq(_admin), any()));
        verify(_userRoleService).delete(userRole);
    }

    private void verifyOneUpdateEvent() {
        _xdat.verify(() -> XDAT.triggerUserIEvent(USERNAME, XftItemEvent.UPDATE, ImmutableMap.of(OPERATION, OPERATION_DELETE_ROLE, Roles.ROLE, ROLE)));
    }

    /**
     * Makes the given users the site's administrators, all enabled and verified. Like the database, the count query
     * fails on an empty list of logins.
     */
    private void administrators(final String... usernames) {
        final RoleHolder roleHolder = mock(RoleHolder.class);
        when(roleHolder.getUsers(UserRole.ROLE_ADMINISTRATOR)).thenReturn(new HashSet<>(Arrays.asList(usernames)));
        when(_contextService.getBean(RoleHolder.class)).thenReturn(roleHolder);

        final NamedParameterJdbcTemplate template = mock(NamedParameterJdbcTemplate.class);
        when(template.queryForObject(anyString(), any(SqlParameterSource.class), eq(Integer.class))).thenAnswer(invocation -> {
            final Collection<?> logins = (Collection<?>) invocation.<SqlParameterSource>getArgument(1).getValue("admins");
            if (logins.isEmpty()) {
                throw new BadSqlGrammarException("count", invocation.getArgument(0), new SQLException("syntax error at or near \")\""));
            }
            return logins.size();
        });
        _xdat.when(XDAT::getNamedParameterJdbcTemplate).thenReturn(template);
    }

    private XDATUser userWithXftRole(final String xftRole) throws Exception {
        final XDATUser user = spy(new XDATUser());
        doReturn(USERNAME).when(user).getUsername();
        doReturn("2").when(user).getStringProperty("xdat_user_id");
        doReturn(null).when(user).getItem();
        final List<ItemI> assignedRoles = new ArrayList<>();
        if (xftRole != null) {
            final ItemI assignedRole = mock(ItemI.class);
            when(assignedRole.getStringProperty("role_name")).thenReturn(xftRole);
            assignedRoles.add(assignedRole);
        }
        doReturn(assignedRoles).when(user).getChildItems(XFT.PREFIX + ":user.assigned_roles.assigned_role");
        return user;
    }
}
