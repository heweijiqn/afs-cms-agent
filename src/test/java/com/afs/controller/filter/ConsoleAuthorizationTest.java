package com.afs.controller.filter;

import com.afs.dao.UserMapper;
import com.afs.dao.model.User;
import com.afs.service.SessionTokenService;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.util.TreeMap;
import java.util.UUID;
import javax.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.method.HandlerMethod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConsoleAuthorizationTest {
    private final AuthInterceptor interceptor = new AuthInterceptor();
    private final UserMapper users = mock(UserMapper.class);
    private final String path = "/cms/ad/resource/rule/del";

    @BeforeEach
    void configure() {
        ReflectionTestUtils.setField(interceptor, "userMapper", users);
    }

    @Test
    void consoleRequiresAuthenticationEvenForLegacyNoAuthActions() throws Exception {
        var request = new MockHttpServletRequest("POST", path);
        request.addHeader("admin-console", "1");
        var response = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(request, response, handler())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void noAuthNeverBypassesCmsRoutesOutsideLocalWorkspace() throws Exception {
        var request = new MockHttpServletRequest("POST", "/cms/noauth/probe");
        var response = new MockHttpServletResponse();
        var noAuthHandler = new HandlerMethod(this, getClass().getMethod("noAuthHandler"));
        assertThat(interceptor.preHandle(request, response, noAuthHandler)).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void externalProfileRequiresSessionTokenAndBodyHmac() throws Exception {
        var tokens = new SessionTokenService();
        ReflectionTestUtils.setField(interceptor, "sessionTokens", tokens);
        ReflectionTestUtils.setField(interceptor, "localWorkspace", false);

        var user = new User();
        user.setName("sample");
        user.setPassword("$2a$12$stored-password-hash-is-not-a-signing-key");
        user.setRoot(User.RootUser);
        user.setStatus(User.StatusValid);
        when(users.get("sample")).thenReturn(user);
        String token = tokens.issue("sample");
        byte[] body = "{\"value\":1}".getBytes(StandardCharsets.UTF_8);

        var valid = sessionRequest(token, body, true);
        var approved = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(valid, approved, handler())).isTrue();
        interceptor.afterCompletion(valid, approved, handler(), null);

        var missingBodySignature = sessionRequest(token, body, false);
        var rejectedBody = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(missingBodySignature, rejectedBody, handler())).isFalse();
        assertThat(rejectedBody.getStatus()).isEqualTo(401);

        var legacyPasswordRequest = new MockHttpServletRequest("POST", path);
        legacyPasswordRequest.addHeader("admin-name", "sample");
        legacyPasswordRequest.addHeader("admin-signature-v2", "00");
        var rejectedLegacy = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(legacyPasswordRequest, rejectedLegacy, handler())).isFalse();
        assertThat(rejectedLegacy.getStatus()).isEqualTo(401);
    }

    @Test
    void localAdminStillNeedsAValidSignatureForProtectedActions() throws Exception {
        ReflectionTestUtils.setField(interceptor, "localWorkspace", true);
        var unsigned = new MockHttpServletRequest("POST", path);
        unsigned.addHeader("admin-name", "local-admin");
        var signed = signed(User.RootUser, "local-admin", true);
        var denied = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(unsigned, denied, handler())).isFalse();
        assertThat(denied.getStatus()).isEqualTo(401);
        var approved = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(signed, approved, handler())).isTrue();
        interceptor.afterCompletion(signed, approved, handler(), null);
    }

    @Test
    void rootIsRequiredForRuleChangesEvenWithoutConsoleHeader() throws Exception {
        ReflectionTestUtils.setField(interceptor, "localWorkspace", true);

        var unsigned = new MockHttpServletRequest("POST", path);
        unsigned.addHeader("admin-name", "sample");
        var denied = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(unsigned, denied, handler())).isFalse();
        assertThat(denied.getStatus()).isEqualTo(401);

        var nonRoot = signed(User.CommonUser, "sample", false);
        var forbidden = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(nonRoot, forbidden, handler())).isFalse();
        assertThat(forbidden.getStatus()).isEqualTo(403);

        var root = signed(User.RootUser, "sample", false);
        var approved = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(root, approved, handler())).isTrue();
        interceptor.afterCompletion(root, approved, handler(), null);
    }

    @Test
    void hmacSha256SignatureIsAcceptedAndTamperedSignatureIsRejected() throws Exception {
        ReflectionTestUtils.setField(interceptor, "localWorkspace", true);
        var approved = new MockHttpServletResponse();
        var signed = signedHmac(User.RootUser, "sample", true);
        assertThat(interceptor.preHandle(signed, approved, handler())).isTrue();
        interceptor.afterCompletion(signed, approved, handler(), null);

        var rejected = new MockHttpServletResponse();
        var tampered = signedHmac(User.RootUser, "sample", false);
        assertThat(interceptor.preHandle(tampered, rejected, handler())).isFalse();
        assertThat(rejected.getStatus()).isEqualTo(401);
    }

    @Test
    void legacyMd5SignatureFallbackIsRejectedEvenInLocalWorkspace() throws Exception {
        ReflectionTestUtils.setField(interceptor, "localWorkspace", true);
        var user = new User();
        user.setName("sample");
        user.setPassword("test-signing-secret");
        user.setRoot(User.CommonUser);
        user.setStatus(User.StatusValid);
        when(users.get("sample")).thenReturn(user);

        var legacy = new MockHttpServletRequest("GET", "/cms/user/profile");
        legacy.addHeader("admin-name", "sample");
        legacy.addHeader("admin-nonce", UUID.randomUUID().toString());
        legacy.addHeader("admin-timestamp", Long.toString(System.currentTimeMillis()));
        legacy.addHeader("admin-console", "1");
        legacy.addHeader("admin-signature", "0123456789abcdef0123456789abcdef");
        var response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(legacy, response, handler())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    void disabledAccountCannotUseExistingSessionOrCookieInProduction() throws Exception {
        var tokens = new SessionTokenService();
        ReflectionTestUtils.setField(interceptor, "sessionTokens", tokens);
        ReflectionTestUtils.setField(interceptor, "localWorkspace", false);
        var disabled = new User();
        disabled.setName("sample");
        disabled.setPassword("stored-password");
        disabled.setRoot(User.RootUser);
        disabled.setStatus(User.StatusInvalid);
        when(users.get("sample")).thenReturn(disabled);
        String token = tokens.issue("sample");

        var headerSession = sessionRequest(token, "{\"value\":1}".getBytes(StandardCharsets.UTF_8), true);
        var headerResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(headerSession, headerResponse, handler())).isFalse();
        assertThat(headerResponse.getStatus()).isEqualTo(401);

        var cookieSession = new MockHttpServletRequest("GET", "/cms/user/profile");
        cookieSession.addHeader("admin-console", "1");
        cookieSession.setCookies(new Cookie(SessionTokenService.COOKIE_SESSION, token));
        var cookieResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(cookieSession, cookieResponse, handler())).isFalse();
        assertThat(cookieResponse.getStatus()).isEqualTo(401);
    }

    @Test
    void httpOnlyCookieSessionAuthenticatesWithoutHmacButRequiresConsoleHeaderAndSameOrigin() throws Exception {
        var tokens = new SessionTokenService();
        ReflectionTestUtils.setField(interceptor, "sessionTokens", tokens);
        ReflectionTestUtils.setField(interceptor, "localWorkspace", false);
        var user = new User();
        user.setName("sample");
        user.setRoot(User.RootUser);
        user.setStatus(User.StatusValid);
        when(users.get("sample")).thenReturn(user);
        String token = tokens.issue("sample");

        // GET with the HttpOnly cookie + custom console header: no HMAC headers required.
        var get = new MockHttpServletRequest("GET", "/cms/user/profile");
        get.addHeader("admin-console", "1");
        get.setCookies(new Cookie(SessionTokenService.COOKIE_SESSION, token));
        var getResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(get, getResponse, handler())).isTrue();
        interceptor.afterCompletion(get, getResponse, handler(), null);

        // The custom header is the CSRF guard; without it the cookie alone is rejected.
        var noHeader = new MockHttpServletRequest("GET", "/cms/user/profile");
        noHeader.setCookies(new Cookie(SessionTokenService.COOKIE_SESSION, token));
        var noHeaderResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(noHeader, noHeaderResponse, handler())).isFalse();
        assertThat(noHeaderResponse.getStatus()).isEqualTo(401);

        // State-changing cookie requests need a same-origin Origin (or Referer).
        var post = new MockHttpServletRequest("POST", "/cms/user/profile");
        post.addHeader("admin-console", "1");
        post.setCookies(new Cookie(SessionTokenService.COOKIE_SESSION, token));
        var noOriginResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(post, noOriginResponse, handler())).isFalse();
        assertThat(noOriginResponse.getStatus()).isEqualTo(401);

        post.addHeader("Origin", "http://localhost");
        var sameOriginResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(post, sameOriginResponse, handler())).isTrue();
        interceptor.afterCompletion(post, sameOriginResponse, handler(), null);

        var crossOrigin = new MockHttpServletRequest("POST", "/cms/user/profile");
        crossOrigin.addHeader("admin-console", "1");
        crossOrigin.addHeader("Origin", "http://evil.example");
        crossOrigin.setCookies(new Cookie(SessionTokenService.COOKIE_SESSION, token));
        var crossOriginResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(crossOrigin, crossOriginResponse, handler())).isFalse();
        assertThat(crossOriginResponse.getStatus()).isEqualTo(401);

        // Revoking the session invalidates the cookie immediately.
        tokens.revoke(token);
        var revoked = new MockHttpServletRequest("GET", "/cms/user/profile");
        revoked.addHeader("admin-console", "1");
        revoked.setCookies(new Cookie(SessionTokenService.COOKIE_SESSION, token));
        var revokedResponse = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(revoked, revokedResponse, handler())).isFalse();
        assertThat(revokedResponse.getStatus()).isEqualTo(401);
    }

    @Test
    void cookieSessionRejectsSpoofedAdminNameHeader() throws Exception {
        var tokens = new SessionTokenService();
        ReflectionTestUtils.setField(interceptor, "sessionTokens", tokens);
        ReflectionTestUtils.setField(interceptor, "localWorkspace", false);
        var victim = new User();
        victim.setName("sample");
        victim.setRoot(User.CommonUser);
        victim.setStatus(User.StatusValid);
        when(users.get("sample")).thenReturn(victim);
        when(users.get("local-admin")).thenReturn(null);
        String token = tokens.issue("sample");

        var spoofed = new MockHttpServletRequest("GET", "/cms/user/profile");
        spoofed.addHeader("admin-console", "1");
        spoofed.addHeader("admin-name", "local-admin");
        spoofed.setCookies(new Cookie(SessionTokenService.COOKIE_SESSION, token));
        var response = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(spoofed, response, handler())).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
    }

    private MockHttpServletRequest signedHmac(int role, String username, boolean valid) throws Exception {
        var user = new User();
        user.setName(username);
        user.setPassword("test-signing-secret");
        user.setRoot(role);
        user.setStatus(User.StatusValid);
        when(users.get(user.getName())).thenReturn(user);
        var request = new MockHttpServletRequest("POST", path);
        var headers = new TreeMap<String, String>();
        headers.put("admin-name", user.getName());
        headers.put("admin-nonce", UUID.randomUUID().toString());
        headers.put("admin-timestamp", Long.toString(System.currentTimeMillis()));
        headers.put("admin-console", "1");
        var plain = new StringBuilder(path).append("&POST&");
        headers.forEach((name, value) -> {
            request.addHeader(name, value);
            plain.append(name).append('=').append(value).append('&');
        });
        plain.append(user.getPassword()).append('&');
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(user.getPassword().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal(plain.toString().getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte value : digest) hex.append(String.format("%02x", value));
        request.addHeader("admin-signature-v2", valid ? hex.toString() : "00" + hex.substring(2));
        return request;
    }

    private MockHttpServletRequest signed(int role, String username, boolean console) throws Exception {
        var user = new User();
        user.setName(username);
        user.setPassword("test-signing-secret");
        user.setRoot(role);
        user.setStatus(User.StatusValid);
        when(users.get(user.getName())).thenReturn(user);
        var request = new MockHttpServletRequest("POST", path);
        var headers = new TreeMap<String, String>();
        headers.put("admin-name", user.getName());
        headers.put("admin-nonce", UUID.randomUUID().toString());
        headers.put("admin-timestamp", Long.toString(System.currentTimeMillis()));
        if (console) headers.put("admin-console", "1");
        var signature = new StringBuilder(path).append("&POST&");
        headers.forEach((name, value) -> {
            request.addHeader(name, value);
            signature.append(name).append('=').append(value).append('&');
        });
        signature.append(user.getPassword()).append('&');
        request.addHeader("admin-signature-v2",
                hmacHex(user.getPassword(), signature.toString().getBytes(StandardCharsets.UTF_8)));
        return request;
    }

    private HandlerMethod handler() throws NoSuchMethodException {
        return new HandlerMethod(this, getClass().getMethod("protectedHandler"));
    }

    private CmsJsonBodyFilter.CachedBodyRequest sessionRequest(String token, byte[] body, boolean withBodyHmac)
            throws Exception {
        var base = new MockHttpServletRequest("POST", path);
        base.setContentType("application/json");
        base.setContent(body);
        var headers = new TreeMap<String, String>();
        headers.put("admin-console", "1");
        headers.put("admin-name", "sample");
        headers.put("admin-nonce", UUID.randomUUID().toString());
        headers.put("admin-timestamp", Long.toString(System.currentTimeMillis()));
        headers.put("admin-session", token);
        if (withBodyHmac) {
            headers.put("admin-body-signature-v2", hmacHex(token, body));
        }
        headers.forEach(base::addHeader);
        StringBuilder plain = new StringBuilder(path).append("&POST&");
        new TreeMap<>(headers).forEach((name, value) -> plain.append(name).append('=').append(value).append('&'));
        plain.append(token).append('&');
        base.addHeader("admin-signature-v2", hmacHex(token, plain.toString().getBytes(StandardCharsets.UTF_8)));
        return new CmsJsonBodyFilter.CachedBodyRequest(base, body);
    }

    private static String hmacHex(String key, byte[] value) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] digest = mac.doFinal(value);
        StringBuilder hex = new StringBuilder();
        for (byte item : digest) hex.append(String.format("%02x", item));
        return hex.toString();
    }

    @NoAuth
    public void noAuthHandler() {}

    public void protectedHandler() {}
}
