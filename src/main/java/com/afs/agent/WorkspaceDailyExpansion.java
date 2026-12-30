package com.afs.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Keeps the workspace itself moving every calendar day.
 *
 * <p>Daily rows alone leave the counts on the console frozen: the campaign list, the content
 * library, the feedback inbox and the observation panels all keep showing the seed-day numbers.
 * This component adds, once per calendar day (deterministically, so MySQL and H2 make the same
 * additions):
 * <ul>
 *   <li>10–30 new campaigns with a fresh article, creative, ad copy, rule binding and report rows;</li>
 *   <li>10–20 standalone editorial articles (content grows faster than the campaign book);</li>
 *   <li>20–50 new user feedback entries;</li>
 *   <li>current account-balance snapshots, landing-page observations and acquisition cohorts
 *       (replacing the old frozen/QA-imported observation rows).</li>
 * </ul>
 */
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "afs.workspace.realistic-data", havingValue = "true")
class WorkspaceDailyExpansion {
    private static final Logger log = LoggerFactory.getLogger(WorkspaceDailyExpansion.class);
    private static final ZoneId REPORT_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int OBS_DAYS = 14;
    private static final int COHORT_LOOKBACK_DAYS = 60;
    private static final int CONTENT_BACKFILL_DAYS = 7;
    private static final int CONTENT_CATCHUP_LIMIT_DAYS = 14;
    private static final String OBS_MARKER = "workspace-observations-v1";
    private static final String CONTENT_MARKER_PREFIX = "daily-workspace-";

    private static final String[] FEEDBACK_TEXTS = {
            "Price table matched what I was quoted on the phone — saved me a wasted trip.",
            "The comparison chart is the reason I shortlisted two options instead of ten.",
            "Would like more detail on warranty exclusions, but the cost breakdown is clear.",
            "Booked through the link in this guide and the discount showed up at checkout.",
            "The method section is refreshingly honest about what was measured and what was not.",
            "Regional pricing notes were accurate for my postcode; ordered the second pick.",
            "Good read, though the top pick was out of stock when I checked the retailer.",
            "Finally a guide that explains the ongoing fees instead of burying them.",
            "Used the checklist at the store and avoided the upsell completely.",
            "Solid data and quick to scan on mobile; bookmarked for the next purchase.",
            "The five-year cost table changed my mind completely, thank you.",
            "Support answered my sizing question in a day after I used the contact link."
    };

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final RealisticWorkspaceExpansion campaigns;
    private final RagService rag;

    WorkspaceDailyExpansion(JdbcTemplate db, ObjectMapper json,
                           RealisticWorkspaceExpansion campaigns, RagService rag) {
        this.db = db;
        this.json = json;
        this.campaigns = campaigns;
        this.rag = rag;
    }

    /**
     * Applies every daily increment for {@code today}. Idempotent: content additions are keyed by
     * {@code daily-workspace-YYYY-MM-DD} markers and observations are deterministic upserts.
     */
    Map<String, Object> expand(LocalDate today) {
        int observationRows = syncObservations(today);
        Map<String, Object> content = growContentAndFeedback(today);
        Map<String, Object> out = new LinkedHashMap<>(content);
        out.put("observations", observationRows);
        return out;
    }

    // ------------------------------------------------------------------ observations

