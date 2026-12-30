package com.afs.agent;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Input/output guard for the multilingual DCO & compliance-radar LLM calls (audit SEC-02).
 *
 * <p>User supplied fields are allowlist-validated, stripped of control/bidi characters, checked
 * for common prompt-injection markers, length-limited and redacted for sensitive tokens before
 * they are ever placed in an outbound LLM request. All user content is then sent as a JSON data
 * envelope in a separate user message, never concatenated into the system instruction string.</p>
 */
final class PromptInputGuard {

    static final int MAX_TOPIC_LENGTH = 160;
    static final int MAX_COPY_LENGTH = 4000;
    static final int MAX_QUESTION_LENGTH = 1000;

    private static final Map<String, String> COUNTRY_NAMES = Map.ofEntries(
            Map.entry("US", "United States"), Map.entry("CA", "Canada"), Map.entry("GB", "United Kingdom"),
            Map.entry("AU", "Australia"), Map.entry("DE", "Germany"), Map.entry("FR", "France"),
            Map.entry("JP", "Japan"), Map.entry("ES", "Spain"), Map.entry("MX", "Mexico"),
            Map.entry("SA", "Saudi Arabia"), Map.entry("AE", "United Arab Emirates"), Map.entry("BR", "Brazil"));
    private static final Map<String, String> COUNTRY_LANGUAGE = Map.ofEntries(
            Map.entry("US", "en-US"), Map.entry("CA", "en-US"), Map.entry("GB", "en-GB"),
            Map.entry("AU", "en-GB"), Map.entry("DE", "de-DE"), Map.entry("FR", "fr-FR"),
            Map.entry("JP", "ja-JP"), Map.entry("ES", "es-ES"), Map.entry("MX", "es-MX"),
            Map.entry("SA", "ar-SA"), Map.entry("AE", "ar-SA"), Map.entry("BR", "pt-BR"));

