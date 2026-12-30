package com.afs.agent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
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
    private static final int GROWTH_MIN_DAYS = 3;
    private static final int GROWTH_MAX_DAYS = 30;
    private static final int GROWTH_CATCHUP_LIMIT_DAYS = 7;
    private static final String GROWTH_MARKER_PREFIX = "data-growth-";
    private static final String SERIES_REVISION_MARKER = "daily-series-v2";

    private final JdbcTemplate db;
    private final WorkspaceDailyExpansion dailyExpansion;
    private final boolean enabled;
    private final boolean topupOnly;
    private final boolean repairSeries;

    WorkspaceDataTopUp(JdbcTemplate db, WorkspaceDailyExpansion dailyExpansion,
                       @Value("${afs.workspace.data-topup:true}") boolean enabled,
                       @Value("${afs.workspace.topup-only:false}") boolean topupOnly,
                       @Value("${afs.workspace.repair-series:false}") boolean repairSeries) {
        this.db = db;
        this.dailyExpansion = dailyExpansion;
        this.enabled = enabled;
        this.topupOnly = topupOnly;
        this.repairSeries = repairSeries;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.info("Data top-up disabled (afs.workspace.data-topup=false): reporting data stays "
                    + "frozen at the newest stored day.");
            return;
        }
        if (!topupOnly) startBackgroundLoop();
        try {
            if (repairSeries && !seriesRevisionApplied()) {
                int repaired = repairHistoricalSeries();
                db.update("INSERT INTO local_migration(name) VALUES (?)", SERIES_REVISION_MARKER);
                log.info("Repaired {} historical campaign-days with stable date-keyed series", repaired);
            }
            var result = topUp(false);
            // Log the no-op path too: otherwise "no line in the log" is indistinguishable
            // from "the job never ran", which is exactly the ambiguity this class caused.
            if (Integer.parseInt(String.valueOf(result.getOrDefault("insertedDays", 0))) == 0) {
                log.info("Data top-up: already current through {}", result.get("through"));
            }
            if (topupOnly) {
                log.info("Top-up-only mode completed; exiting");
                System.exit(0);
            }
        } catch (Exception failure) {
            log.warn("Startup data top-up skipped: {}", failure.getMessage());
            if (topupOnly) System.exit(1);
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
                SELECT ad_resource_id, article_id, channel_id, country, ad_platform, campaign, land_page_url
                FROM ad_resource
                WHERE partner = ? AND ad_platform_state = 'PLATFORM_ACTIVE'
                ORDER BY ad_resource_id
                """, PlatformEconomics.PARTNER);
        if (campaigns.isEmpty()) return Map.of("campaigns", 0, "insertedDays", 0);

        int touchedCampaigns = 0;
        int insertedDays = 0;
        for (Map<String, Object> campaign : campaigns) {
            String campaignId = String.valueOf(campaign.get("ad_resource_id"));
            String articleId = String.valueOf(campaign.get("article_id"));
            if (!articleId.startsWith("afs-article-")) continue;
            int sequence = sequenceOf(articleId);
            if (sequence < 0) continue;

            LocalDate latest = latestDay(campaignId);
            if (latest == null) continue;
            LocalDate from = latest.plusDays(1);
            if (force) from = today.minusDays(13);
            if (from.isBefore(today.minusDays(MAX_BACKFILL_DAYS))) from = today.minusDays(MAX_BACKFILL_DAYS);
            if (from.isAfter(today)) continue;

            int inserted = writeCampaignDays(campaign, from, today, true, true);
            insertedDays += inserted;
            touchedCampaigns++;
        }
        int growthRows = growHistories(today, campaigns);
        if (insertedDays > 0) {
            log.info("Data top-up: {} campaign-days across {} live campaigns, newest day {}",
                    insertedDays, touchedCampaigns, today);
        }
        // New campaigns/articles, fresh feedback and observation snapshots keep the workspace
        // itself moving, not only the daily rows of the original campaigns.
        Map<String, Object> daily = dailyExpansion.expand(today);
        int totalRows = insertedDays + growthRows;
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("campaigns", touchedCampaigns);
        result.put("insertedDays", totalRows);
        result.put("campaignDays", totalRows);
        result.put("topupDays", insertedDays);
        result.put("growthDays", growthRows);
        result.put("newCampaigns", daily.getOrDefault("newCampaigns", 0));
        result.put("newArticles", daily.getOrDefault("newArticles", 0));
        result.put("newFeedback", daily.getOrDefault("newFeedback", 0));
        result.put("observations", daily.getOrDefault("observations", 0));
        result.put("through", today.toString());
        return result;
    }

    private boolean seriesRevisionApplied() {
        try {
            Integer count = db.queryForObject(
                    "SELECT COUNT(*) FROM local_migration WHERE name = ?", Integer.class, SERIES_REVISION_MARKER);
            return count != null && count > 0;
        } catch (Exception missingTable) {
            return false;
        }
    }

    /** One-time migration entry point: rewrites every active campaign's stored daily series. */
    private int repairHistoricalSeries() {
        List<Map<String, Object>> campaigns = db.queryForList("""
                SELECT ad_resource_id, article_id, channel_id, country, ad_platform, campaign, land_page_url
                FROM ad_resource
                WHERE partner = ? AND ad_platform_state = 'PLATFORM_ACTIVE'
                ORDER BY ad_resource_id
                """, PlatformEconomics.PARTNER);
        int repaired = 0;
        int processed = 0;
        for (Map<String, Object> campaign : campaigns) {
            String campaignId = String.valueOf(campaign.get("ad_resource_id"));
            String articleId = String.valueOf(campaign.get("article_id"));
            if (!articleId.startsWith("afs-article-")) continue;
            LocalDate earliest = earliestDay(campaignId);
            LocalDate latest = latestDay(campaignId);
            if (earliest == null || latest == null || earliest.isAfter(latest)) continue;
            repaired += rewriteCampaignHistoryBatch(campaign, earliest, latest);
            processed++;
            if (processed % 25 == 0) {
                log.info("Daily series repair progress: {}/{} campaigns, {} rows", processed, campaigns.size(), repaired);
            }
        }
        return repaired;
    }

    /**
     * Full-history repair uses one range delete and batched inserts per table. This is equivalent
     * to writeCampaignDays(overwrite=true) but avoids millions of row-by-row round trips.
     */
    private int rewriteCampaignHistoryBatch(Map<String, Object> campaign, LocalDate earliest, LocalDate latest) {
        String campaignId = String.valueOf(campaign.get("ad_resource_id"));
        int sequence = sequenceOf(String.valueOf(campaign.get("article_id")));
        if (sequence < 0) return 0;
        int siteIndex = PlatformEconomics.siteIndexOfSequence(sequence);
        int slot = PlatformEconomics.slotOfSequence(sequence);
        if (siteIndex < 0 || siteIndex >= PlatformEconomics.SITE_COUNT) return 0;
        int days = (int) java.time.temporal.ChronoUnit.DAYS.between(earliest, latest) + 1;
        var series = PlatformEconomics.generateDailySeries(siteIndex, slot, earliest, days, sequence, earliest);
        if (series.isEmpty()) return 0;

        String platform = PlatformEconomics.vertical(siteIndex).platform();
        String channelId = String.valueOf(campaign.get("channel_id"));
        String country = String.valueOf(campaign.get("country"));
        String campaignName = String.valueOf(campaign.get("campaign"));
        if (campaignName.isBlank() || "null".equals(campaignName)) {
            campaignName = PlatformEconomics.campaignName(siteIndex, slot);
        }
        String landingUrl = String.valueOf(campaign.get("land_page_url"));
        if (landingUrl.isBlank() || "null".equals(landingUrl)) {
            landingUrl = PlatformEconomics.landingPageUrl(siteIndex, slot, channelId, sequence);
        }
        String accountId = PlatformEconomics.account(siteIndex).accountId();
        String publisher = "pub-" + (7_420_581_639_025_100L + (siteIndex + 1) * 137L);
        String appId = "afs-app-%02d".formatted(siteIndex + 1);
        String adId = "afs-ad-%03d".formatted(sequence + 1);
        String site = PlatformEconomics.siteCode(siteIndex);
        String customChannel = "partner-" + publisher + ":" + channelId;
        String sourceTag = "{\"source\":\"platform-sync\",\"platform\":\"" + platform + "\"}";
        long startEpoch = earliest.atStartOfDay(REPORT_ZONE).toInstant().toEpochMilli();
        long endEpoch = latest.atStartOfDay(REPORT_ZONE).toInstant().toEpochMilli();

        db.update("DELETE FROM " + platformTable(platform)
                + " WHERE campaign_id = ? AND `date` BETWEEN ? AND ?", campaignId, earliest.toString(), latest.toString());
        db.update("DELETE FROM adsense_data WHERE ad_resource_id = ? AND `date` BETWEEN ? AND ?",
                campaignId, earliest.toString(), latest.toString());
        db.update("DELETE FROM ad_data WHERE ad_id = ? AND day_time BETWEEN ? AND ?", adId, startEpoch, endEpoch);

        List<Object[]> platformRows = new ArrayList<>(series.size());
        List<Object[]> adsenseRows = new ArrayList<>(series.size());
        List<Object[]> adDataRows = new ArrayList<>(series.size());
        for (var day : series) {
            String date = day.date().toString();
            double spend = day.adSpend().doubleValue();
            double revenue = day.grossRevenue().doubleValue();
            Object[] platformRow = {date, country, campaignId, campaignName, landingUrl, channelId,
                    day.adClicks(), spend, day.adImpressions(), day.adConversions(), accountId};
            if ("Google".equals(platform)) {
                platformRow = java.util.Arrays.copyOf(platformRow, 12);
                platformRow[11] = accountId;
            }
            platformRows.add(platformRow);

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
            adsenseRows.add(new Object[]{date, country, customChannel, campaignId, sourceTag, revenue,
                    day.serpImpressions(), day.funnelImpressions(), day.serpImpressions(),
                    day.serpImpressions(), day.funnelImpressions(), day.funnelImpressions(), day.funnelClicks(),
                    day.afsClicks(), day.afsRpc(), day.afsCtr(), day.funnelRpm(),
                    ttClicks, ttSpend, ttImpressions, ttConversions,
                    tbClicks, tbSpend, tbImpressions, tbConversions,
                    ggClicks, ggSpend, ggImpressions, ggConversions,
                    fbClicks, fbSpend, fbImpressions, fbConversions});
            long epoch = day.date().atStartOfDay(REPORT_ZONE).toInstant().toEpochMilli();
            adDataRows.add(new Object[]{appId, adId, epoch, country, day.funnelImpressions(), revenue,
                    day.funnelRpm(), site, day.funnelImpressions(), day.afsClicks(), day.funnelRpm(), sourceTag});
        }

        String platformSql = switch (platform) {
            case "TikTok" -> """
                    INSERT INTO tiktok_data (`date`, country_code, campaign_id, campaign_name, landing_url,
                                             channel_id, clicks, spend, impressions, conversion, advertiser)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            case "Taboola" -> """
                    INSERT INTO taboola_data (`date`, country_code, campaign_id, campaign_name, landing_url,
                                              channel_id, clicks, spend, impressions, conversion, account_name)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            case "Google" -> """
                    INSERT INTO google_data (`date`, country_code, campaign_id, campaign_name, landing_url,
                                             channel_id, clicks, spend, impressions, conversion, advertiser, account_name)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            default -> """
                    INSERT INTO meta_data (`date`, country_code, campaign_id, campaign_name, landing_url,
                                           channel_id, clicks, spend, impressions, conversion, advertiser)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
        };
        for (int from = 0; from < platformRows.size(); from += 500) {
            db.batchUpdate(platformSql, platformRows.subList(from, Math.min(platformRows.size(), from + 500)));
        }
        String adsenseSql = """
                INSERT INTO adsense_data (`date`, product_code, country_code, custom_channel_id, ad_resource_id,
                    adsense_data, estimated_earnings, impressions, ad_requests, matched_ad_requests,
                    individual_ad_impressions, funnel_requests, funnel_impressions, funnel_clicks,
                    clicks, cost_per_click, impressions_ctr, funnel_rpm,
                    tt_clicks, tt_spend, tt_impressions, tt_conversion,
                    tb_clicks, tb_spend, tb_impressions, tb_conversion,
                    gg_clicks, gg_spend, gg_impressions, gg_conversion,
                    fb_clicks, fb_spend, fb_impressions, fb_conversion)
                VALUES (?, 'AFS', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        for (int from = 0; from < adsenseRows.size(); from += 500) {
            db.batchUpdate(adsenseSql, adsenseRows.subList(from, Math.min(adsenseRows.size(), from + 500)));
        }
        String adDataSql = """
                INSERT INTO ad_data (app_id, ad_id, day_time, country, pv, total, ecpm, page_site, page_pv,
                                     click, page_ecpm, other)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        for (int from = 0; from < adDataRows.size(); from += 500) {
            db.batchUpdate(adDataSql, adDataRows.subList(from, Math.min(adDataRows.size(), from + 500)));
        }
        refreshAggregates(campaignId);
        return series.size();
    }

    /** Random-but-deterministic number of historical days added on a calendar date (3..30). */
    static int growthDays(LocalDate date) {
        int span = GROWTH_MAX_DAYS - GROWTH_MIN_DAYS + 1;
        return GROWTH_MIN_DAYS + Math.floorMod(date.toEpochDay() * 37L + 11L, span);
    }

    /**
     * Adds N(date) older days to every live campaign for each unprocessed calendar date. Both
     * MySQL and H2 run the same deterministic rule, so their histories stay aligned; archive,
     * review and rejected campaigns keep their original windows.
     */
    private int growHistories(LocalDate today, List<Map<String, Object>> campaigns) {
        LocalDate last = lastGrowthDate();
        LocalDate first = last == null ? today : last.plusDays(1);
        LocalDate earliestAllowed = today.minusDays(GROWTH_CATCHUP_LIMIT_DAYS - 1);
        if (first.isBefore(earliestAllowed)) first = earliestAllowed;
        if (first.isAfter(today)) return 0;
        int totalRows = 0;
        java.util.Set<String> refreshIds = new java.util.LinkedHashSet<>();
        for (LocalDate date = first; !date.isAfter(today); date = date.plusDays(1)) {
            int days = growthDays(date);
            int rows = 0;
            int touched = 0;
            for (Map<String, Object> campaign : campaigns) {
                String campaignId = String.valueOf(campaign.get("ad_resource_id"));
                LocalDate earliest = earliestDay(campaignId);
                if (earliest == null) continue;
                // Growth always prepends dates before the current earliest row, so no delete is
                // needed; aggregate rollups are refreshed once per campaign after the loop.
                int inserted = writeCampaignDays(campaign, earliest.minusDays(days), earliest.minusDays(1), false, false);
                if (inserted > 0) {
                    rows += inserted;
                    touched++;
                    refreshIds.add(campaignId);
                }
            }
            db.update("INSERT INTO local_migration(name) VALUES (?)", GROWTH_MARKER_PREFIX + date);
            totalRows += rows;
            log.info("Daily data growth: +{} days × {} live campaigns = {} campaign-days ({})",
                    days, touched, rows, date);
        }
        for (String campaignId : refreshIds) refreshAggregates(campaignId);
        return totalRows;
    }

    private int writeCampaignDays(Map<String, Object> campaign, LocalDate from, LocalDate through,
                                  boolean overwrite, boolean refresh) {
        if (from.isAfter(through)) return 0;
        String campaignId = String.valueOf(campaign.get("ad_resource_id"));
        int sequence = sequenceOf(String.valueOf(campaign.get("article_id")));
        if (sequence < 0) return 0;
        int siteIndex = PlatformEconomics.siteIndexOfSequence(sequence);
        int slot = PlatformEconomics.slotOfSequence(sequence);
        if (siteIndex < 0 || siteIndex >= PlatformEconomics.SITE_COUNT) return 0;

        int days = (int) java.time.temporal.ChronoUnit.DAYS.between(from, through) + 1;
        LocalDate campaignStart = earliestDay(campaignId);
        if (campaignStart == null) campaignStart = from;
        var series = PlatformEconomics.generateDailySeries(siteIndex, slot, from, days, sequence, campaignStart);
        String platform = PlatformEconomics.vertical(siteIndex).platform();
        String channelId = String.valueOf(campaign.get("channel_id"));
        String country = String.valueOf(campaign.get("country"));
        String campaignName = String.valueOf(campaign.get("campaign"));
        if (campaignName.isBlank() || "null".equals(campaignName)) {
            campaignName = PlatformEconomics.campaignName(siteIndex, slot);
        }
        String landingUrl = String.valueOf(campaign.get("land_page_url"));
        if (landingUrl.isBlank() || "null".equals(landingUrl)) {
            landingUrl = PlatformEconomics.landingPageUrl(siteIndex, slot, channelId, sequence);
        }
        String accountId = PlatformEconomics.account(siteIndex).accountId();
        String publisher = "pub-" + (7_420_581_639_025_100L + (siteIndex + 1) * 137L);
        String appId = "afs-app-%02d".formatted(siteIndex + 1);
        String adId = "afs-ad-%03d".formatted(sequence + 1);
        String site = PlatformEconomics.siteCode(siteIndex);

        int inserted = 0;
        for (var day : series) {
            String date = day.date().toString();
            if (overwrite) {
                deleteDay(platform, campaignId, date, publisher, channelId, country, adId, day);
            }
            insertPlatformDay(platform, date, country, campaignId, campaignName, landingUrl,
                    channelId, day, accountId);
            insertAdsenseDay(publisher, channelId, campaignId, country, date, platform, day);
            insertAdDataDay(appId, adId, site, country, date, platform, day);
            inserted++;
        }
        if (refresh && inserted > 0) refreshAggregates(campaignId);
        return inserted;
    }

    private static int sequenceOf(String articleId) {
        if (articleId == null || !articleId.startsWith("afs-article-")) return -1;
        try {
            return Integer.parseInt(articleId.substring("afs-article-".length())) - 1;
        } catch (NumberFormatException malformed) {
            return -1;
        }
    }

    private LocalDate earliestDay(String campaignId) {
        String earliest = db.query("SELECT MIN(`date`) FROM adsense_data WHERE ad_resource_id = ?",
                rs -> rs.next() ? rs.getString(1) : null, campaignId);
        return earliest == null || earliest.isBlank() ? null : LocalDate.parse(earliest);
    }

    private LocalDate lastGrowthDate() {
        String marker = db.query("SELECT MAX(name) FROM local_migration WHERE name LIKE ?",
                rs -> rs.next() ? rs.getString(1) : null, GROWTH_MARKER_PREFIX + "%");
        if (marker == null || !marker.startsWith(GROWTH_MARKER_PREFIX)) return null;
        try {
            return LocalDate.parse(marker.substring(GROWTH_MARKER_PREFIX.length()));
        } catch (Exception malformed) {
            return null;
        }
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
