package com.afs.controller;

import com.afs.controller.filter.KiwiContext;
import com.afs.dao.AdAccountInfoMapper;
import com.afs.dao.TiktokPixelInfoMapper;
import com.afs.dao.UserMapper;
import com.afs.dao.model.AdAccountInfo;
import com.afs.dao.model.User;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConsoleDirectoryIdentityTest {
    private final UserMapper users = mock(UserMapper.class);
    private final AdAccountInfoMapper accounts = mock(AdAccountInfoMapper.class);
    private final TiktokPixelInfoMapper pixels = mock(TiktokPixelInfoMapper.class);
    private final ConsoleDirectoryController controller = new ConsoleDirectoryController(users, accounts, pixels);

    @AfterEach
    void clearIdentity() {
        KiwiContext.clear();
    }

    @Test
    void ordinaryUserChoicesComeOnlyFromAssignedAccountsAndNeverExposePixels() {
        User operator = new User();
        operator.setName("alice");
        operator.setRoot(User.CommonUser);
        operator.setStatus(User.StatusValid);
        operator.setAdAccountList("[7]");
        login(operator);

        AdAccountInfo assigned = new AdAccountInfo();
        assigned.setId(7L);
        assigned.setName("Own Google");
        assigned.setAccountId("acc-7");
        assigned.setAdPlatform("Google");
        assigned.setStatus(AdAccountInfo.StatusEnabled);
        when(accounts.getByIds(List.of(7L))).thenReturn(List.of(assigned));

        Map<?, ?> data = (Map<?, ?>) controller.campaignChoices().data;
        assertThat((List<?>) data.get("accounts")).hasSize(1);
        assertThat((List<?>) data.get("pixels")).isEmpty();
        verify(accounts).getByIds(List.of(7L));
        verify(accounts, never()).getListByQuery(0, 0);
        verify(pixels, never()).list();
    }

    @Test
    void choicesWithoutAuthenticatedContextAreRejected() {
        assertThatThrownBy(() -> controller.campaignChoices())
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatus())
                        .isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    private static void login(User user) {
        var context = new KiwiContext.Context();
        context.setUser(user);
        KiwiContext.setContext(context);
    }
}