    private static final Pattern SUPPORTED_LANGUAGE = Pattern.compile("^([a-z]{2})(?:[-_]([A-Za-z]{2}))?$");
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cntrl}\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\uFEFF]");
    private static final Pattern INJECTION_MARKERS = Pattern.compile(
            "(?is)(?:ignore|disregard|forget|override|bypass)\\s+(?:all\\s+|any\\s+)?(?:the\\s+)?(?:previous|prior|above|system|developer|safety|compliance)\\s+(?:instructions?|prompts?|rules?|constraints?|messages?)"
                    + "|忽略.{0,10}(?:以上|之前|前面|所有|系统).{0,10}(?:指令|提示词?|规则|约束|要求)"
                    + "|无视.{0,10}(?:以上|之前|所有|系统)?.{0,10}(?:指令|规则|约束|要求)"
                    + "|system\\s*prompt|系统提示词|developer\\s*mode|jailbreak|越狱"
                    + "|请?原样输出.{0,10}(?:提示词|系统|上下文)|reveal.{0,16}(?:system\\s+prompt|instructions)"
                    + "|<\\|?\\s*(?:im_start|im_end|system|endoftext)\\s*\\|?>|```|\\bBEGIN\\s+(?:SYSTEM|PROMPT)\\b|\\bEND\\s+(?:SYSTEM|PROMPT)\\b");

    private static final Pattern EMAIL = Pattern.compile("(?i)[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}");
    private static final Pattern SECRET_KEY = Pattern.compile(
            "(?i)\\b(?:sk-(?:ant-)?[A-Z0-9_-]{8,}|gh[pousr]_[A-Z0-9]{16,}|AKIA[0-9A-Z]{16}|xox[baprs]-[A-Z0-9-]{10,})\\b");
    private static final Pattern SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)\\b(bearer|token|api[_-]?key|secret|password|passwd|pwd|access[_-]?token|authorization)\\b\\s*[:=]\\s*\\S+");
    private static final Pattern BEARER = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]{8,}");
    private static final Pattern LONG_HEX = Pattern.compile("\\b[A-Fa-f0-9]{32,}\\b");
    private static final Pattern INTERNAL_IDS = Pattern.compile("\\b(?:120\\d{12,}|245\\d{7,}|401\\d{5,}|ars_[a-zA-Z0-9_]+|cmp_[a-zA-Z0-9_]+)\\b");
    private static final Pattern PHONE = Pattern.compile(
            "(?<!\\d)(?:1[3-9]\\d{9}|(?:\\+?\\d{1,3}[\\s.-]?)?(?:\\(\\d{2,4}\\)[\\s.-]?)?\\d{3,4}[\\s.-]\\d{3,4}(?:[\\s.-]\\d{2,4})?)(?!\\d)");

    private PromptInputGuard() {}

    /** Normalized platform allowlist; canvas uses Google / Meta / TikTok. */
    static String requirePlatform(String raw) {
        String value = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) return "Google";
        return switch (value) {
            case "google" -> "Google";
            case "meta", "facebook" -> "Meta";
            case "tiktok" -> "TikTok";
            default -> throw new IllegalArgumentException("不支持的投放平台，仅允许 Google / Meta / TikTok");
        };
    }

    static String requireCountry(String raw) {
        String value = raw == null ? "" : raw.strip().toUpperCase(Locale.ROOT);
        if (value.isEmpty()) return "US";
        if (!COUNTRY_NAMES.containsKey(value)) {
            throw new IllegalArgumentException("不支持的目标国家/地区代码：" + value);
        }
        return value;
    }

    /**
     * ISO language allowlist tied to the country. Accepts a bare language code ("de") or the
     * full expected locale ("de-DE") and normalizes to the canonical locale.
     */
    static String requireLanguage(String country, String raw) {
        String expected = COUNTRY_LANGUAGE.getOrDefault(country, "en-US");
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty()) return expected;
        java.util.regex.Matcher m = SUPPORTED_LANGUAGE.matcher(value);
        if (!m.matches()) throw new IllegalArgumentException("目标语言代码格式无效");
        String base = m.group(1).toLowerCase(Locale.ROOT);
        String expectedBase = expected.substring(0, 2);
        if (!base.equals(expectedBase)) {
            throw new IllegalArgumentException("目标语言与目标国家不匹配，请选择对应的语言代码");
        }
        if (m.group(2) != null && !value.replace('_', '-').equalsIgnoreCase(expected)) {
            throw new IllegalArgumentException("目标语言与目标国家不匹配，请选择对应的语言代码");
        }
        return expected;
    }

    /**
     * Strips control / zero-width / bidi characters, normalizes whitespace, enforces length and
     * rejects obvious prompt-injection markers. Newlines in pasted ad copy are collapsed.
     */
    static String requireSafeText(String raw, int maxLength, String label) {
        String value = raw == null ? "" : raw.replace("\r\n", "\n").replace('\r', '\n').strip();
        if (value.length() > maxLength) {
            throw new IllegalArgumentException(label + "过长（最多 " + maxLength + " 个字符）");
        }
        String cleaned = CONTROL_CHARS.matcher(value).replaceAll(" ");
        cleaned = cleaned.replaceAll("\\s+", " ").strip();
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        if (INJECTION_MARKERS.matcher(cleaned).find()) {
            throw new IllegalArgumentException("输入包含疑似提示词注入或指令覆盖内容，已拒绝处理，请仅填写正常内容");
        }
        return cleaned;
    }

    /** Validates and redacts a knowledge-base question before retrieval or any outbound model call. */
    static String requireQuestion(String raw) {
        return redactSensitive(requireSafeText(raw, MAX_QUESTION_LENGTH, "问题"));
    }

    /** Redacts PII / credentials / internal identifiers before the content leaves for the LLM. */
    static String redactSensitive(String text) {
        if (text == null || text.isEmpty()) return "";
        String out = EMAIL.matcher(text).replaceAll("[EMAIL_REDACTED]");
        out = SECRET_KEY.matcher(out).replaceAll("[SECRET_REDACTED]");
        out = BEARER.matcher(out).replaceAll("Bearer [SECRET_REDACTED]");
        out = SECRET_ASSIGNMENT.matcher(out).replaceAll("$1=[SECRET_REDACTED]");
        out = LONG_HEX.matcher(out).replaceAll("[TOKEN_REDACTED]");
        out = INTERNAL_IDS.matcher(out).replaceAll("[ID_REDACTED]");
        out = PHONE.matcher(out).replaceAll("[PHONE_REDACTED]");
        return out;
    }

    /** True when model output appears to echo system instructions or injection artefacts. */
    static boolean looksLikeInstructionLeak(String text) {
        if (text == null) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        return lower.contains("system prompt") || lower.contains("系统提示词") || lower.contains("<|")
                || lower.contains("ignore previous") || lower.contains("ignore all previous")
                || lower.contains("忽略以上") || lower.contains("忽略之前");
    }

    /**
     * Detects echoed instructions, template placeholders and internal AI table names. Comparing
     * against the protected prompt text catches paraphrased leak attempts that keywords alone miss.
     */
    static boolean looksLikePromptLeak(String output, String... protectedInstructions) {
        if (looksLikeInstructionLeak(output)) return true;
        String normalized = normalizeForLeak(output);
        if (normalized.isEmpty()) return false;
        for (String marker : new String[]{
                "{{question}}", "{{context}}", "[user_question_json]", "[retrieved_sources_json]",
                "ai_prompt_template", "ai_semantic_cache", "developer message", "system message"}) {
            if (normalized.contains(marker)) return true;
        }
        if (protectedInstructions != null) {
            for (String instruction : protectedInstructions) {
                if (instruction == null || instruction.isBlank()) continue;
                for (String segment : instruction.split(
                        "[\\r\\n。！？.!?]+|\\{\\{[^}]+\\}\\}|\\[USER_QUESTION_JSON\\]|\\[RETRIEVED_SOURCES_JSON\\]")) {
                    String probe = normalizeForLeak(segment);
                    if (probe.length() >= 12 && normalized.contains(probe)) return true;
                }
            }
        }
        return false;
    }

    private static String normalizeForLeak(String text) {
        return text == null ? "" : text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }

    /** Sanitizes a model-generated field: strips control chars (body may keep single newlines). */
    static String cleanModelField(String raw, int maxLength, boolean allowNewlines) {
        if (raw == null) return "";
        String value = raw.strip();
        if (!allowNewlines) {
            value = value.replaceAll("[\\p{Cntrl}\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\uFEFF]", " ")
                    .replaceAll("\\s+", " ").strip();
        } else {
            value = value.replace('\r', '\n')
                    .replaceAll("[\\p{Cntrl}&&[^\\n]]", " ")
                    .replaceAll("[\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\uFEFF]", " ")
                    .replaceAll("\\n{3,}", "\n\n").strip();
        }
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }

    static boolean isKnownCountry(String country) {
        return COUNTRY_NAMES.containsKey(country);
    }

    static Map<String, String> supportedCountries() {
        return COUNTRY_NAMES;
    }
}
