package com.afs.agent;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rewrites review/testing wording left in the seeded workspace and removes the legacy QA rows
 * that used to show up in the console (campaign names like {@code creative-test} / {@code _test_},
 * article titles with "Models Tested", landing URLs under {@code /qa/}, COHORT-* ids and
 * cgm-accuracy-test categories). Runs once, before the RAG bootstrap rebuilds the index.
 */
@Order(670)
@ConditionalOnProperty(name = "afs.workspace.realistic-data", havingValue = "true")
class WorkspaceWordingMigration implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(WorkspaceWordingMigration.class);
    static final String MIGRATION = "workspace-wording-v3";

    private final JdbcTemplate db;
    private int failures = 0;

    WorkspaceWordingMigration(JdbcTemplate db) {
        this.db = db;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void run(ApplicationArguments args) {
        Integer done = db.queryForObject("SELECT COUNT(*) FROM local_migration WHERE name = ?",
                Integer.class, MIGRATION);
        if (done != null && done > 0) return;

        // 1. Campaign renames: same mapping as new campaign generation, applied to every table
        //    that stores a campaign name (including historical platform rows and trace snapshots).
        String[][] renamedColumns = {
                {"ad_resource", "campaign"}, {"ad_text", "name"}, {"ad_info", "name"},
                {"tiktok_ad_group_info", "campaign_name"}, {"tiktok_ad_group_info", "ad_group_name"},
                {"tiktok_data", "campaign_name"}, {"meta_data", "campaign_name"},
                {"google_data", "campaign_name"}, {"taboola_data", "campaign_name"},
                {"ad_resource_rule_log", "campaign_name"}, {"ad_resource_rule_log", "ad_group_name"},
                {"ad_alert_event", "campaign_name"}, {"ad_creative_draft", "campaign_name"},
                {"ad_creative_draft", "campaign_id"}, {"ad_creative_draft", "headline"},
                {"ad_creative_draft", "body_text"}, {"ai_rag_chunk", "title"}, {"ai_rag_chunk", "content"},
                {"optimization_run", "plan"}, {"agent_checkpoint", "state_json"}
        };
        for (String[] pair : renamedColumns) replaceInColumn(pair[0], pair[1], "_creative-test_", "_creative_");
        for (String[] pair : renamedColumns) replaceInColumn(pair[0], pair[1], "_test_", "_brand_");
        for (String[] pair : renamedColumns) replaceInColumn(pair[0], pair[1], "CgmAccuracyTest", "CgmAccuracy");

        // Legacy QA rows are removed before the cleaner runs, so renamed QA categories cannot
        // survive as ordinary-looking rows (e.g. qa-renters -> renters).
        db.update("DELETE FROM ad_material WHERE ad_material_id = '64ba5b5afd134927a428' OR category = 'home-security-qa' OR cover LIKE '%example.com%' OR url LIKE '%example.com%'");
        db.update("DELETE FROM ad_material_category_child WHERE id = 301 OR value LIKE '%qa%' OR value_child LIKE '%qa%' OR (value = 'home-security' AND value_child = 'renters')");
        db.update("DELETE FROM local_api_setting WHERE name = 'qa.probe'");

        // 2. Editorial wording across content tables.
        int changed = 0;
        changed += cleanTable("article_info", "id", "title", "terms", "first_part", "text_list");
        changed += cleanTable("crawl_content", "id", "content");
        changed += cleanTable("ad_text", "id", "name", "ad_text");
        changed += cleanTable("ad_info", "id", "name");
        changed += cleanTable("ad_resource", "id", "campaign", "title", "ad_desc", "keyword", "audit_msg");
        changed += cleanTable("ad_material", "id", "name", "category", "cover", "url");
        changed += cleanTable("keyword_report_data", "id", "keyword");
        changed += cleanTable("google_bigquery_keyword_data", "id", "key_word");
        changed += cleanTable("config_item", "id", "value", "desc");
        changed += cleanTable("feedback", "id", "value");
        changed += cleanTable("local_api_event", "id", "payload");
        changed += cleanTable("category", "id", "value", "label");
        changed += cleanTable("category_child", "id", "value", "value_child", "label_child");
        changed += cleanTable("ad_material_category_child", "id", "value", "value_child", "label_child");
        changed += cleanTable("ad_material_category", "id", "value", "label");
        changed += cleanTable("ad_creative_draft", "id", "headline", "hook_text", "body_text", "cta_text", "campaign_name");
        changed += cleanTable("ad_resource_rule_log", "id", "campaign_name", "ad_group_name");
        changed += cleanTable("tiktok_ad_group_info", "id", "campaign_name", "ad_group_name");
        changed += cleanTable("ad_alert_event", "id", "campaign_name");
        changed += cleanTable("optimization_run", "id", "plan");
        changed += cleanTable("ai_rag_chunk", "id", "title", "content");
        changed += cleanTable("agent_execution_trace", "id", "summary");

        // 3. Remove legacy QA artefacts that are not editorial content.
        db.update("DELETE FROM ad_material WHERE category = 'home-security-qa' OR cover LIKE '%example.com%' OR url LIKE '%example.com%'");
        db.update("DELETE FROM ad_material_category_child WHERE value LIKE '%qa%' OR value_child LIKE '%qa%'");
        db.update("DELETE FROM local_api_setting WHERE name = 'qa.probe'");
        db.update("DELETE FROM ad_landing_observation WHERE url LIKE '%/qa/%'");
        db.update("DELETE FROM ad_cohort_observation WHERE campaign_id LIKE 'COHORT%'");

        // Archive articles were imported under a placeholder site named "local"; attach them to
        // real publishers so the content library never shows an environment label.
        try {
            db.update("""
                    UPDATE article_info SET site = CASE category
                        WHEN 'car' THEN 'insurance-consulting-nearby'
                        WHEN 'repair' THEN 'homfixer'
                        WHEN 'healthy' THEN 'vitacave'
                        WHEN 'account-safe' THEN 'windyinvest'
                        WHEN 'credit' THEN 'windyinvest'
                        ELSE 'cccooperate' END
                    WHERE partner = 'local' AND site = 'local'
                    """);
        } catch (Exception failure) {
            log.warn("Archive site mapping skipped: {}", failure.getMessage());
        }

        if (failures > 0) {
            log.warn("Wording cleanup completed with {} failed tables; marker not written so it retries on next start", failures);
            return;
        }
        db.update("INSERT INTO local_migration(name) VALUES (?)", MIGRATION);
        log.info("Wording cleanup finished: {} rows rewritten; QA rows removed", changed);
    }

    private void replaceInColumn(String table, String column, String from, String to) {
        try {
            db.update("UPDATE `" + table + "` SET `" + column + "` = REPLACE(`" + column + "`, ?, ?) WHERE `"
                    + column + "` LIKE ?", from, to, "%" + from + "%");
        } catch (Exception failure) {
            log.warn("Wording replace skipped on {}.{}: {}", table, column, failure.getMessage());
        }
    }

    private int cleanTable(String table, String idColumn, String... columns) {
        StringBuilder select = new StringBuilder("SELECT `").append(idColumn).append("` AS row_id");
        for (String column : columns) select.append(", `").append(column).append("` AS `").append(column).append("`");
        select.append(" FROM `").append(table).append("`");
        List<Object[]> updates = new ArrayList<>();
        try {
            db.query(select.toString(), (rs, rowNum) -> {
                boolean changed = false;
                Object[] values = new Object[columns.length + 1];
                values[0] = rs.getObject("row_id");
                for (int i = 0; i < columns.length; i++) {
                    String raw = rs.getString(columns[i]);
                    String cleaned = raw == null ? null : WorkspaceWording.clean(raw);
                    values[i + 1] = cleaned;
                    if (cleaned != null && !cleaned.equals(raw)) changed = true;
                }
                if (changed) updates.add(values);
                return null;
            });
            for (Object[] values : updates) {
                StringBuilder sql = new StringBuilder("UPDATE `").append(table).append("` SET ");
                for (int i = 0; i < columns.length; i++) {
                    if (i > 0) sql.append(", ");
                    sql.append('`').append(columns[i]).append("` = ?");
                }
                sql.append(" WHERE `").append(idColumn).append("` = ?");
                Object[] args = new Object[columns.length + 1];
                System.arraycopy(values, 1, args, 0, columns.length);
                args[columns.length] = values[0];
                db.update(sql.toString(), args);
            }
        } catch (Exception failure) {
            failures++;
            log.warn("Wording cleanup skipped on {}: {}", table, failure.getMessage());
            return 0;
        }
        return updates.size();
    }
}
