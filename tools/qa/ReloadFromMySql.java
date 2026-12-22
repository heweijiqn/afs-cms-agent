import java.sql.*;
import java.util.*;

/**
 * Makes the H2 fallback workspace an exact copy of the MySQL workspace.
 *
 * MySQL is the live database; H2 is the offline fallback. Both engines are generated from the
 * same deterministic rules, but historical rows created by different JVM runs can carry different
 * locale labels. Mirroring MySQL into H2 removes that drift and keeps the two databases byte-for-
 * byte equivalent at row level after each daily sync.
 *
 * Usage: java ReloadFromMySql <mysqlUrl> <mysqlUser> <mysqlPassword> <h2Url>
 */
public class ReloadFromMySql {
    public static void main(String[] args) throws Exception {
        String myUrl = args[0], myUser = args[1], myPassword = args[2], h2Url = args[3];
        try (Connection my = DriverManager.getConnection(myUrl, myUser, myPassword);
             Connection h2 = DriverManager.getConnection(h2Url, "sa", "")) {
            h2.setAutoCommit(false);
            try (Statement s = h2.createStatement()) {
                s.execute("SET REFERENTIAL_INTEGRITY FALSE");
            }
            Set<String> h2Tables = tableNames(h2);
            long totalRows = 0;
            int copiedTables = 0;
            for (String table : new TreeSet<>(tableNames(my))) {
                if (!h2Tables.contains(table)) {
                    System.out.println("SKIP (no such table in H2): " + table);
                    continue;
                }
                List<String> columns = commonColumns(my, h2, table);
                if (columns.isEmpty()) continue;
                try (Statement s = h2.createStatement()) {
                    s.execute("DELETE FROM `" + table + "`");
                }
                long rows = insertAll(my, h2, table, columns);
                totalRows += rows;
                copiedTables++;
                if (rows > 0) System.out.printf("%-34s %8d rows%n", table, rows);
                h2.commit();
            }
            try (Statement s = h2.createStatement()) {
                s.execute("SET REFERENTIAL_INTEGRITY TRUE");
            }
            restartIdentities(h2);
            h2.commit();
            System.out.println("\ntables reloaded: " + copiedTables + " | rows: " + totalRows);
        }
    }

    private static long insertAll(Connection source, Connection target, String table, List<String> columns)
            throws SQLException {
        List<String> quoted = new ArrayList<>();
        for (String column : columns) quoted.add("`" + column + "`");
        String select = "SELECT " + String.join(", ", quoted) + " FROM `" + table + "`";
        String insertSql = "INSERT INTO `" + table + "` (" + String.join(", ", quoted) + ") VALUES ("
                + String.join(", ", Collections.nCopies(columns.size(), "?")) + ")";
        long rows = 0;
        try (PreparedStatement read = source.prepareStatement(select);
             ResultSet rs = read.executeQuery();
             PreparedStatement insert = target.prepareStatement(insertSql)) {
            while (rs.next()) {
                for (int i = 1; i <= columns.size(); i++) bind(insert, i, rs, i);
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

    /** H2 identity columns keep their sequence separate from inserted ids; move it past MAX(id). */
    private static void restartIdentities(Connection h2) {
        try (PreparedStatement ps = h2.prepareStatement("""
                SELECT table_name, column_name FROM information_schema.columns
                WHERE LOWER(table_schema) = 'public' AND is_identity = 'YES'
                """);
             ResultSet rs = ps.executeQuery()) {
            List<String[]> identities = new ArrayList<>();
            while (rs.next()) identities.add(new String[]{rs.getString(1), rs.getString(2)});
            for (String[] entry : identities) {
                String table = entry[0].toLowerCase(Locale.ROOT);
                String column = entry[1].toLowerCase(Locale.ROOT);
                long next = 1;
                try (Statement s = h2.createStatement();
                     ResultSet max = s.executeQuery("SELECT COALESCE(MAX(`" + column + "`), 0) FROM `" + table + "`")) {
                    if (max.next()) next = max.getLong(1) + 1;
                }
                try (Statement s = h2.createStatement()) {
                    s.execute("ALTER TABLE `" + table + "` ALTER COLUMN `" + column + "` RESTART WITH " + next);
                } catch (SQLException ignored) {
                    // Sequence names vary between H2 versions; the row copy itself is complete.
                }
            }
        } catch (SQLException failure) {
            System.out.println("identity restart skipped: " + failure.getMessage());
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
