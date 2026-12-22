package com.afs.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class PasswordService {
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);

    public String encode(String rawPassword) {
        if (rawPassword == null || rawPassword.length() < 8) {
            throw new IllegalArgumentException("密码长度需在 8 到 72 字节之间");
        }
        return encodeForStorage(rawPassword);
    }

    /** Used only for one-time migration of legacy passwords created under the old policy. */
    public String encodeForStorage(String rawPassword) {
        if (rawPassword == null || rawPassword.isEmpty()
                || rawPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException("密码长度需在 1 到 72 字节之间");
        }
        return encoder.encode(rawPassword);
    }

    public boolean matches(String rawPassword, String storedPassword) {
        if (rawPassword == null || storedPassword == null || storedPassword.isEmpty()) return false;
        if (storedPassword.startsWith("$2a$") || storedPassword.startsWith("$2b$")
                || storedPassword.startsWith("$2y$") || storedPassword.startsWith("{bcrypt}")) {
            String hash = storedPassword.startsWith("{bcrypt}")
                    ? storedPassword.substring("{bcrypt}".length()) : storedPassword;
            return encoder.matches(rawPassword, hash);
        }
        return MessageDigest.isEqual(rawPassword.getBytes(StandardCharsets.UTF_8),
                storedPassword.getBytes(StandardCharsets.UTF_8));
    }

    public boolean needsUpgrade(String storedPassword) {
        return storedPassword != null && !storedPassword.isEmpty()
                && !(storedPassword.startsWith("$2a$") || storedPassword.startsWith("$2b$")
                || storedPassword.startsWith("$2y$") || storedPassword.startsWith("{bcrypt}"));
    }
}
