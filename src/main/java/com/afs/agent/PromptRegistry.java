package com.afs.agent;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Versioned prompt registry.
 *
 * <p>Prompts used to be string literals scattered across the agent services, which makes an
 * A/B test or a rollback impossible. Every prompt now has a key, an immutable version row and
 * exactly one active version. Callers render the active version with named variables, and the
 * eval harness always records which version produced a score.
 */
@Component
class PromptRegistry {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([a-zA-Z0-9_.]+)\\s*}}");

    record Prompt(String key, int version, String role, String content, String variables) {}

    private final JdbcTemplate db;

    PromptRegistry(JdbcTemplate db) {
        this.db = db;
    }

    void seedDefaults() {
        for (Prompt prompt : defaults()) {
            Integer exists = db.queryForObject(
                    "SELECT COUNT(*) FROM ai_prompt_template WHERE prompt_key = ? AND version = ?",
                    Integer.class, prompt.key(), prompt.version());
            String note = usageNote(prompt.key());
            if (exists != null && exists > 0) {
                db.update("""
                        UPDATE ai_prompt_template SET note = ?
                        WHERE prompt_key = ? AND version = ? AND note = 'seeded'
                        """, note, prompt.key(), prompt.version());
                continue;
            }
            db.update("""
                    INSERT INTO ai_prompt_template (prompt_key, version, role, content, variables, active, note)
                    VALUES (?, ?, ?, ?, ?, 1, ?)
                    """, prompt.key(), prompt.version(), prompt.role(), prompt.content(),
                    prompt.variables(), note);
            // Only the newest seeded version stays active.
            db.update("""
                    UPDATE ai_prompt_template SET active = CASE WHEN version = ? THEN 1 ELSE 0 END
                    WHERE prompt_key = ?
                    """, prompt.version(), prompt.key());
        }
    }

    /** Renders the active version, substituting {{variable}} placeholders. */
    String render(String key, Map<String, Object> variables) {
        Prompt prompt = active(key);
        if (prompt == null) throw new IllegalArgumentException("未知提示词模板：" + key);
        String rendered = prompt.content();
        Matcher matcher = PLACEHOLDER.matcher(rendered);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            Object value = variables == null ? null : variables.get(matcher.group(1));
            matcher.appendReplacement(out, Matcher.quoteReplacement(value == null ? "" : String.valueOf(value)));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    Prompt active(String key) {
        try {
            var rows = db.query("""
                    SELECT prompt_key, version, role, content, variables FROM ai_prompt_template
                    WHERE prompt_key = ? AND active = 1 ORDER BY version DESC LIMIT 1
                    """, (rs, index) -> new Prompt(rs.getString(1), rs.getInt(2), rs.getString(3),
                            rs.getString(4), rs.getString(5)), key);
            return rows.isEmpty() ? fallback(key) : rows.get(0);
        } catch (Exception missingTable) {
            return fallback(key);
        }
    }

    private static Prompt fallback(String key) {
        return defaults().stream()
                .filter(prompt -> prompt.key().equals(key))
                .max(java.util.Comparator.comparingInt(Prompt::version))
                .orElse(null);
    }

    List<Map<String, Object>> list() {
        return db.query("""
                SELECT prompt_key, version, role, active, variables, note, ctime FROM ai_prompt_template
                ORDER BY prompt_key, version DESC
                """, (rs, index) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", rs.getString("prompt_key"));
            row.put("version", rs.getInt("version"));
            row.put("role", rs.getString("role"));
            row.put("active", rs.getInt("active") == 1);
            row.put("variables", rs.getString("variables"));
            row.put("note", rs.getString("note"));
            row.put("createdAt", rs.getTimestamp("ctime"));
            return row;
        });
    }

    Map<String, Object> detail(String key, int version) {
        List<Map<String, Object>> rows = db.query("""
                SELECT prompt_key, version, role, content, variables, active, note, ctime
                FROM ai_prompt_template WHERE prompt_key = ? AND version = ?
                """, (rs, index) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", rs.getString("prompt_key"));
            row.put("version", rs.getInt("version"));
            row.put("role", rs.getString("role"));
            row.put("content", rs.getString("content"));
            row.put("variables", rs.getString("variables"));
            row.put("active", rs.getInt("active") == 1);
            row.put("note", rs.getString("note"));
            row.put("createdAt", rs.getTimestamp("ctime"));
            return row;
        }, key, version);
        if (rows.isEmpty()) throw new IllegalArgumentException("提示词版本不存在：" + key + " v" + version);
        return rows.get(0);
    }

    Map<String, Object> activate(String key, int version) {
        Integer exists = db.queryForObject(
                "SELECT COUNT(*) FROM ai_prompt_template WHERE prompt_key = ? AND version = ?",
                Integer.class, key, version);
        if (exists == null || exists == 0) throw new IllegalArgumentException("提示词版本不存在：" + key + " v" + version);
        db.update("UPDATE ai_prompt_template SET active = CASE WHEN version = ? THEN 1 ELSE 0 END WHERE prompt_key = ?",
                version, key);
        return Map.of("key", key, "activeVersion", version);
    }

    /** Editing is append-only: the previous version remains available for rollback. */
    @Transactional
    Map<String, Object> createRevision(String key, int basedOnVersion, String newContent) {
        if (newContent == null || newContent.isBlank()) {
            throw new IllegalArgumentException("提示词正文不能为空");
        }
        String content = newContent.strip();
        if (content.length() > 20_000) {
            throw new IllegalArgumentException("提示词正文不能超过 20000 个字符");
        }
        Map<String, Object> source = detail(key, basedOnVersion);
        String variables = source.get("variables") == null ? "" : String.valueOf(source.get("variables"));
        validatePlaceholders(content, variables);
        Long nextVersion = db.queryForObject(
                "SELECT COALESCE(MAX(version), 0) + 1 FROM ai_prompt_template WHERE prompt_key = ?",
                Long.class, key);
        if (nextVersion == null) throw new IllegalStateException("无法生成提示词版本号");
        String role = String.valueOf(source.getOrDefault("role", "user"));
        String note = String.valueOf(source.getOrDefault("note", usageNote(key)));
        db.update("""
                INSERT INTO ai_prompt_template (prompt_key, version, role, content, variables, active, note)
                VALUES (?, ?, ?, ?, ?, 0, ?)
                """, key, nextVersion.intValue(), role, content, variables, note);
        activate(key, nextVersion.intValue());
        return detail(key, nextVersion.intValue());
    }

    private static void validatePlaceholders(String content, String variables) {
        Set<String> expected = new LinkedHashSet<>();
        for (String variable : variables == null ? new String[0] : variables.split(",")) {
            String value = variable.strip();
            if (!value.isEmpty()) expected.add(value);
        }
        Set<String> actual = new LinkedHashSet<>();
        Matcher matcher = PLACEHOLDER.matcher(content);
        while (matcher.find()) actual.add(matcher.group(1));
        if (!actual.equals(expected)) {
            String required = expected.isEmpty() ? "无" : String.join("、", expected.stream()
                    .map(value -> "{{" + value + "}}").toList());
            String present = actual.isEmpty() ? "无" : String.join("、", actual.stream()
                    .map(value -> "{{" + value + "}}").toList());
            throw new IllegalArgumentException(
                    "变量占位符必须与当前版本一致，要求的变量：" + required + "；当前正文变量：" + present);
        }
    }

    int activeVersion(String key) {
        Prompt prompt = active(key);
        return prompt == null ? 0 : prompt.version();
    }

    private static String usageNote(String key) {
        return switch (key) {
            case "anomaly.scan" -> "已接入：异常巡检深度解读";
            case "compliance.radar" -> "已接入：海外广告合规审核";
            case "copilot.system" -> "已接入：投放 Copilot";
            case "creative.lab" -> "已接入：广告创意生成";
            case "rag.answer" -> "已接入：知识库提问";
            case "rag.answer.strict" -> "已接入：RAG 评测严格回答";
            default -> "已接入：AI 平台";
        };
    }

    private static List<Prompt> defaults() {
        return List.of(
                new Prompt("copilot.system", 1, "system", """
                        你是 AFS 商业广告投放智能副驾驶，连接 CMS 投放数据库完成诊断与预算建议。
                        规则：只依据工具返回的数据下结论；缺证据时明确说明；金额保留两位小数；不得编造平台接口结果。
                        """, ""),
                new Prompt("anomaly.scan", 1, "user", """
                        以下是近 14 天活动指标，请判断是否存在异常并给出归因：
                        {{metrics}}
                        """, "metrics"),
                new Prompt("creative.lab", 1, "user", """
                        为 {{vertical}} 垂类在 {{market}} 市场生成 3 条 {{format}} 创意脚本，突出 {{angle}}，避免绝对化表述。
                        """, "vertical,market,format,angle"),
                new Prompt("compliance.radar", 1, "user", """
                        检查以下广告文案是否符合 {{platform}} 政策，逐条列出违规点和可执行的修改建议：
                        {{copy}}
                        """, "platform,copy"),
                new Prompt("rag.answer", 2, "user", """
                        你是 AFS 内容与投放知识库助手。仅依据下面的检索片段回答，逐句标注引用编号 [1][2]。
                        如果片段不足以回答，直接说明缺少哪些数据，不要猜测。

                        问题：{{question}}

                        检索片段：
                        {{context}}
                        """, "question,context"),
                new Prompt("rag.answer.strict", 1, "user", """
                        只输出 JSON：{"answer": "...", "citations": [1,2], "confidence": 0.0-1.0}。
                        依据下列片段作答，未覆盖的内容写进 missing。
                        问题：{{question}}
                        片段：{{context}}
                        """, "question,context")
        );
    }
}