    private int syncObservations(LocalDate today) {
        boolean firstRun = !hasMarker(OBS_MARKER);
        if (firstRun) {
            // Earlier rows were manual QA imports (5 account snapshots, 4 /qa/ landing URLs and
            // COHORT-* ids); replace them with data derived from the real campaign book.
            db.update("DELETE FROM ad_account_snapshot");
            db.update("DELETE FROM ad_landing_observation");
            db.update("DELETE FROM ad_cohort_observation");
        }
        db.update("DELETE FROM ad_account_snapshot WHERE report_date < ?", today.minusDays(OBS_DAYS - 1).toString());
        db.update("DELETE FROM ad_landing_observation WHERE report_date < ?", today.minusDays(OBS_DAYS - 1).toString());
        db.update("DELETE FROM ad_cohort_observation WHERE cohort_date < ?", today.minusDays(COHORT_LOOKBACK_DAYS).toString());
        db.update("DELETE FROM ad_landing_observation WHERE url LIKE '%/qa/%'");
        db.update("DELETE FROM ad_cohort_observation WHERE campaign_id LIKE 'COHORT%'");
        db.update("DELETE FROM ad_cohort_observation WHERE campaign_id NOT IN (SELECT ad_resource_id FROM ad_resource)");

        int rows = syncAccountSnapshots(today);
        rows += syncLandingObservations(today);
        rows += syncCohorts(today);

        Timestamp now = Timestamp.valueOf(LocalDateTime.now(REPORT_ZONE));
        db.update("UPDATE adsense_account SET utime = ?", now);
        db.update("UPDATE ad_account_info SET utime = ? WHERE status = 1", now);

        if (firstRun) db.update("INSERT INTO local_migration(name) VALUES (?)", OBS_MARKER);
        log.info("Observations synced for {}: {} rows (accounts + landing + cohorts)", today, rows);
        return rows;
    }

    private int syncAccountSnapshots(LocalDate today) {
        List<Map<String, Object>> accounts = db.queryForList("""
                SELECT account_id, ad_platform FROM ad_account_info WHERE status = 1 ORDER BY account_id
                """);
        if (accounts.isEmpty()) return 0;

        var spend = db.queryForMap("""
                SELECT COALESCE(SUM(tt_spend), 0) AS tt, COALESCE(SUM(tb_spend), 0) AS tb,
                       COALESCE(SUM(gg_spend), 0) AS gg, COALESCE(SUM(fb_spend), 0) AS fb,
                       COUNT(DISTINCT `date`) AS days
                FROM adsense_data WHERE `date` >= ?
                """, today.minusDays(6).toString());
        double days = Math.max(1.0, dbl(spend.get("days")));
        Map<String, Double> platformDaily = new HashMap<>();
        platformDaily.put("TikTok", Math.max(120.0, dbl(spend.get("tt")) / days));
        platformDaily.put("Taboola", Math.max(120.0, dbl(spend.get("tb")) / days));
        platformDaily.put("Google", Math.max(120.0, dbl(spend.get("gg")) / days));
        platformDaily.put("Facebook", Math.max(120.0, dbl(spend.get("fb")) / days));

        Map<String, Integer> platformAccounts = new HashMap<>();
        for (var account : accounts) {
            platformAccounts.merge(normalisePlatform(String.valueOf(account.get("ad_platform"))), 1, Integer::sum);
        }

        LocalDate start = today.minusDays(OBS_DAYS - 1);
        int rows = 0;
        for (int i = 0; i < accounts.size(); i++) {
            String accountId = String.valueOf(accounts.get(i).get("account_id"));
            String platform = normalisePlatform(String.valueOf(accounts.get(i).get("ad_platform")));
            int seed = hash(accountId + "|" + platform);
            double share = Math.max(25.0, round2(platformDaily.getOrDefault(platform, 500.0)
                    / Math.max(1, platformAccounts.getOrDefault(platform, 1))
                    * (0.78 + Math.floorMod(seed, 61) / 100.0)));
            int cycle = 9 + Math.floorMod(seed, 5);
            // One account is always running low and one is paused, so the health column shows
            // real variation instead of a wall of identical green rows.
            boolean lowBalance = i == 2 || seed % 41 == 7;
            boolean paused = i == 5;
            int rejectedAds = i == 7 ? 3 : (i == 13 ? 1 : 0);
            String accountStatus = paused ? "PAUSED" : "ACTIVE";
            for (LocalDate day = start; !day.isAfter(today); day = day.plusDays(1)) {
                long epoch = day.toEpochDay();
                long within = Math.floorMod(epoch + seed, cycle);
                double remaining = cycle - within;
                double noise = 0.97 + Math.floorMod(seed + epoch * 7, 7) / 100.0;
                double balance = lowBalance
                        ? share * (0.35 + remaining * 0.20) * noise
                        : share * (0.90 + remaining * 0.85) * noise;
                db.update("""
                        MERGE INTO ad_account_snapshot(account_id, platform, report_date, currency, balance,
                            daily_spend, account_status, rejected_ads)
                        KEY(account_id, platform, report_date) VALUES(?, ?, ?, 'USD', ?, ?, ?, ?)
                        """, accountId, platform, day.toString(), round2(balance), share, accountStatus, rejectedAds);
                rows++;
            }
        }
        return rows;
    }

