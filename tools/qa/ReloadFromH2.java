import java.sql.*;
import java.util.*;

/**
 * Makes the MySQL workspace an exact copy of the H2 workspace.
 *
 * Merging row-by-row was wrong for the reporting tables: the two workspaces were generated
 * independently, so the same (campaign, day) key exists on both sides with different numbers, and
 * a union leaves campaign totals that no aggregation produced. Replacing the content instead keeps
 * one coherent dataset: MySQL ends up identical to H2, which is what "the H2 data must be there"
 * actually means.
 */
public class ReloadFromH2 {
    public static void main(String[] args) throws Exception {
        String h2Url = args[0], myUrl = args[1], myUser = args[2], myPassword = args[3];

        try (Connection h2 = DriverManager.getConnection(h2Url, "sa", "");
             Connection my = DriverManager.getConnection(myUrl, myUser, myPassword)) {
            my.setAutoCommit(false);
            try (Statement s = my.createStatement()) {
                s.execute("SET FOREIGN_KEY_CHECKS = 0");
            }

            Set<String> myTables = tableNames(my);
            long totalRows = 0;
            int copiedTables = 0;
            for (String table : new TreeSet<>(tableNames(h2))) {
                if (!myTables.contains(table)) {
                    System.out.println("SKIP (no such table in MySQL): " + table);
                    continue;
                }
                List<String> columns = commonColumns(h2, my, table);
                if (columns.isEmpty()) continue;

                try (Statement s = my.createStatement()) {
                    s.execute("TRUNCATE TABLE `" + table + "`");
                }
                long rows = insertAll(h2, my, table, columns);
                totalRows += rows;
                copiedTables++;
                if (rows > 0) System.out.printf("%-34s %8d rows%n", table, rows);
                my.commit();
            }

            try (Statement s = my.createStatement()) {
                s.execute("SET FOREIGN_KEY_CHECKS = 1");
            }
            System.out.println("\ntables reloaded: " + copiedTables + " | rows: " + totalRows);
        }
    }

    private static long insertAll(Connection h2, Connection my, String table, List<String> columns)
            throws SQLException {
        List<String> quoted = new ArrayList<>();
        for (String column : columns) quoted.add("`" + column + "`");
        String select = "SELECT " + String.join(", ", quoted) + " FROM `" + table + "`";
        String insertSql = "INSERT INTO `" + table + "` (" + String.join(", ", quoted) + ") VALUES ("
                + String.join(", ", Collections.nCopies(columns.size(), "?")) + ")";
        long rows = 0;
        try (PreparedStatement read = h2.prepareStatement(select);
             ResultSet rs = read.executeQuery();
             PreparedStatement insert = my.prepareStatement(insertSql)) {
            while (rs.next()) {
                for (int i = 1; i <= columns.size(); i++) {
                    bind(insert, i, rs, i);
                }
                insert.addBatch();
                if (++rows % 1000 == 0) insert.executeBatch();
            }
            insert.executeBatch();
        }
        return rows;
    }

    private static void bind(PreparedStatement ps, int index, ResultSet rs, int columnIndex) throws SQLException {
        int type = rs.getMetaData().getColumnType(columnIndex);
        switch (type) {
            case Types.CLOB, Types.LONGVARCHAR, Types.VARCHAR, Types.CHAR, Types.NVARCHAR, Types.NCHAR ->
                    ps.setString(index, rs.getString(columnIndex));
            case Types.BLOB, Types.LONGVARBINARY, Types.VARBINARY, Types.BINARY ->
                    ps.setBytes(index, rs.getBytes(columnIndex));
            case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE ->
                    ps.setTimestamp(index, rs.getTimestamp(columnIndex));
            case Types.DATE -> ps.setDate(index, rs.getDate(columnIndex));
            case Types.TIME -> ps.setTime(index, rs.getTime(columnIndex));
            default -> ps.setObject(index, rs.getObject(columnIndex));
        }
    }

    private static List<String> commonColumns(Connection a, Connection b, String table) throws SQLException {
        Set<String> left = columnNames(a, table);
        List<String> ordered = new ArrayList<>();
        for (String column : columnNames(b, table)) {
            if (left.contains(column)) ordered.add(column);
        }
        return ordered;
    }

    private static Set<String> columnNames(Connection connection, String table) throws SQLException {
        Set<String> names = new LinkedHashSet<>();
        String sql = "SELECT column_name FROM information_schema.columns"
                + " WHERE LOWER(table_name) = ? AND LOWER(table_schema) IN ('public', DATABASE())"
                + " ORDER BY ordinal_position";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, table.toLowerCase(Locale.ROOT));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) names.add(rs.getString(1).toLowerCase(Locale.ROOT));
            }
        }
        return names;
    }

    private static Set<String> tableNames(Connection connection) throws SQLException {
        Set<String> names = new TreeSet<>();
        try (Statement s = connection.createStatement();
             ResultSet rs = s.executeQuery("SELECT table_name FROM information_schema.tables"
                     + " WHERE LOWER(table_schema) IN ('public', DATABASE())")) {
            while (rs.next()) names.add(rs.getString(1).toLowerCase(Locale.ROOT));
        }
        return names;
    }
}
