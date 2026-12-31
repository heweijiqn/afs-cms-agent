package com.afs.service;

import com.afs.agent.WebhookUrlGuard;
import com.afs.controller.SiteController;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** SSRF protection for user-supplied TikTok material URLs. */
@Component
public class MediaDownloadGuard {
    @FunctionalInterface
    public interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private static final Set<String> DEFAULT_HOSTS = Set.of(
            "*.tiktokcdn.com", "*.tiktokcdn-us.com", "*.tiktokv.com", "*.tiktok.com",
            "*.byteoversea.com", "*.ibytedtos.com", "*.ttwstatic.com");

    private final Set<String> allowedHosts;
    private final HostResolver resolver;

    @Autowired
    public MediaDownloadGuard(@Value("${afs.security.media.allowed-hosts:}") String configuredHosts) {
        this(allowedHosts(configuredHosts), InetAddress::getAllByName);
    }

    private MediaDownloadGuard(Set<String> allowedHosts, HostResolver resolver) {
        this.allowedHosts = Set.copyOf(allowedHosts);
        this.resolver = resolver;
    }

    public static MediaDownloadGuard forTesting(Set<String> hosts, HostResolver resolver) {
        return new MediaDownloadGuard(Set.copyOf(hosts), resolver);
    }

    public URI validateForStorage(String rawUrl) {
        return parseAndCheckHost(rawUrl);
    }

    public URI validate(String rawUrl) {
        URI uri = parseAndCheckHost(rawUrl);
        String host = normalizeHost(uri.getHost());
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException failure) {
            throw new IllegalArgumentException("Media host cannot be resolved: " + host);
        }
        if (addresses == null || addresses.length == 0) {
            throw new IllegalArgumentException("Media host cannot be resolved: " + host);
        }
        for (InetAddress address : addresses) {
            if (WebhookUrlGuard.isBlockedAddress(address)) {
                throw new IllegalArgumentException("Media URL resolves to a blocked internal address");
            }
        }
        return uri;
    }

    private URI parseAndCheckHost(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Media URL is required");
        }
        String url = rawUrl.strip();
        if (url.length() > 2048) {
            throw new IllegalArgumentException("Media URL is too long");
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException malformed) {
            throw new IllegalArgumentException("Invalid media URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme)) {
            throw new IllegalArgumentException("Media URL must use HTTPS");
        }
        if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Media URL cannot contain credentials or fragments");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("Media URL has no hostname");
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            throw new IllegalArgumentException("Media URL must use the default HTTPS port");
        }
        String host = normalizeHost(uri.getHost());
        if (host.matches("[0-9.]+") || host.contains(":") || !hostAllowed(host)) {
            throw new IllegalArgumentException("Media host is not in the allowlist: " + host);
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

    private static Set<String> allowedHosts(String configured) {
        Set<String> hosts = new LinkedHashSet<>(DEFAULT_HOSTS);
        for (String site : SiteController.sites()) hosts.add("cdn." + site + ".com");
        if (configured != null) {
            for (String item : configured.split(",")) {
                String host = normalizeAllowedPattern(item);
                if (!host.isEmpty()) hosts.add(host);
            }
        }
        return hosts;
    }

    private static String normalizeAllowedPattern(String value) {
        if (value == null) return "";
        String raw = value.strip().toLowerCase(Locale.ROOT);
        boolean wildcard = raw.startsWith("*.");
        String host = normalizeHost(wildcard ? raw.substring(2) : raw);
        if (host.isEmpty()) return "";
        return wildcard ? "*." + host : host;
    }

    private static String normalizeHost(String host) {
        if (host == null) return "";
        String normalized = host.strip().toLowerCase(Locale.ROOT);
        while (normalized.endsWith(".")) normalized = normalized.substring(0, normalized.length() - 1);
        return normalized;
    }
}