    private int syncLandingObservations(LocalDate today) {
        List<Map<String, Object>> live = db.queryForList("""
                SELECT ad_resource_id, land_page_url FROM ad_resource
                WHERE partner = ? AND ad_platform_state = 'PLATFORM_ACTIVE'
                ORDER BY ad_spend DESC, ad_resource_id LIMIT 16
                """, PlatformEconomics.PARTNER);
        LocalDate start = today.minusDays(OBS_DAYS - 1);
        int rows = 0;
        for (int i = 0; i < live.size(); i++) {
            String campaignId = String.valueOf(live.get(i).get("ad_resource_id"));
            String url = String.valueOf(live.get(i).get("land_page_url"));
            if (url.isBlank() || "null".equals(url)) continue;
            int seed = hash(campaignId);
            for (LocalDate day = start; !day.isAfter(today); day = day.plusDays(1)) {
                long epoch = day.toEpochDay();
                long ttfb = 190 + Math.floorMod(seed + epoch * 13, 360) + (i % 4) * 18L;
                long sessions = 280 + Math.floorMod(seed * 3L + epoch * 17, 1700);
                double bounceRate = 0.27 + Math.floorMod(seed + epoch * 5, 24) / 100.0;
                double cvr = 0.25 - ((ttfb - 190) / 420.0) * 0.12
                        + Math.floorMod(seed + epoch * 11, 6) / 100.0 - 0.025;
                cvr = Math.max(0.06, Math.min(0.28, cvr));
                long conversions = Math.max(1, Math.min(sessions, Math.round(sessions * cvr)));
                long bounces = Math.max(0, Math.min(sessions, Math.round(sessions * bounceRate)));
                db.update("""
                        MERGE INTO ad_landing_observation(campaign_id, report_date, url, ttfb_ms, sessions,
                            bounces, conversions)
                        KEY(campaign_id, report_date) VALUES(?, ?, ?, ?, ?, ?, ?)
                        """, campaignId, day.toString(), url, ttfb, sessions, bounces, conversions);
                rows++;
            }
        }
        return rows;
    }

