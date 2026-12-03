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
import org.nrg.xdat.services.UserRoleService;
import org.nrg.xft.ItemI;
import org.nrg.xft.XFT;
import org.nrg.xft.event.XftItemEvent;
import org.nrg.xft.event.persist.PersistentWorkflowI;
import org.nrg.xft.event.persist.PersistentWorkflowUtils;
import org.nrg.xft.utils.SaveItemHelper;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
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
    private UserRoleService                       _userRoleService;
    private XDATUser                              _admin;

    @Before
    public void setUp() {
        _userRoleService = mock(UserRoleService.class);
        final ContextService contextService = mock(ContextService.class);
        when(contextService.getBean(UserRoleService.class)).thenReturn(_userRoleService);

        _xdat = mockStatic(XDAT.class);
        _xdat.when(XDAT::getContextService).thenReturn(contextService);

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
        _saveItemHelper.close();
        _workflows.close();
        _xdat.close();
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

    private void verifyOneUpdateEvent() {
        _xdat.verify(() -> XDAT.triggerUserIEvent(USERNAME, XftItemEvent.UPDATE, ImmutableMap.of(OPERATION, OPERATION_DELETE_ROLE, Roles.ROLE, ROLE)));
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
