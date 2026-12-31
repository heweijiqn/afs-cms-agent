package com.afs.publicapi.utils;

import com.afs.controller.SiteController;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Shared allowlists for anonymous public API inputs. */
public final class PublicApiPolicy {
    private static final Pattern PUBLIC_CONFIG_NAME = Pattern.compile(
            "^(?:placement-[0-9]{1,4}|homeList|homeCategoryContentList|homeCategoryList|homeHotWords|feedList)$");

    private PublicApiPolicy() {
    }

    public static String requireSite(String raw) {
        String site = raw == null ? "" : raw.strip();
        if (!SiteController.sites().contains(site)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid site");
        }
        return site;
    }

    public static String requirePublicConfigName(String raw) {
        String name = raw == null ? "" : raw.strip();
        if (!PUBLIC_CONFIG_NAME.matcher(name).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Configuration key is not public");
        }
        return name;
    }
}
