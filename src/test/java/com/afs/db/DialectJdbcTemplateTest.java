package com.afs.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** The MERGE -> INSERT ... ON DUPLICATE KEY UPDATE rewrite is what makes H2 and MySQL share SQL. */
class DialectJdbcTemplateTest {

    @Test
    void rewritesSingleKeyMerge() {
        String sql = "MERGE INTO local_api_setting(kind,site,name,setting_value) "
                + "KEY(kind,site,name) VALUES('automation','local','rules_initialized','true')";
        String out = DialectJdbcTemplate.translate(sql);
        assertEquals("INSERT INTO local_api_setting (kind, site, name, setting_value) "
                + "VALUES ('automation','local','rules_initialized','true') "
                + "ON DUPLICATE KEY UPDATE setting_value = VALUES(setting_value)", out);
    }

    @Test
    void rewritesCompositeKeyAndKeepsPlaceholders() {
        String sql = "MERGE INTO ad_info(ad_id, app_id, name, on_off) "
                + "KEY(app_id, ad_id) VALUES (?, ?, ?, ?)";
        String out = DialectJdbcTemplate.translate(sql);
        assertTrue(out.startsWith("INSERT INTO ad_info (ad_id, app_id, name, on_off) VALUES (?, ?, ?, ?)"));
        assertTrue(out.endsWith("ON DUPLICATE KEY UPDATE name = VALUES(name), on_off = VALUES(on_off)"));
    }

    @Test
    void keepsBacktickedIdentifiers() {
        String sql = "MERGE INTO category (site, `value`, label) KEY(site, `value`) VALUES (?, ?, ?)";
        String out = DialectJdbcTemplate.translate(sql);
        assertTrue(out.contains("(site, `value`, label)"));
        assertTrue(out.endsWith("ON DUPLICATE KEY UPDATE label = VALUES(label)"));
    }

    @Test
    void leavesOrdinaryStatementsUntouched() {
        String sql = "SELECT COUNT(*) FROM adsense_data WHERE `date` = ?";
        assertEquals(sql, DialectJdbcTemplate.translate(sql));
    }

    @Test
    void fallsBackToNoOpUpdateWhenEveryColumnIsAKey() {
        String out = DialectJdbcTemplate.translate("MERGE INTO t (a, b) KEY(a, b) VALUES (?, ?)");
        assertEquals("INSERT INTO t (a, b) VALUES (?, ?) ON DUPLICATE KEY UPDATE a = a", out);
    }
}
