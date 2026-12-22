package com.afs.publicapi.utils;

import org.apache.commons.lang3.StringUtils;

public class AppUtils {
    private static final String SAFE_ARTICLE_ID = "[A-Za-z0-9._-]{1,64}";

    public static String getArticleIdFixed(String articleId) {
        if (StringUtils.isBlank(articleId)) return "";
        String candidate = articleId.strip();
        return candidate.matches(SAFE_ARTICLE_ID) ? candidate : "";
    }
}
