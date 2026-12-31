package com.afs.service;

import java.net.URI;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TikTokApiServiceSecurityTest {
    private final TikTokApiService service = new TikTokApiService();
    private final HttpService http = mock(HttpService.class);

    @BeforeEach
    void setup() {
        service.httpService = http;
    }

    @Test
    void pixelLookupBuildsAnEncodedUriFromValidatedValues() {
        when(http.get(any(URI.class), anyMap())).thenReturn("""
                {"code":0,"data":{"pixels":[{"pixel_id":"PX-1","events":[
                  {"event_type":"COMPLETE_PAYMENT"},{"event_type":"ADD_TO_CART"}]}]}}
                """);

        var result = service.getPixelIdByCode("1234567890", "C_ABC-123");

        assertThat(result).containsEntry("pixelId", "PX-1");
        assertThat(result.get("eventType")).contains("COMPLETE_PAYMENT").contains("ADD_TO_CART");
        ArgumentCaptor<URI> uri = ArgumentCaptor.forClass(URI.class);
        verify(http).get(uri.capture(), anyMap());
        assertThat(uri.getValue().getScheme()).isEqualTo("https");
        assertThat(uri.getValue().getHost()).isEqualTo("business-api.tiktok.com");
        assertThat(uri.getValue().getRawQuery())
                .isEqualTo("advertiser_id=1234567890&code=C_ABC-123");
    }

    @Test
    void maliciousAdvertiserAndPixelParametersNeverReachTheOutboundClient() {
        assertBadRequest(() -> service.getPixelIdByCode("123&advertiser_id=999", "C_SAFE"));
        assertBadRequest(() -> service.getPixelIdByCode("123", "C_SAFE&advertiser_id=999"));
        assertBadRequest(() -> service.getIdentityInfo("123?injected=1"));
        assertBadRequest(() -> service.getIdentityInfo("123#fragment"));

        verify(http, never()).get(any(URI.class), anyMap());
        verify(http, never()).get(any(String.class), anyMap());
    }

    private static void assertBadRequest(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(error -> assertThat(((ResponseStatusException) error).getStatus())
                        .isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
