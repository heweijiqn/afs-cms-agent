package com.afs.controller.filter;

import com.afs.dao.UserMapper;
import com.afs.dao.model.User;
import com.afs.service.SessionTokenService;
import com.afs.utils.*;
import com.afs.controller.filter.CmsJsonBodyFilter.CachedBodyRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.Cookie;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.MessageDigest;
import java.util.Locale;

@Slf4j
@Component
public class AuthInterceptor implements HandlerInterceptor {
    private static final String CONSOLE_HEADER = "admin-console";
    private static final String BODY_HASH_HEADER = "admin-body-md5";
    private static final Set<String> PUBLIC_ROUTES = Set.of("/", "/health", "/error", "/cms/console/mode");
    private static final Set<String> LOCAL_MAINTENANCE_ROUTES = Set.of("/open/endless/ad/resource/archive",
            "/open/adsense/data/list", "/open/ad/resource/do/last-day", "/healthX");
    private static final Set<String> CONSOLE_ADMIN_ACTIONS = Set.of(
            "/cms/ad/material/del", "/cms/ad/material/category/add", "/cms/ad/text/del",
            "/cms/ad/resource/rule/add", "/cms/ad/resource/rule/edit", "/cms/ad/resource/rule/del",
            "/cms/article/cache/clear", "/cms/ad/account/info/add",
            "/cms/adsense/account/add", "/cms/adsense/account/edit", "/cms/adsense/channel/add",
            "/cms/adsense/channel/delete", "/cms/lang/add", "/cms/lang/edit", "/cms/category/add",
            "/cms/ad/resource/rule/bind", "/cms/ad/resource/rule/unbind");
    /** Signed requests are accepted for twelve minutes; each nonce can be used once. */
    private static final long SIGNATURE_WINDOW_MS = 12 * 60 * 1000L;
    private static final long NONCE_RETENTION_MS = SIGNATURE_WINDOW_MS + 60_000L;
    private static final ConcurrentHashMap<String, Long> USED_NONCES = new ConcurrentHashMap<>();

    @Autowired
    UserMapper userMapper;
    @Autowired(required = false)
    SessionTokenService sessionTokens;

    @Value("${afs.local-workspace:false}")
    private boolean localWorkspace;

    @Override
    public boolean preHandle(HttpServletRequest httpServletRequest, HttpServletResponse httpServletResponse, Object object) throws Exception {
        if (!(object instanceof HandlerMethod)) {
            return true;
        }
        HandlerMethod handlerMethod = (HandlerMethod) object;
        Method method = handlerMethod.getMethod();
        boolean console = "1".equals(httpServletRequest.getHeader(CONSOLE_HEADER));
        String path = normalizedPath(httpServletRequest);
        if (!console && PUBLIC_ROUTES.contains(path)) {
            return true;
        }
        if ("POST".equalsIgnoreCase(httpServletRequest.getMethod()) && "/cms/user/login".equals(path)) {
            return true;
        }
        // CMS routes are authenticated by default. @NoAuth is never allowed to bypass /cms/**;
        // only explicitly public non-CMS routes (for example /open/** with their own token) may opt out.
        if (method.isAnnotationPresent(NoAuth.class) && !console && !isCmsPath(path)) {
            return true;
        }
        boolean rootRequired = method.isAnnotationPresent(RootAuth.class)
                || (localWorkspace && LOCAL_MAINTENANCE_ROUTES.contains(path))
                || CONSOLE_ADMIN_ACTIONS.contains(path);
        String userName = httpServletRequest.getHeader(Consts.HeaderUserName);
        User user = userMapper.get(userName);
        String sessionToken = httpServletRequest.getHeader(SessionTokenService.HEADER_SESSION);
        boolean sessionAuth = StringUtils.isNotBlank(sessionToken);
        boolean authenticated = false;
        if (user != null && (!localWorkspace || user.status == User.StatusValid)) {
            if (sessionAuth) {
                authenticated = sessionTokens != null && sessionTokens.validFor(sessionToken, userName)
                        && verifyAdminAuth(httpServletRequest, sessionToken, false);
            } else if (localWorkspace) {
                // CLI/QA compatibility is restricted to loopback local-cms. External deployments
                // must exchange a password for a short-lived session token.
                authenticated = verifyAdminAuth(httpServletRequest, user.password, true);
            }
        }
        // Browser console (SEC-03): the random session token lives in an HttpOnly + Secure +
        // SameSite=Strict cookie, so page scripts never hold credentials. The custom
        // admin-console header (not settable by cross-site forms without CORS) plus a same-origin
        // Origin/Referer check on state-changing requests provides CSRF protection. HMAC-signed
        // header sessions above remain supported for API/QA tooling.
        if (!authenticated && sessionTokens != null) {
            String cookieToken = sessionCookie(httpServletRequest);
            if (StringUtils.isNotBlank(cookieToken) && cookieAuthAllowed(httpServletRequest, path)) {
                String sessionUser = sessionTokens.userFor(cookieToken);
                if (StringUtils.isNotBlank(sessionUser)) {
                    User cookieUser = userMapper.get(sessionUser);
                    if (cookieUser != null && (!localWorkspace || cookieUser.status == User.StatusValid)) {
                        authenticated = true;
                        user = cookieUser;
                    }
                }
            }
        }
        if (authenticated && user != null) {
            if (rootRequired && user.root != User.RootUser) {
                onFailureLogin(httpServletResponse, "权限不够", console ? 403 : 403);
                return false;
            }
            KiwiContext.Context context = new KiwiContext.Context();
            context.setUser(user);
            KiwiContext.setContext(context);
            return true;
        } else {
            onFailureLogin(httpServletResponse, "账号或密码不正确", 401);
            return false;
        }
    }