    private int syncCohorts(LocalDate today) {
        List<Map<String, Object>> cohortCampaigns = db.queryForList("""
                SELECT ad_resource_id, ad_platform, ad_spend, roi FROM ad_resource
                WHERE partner = ? AND ad_platform_state = 'PLATFORM_ACTIVE'
                ORDER BY ad_spend DESC, ad_resource_id LIMIT 10
                """, PlatformEconomics.PARTNER);
        List<LocalDate> cohortDates = new ArrayList<>();
        for (int i = 0; i < 12; i++) cohortDates.add(today.minusDays(34 - i * 3));
        cohortDates.add(today);
        int[] ages = {0, 1, 3, 7, 14, 30};
        int rows = 0;
        for (int i = 0; i < cohortCampaigns.size(); i++) {
            String campaignId = String.valueOf(cohortCampaigns.get(i).get("ad_resource_id"));
            String platform = normalisePlatform(String.valueOf(cohortCampaigns.get(i).get("ad_platform")));
            double adSpend = dbl(cohortCampaigns.get(i).get("ad_spend"));
            double roi = dbl(cohortCampaigns.get(i).get("roi"));
            double dailySpend = Math.max(120.0, Math.min(900.0, adSpend / 90.0));
            for (LocalDate cohortDate : cohortDates) {
                int seed = hash(campaignId + "|" + cohortDate);
                double spend = round2(dailySpend * (0.82 + Math.floorMod(seed, 37) / 100.0));
                double cpa = 1.15 + Math.floorMod(seed * 3, 31) / 10.0;
                int acquisitions = Math.max(12, (int) Math.round(spend / cpa));
                double quality;
                if (roi >= 1.35) quality = 1.32 + Math.floorMod(seed, 40) / 100.0;
                else if (roi >= 1.10) quality = 1.04 + Math.floorMod(seed, 26) / 100.0;
                else quality = 0.78 + Math.floorMod(seed, 25) / 100.0;
                double tau = 6.0 + Math.floorMod(seed, 7);
                double denominator = 1.0 - Math.exp(-32.0 / tau);
                double previousRevenue = 0.0;
                for (int age : ages) {
                    if (cohortDate.plusDays(age).isAfter(today)) continue;
                    double curve = quality * (1.0 - Math.exp(-(age + 2.0) / tau)) / denominator;
                    double noise = 0.97 + Math.floorMod(seed + age * 3, 7) / 100.0;
                    double revenue = Math.max(previousRevenue, round2(spend * curve * noise));
                    previousRevenue = revenue;
                    int activeUsers;
                    if (age == 0) {
                        activeUsers = acquisitions;
                    } else {
                        double retention = switch (age) {
                            case 1 -> 0.44 + Math.floorMod(seed, 16) / 100.0;
                            case 3 -> 0.29 + Math.floorMod(seed + 1, 12) / 100.0;
                            case 7 -> 0.20 + Math.floorMod(seed + 2, 11) / 100.0;
                            case 14 -> 0.14 + Math.floorMod(seed + 3, 9) / 100.0;
                            default -> 0.08 + Math.floorMod(seed + 4, 7) / 100.0;
                        };
                        activeUsers = Math.min(acquisitions, (int) Math.round(acquisitions * retention));
                    }
                    db.update("""
                            MERGE INTO ad_cohort_observation(campaign_id, platform, cohort_date, age_day,
                                acquisitions, spend_usd, revenue_usd, active_users)
                            KEY(campaign_id, cohort_date, age_day) VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                            """, campaignId, platform, cohortDate.toString(), age, acquisitions, spend,
                            revenue, activeUsers);
                    rows++;
                }
            }
        }
        return rows;
    }

    // ------------------------------------------------------------------ campaigns, articles, feedback

    /** New campaigns launched on a calendar date (10..30, deterministic across engines). */
    static int dailyCampaignCount(LocalDate day) {
        return (1 + Math.floorMod(day.toEpochDay() * 17 + 5, 3)) * 10;
    }

    /** Standalone editorial articles published on a date (10..20), in addition to campaign articles. */
    static int dailyExtraArticleCount(LocalDate day) {
        return (1 + Math.floorMod(day.toEpochDay() * 29 + 3, 2)) * 10;
    }

    /** New reader feedback entries recorded on a date (20..50). */
    static int dailyFeedbackCount(LocalDate day) {
        return (2 + Math.floorMod(day.toEpochDay() * 31 + 7, 4)) * 10;
    }

