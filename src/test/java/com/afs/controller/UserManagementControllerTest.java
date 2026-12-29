package com.afs.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.afs.controller.filter.RootAuth;
import com.afs.dao.UserMapper;
import com.afs.dao.model.User;
import com.afs.service.PasswordService;
import com.afs.service.SessionTokenService;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

class UserManagementControllerTest {
    private UserMapper mapper;
    private PasswordService passwords;
    private SessionTokenService sessions;
    private UserManagementController controller;

    @BeforeEach
    void setUp() {
        mapper = mock(UserMapper.class);
        passwords = new PasswordService();
        sessions = new SessionTokenService();
        controller = new UserManagementController(mapper, passwords, sessions);
    }

    @Test
    void everyAdministrationEndpointRequiresRootAuth() throws Exception {
        assertRootAuth("list");
        assertRootAuth("create", String.class, UserManagementController.UserPayload.class);
        assertRootAuth("update", String.class, String.class, UserManagementController.UserPayload.class);
        assertRootAuth("resetPassword", String.class, String.class, UserManagementController.PasswordPayload.class);
    }

    @Test
    void createsAnOrdinaryUserWithHashedPasswordSiteScopeAndPermissions() {
        AtomicReference<User> saved = new AtomicReference<>();
        when(mapper.get("ops.user")).thenAnswer(invocation -> saved.get());
        when(mapper.adminAdd(any(User.class))).thenAnswer(invocation -> {
            saved.set(invocation.getArgument(0));
            return 1;
        });
        var payload = new UserManagementController.UserPayload(
                "ops.user", "StrongPass123", "运营专员", "ops@afs-media.com", "",
                "海外买量运营部", "投放优化师", "AFS Media", "负责站点投放", "teal", "Asia/Shanghai",
                0, 1, List.of("cccooperate", "askweai"), true, false, true);

        var result = controller.create("local-admin", payload);

        User created = saved.get();
        assertThat(created.getRoot()).isZero();
        assertThat(created.getStatus()).isEqualTo(User.StatusValid);
        assertThat(created.getPassword()).isNotEqualTo("StrongPass123");
        assertThat(passwords.matches("StrongPass123", created.getPassword())).isTrue();
        assertThat(created.getSiteList()).contains("cccooperate").contains("askweai");
        assertThat(created.getAutoArticle()).isTrue();
        assertThat(created.getAutoCampaign()).isFalse();
        assertThat(created.getShowMaterial()).isTrue();
        assertThat(((Map<?, ?>) result.data).get("roleLabel")).isEqualTo("普通用户");
    }

    @Test
    void preventsSelfDemotionSelfDisableAndRemovingTheLastAdmin() {
        User self = admin("local-admin");
        when(mapper.get("local-admin")).thenReturn(self);
        var demote = new UserManagementController.UserPayload(
                null, null, null, null, null, null, null, null, null, null, null,
                0, 1, null, null, null, null);
        assertThatThrownBy(() -> controller.update("local-admin", "local-admin", demote))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("不能取消自己的管理员权限");

        var disable = new UserManagementController.UserPayload(
                null, null, null, null, null, null, null, null, null, null, null,
                1, 0, null, null, null, null);
        assertThatThrownBy(() -> controller.update("local-admin", "local-admin", disable))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("不能停用当前登录账号");

        User onlyAdmin = admin("other-admin");
        when(mapper.get("other-admin")).thenReturn(onlyAdmin);
        when(mapper.listAll()).thenReturn(List.of(onlyAdmin));
        assertThatThrownBy(() -> controller.update("other-admin", "ghost-admin", demote))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("至少保留一个启用的管理员");
    }

    @Test
    void resettingAnotherUsersPasswordRevokesTheirSessions() {
        User target = admin("alice");
        target.setRoot(User.CommonUser);
        when(mapper.get("alice")).thenReturn(target);
        String token = sessions.issue("alice");
        assertThat(sessions.validFor(token, "alice")).isTrue();

        controller.resetPassword("alice", "local-admin", new UserManagementController.PasswordPayload("NewStrongPass123"));

        assertThat(sessions.validFor(token, "alice")).isFalse();
        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(mapper).updatePassword(eq("alice"), hash.capture());
        assertThat(hash.getValue()).isNotEqualTo("NewStrongPass123");
        assertThat(passwords.matches("NewStrongPass123", hash.getValue())).isTrue();
    }

    private void assertRootAuth(String name, Class<?>... parameters) throws Exception {
        Method method = UserManagementController.class.getDeclaredMethod(name, parameters);
        assertThat(method.isAnnotationPresent(RootAuth.class))
                .as(name + " must be root-only")
                .isTrue();
    }

    private static User admin(String name) {
        User user = new User();
        user.setName(name);
        user.setDisplayName(name);
        user.setRoot(User.RootUser);
        user.setStatus(User.StatusValid);
        user.setPartner("AFS Media HQ");
        user.setSiteList("[]");
        user.setAdAccountList("[]");
        return user;
    }
}
