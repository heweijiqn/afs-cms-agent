package com.afs.service;

import com.afs.dao.AdsenseAccountMapper;
import com.afs.dao.model.AdsenseAccount;
import com.afs.utils.AppUtils;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class AdResourceService {

    /** The mapping changes rarely; caching avoids one LIKE query per campaign per report call. */
    private static final long ACCOUNT_CACHE_TTL_MS = 60_000L;
    private record CachedAccount(AdsenseAccount account, long loadedAt) {}

    private final ConcurrentHashMap<String, CachedAccount> accountCache = new ConcurrentHashMap<>();

    @Autowired
    AdsenseAccountMapper adsenseAccountMapper;

    private AdsenseAccount accountForSite(String site) {
        if (StringUtils.isBlank(site)) return null;
        CachedAccount cached = accountCache.get(site);
        long now = System.currentTimeMillis();
        if (cached != null && now - cached.loadedAt() < ACCOUNT_CACHE_TTL_MS) {
            return cached.account();
        }
        AdsenseAccount account = adsenseAccountMapper.getBySite(site);
        accountCache.put(site, new CachedAccount(account, now));
        return account;
    }

    public String getCusChannelId(String adResourceId, String channelId, String landPageUrl) {
        if (StringUtils.isBlank(channelId) || StringUtils.isBlank(landPageUrl)) {
            return "";
        }
        String site = null;
        try {
            site = AppUtils.getSite(landPageUrl);
        } catch (Exception e) {
            log.error("error to getCusChannelId, adResourceId={}, channelId={}, landPageUrl={}", adResourceId, channelId, landPageUrl);
        }
        AdsenseAccount adsenseAccount = accountForSite(site);
        if (adsenseAccount == null) {
            log.error("getCusChannelId site={}, land={}, adsenseAccount={}", site, landPageUrl, adsenseAccount);
            return channelId;
        }
        return "partner-" + adsenseAccount.getPubId() + ":" + channelId;
    }

    public String getCusChannelId(String channelId, String landPageUrl) {
        if (StringUtils.isBlank(channelId) || StringUtils.isBlank(landPageUrl)) {
            return "";
        }
        String site = null;
        try {
            site = AppUtils.getSite(landPageUrl);
        } catch (Exception e) {
            log.error("error to getCusChannelId channelId={}, landPageUrl={}", channelId, landPageUrl);
        }
        AdsenseAccount adsenseAccount = accountForSite(site);
        if (adsenseAccount == null) {
            log.error("getCusChannelId site={}, land={}, adsenseAccount={}", site, landPageUrl, adsenseAccount);
            return channelId;
        }
        return "partner-" + adsenseAccount.getPubId() + ":" + channelId;
    }

}
