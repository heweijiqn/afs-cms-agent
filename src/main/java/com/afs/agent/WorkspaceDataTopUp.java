package com.afs.agent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps the workspace's reporting data current.
 *
 * <p>The fixture is generated once, so without this the newest row is the day the seed ran and
 * every "last 7 days" view slowly drifts into the past. On every boot (and every few hours) this
 * fills the gap between the newest stored day and today for campaigns that are still live, then
 * recomputes the campaign-level aggregates from the daily rows so spend/ROAS stay consistent.
 *
 * <p>Idempotent: each (campaign, day) row is deleted before it is re-inserted, so a crash
 * mid-run cannot double count, and a second run on the same day is a no-op.
 */
@Order(760)
@ConditionalOnProperty(name = "afs.workspace.realistic-data", havingValue = "true")
class WorkspaceDataTopUp implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(WorkspaceDataTopUp.class);
    private static final ZoneId REPORT_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int MAX_BACKFILL_DAYS = 45;
    private static final long BACKGROUND_INTERVAL_MS = 30 * 60 * 1000L;

    private final JdbcTemplate db;
    private final boolean enabled;

    WorkspaceDataTopUp(JdbcTemplate db,
                       @Value("${afs.workspace.data-topup:true}") boolean enabled) {
        this.db = db;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.info("Data top-up disabled (afs.workspace.data-topup=false): reporting data stays "
                    + "frozen at the newest stored day.");
            return;
        }
        startBackgroundLoop();
        try {
            var result = topUp(false);
            // Log the no-op path too: otherwise "no line in the log" is indistinguishable
            // from "the job never ran", which is exactly the ambiguity this class caused.
            if (Integer.parseInt(String.valueOf(result.getOrDefault("insertedDays", 0))) == 0) {
                log.info("Data top-up: already current through {}", result.get("through"));
            }
        } catch (Exception failure) {
            log.warn("Startup data top-up skipped: {}", failure.getMessage());
        }
    }

    /** Runs every six hours so a long-lived instance never serves week-old dashboards. */
    @Scheduled(fixedDelay = 6 * 60 * 60 * 1000L, initialDelay = 22 * 60 * 1000L)
    void scheduledTopUp() {
        if (!enabled) return;
        try {
            topUp(false);
        } catch (Exception failure) {
            log.warn("Scheduled data top-up failed: {}", failure.getMessage());
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> topUp(boolean force) {
        LocalDate today = LocalDate.now(REPORT_ZONE);
        List<Map<String, Object>> campaigns = db.queryForList("""
                SELECT ad_resource_id, article_id, channel_id, country, ad_platform
                FROM ad_resource
                WHERE partner = ? AND ad_platform_state = 'PLATFORM_ACTIVE'
                """, PlatformEconomics.PARTNER);
        if (campaigns.isEmpty()) return Map.of("campaigns", 0, "insertedDays", 0);

        int touchedCampaigns = 0;
        int insertedDays = 0;
        for (Map<String, Object> campaign : campaigns) {
            String campaignId = String.valueOf(campaign.get("ad_resource_id"));
            String articleId = String.valueOf(campaign.get("article_id"));
            if (!articleId.startsWith("afs-article-")) continue;
            int sequence;
            try {
                sequence = Integer.parseInt(articleId.substring("afs-article-".length())) - 1;
            } catch (NumberFormatException malformed) {
                continue;
            }
            int siteIndex = sequence / PlatformEconomics.SLOTS_PER_SITE;
            int slot = sequence % PlatformEconomics.SLOTS_PER_SITE;
            if (siteIndex < 0 || siteIndex >= PlatformEconomics.SITE_COUNT) continue;

            LocalDate latest = latestDay(campaignId);
            if (latest == null) continue;
            LocalDate from = latest.plusDays(1);
            if (force) from = today.minusDays(13);
            if (from.isBefore(today.minusDays(MAX_BACKFILL_DAYS))) from = today.minusDays(MAX_BACKFILL_DAYS);
            if (from.isAfter(today)) continue;

            int days = (int) java.time.temporal.ChronoUnit.DAYS.between(from, today) + 1;
            var series = PlatformEconomics.generateDailySeries(siteIndex, slot, from, days);
            String platform = PlatformEconomics.vertical(siteIndex).platform();
            String channelId = String.valueOf(campaign.get("channel_id"));
            String country = String.valueOf(campaign.get("country"));
            String campaignName = PlatformEconomics.campaignName(siteIndex, slot);
            String landingUrl = PlatformEconomics.landingPageUrl(siteIndex, slot, channelId);
            String accountId = PlatformEconomics.account(siteIndex).accountId();
            String publisher = "pub-" + (7_420_581_639_025_100L + (siteIndex + 1) * 137L);
            String appId = "afs-app-%02d".formatted(siteIndex + 1);
            String adId = "afs-ad-%03d".formatted(sequence + 1);
            String site = PlatformEconomics.siteCode(siteIndex);

            for (var day : series) {
                String date = day.date().toString();
                deleteDay(platform, campaignId, date, publisher, channelId, country, adId, day);
                insertPlatformDay(platform, date, country, campaignId, campaignName, landingUrl,
                        channelId, day, accountId);
                insertAdsenseDay(publisher, channelId, campaignId, country, date, platform, day);
                insertAdDataDay(appId, adId, site, country, date, platform, day);
                insertedDays++;
            }
            refreshAggregates(campaignId);
            touchedCampaigns++;
        }
        if (insertedDays > 0) {
            log.info("Data top-up: {} campaign-days across {} live campaigns, newest day {}",
                    insertedDays, touchedCampaigns, today);
        }
        return Map.of("campaigns", touchedCampaigns, "insertedDays", insertedDays,
                "campaignDays", insertedDays, "through", today.toString());
    }


    /**
     * Polls every 30 minutes on a daemon thread. The work is idempotent and a no-op when the data
     * is already current, so a short interval is cheaper than trying to land exactly on midnight.
     */
    private void startBackgroundLoop() {
        Thread loop = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(BACKGROUND_INTERVAL_MS);
                    var result = topUp(false);
                    if (Integer.parseInt(String.valueOf(result.getOrDefault("insertedDays", 0))) > 0) {
                        log.info("Scheduled data top-up: {} campaign-days, newest day {}",
                                result.get("insertedDays"), result.get("through"));
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception failure) {
                    log.warn("Scheduled data top-up failed: {}", failure.getMessage());
                }
            }
        }, "data-topup-loop");
        loop.setDaemon(true);
        loop.start();
    }

    private LocalDate latestDay(String campaignId) {
        String latest = db.query("""
                SELECT MAX(`date`) FROM adsense_data WHERE ad_resource_id = ?
                """, rs -> rs.next() ? rs.getString(1) : null, campaignId);
        return latest == null || latest.isBlank() ? null : LocalDate.parse(latest);
    }

    private void deleteDay(String platform, String campaignId, String date, String publisher, String channelId,
                           String country, String adId, PlatformEconomics.DailyRow day) {
        String table = platformTable(platform);
        db.update("DELETE FROM " + table + " WHERE campaign_id = ? AND `date` = ?", campaignId, date);
        db.update("DELETE FROM adsense_data WHERE ad_resource_id = ? AND `date` = ? AND country_code = ?",
                campaignId, date, country);
        long epoch = day.date().atStartOfDay(REPORT_ZONE).toInstant().toEpochMilli();
        db.update("DELETE FROM ad_data WHERE ad_id = ? AND day_time = ?", adId, epoch);
    }

    private void insertPlatformDay(String platform, String date, String country, String campaignId,
                                   String campaignName, String landingUrl, String channelId,
                                   PlatformEconomics.DailyRow day, String accountId) {
        double spend = day.adSpend().doubleValue();
        switch (platform) {
            case "TikTok" -> db.update("""
                    INSERT INTO tiktok_data (`date`, country_code, campaign_id, campaign_name, landing_url,
                                             channel_id, clicks, spend, impressions, conversion, advertiser)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, date, country, campaignId, campaignName, landingUrl, channelId,
                    day.adClicks(), spend, day.adImpressions(), day.adConversions(), accountId);
            case "Taboola" -> db.update("""
                    INSERT INTO taboola_data (`date`, country_code, campaign_id, campaign_name, landing_url,
                                              channel_id, clicks, spend, impressions, conversion, account_name)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, date, country, campaignId, campaignName, landingUrl, channelId,
                    day.adClicks(), spend, day.adImpressions(), day.adConversions(), accountId);
            case "Google" -> db.update("""
                    INSERT INTO google_data (`date`, country_code, campaign_id, campaign_name, landing_url,
                                             channel_id, clicks, spend, impressions, conversion, advertiser, account_name)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, date, country, campaignId, campaignName, landingUrl, channelId,
                    day.adClicks(), spend, day.adImpressions(), day.adConversions(), accountId, accountId);
            default -> db.update("""
                    INSERT INTO meta_data (`date`, country_code, campaign_id, campaign_name, landing_url,
                                           channel_id, clicks, spend, impressions, conversion, advertiser)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, date, country, campaignId, campaignName, landingUrl, channelId,
                    day.adClicks(), spend, day.adImpressions(), day.adConversions(), accountId);
        }
    }

    private void insertAdsenseDay(String publisher, String channelId, String campaignId, String country,
                                  String date, String platform, PlatformEconomics.DailyRow day) {
        double spend = day.adSpend().doubleValue();
        double revenue = day.grossRevenue().doubleValue();
        double ttClicks = 0, ttSpend = 0, ttImpressions = 0, ttConversions = 0;
        double tbClicks = 0, tbSpend = 0, tbImpressions = 0, tbConversions = 0;
        double ggClicks = 0, ggSpend = 0, ggImpressions = 0, ggConversions = 0;
        double fbClicks = 0, fbSpend = 0, fbImpressions = 0, fbConversions = 0;
        switch (platform) {
            case "TikTok" -> { ttClicks = day.adClicks(); ttSpend = spend; ttImpressions = day.adImpressions(); ttConversions = day.adConversions(); }
            case "Taboola" -> { tbClicks = day.adClicks(); tbSpend = spend; tbImpressions = day.adImpressions(); tbConversions = day.adConversions(); }
            case "Google" -> { ggClicks = day.adClicks(); ggSpend = spend; ggImpressions = day.adImpressions(); ggConversions = day.adConversions(); }
            default -> { fbClicks = day.adClicks(); fbSpend = spend; fbImpressions = day.adImpressions(); fbConversions = day.adConversions(); }
        }
        db.update("""
                INSERT INTO adsense_data (`date`, product_code, country_code, custom_channel_id, ad_resource_id,
                    adsense_data, estimated_earnings, impressions, ad_requests, matched_ad_requests,
                    individual_ad_impressions, funnel_requests, funnel_impressions, funnel_clicks,
                    clicks, cost_per_click, impressions_ctr, funnel_rpm,
                    tt_clicks, tt_spend, tt_impressions, tt_conversion,
                    tb_clicks, tb_spend, tb_impressions, tb_conversion,
                    gg_clicks, gg_spend, gg_impressions, gg_conversion,
                    fb_clicks, fb_spend, fb_impressions, fb_conversion)
                VALUES (?, 'AFS', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, date, country, "partner-" + publisher + ":" + channelId, campaignId,
                "{\"source\":\"platform-sync\",\"platform\":\"" + platform + "\"}", revenue,
                day.serpImpressions(), day.funnelImpressions(), day.serpImpressions(),
                day.serpImpressions(), day.funnelImpressions(), day.funnelImpressions(), day.funnelClicks(),
                day.afsClicks(), day.afsRpc(), day.afsCtr(), day.funnelRpm(),
                ttClicks, ttSpend, ttImpressions, ttConversions,
                tbClicks, tbSpend, tbImpressions, tbConversions,
                ggClicks, ggSpend, ggImpressions, ggConversions,
                fbClicks, fbSpend, fbImpressions, fbConversions);
    }

    private void insertAdDataDay(String appId, String adId, String site, String country, String date,
                                 String platform, PlatformEconomics.DailyRow day) {
        long epoch = day.date().atStartOfDay(REPORT_ZONE).toInstant().toEpochMilli();
        db.update("""
                INSERT INTO ad_data (app_id, ad_id, day_time, country, pv, total, ecpm, page_site, page_pv,
                                     click, page_ecpm, other)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, appId, adId, epoch, country, day.funnelImpressions(), day.grossRevenue(),
                day.funnelRpm(), site, day.funnelImpressions(), day.afsClicks(), day.funnelRpm(),
                "{\"source\":\"platform-sync\",\"platform\":\"" + platform + "\"}");
    }

    /**
     * Recomputes the campaign rollup from its daily rows. Without this the list page would keep
     * showing the totals captured at seed time while the chart shows the new days.
     */
    private void refreshAggregates(String campaignId) {
        Map<String, Object> totals = db.queryForMap("""
                SELECT COALESCE(SUM(tt_spend + tb_spend + gg_spend + fb_spend), 0) AS spend,
                       COALESCE(SUM(estimated_earnings), 0) AS revenue
                FROM adsense_data WHERE ad_resource_id = ?
                """, campaignId);
        BigDecimal spend = new BigDecimal(String.valueOf(totals.get("spend")));
        BigDecimal revenue = new BigDecimal(String.valueOf(totals.get("revenue")));
        BigDecimal profit = revenue.subtract(spend);
        double roas = spend.signum() > 0
                ? revenue.divide(spend, 4, RoundingMode.HALF_UP).doubleValue() : 0.0;
        db.update("""
                UPDATE ad_resource SET ad_spend = ?, gross_revenue = ?, profit = ?, roi = ?, utime = ?
                WHERE ad_resource_id = ?
                """, spend.doubleValue(), revenue.doubleValue(), profit.doubleValue(), roas,
                Timestamp.valueOf(LocalDate.now(REPORT_ZONE).atTime(9, 30)), campaignId);
    }

    private static String platformTable(String platform) {
        return switch (platform) {
            case "TikTok" -> "tiktok_data";
            case "Taboola" -> "taboola_data";
            case "Google" -> "google_data";
            default -> "meta_data";
        };
    }
}
