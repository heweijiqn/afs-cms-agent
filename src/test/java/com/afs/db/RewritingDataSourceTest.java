package com.afs.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Dialect rewrites applied by the datasource wrapper itself. */
class RewritingDataSourceTest {

    @Test
    void mergeIsRewrittenForBothEngines() {
        String sql = "MERGE INTO config_item (site, name, `value`) KEY(site, name) VALUES (?, ?, ?)";
        String rewritten = RewritingDataSource.rewrite(sql, false);
        assertTrue(rewritten.startsWith("INSERT INTO config_item (site, name, `value`) VALUES (?, ?, ?)"));
        assertTrue(rewritten.endsWith("ON DUPLICATE KEY UPDATE `value` = VALUES(`value`)"));
    }

    @Test
    void castToVarcharBecomesCharOnMySql() {
        String sql = "SELECT CAST(`value` AS VARCHAR) FROM feedback WHERE site = ?";
        assertEquals("SELECT CAST(`value` AS CHAR) FROM feedback WHERE site = ?",
                RewritingDataSource.rewrite(sql, true));
    }

    @Test
    void castToVarcharIsLeftAloneOnH2() {
        String sql = "SELECT CAST(`value` AS VARCHAR) FROM feedback";
        assertEquals(sql, RewritingDataSource.rewrite(sql, false));
    }

    @Test
    void castWithLengthIsAlsoRewritten() {
        String sql = "SELECT CAST(x AS VARCHAR(10)) FROM t";
        assertEquals("SELECT CAST(x AS CHAR(10)) FROM t", RewritingDataSource.rewrite(sql, true));
    }

    @Test
    void ordinarySqlPassesThrough() {
        String sql = "SELECT COUNT(*) FROM adsense_data WHERE `date` = ?";
        assertEquals(sql, RewritingDataSource.rewrite(sql, true));
        assertEquals(sql, RewritingDataSource.rewrite(sql, false));
    }
}