    private Map<String, Object> growContentAndFeedback(LocalDate today) {
        LocalDate last = lastContentDate();
        LocalDate first = last == null ? today.minusDays(CONTENT_BACKFILL_DAYS - 1) : last.plusDays(1);
        LocalDate earliestAllowed = today.minusDays(CONTENT_CATCHUP_LIMIT_DAYS - 1);
        if (first.isBefore(earliestAllowed)) first = earliestAllowed;

        int newCampaigns = 0;
        int newArticles = 0;
        int newFeedback = 0;
        int nextSequence = nextSequence();
        if (!first.isAfter(today)) {
            for (LocalDate day = first; !day.isAfter(today); day = day.plusDays(1)) {
                int campaignCount = dailyCampaignCount(day);
                int extraArticles = dailyExtraArticleCount(day);
                int feedbackCount = dailyFeedbackCount(day);
                int campaignsToday = 0;
                int articlesToday = 0;
                for (int i = 0; i < campaignCount; i++) {
                    int sequence = nextSequence++;
                    try {
                        String campaignId = campaigns.appendDailyCampaign(day, sequence, today);
                        if (campaignId == null) continue;
                        String articleId = "afs-article-%03d".formatted(sequence + 1);
                        appendToSiteConfig(PlatformEconomics.siteIndexOfSequence(sequence), articleId,
                                categorySlug(sequence));
                        campaignsToday++;
                        articlesToday++;
                    } catch (Exception failure) {
                        log.warn("Daily campaign {} ({}) failed: {}", sequence, day, failure.getMessage());
                    }
                }
                for (int i = 0; i < extraArticles; i++) {
                    int sequence = nextSequence++;
                    try {
                        var article = campaigns.appendStandaloneArticle(day, sequence, today);
                        if (article == null) continue;
                        appendToSiteConfig(article.siteIndex(), article.articleId(), article.categorySlug());
                        articlesToday++;
                    } catch (Exception failure) {
                        log.warn("Daily article {} ({}) failed: {}", sequence, day, failure.getMessage());
                    }
                }
                int feedbackToday = insertFeedback(day, feedbackCount);
                db.update("INSERT INTO local_migration(name) VALUES (?)", CONTENT_MARKER_PREFIX + day);
                newCampaigns += campaignsToday;
                newArticles += articlesToday;
                newFeedback += feedbackToday;
                log.info("Daily workspace growth for {}: +{} campaigns, +{} articles, +{} feedback",
                        day, campaignsToday, articlesToday, feedbackToday);
            }
        }
        if (newCampaigns + newArticles + newFeedback > 0) {
            try {
                var stats = rag.rebuildIndex();
                log.info("RAG index rebuilt after daily workspace growth: {} chunks / {} docs",
                        stats.get("chunks"), stats.get("documents"));
            } catch (Exception failure) {
                log.warn("RAG rebuild after daily growth failed: {}", failure.getMessage());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("newCampaigns", newCampaigns);
        out.put("newArticles", newArticles);
        out.put("newFeedback", newFeedback);
        return out;
    }

    private int nextSequence() {
        int max = PlatformEconomics.BASE_SEQUENCE;
        List<String> ids = db.query("""
                SELECT article_id FROM article_info WHERE article_id LIKE 'afs-article-%'
                """, (rs, index) -> rs.getString(1));
        for (String id : ids) {
            try {
                max = Math.max(max, Integer.parseInt(id.substring("afs-article-".length())));
            } catch (RuntimeException ignored) {
                // non-numeric id; keep scanning
            }
        }
        return max;
    }

    private LocalDate lastContentDate() {
        String marker = db.query("SELECT MAX(name) FROM local_migration WHERE name LIKE ?",
                rs -> rs.next() ? rs.getString(1) : null, CONTENT_MARKER_PREFIX + "%");
        if (marker == null || !marker.startsWith(CONTENT_MARKER_PREFIX)) return null;
        try {
            return LocalDate.parse(marker.substring(CONTENT_MARKER_PREFIX.length()));
        } catch (Exception malformed) {
            return null;
        }
    }

    private String categorySlug(int sequence) {
        int siteIndex = PlatformEconomics.siteIndexOfSequence(sequence);
        int slot = PlatformEconomics.slotOfSequence(sequence);
        return slugify(PlatformEconomics.subtopic(siteIndex, slot).slug());
    }

    private void appendToSiteConfig(int siteIndex, String articleId, String categorySlug) {
        String site = PlatformEconomics.siteCode(siteIndex);
        try {
            updateConfig(site, "feedList", node -> {
                if (node.isArray()) ((ArrayNode) node).add(articleId);
            });
            updateConfig(site, "homeList", node -> {
                if (!node.isArray()) return;
                for (JsonNode section : node) {
                    if (section.isObject() && section.path("list").isArray()) {
                        ((ArrayNode) section.get("list")).add(articleId);
                    }
                }
            });
            updateConfig(site, "homeCategoryContentList", node -> {
                if (!node.isObject()) return;
                ObjectNode map = (ObjectNode) node;
                ArrayNode list = map.has(categorySlug) && map.get(categorySlug).isArray()
                        ? (ArrayNode) map.get(categorySlug) : map.putArray(categorySlug);
                list.add(articleId);
            });
        } catch (Exception failure) {
            log.warn("Could not append {} to site config for {}: {}", articleId, site, failure.getMessage());
        }
    }

    private void updateConfig(String site, String name, java.util.function.Consumer<JsonNode> mutator) throws Exception {
        String raw = db.query("SELECT `value` AS v FROM config_item WHERE site = ? AND name = ?",
                rs -> rs.next() ? rs.getString(1) : null, site, name);
        if (raw == null || raw.isBlank()) return;
        JsonNode node = json.readTree(raw);
        mutator.accept(node);
        db.update("UPDATE config_item SET `value` = ? WHERE site = ? AND name = ?",
                json.writeValueAsString(node), site, name);
    }

    private int insertFeedback(LocalDate day, int count) {
        for (int k = 0; k < count; k++) {
            int siteIndex = (int) Math.floorMod(day.toEpochDay() * 7 + k * 11 + 3, PlatformEconomics.SITE_COUNT);
            String site = PlatformEconomics.siteCode(siteIndex);
            String locale = PlatformEconomics.countryForSiteSlot(siteIndex, k % 2).locale();
            String category = PlatformEconomics.vertical(siteIndex).categorySlug();
            int rate = 3 + (int) Math.floorMod(day.toEpochDay() + k * 13, 3);
            String value = FEEDBACK_TEXTS[(int) Math.floorMod(day.toEpochDay() * 5 + k * 3, FEEDBACK_TEXTS.length)];
            LocalDateTime at = day.atTime(8 + (int) Math.floorMod(k * 5 + day.toEpochDay(), 12),
                    (int) Math.floorMod(k * 17 + 7, 60));
            Timestamp timestamp = Timestamp.valueOf(at);
            db.update("""
                    INSERT INTO feedback (site, rate, locale, `value`, ctime, utime) VALUES (?, ?, ?, ?, ?, ?)
                    """, site, String.valueOf(rate), locale, value, timestamp, timestamp);
            try {
                String payload = json.writeValueAsString(Map.of(
                        "rate", rate, "locale", locale, "vertical", category,
                        "value", value, "source", "site-feedback"));
                db.update("""
                        INSERT INTO local_api_event (kind, site, payload, created_at) VALUES ('feedback', ?, ?, ?)
                        """, site, payload, timestamp);
            } catch (Exception ignored) {
                // Analytics mirror is best-effort; feedback itself is stored.
            }
        }
        return count;
    }

    // ------------------------------------------------------------------ helpers

    private boolean hasMarker(String name) {
        Integer count = db.queryForObject("SELECT COUNT(*) FROM local_migration WHERE name = ?", Integer.class, name);
        return count != null && count > 0;
    }

    private static String normalisePlatform(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (value.contains("tiktok")) return "TikTok";
        if (value.contains("taboola")) return "Taboola";
        if (value.contains("google")) return "Google";
        if (value.contains("meta") || value.contains("facebook")) return "Facebook";
        return "Facebook";
    }

    private static int hash(String value) {
        int result = 17;
        for (int i = 0; i < value.length(); i++) result = 31 * result + value.charAt(i);
        return Math.floorMod(result, 100_000);
    }

    private static double dbl(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0.0;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String slugify(String value) {
        return value.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
    }
}
