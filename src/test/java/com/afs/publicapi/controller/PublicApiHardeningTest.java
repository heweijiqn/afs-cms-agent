package com.afs.publicapi.controller;

import com.afs.publicapi.dao.ConfigMapper;
import com.afs.publicapi.dao.IpInfoMapper;
import com.afs.publicapi.dao.model.IpInfo;
import java.sql.Timestamp;
import java.util.Date;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PublicApiHardeningTest {

    @Test
    void publicConfigAllowsOnlyRegisteredSitesAndPublicKeys() {
        ConfigMapper mapper = mock(ConfigMapper.class);
        ConfigController controller = new ConfigController();
        ReflectionTestUtils.setField(controller, "configMapper", mapper);

        assertBadRequest(() -> controller.get("cccooperate", "appSecret"));
        assertBadRequest(() -> controller.get("evil-site", "homeList"));
        verifyNoInteractions(mapper);

        controller.get("cccooperate", "placement-020");
        verify(mapper).getConfig("cccooperate", "placement-020");
    }

    @Test
    void expiredIpLookupIsReadOnlyAndCleanupRunsOutOfBand() {
        IpInfoMapper mapper = mock(IpInfoMapper.class);
        ClientInfoController controller = new ClientInfoController();
        ReflectionTestUtils.setField(controller, "ipInfoMapper", mapper);
        IpInfo stale = new IpInfo();
        ReflectionTestUtils.setField(stale, "utime", new Date(0));
        when(mapper.getInfoByIpAndSite("cccooperate", "203.0.113.9")).thenReturn(stale);

        Map<?, ?> data = (Map<?, ?>) controller.getList("cccooperate", "203.0.113.9").data;
        assertThat(data.get("todayReport")).isEqualTo(false);
        verify(mapper).getInfoByIpAndSite("cccooperate", "203.0.113.9");
        verify(mapper, never()).delete("cccooperate", "203.0.113.9");

        controller.purgeExpiredReports();
        verify(mapper).deleteOlderThan(any(Timestamp.class));
    }

    private static void assertBadRequest(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatus())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
