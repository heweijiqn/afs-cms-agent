import java.sql.*;
import java.util.*;

/**
 * Compares the H2 workspace with the MySQL workspace: table set, column set, and row counts.
 *
 * Runtime/telemetry tables (agent traces, checkpoints, eval runs, jobs, cache, API events) naturally
 * differ between the two live databases, so their row-count deltas are reported but do not fail the
 * check. Seeded business tables must match exactly; a missing table/column also fails.
 */
public class CompareH2MySql {
    private static final Set<String> CORE_TABLES = Set.of(
            "ad_resource", "article_info", "ad_text", "ad_material", "ad_material_category",
            "ad_material_category_child", "adsense_data", "tiktok_data", "meta_data", "google_data",
            "taboola_data", "ad_data", "ad_info", "app_info", "adsense_account", "adsense_channel",
            "config_item", "report_data_config", "local_api_setting", "channel_credential",
            "ad_resource_rule", "user", "user_access", "category", "category_child",
            "author_category_map", "local_migration", "public_ad_case_metric", "feedback",
            "ai_rag_chunk", "ai_prompt_template", "ai_eval_suite", "ai_eval_case"
    );

    public static void main(String[] args) throws Exception {
        Map<String, Long> h2 = counts(args[0], "sa", "", true);
        Map<String, Long> my = counts(args[1], args[2], args[3], false);
        Map<String, Set<String>> h2Columns = columns(args[0], "sa", "", true);
        Map<String, Set<String>> myColumns = columns(args[1], args[2], args[3], false);

        boolean failed = false;
        TreeSet<String> all = new TreeSet<>();
        all.addAll(h2.keySet());
        all.addAll(my.keySet());

        System.out.printf("%-38s %10s %10s %s%n", "table", "h2", "mysql", "delta");
        for (String table : all) {
            long a = h2.getOrDefault(table, -1L);
            long b = my.getOrDefault(table, -1L);
            boolean core = CORE_TABLES.contains(table);
            if (a != b) {
                String note;
                if (b < 0) { note = "MISSING TABLE"; failed = true; }
                else if (a < 0) { note = "EXTRA TABLE"; failed = true; }
                else if (core) { note = (a > b ? "CORE mysql short by " : "CORE mysql has more by ") + Math.abs(a - b); failed = true; }
                else { note = "runtime delta " + (b - a); }
                System.out.printf("%-38s %10d %10d %s%n", table, a, b, note);
            }
            if (core) {
                Set<String> left = h2Columns.getOrDefault(table, Set.of());
                Set<String> right = myColumns.getOrDefault(table, Set.of());
                Set<String> missing = new TreeSet<>(left);
                missing.removeAll(right);
                Set<String> extra = new TreeSet<>(right);
                extra.removeAll(left);
                if (!missing.isEmpty() || !extra.isEmpty()) {
                    failed = true;
                    System.out.printf("%-38s column mismatch: missingInMysql=%s extraInMysql=%s%n", table, missing, extra);
                }
            }
        }
        if (h2.size() != my.size()) failed = true;
        System.out.println("\nh2 tables: " + h2.size() + " | mysql tables: " + my.size()
                + " | core tables compared: " + CORE_TABLES.size()
                + " | result: " + (failed ? "MISMATCH" : "OK"));
        if (failed) System.exit(1);
    }

    private static Map<String, Long> counts(String url, String user, String password, boolean h2)
            throws SQLException {
        Map<String, Long> out = new TreeMap<>();
        try (Connection c = DriverManager.getConnection(url, user, password)) {
            for (String table : tables(c, h2)) {
                try (Statement s = c.createStatement();
                     ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM `" + table + "`")) {
                    rs.next();
                    out.put(table, rs.getLong(1));
                } catch (SQLException failure) {
                    out.put(table, -2L);
                }
            }
        }
        return out;
    }

    private static Map<String, Set<String>> columns(String url, String user, String password, boolean h2)
            throws SQLException {
        Map<String, Set<String>> out = new TreeMap<>();
        try (Connection c = DriverManager.getConnection(url, user, password)) {
            String sql = h2
                    ? "SELECT table_name, column_name FROM information_schema.columns WHERE LOWER(table_schema) = 'public'"
                    : "SELECT table_name, column_name FROM information_schema.columns WHERE table_schema = DATABASE()";
            try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery(sql)) {
                while (rs.next()) {
                    out.computeIfAbsent(rs.getString(1).toLowerCase(Locale.ROOT), k -> new TreeSet<>())
                            .add(rs.getString(2).toLowerCase(Locale.ROOT));
                }
            }
        }
        return out;
    }

    private static List<String> tables(Connection connection, boolean h2) throws SQLException {
        List<String> tables = new ArrayList<>();
        String sql = h2
                ? "SELECT table_name FROM information_schema.tables WHERE LOWER(table_schema) = 'public'"
                : "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()";
        try (Statement s = connection.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            while (rs.next()) tables.add(rs.getString(1).toLowerCase(Locale.ROOT));
        }
        return tables;
    }
}
