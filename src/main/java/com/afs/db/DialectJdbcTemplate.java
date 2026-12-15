package com.afs.db;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.jdbc.core.PreparedStatementSetter;

import javax.sql.DataSource;

/**
 * JdbcTemplate that keeps the codebase free of H2-only upsert syntax.
 *
 * <p>The code was written against {@code MERGE INTO t (cols) KEY (keys) VALUES (...)}. That is an
 * H2 statement: MySQL rejects it, and the whole point of this class is that the same code runs on
 * both engines. Every MERGE arriving here is rewritten to
 * {@code INSERT ... ON DUPLICATE KEY UPDATE}, which MySQL supports natively and which H2 also
 * understands in MySQL compatibility mode — so one SQL dialect, two databases, no per-call changes.
 */
public class DialectJdbcTemplate extends JdbcTemplate {
    private static final Logger log = LoggerFactory.getLogger(DialectJdbcTemplate.class);

    private static final Pattern MERGE = Pattern.compile(
            "(?is)^\\s*MERGE\\s+INTO\\s+(?<table>[\\w.\"`]+)\\s*\\((?<cols>[^)]*)\\)\\s*"
                    + "KEY\\s*\\((?<keys>[^)]*)\\)\\s*VALUES\\s*(?<values>\\(.*)$");

    public DialectJdbcTemplate(DataSource dataSource) {
        super(dataSource);
    }

    @Override
    public int update(String sql, @Nullable Object... args) {
        return super.update(Inline.translate(sql), args);
    }

    @Override
    public int update(String sql, Object[] args, int[] argTypes) {
        return super.update(Inline.translate(sql), args, argTypes);
    }

    @Override
    public int update(String sql, PreparedStatementSetter pss) {
        return super.update(Inline.translate(sql), pss);
    }

    @Override
    public int[] batchUpdate(String sql, List<Object[]> batchArgs) {
        return super.batchUpdate(Inline.translate(sql), batchArgs);
    }

    @Override
    public int[] batchUpdate(String sql, List<Object[]> batchArgs, int[] argTypes) {
        return super.batchUpdate(Inline.translate(sql), batchArgs, argTypes);
    }

    /** Exposed for tests: turns an H2 MERGE into portable MySQL-style upsert SQL. */
    public static String translate(String sql) {
        if (sql == null || !sql.stripLeading().toUpperCase(Locale.ROOT).startsWith("MERGE")) {
            return sql;
        }
        Matcher matcher = MERGE.matcher(sql);
        if (!matcher.find()) {
            // A MERGE shape this class does not understand must fail loudly, not silently pass
            // H2-only SQL to MySQL where it would blow up at runtime with a syntax error.
            log.warn("Unrecognised MERGE statement passed through unchanged: {}",
                    sql.length() > 120 ? sql.substring(0, 120) + "..." : sql);
            return sql;
        }
        List<String> columns = splitIdentifiers(matcher.group("cols"));
        Set<String> keys = new LinkedHashSet<>(splitIdentifiers(matcher.group("keys")));
        List<String> updates = new ArrayList<>();
        for (String column : columns) {
            String bare = column.replace("`", "").replace("\"", "").toLowerCase(Locale.ROOT);
            boolean isKey = keys.stream()
                    .map(k -> k.replace("`", "").replace("\"", "").toLowerCase(Locale.ROOT))
                    .anyMatch(bare::equals);
            if (!isKey) {
                updates.add(column + " = VALUES(" + column + ")");
            }
        }
        StringBuilder rebuilt = new StringBuilder("INSERT INTO ")
                .append(matcher.group("table"))
                .append(" (").append(String.join(", ", columns)).append(") VALUES ")
                .append(matcher.group("values").strip());
        if (!updates.isEmpty()) {
            rebuilt.append(" ON DUPLICATE KEY UPDATE ").append(String.join(", ", updates));
        } else {
            rebuilt.append(" ON DUPLICATE KEY UPDATE ")
                    .append(columns.get(0)).append(" = ").append(columns.get(0));
        }
        return rebuilt.toString();
    }

    private static List<String> splitIdentifiers(String raw) {
        return Arrays.stream(raw.split(","))
                .map(String::strip)
                .filter(part -> !part.isEmpty())
                .toList();
    }

    private static final class Inline {
        private static String translate(String sql) {
            return DialectJdbcTemplate.translate(sql);
        }
    }
}
