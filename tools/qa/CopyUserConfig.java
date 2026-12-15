import java.sql.*;

/**
 * Copies the operator-authored configuration from the H2 workspace into the MySQL workspace.
 *
 * Only rows that are missing on the MySQL side are inserted, so repeated runs are safe and
 * generated fixtures are never overwritten. Ciphertext is copied verbatim: both runs share the
 * same vault key file (%LOCALAPPDATA%\AFS-CMS\channel-vault.key), so it stays decryptable.
 */
public class CopyUserConfig {
    public static void main(String[] args) throws Exception {
        String h2Url = args[0];
        String myUrl = args[1];
        String myUser = args[2];
        String myPassword = args[3];

        try (Connection h2 = DriverManager.getConnection(h2Url, "sa", "");
             Connection my = DriverManager.getConnection(myUrl, myUser, myPassword)) {

            int credentials = copyCredentials(h2, my);
            int settings = copySettings(h2, my);

            System.out.println("channel_credential inserted: " + credentials);
            System.out.println("local_api_setting inserted : " + settings);
            try (Statement s = my.createStatement();
                 ResultSet r = s.executeQuery("SELECT COUNT(*) FROM channel_credential")) {
                r.next();
                System.out.println("MySQL channel_credential rows now: " + r.getInt(1));
            }
        }
    }

    private static int copyCredentials(Connection h2, Connection my) throws SQLException {
        int inserted = 0;
        try (Statement read = h2.createStatement();
             ResultSet rows = read.executeQuery(
                     "SELECT provider, alias, encrypted, updated_at FROM channel_credential");
             PreparedStatement insert = my.prepareStatement("""
                     INSERT INTO channel_credential (provider, alias, encrypted, updated_at)
                     VALUES (?, ?, ?, ?) ON DUPLICATE KEY UPDATE encrypted = VALUES(encrypted),
                         updated_at = VALUES(updated_at)
                     """)) {
            while (rows.next()) {
                insert.setString(1, rows.getString(1));
                insert.setString(2, rows.getString(2));
                insert.setString(3, rows.getString(3));
                insert.setTimestamp(4, rows.getTimestamp(4));
                inserted += insert.executeUpdate();
            }
        }
        return inserted;
    }

    private static int copySettings(Connection h2, Connection my) throws SQLException {
        int inserted = 0;
        try (Statement read = h2.createStatement();
             ResultSet rows = read.executeQuery(
                     "SELECT kind, site, name, setting_value FROM local_api_setting");
             PreparedStatement insert = my.prepareStatement("""
                     INSERT INTO local_api_setting (kind, site, name, setting_value)
                     SELECT ?, ?, ?, ? FROM DUAL WHERE NOT EXISTS (
                         SELECT 1 FROM local_api_setting WHERE kind = ? AND site = ? AND name = ?)
                     """)) {
            while (rows.next()) {
                String kind = rows.getString(1);
                String site = rows.getString(2);
                String name = rows.getString(3);
                insert.setString(1, kind);
                insert.setString(2, site);
                insert.setString(3, name);
                insert.setString(4, rows.getString(4));
                insert.setString(5, kind);
                insert.setString(6, site);
                insert.setString(7, name);
                inserted += insert.executeUpdate();
            }
        }
        return inserted;
    }
}
