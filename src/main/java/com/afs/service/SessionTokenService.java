package com.afs.service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

@Service
public class SessionTokenService {
    public static final String HEADER_SESSION = "admin-session";
    /** HttpOnly session cookie used by the browser console (SEC-03). */
    public static final String COOKIE_SESSION = "afs_session";
    private static final Duration LIFETIME = Duration.ofHours(12);
    private static final int TOKEN_BYTES = 32;

    private final SecureRandom random = new SecureRandom();
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    public String issue(String userName) {
        long now = System.currentTimeMillis();
        sessions.entrySet().removeIf(entry -> entry.getValue().expiresAt <= now);
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String token = "sess_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        sessions.put(token, new Session(userName, now + LIFETIME.toMillis()));
        return token;
    }

    public boolean validFor(String token, String userName) {
        if (token == null || token.isBlank() || userName == null || userName.isBlank()) return false;
        String owner = userFor(token);
        return owner != null && userName.equals(owner);
    }

    /** Returns the account bound to a valid, unexpired session token, otherwise null. */
    public String userFor(String token) {
        if (token == null || token.isBlank()) return null;
        Session session = sessions.get(token);
        if (session == null) return null;
        if (session.expiresAt <= System.currentTimeMillis()) {
            sessions.remove(token, session);
            return null;
        }
        return session.userName;
    }

    public void revoke(String token) {
        if (token != null) sessions.remove(token);
    }

    public void revokeUser(String userName) {
        if (userName == null) return;
        sessions.entrySet().removeIf(entry -> userName.equals(entry.getValue().userName));
    }

    private record Session(String userName, long expiresAt) {
    }
}
