package com.afs.agent;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * SSRF guard for operator-configurable webhook destinations.
 *
 * <p>Security audit SEC-01: webhook URLs were previously accepted for any http(s) host and the
 * response body/status was echoed back to the caller. This guard enforces:</p>
 * <ul>
 *   <li>scheme allowlist (http/https only), no embedded credentials or fragments;</li>
 *   <li>hostname allowlist — Feishu / DingTalk / WeCom bot hosts by default, overridable through
 *       {@code afs.security.webhook.allowed-hosts} for self-hosted relay endpoints;</li>
 *   <li>DNS resolution and rejection of loopback, private, link-local, CGNAT, multicast,
 *       unspecified and other non-public addresses (IPv4 + IPv6, including IPv4-mapped forms),
 *       which also blocks cloud metadata endpoints such as 169.254.169.254;</li>
 *   <li>a second resolution check in {@link #validate(String)} right before sending, and the
 *       HTTP client is configured with {@code Redirect.NEVER} by the caller.</li>
 * </ul>
 */
@Component
public class WebhookUrlGuard {

    public static final Set<String> DEFAULT_ALLOWED_HOSTS = Set.of(
            "open.feishu.cn", "oapi.dingtalk.com", "qyapi.weixin.qq.com");

    @FunctionalInterface
    public interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final Set<String> allowedHosts;
    private final HostResolver resolver;

    @Autowired
    public WebhookUrlGuard(
            @Value("${afs.security.webhook.allowed-hosts:open.feishu.cn,oapi.dingtalk.com,qyapi.weixin.qq.com}")
            String allowedHosts) {
        this(parseHosts(allowedHosts), InetAddress::getAllByName);
    }

    private WebhookUrlGuard(Set<String> allowedHosts, HostResolver resolver) {
        this.allowedHosts = Set.copyOf(allowedHosts);
        this.resolver = resolver;
    }

    /** For tests: construct a guard with a custom allowlist and deterministic DNS resolver. */
    public static WebhookUrlGuard forTesting(Set<String> allowedHosts, HostResolver resolver) {
        return new WebhookUrlGuard(allowedHosts, resolver);
    }

    static Set<String> parseHosts(String raw) {
        if (raw == null || raw.isBlank()) return DEFAULT_ALLOWED_HOSTS;
        Set<String> hosts = new HashSet<>();
        for (String part : raw.split(",")) {
            String host = normalizeHost(part);
            if (!host.isEmpty()) hosts.add(host);
        }
        return hosts.isEmpty() ? DEFAULT_ALLOWED_HOSTS : hosts;
    }

    /**
     * Validate URL shape + hostname allowlist without doing DNS (safe to call when persisting a
     * configuration, keeps tests and offline setups deterministic).
     */
    public URI validateForStorage(String rawUrl) {
        return parseAndCheckHost(rawUrl);
    }

    /**
     * Full validation used immediately before an outbound request: shape + allowlist + DNS
     * resolution, rejecting any resolved non-public address (defends against DNS rebinding to
     * internal targets).
     */
    public URI validate(String rawUrl) {
        URI uri = parseAndCheckHost(rawUrl);
        String host = normalizeHost(uri.getHost());
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException failure) {
            throw new IllegalArgumentException("Webhook 域名无法解析：" + host);
        }
        if (addresses == null || addresses.length == 0) {
            throw new IllegalArgumentException("Webhook 域名无法解析：" + host);
        }
        for (InetAddress address : addresses) {
            if (isBlockedAddress(address)) {
                throw new IllegalArgumentException("Webhook 目标解析到受限制的内网/环回地址，已拒绝");
            }
        }
        return uri;
    }

    public String allowedHostsLabel() {
        return allowedHosts.stream().sorted().collect(Collectors.joining(" / "));
    }

    private URI parseAndCheckHost(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Webhook 地址不能为空");
        }
        String url = rawUrl.strip();
        if (url.length() > 2048) {
            throw new IllegalArgumentException("Webhook 地址过长");
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException malformed) {
            throw new IllegalArgumentException("Webhook 地址格式不正确");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("Webhook 地址必须以 http:// 或 https:// 开头");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("Webhook 地址不允许携带用户名或密码");
        }
        if (uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Webhook 地址不允许携带 URL 片段");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("Webhook 地址缺少主机名");
        }
        int port = uri.getPort();
        if (port != -1 && port != 80 && port != 443) {
            throw new IllegalArgumentException("Webhook 地址只允许使用默认 HTTP/HTTPS 端口");
        }
        String host = normalizeHost(uri.getHost());
        if (host.isEmpty() || !hostAllowed(host)) {
            throw new IllegalArgumentException(
                    "Webhook 地址不在允许的域名白名单内（仅允许 " + allowedHostsLabel() + "）");
        }
        return uri;
    }

    private boolean hostAllowed(String host) {
        for (String allowed : allowedHosts) {
            if (allowed.startsWith("*.")) {
                String suffix = allowed.substring(1);
                if (host.endsWith(suffix) && host.length() > suffix.length()) return true;
            } else if (host.equals(allowed)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeHost(String host) {
        if (host == null) return "";
        String normalized = host.strip().toLowerCase(Locale.ROOT);
        while (normalized.endsWith(".")) normalized = normalized.substring(0, normalized.length() - 1);
        return normalized;
    }

    /**
     * Rejects any address that is not a normal public unicast address. Uses {@link InetAddress}
     * flags where available and explicit CIDR checks for the ranges relevant to SSRF (including
     * CGNAT, documentation networks, benchmarking ranges, IPv4-mapped IPv6 and ULA/link-local).
     */
    public static boolean isBlockedAddress(InetAddress address) {
        if (address == null) return true;
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] b = address.getAddress();
        if (address instanceof Inet4Address || b.length == 4) {
            return isBlockedIpv4(b);
        }
        if (address instanceof Inet6Address || b.length == 16) {
            return isBlockedIpv6(b);
        }
        return true;
    }

    private static boolean isBlockedIpv4(byte[] b) {
        int a = b[0] & 0xff, c = b[1] & 0xff, d = b[2] & 0xff, e = b[3] & 0xff;
        if (a == 0 || a == 10 || a == 127) return true;                       // this-network, private, loopback
        if (a == 100 && c >= 64 && c <= 127) return true;                     // CGNAT 100.64.0.0/10
        if (a == 169 && c == 254) return true;                                // link-local + cloud metadata
        if (a == 172 && c >= 16 && c <= 31) return true;                      // RFC1918 172.16/12
        if (a == 192 && c == 168) return true;                                // RFC1918 192.168/16
        if (a == 192 && c == 0 && (d == 0 || d == 2)) return true;            // IETF protocol / TEST-NET-1
        if (a == 198 && (c == 18 || c == 19)) return true;                    // benchmarking 198.18/15
        if (a == 198 && c == 51 && d == 100) return true;                     // TEST-NET-2
        if (a == 203 && c == 0 && d == 113) return true;                      // TEST-NET-3
        if (a == 192 && c == 88 && d == 99) return true;                      // deprecated 6to4 relay
        if (a >= 224) return true;                                            // multicast + reserved + broadcast
        return false;
    }

    private static boolean isBlockedIpv6(byte[] b) {
        // IPv4-mapped (::ffff:a.b.c.d) and IPv4-compatible (::a.b.c.d): apply IPv4 rules.
        boolean firstTenZero = true;
        for (int i = 0; i < 10; i++) if (b[i] != 0) { firstTenZero = false; break; }
        if (firstTenZero && ((b[10] == 0xff && b[11] == 0xff) || (b[10] == 0 && b[11] == 0))) {
            return isBlockedIpv4(new byte[]{b[12], b[13], b[14], b[15]});
        }
        int b0 = b[0] & 0xff, b1 = b[1] & 0xff, b2 = b[2] & 0xff, b3 = b[3] & 0xff;
        if ((b0 & 0xfe) == 0xfc) return true;                                 // unique local fc00::/7
        if (b0 == 0xfe && (b1 & 0xc0) == 0x80) return true;                   // link-local fe80::/10
        if (b0 == 0xfe && (b1 & 0xc0) == 0xc0) return true;                   // site-local fec0::/10
        if (b0 == 0xff) return true;                                          // multicast ff00::/8
        // Allow only global unicast 2000::/3, then carve out special-purpose ranges.
        if ((b0 & 0xe0) != 0x20) return true;
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0d && b3 == 0xb8) return true; // documentation 2001:db8::/32
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x02) return true; // benchmarking 2001:2::/48
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) return true; // Teredo 2001::/32
        if (b0 == 0x20 && b1 == 0x02) return true;                            // 6to4 2002::/16
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x10) return true; // ORCHID 2001:10::/28
        return false;
    }

    /**
     * Mask webhook secrets for non-admin readers: query strings (DingTalk access_token / WeCom
     * key) and the trailing hook token (Feishu) are replaced before returning configuration.
     */
    public static String maskForDisplay(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) return "";
        try {
            URI uri = new URI(rawUrl.strip());
            String scheme = uri.getScheme() == null ? "https" : uri.getScheme();
            String host = uri.getHost() == null ? "" : uri.getHost();
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            if (path.contains("/hook/")) {
                int cut = path.lastIndexOf('/');
                path = path.substring(0, cut + 1) + "***";
            }
            StringBuilder masked = new StringBuilder(scheme).append("://").append(host);
            if (uri.getPort() != -1) masked.append(':').append(uri.getPort());
            masked.append(path);
            if (uri.getRawQuery() != null && !uri.getRawQuery().isBlank()) masked.append("?***");
            return masked.toString();
        } catch (Exception ignored) {
            return "***";
        }
    }

    @Override
    public String toString() {
        return "WebhookUrlGuard{allowedHosts=" + allowedHosts + "}";
    }

    // Keeps Arrays import used for diagnostics in older JDKs where getAllByName may include duplicates.
    static Set<String> describe(InetAddress[] addresses) {
        if (addresses == null) return Set.of();
        return Arrays.stream(addresses).map(InetAddress::getHostAddress).collect(Collectors.toSet());
    }
}