    private static String normalizedPath(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        int parameterStart = path.indexOf(';');
        return parameterStart >= 0 ? path.substring(0, parameterStart) : path;
    }

    private static boolean isCmsPath(String path) {
        return path.equals("/cms") || path.startsWith("/cms/");
    }

    private static String sessionCookie(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie cookie : cookies) {
            if (SessionTokenService.COOKIE_SESSION.equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }

    /**
     * Cookie sessions are only accepted for console API calls carrying the custom
     * {@code admin-console: 1} header. State-changing calls additionally require a same-origin
     * Origin (or Referer) header, blocking classic cross-site form CSRF.
     */
    private static boolean cookieAuthAllowed(HttpServletRequest request, String path) {
        if (!"1".equals(request.getHeader(CONSOLE_HEADER))) return false;
        String method = request.getMethod();
        if ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method) || "OPTIONS".equalsIgnoreCase(method)) {
            return true;
        }
        String origin = request.getHeader("Origin");
        String source = StringUtils.isNotBlank(origin) ? origin : request.getHeader("Referer");
        if (StringUtils.isBlank(source)) return false;
        try {
            URI uri = URI.create(source);
            String host = uri.getHost();
            if (host == null || !host.equalsIgnoreCase(request.getServerName())) return false;
            int defaultPort = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
            int originPort = uri.getPort() == -1 ? defaultPort : uri.getPort();
            if (originPort != request.getServerPort()) return false;
            String forwardedProto = request.getHeader("X-Forwarded-Proto");
            String expectedScheme = StringUtils.isNotBlank(forwardedProto)
                    ? forwardedProto.split(",")[0].strip() : request.getScheme();
            return uri.getScheme() == null || uri.getScheme().equalsIgnoreCase(expectedScheme);
        } catch (Exception malformed) {
            return false;
        }
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception exception) {
        KiwiContext.clear();
    }

    private void onFailureLogin(HttpServletResponse response, String msg, int status) throws Exception {
        String result = JsonUtils.toJsonString(ResponseUtils.error(status, msg));
        response.setStatus(status);
        response.setContentType("application/json;charset=utf-8");
        response.getWriter().write(result);
    }

    private boolean verifyAdminAuth(HttpServletRequest request, String salt, boolean allowLocalFallback) {
        String timestamp = request.getHeader(Consts.HeaderTimestamp);
        String nonce = request.getHeader(Consts.HeaderNonce);
        String sigClient = request.getHeader(Consts.HeaderSignature);
        String sigV2 = request.getHeader(Consts.HeaderSignatureV2);

        if (StringUtils.isBlank(sigClient) && StringUtils.isBlank(sigV2)) {
            return false;
        }
        if (StringUtils.isBlank(nonce)) {
            return false;
        }
        long _t = NumberUtils.toLong(timestamp);
        long now = System.currentTimeMillis();
        if (Math.abs(now - _t) > SIGNATURE_WINDOW_MS) {
            return false;
        }
        if (!verifyBodyHash(request, salt, allowLocalFallback)) {
            return false;
        }

        TreeMap<String, String> headerMap = new TreeMap<>();
        Enumeration<String> it = request.getHeaderNames();
        while (it.hasMoreElements()) {
            String name = it.nextElement();
            String value = request.getHeader(name);
            if (StringUtils.isNotBlank(value) && name.startsWith(Consts.HeaderPrefix)
                    && !name.equals(Consts.HeaderSignature)
                    && !name.equals(Consts.HeaderSignatureV2)) {
                headerMap.put(name, value);
            }
        }
        String signatureSource = signatureSource(request, headerMap, salt);
        boolean accepted;
        if (StringUtils.isNotBlank(sigV2)) {
            // New clients: HMAC-SHA256 over the same canonical string, keyed by the account secret.
            accepted = hmacMatches(signatureSource, salt, sigV2);
            if (!accepted && allowLocalFallback && "local-admin".equals(request.getHeader(Consts.HeaderUserName))) {
                accepted = hmacMatches(signatureSource.replace(salt + "&", localKey() + "&"), localKey(), sigV2);
            }
        } else {
            if (!allowLocalFallback) return false;
            String sigServer = Coder.from(signatureSource).md5().asHexLower();
            // 本地 CMS 的密钥文件是唯一凭据来源；兼容已有 H2 库中残留的旧密码。
            accepted = constantTimeEquals(sigServer, sigClient);
            if (!accepted && allowLocalFallback && "local-admin".equals(request.getHeader(Consts.HeaderUserName))) {
                try {
                    String localKey = localKey();
                    String fallbackSource = signatureSource.replace(salt + "&", localKey + "&");
                    accepted = constantTimeEquals(Coder.from(fallbackSource).md5().asHexLower(), sigClient);
                } catch (Exception ignored) {
                    // 继续按正常签名失败处理
                }
            }
        }
        if (!accepted) {
            log.warn("Invalid CMS request signature for {}", request.getRequestURI());
            return false;
        }
        return acceptNonce(nonce, now);
    }

    private String localKey() {
        try {
            return Files.readString(Path.of("data", "local-admin.key")).strip();
        } catch (Exception missing) {
            return "";
        }
    }

    /** Constant-time comparison for hex signatures (avoids timing leaks on the MD5 fallback). */
    private static boolean constantTimeEquals(String expected, String claimed) {
        if (expected == null || claimed == null) return false;
        return MessageDigest.isEqual(expected.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
                claimed.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
    }

    private static boolean hmacMatches(String source, String key, String claimed) {
        return hmacMatches(source.getBytes(StandardCharsets.UTF_8), key, claimed);
    }

    private static boolean hmacMatches(byte[] source, String key, String claimed) {
        if (key == null || key.isEmpty() || claimed == null || claimed.isBlank()) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(source);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) hex.append(String.format("%02x", value));
            return constantTimeEquals(hex.toString(), claimed.strip());
        } catch (Exception failure) {
            return false;
        }
    }

    private String signatureSource(HttpServletRequest request, TreeMap<String, String> headers, String salt) {
        String query = request.getQueryString();
        StringBuilder sb = new StringBuilder(request.getRequestURI());
        if (StringUtils.isNotBlank(query)) {
            sb.append('?').append(query);
        }
        sb.append('&').append(request.getMethod()).append('&');
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            sb.append(entry.getKey()).append('=').append(entry.getValue()).append('&');
        }
        return sb.append(salt).append('&').toString();
    }

    /** JSON mutations must carry an HMAC-SHA256 of the exact body; legacy MD5 is local-only. */
    private boolean verifyBodyHash(HttpServletRequest request, String salt, boolean allowLocalFallback) {
        String contentType = request.getContentType();
        boolean json = contentType != null && contentType.toLowerCase().startsWith("application/json");
        if (!json) return true;
        String method = request.getMethod();
        if (!("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method) || "DELETE".equals(method))) {
            return true;
        }
        if (!(request instanceof CachedBodyRequest cached)) {
            log.warn("JSON body was not cached for {}", request.getRequestURI());
            return false;
        }
        byte[] body = cached.getBody();
        String claimedV2 = request.getHeader(Consts.HeaderBodySignatureV2);
        if (StringUtils.isNotBlank(claimedV2)) {
            boolean accepted = hmacMatches(body, salt, claimedV2);
            if (!accepted && allowLocalFallback && "local-admin".equals(request.getHeader(Consts.HeaderUserName))) {
                accepted = hmacMatches(body, localKey(), claimedV2);
            }
            return accepted;
        }
        if (!allowLocalFallback) {
            log.warn("Missing {} for {} {}", Consts.HeaderBodySignatureV2, method, request.getRequestURI());
            return false;
        }
        String claimedMd5 = request.getHeader(BODY_HASH_HEADER);
        if (StringUtils.isBlank(claimedMd5)) {
            log.warn("Missing {} for {} {}", BODY_HASH_HEADER, method, request.getRequestURI());
            return false;
        }
        String actual = Coder.from(body).md5().asHexLower();
        return constantTimeEquals(actual, claimedMd5);
    }

    private boolean acceptNonce(String nonce, long now) {
        long cutoff = now - NONCE_RETENTION_MS;
        if (USED_NONCES.size() > 4096) {
            USED_NONCES.entrySet().removeIf(entry -> entry.getValue() < cutoff);
        }
        Long previous = USED_NONCES.putIfAbsent(nonce, now);
        if (previous != null && previous >= cutoff) {
            log.warn("Rejected replayed CMS request nonce");
            return false;
        }
        if (previous != null) {
            USED_NONCES.put(nonce, now);
        }
        return true;
    }
}
