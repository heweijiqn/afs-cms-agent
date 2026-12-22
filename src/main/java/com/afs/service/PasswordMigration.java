package com.afs.service;

import java.util.List;
import java.util.Map;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** One-time startup migration from legacy plaintext passwords to BCrypt hashes. */
@Component
@Order(1)
public class PasswordMigration implements ApplicationRunner {
    private final JdbcTemplate database;
    private final PasswordService passwords;

    public PasswordMigration(JdbcTemplate database, PasswordService passwords) {
        this.database = database;
        this.passwords = passwords;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Map<String, Object>> rows;
        try {
            rows = database.queryForList("SELECT name, password FROM `user` WHERE password IS NOT NULL AND password <> ''");
        } catch (Exception ignored) {
            return;
        }
        for (Map<String, Object> row : rows) {
            String name = String.valueOf(row.get("name"));
            String password = String.valueOf(row.get("password"));
            if (!passwords.needsUpgrade(password)) continue;
            try {
                database.update("UPDATE `user` SET password = ?, utime = CURRENT_TIMESTAMP WHERE name = ?",
                        passwords.encodeForStorage(password), name);
            } catch (Exception ignored) {
                // Leave the row untouched; login still performs a lazy migration if the value is valid.
            }
        }
    }
}
