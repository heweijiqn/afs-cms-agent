package com.afs.utils;

/**
 * Neutralizes control characters before untrusted values reach a log message.
 * The Logback pattern also escapes line breaks as a second line of defence.
 */
public final class LogSanitizer {
    public static final int DEFAULT_MAX_LENGTH = 256;

    private LogSanitizer() {
    }

    public static String sanitize(String value) {
        return sanitize(value, DEFAULT_MAX_LENGTH);
    }

    public static String sanitize(String value, int maxLength) {
        if (value == null || value.isEmpty()) return "";
        int limit = maxLength > 0 ? maxLength : DEFAULT_MAX_LENGTH;
        StringBuilder out = new StringBuilder(Math.min(value.length(), limit));
        for (int i = 0; i < value.length() && out.length() < limit; i++) {
            char ch = value.charAt(i);
            boolean lineBreak = ch == '\r' || ch == '\n' || ch == '\u0085' || ch == '\u2028' || ch == '\u2029';
            out.append(lineBreak || Character.isISOControl(ch) ? '_' : ch);
        }
        return out.toString();
    }

    public static String sanitizeObject(Object value) {
        return sanitize(value == null ? "" : String.valueOf(value), DEFAULT_MAX_LENGTH);
    }
}
