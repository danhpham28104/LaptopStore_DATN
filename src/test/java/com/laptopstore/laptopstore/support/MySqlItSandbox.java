package com.laptopstore.laptopstore.support;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * [DEMO-5A hardening, R12] Database MySQL <b>riêng, dùng một lần</b> cho từng test opt-in. {@code it.mysql.url} chỉ cho biết
 * MÁY CHỦ; database ghi trong đó không bao giờ bị đụng tới. Mỗi sandbox tạo database tên ngẫu nhiên {@code ls_it_…} và khi
 * đóng chỉ xóa đúng database đó cùng các phê duyệt của nó. Không chạy trên máy chủ có {@code laptopstore_db}.
 *
 * <p>Cần quyền: {@code GRANT ALL ON `ls\\_it\\_%`.* TO …; GRANT ALL ON ls_migration_guard.* TO …}</p>
 */
public final class MySqlItSandbox implements AutoCloseable {

    private static final String BASE = System.getProperty("it.mysql.url", "");
    public static final String USER = System.getProperty("it.mysql.user", "");
    public static final String PASS = System.getProperty("it.mysql.password", "");
    private static final Path SCRIPTS = Path.of("database", "migrations", "mysql");
    private static final String PREFIX = "ls_it_";

    public final String db = PREFIX + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    public final String url;

    public MySqlItSandbox() throws SQLException {
        String server = BASE.substring(0, BASE.indexOf('/', "jdbc:mysql://".length()) + 1);
        url = server + db + (BASE.contains("?") ? BASE.substring(BASE.indexOf('?')) : "");
        try (Connection c = DriverManager.getConnection(server, USER, PASS); Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = 'laptopstore_db'")) {
                rs.next();
                assumeTrue(rs.getInt(1) == 0, "Từ chối: máy chủ này có laptopstore_db – dùng MySQL thử nghiệm riêng");
            }
            st.execute("CREATE DATABASE `" + db + "` CHARACTER SET utf8mb4"); // không IF NOT EXISTS: trùng tên thì lỗi, không dùng ké
            // Cùng cấu trúc với scripts/db_migrate.py
            st.execute("CREATE DATABASE IF NOT EXISTS ls_migration_guard CHARACTER SET utf8mb4");
            st.execute("CREATE TABLE IF NOT EXISTS ls_migration_guard.approval (run_id CHAR(32) CHARACTER SET ascii NOT NULL PRIMARY KEY, "
                    + "script VARCHAR(20) NOT NULL, target_db VARCHAR(64) NOT NULL, server_uuid CHAR(36) NOT NULL, backup_file VARCHAR(255) NOT NULL, "
                    + "backup_sha256 CHAR(64) NOT NULL, restore_verified_at DATETIME(6) NOT NULL, accept_data_loss TINYINT NOT NULL, "
                    + "created_by VARCHAR(288) NOT NULL, created_at DATETIME(6) NOT NULL, expires_at DATETIME(6) NOT NULL, used_at DATETIME(6) NULL)");
        }
    }

    public Connection open() throws SQLException {
        return DriverManager.getConnection(url, USER, PASS);
    }

    /** Chạy script KHÔNG có phê duyệt (như người vận hành bỏ qua công cụ). */
    public List<String> run(Connection c, String file) throws Exception {
        return execute(c, file, null);
    }

    /** Đúng database + mọi biến "tự khai" của bộ script cũ nhưng KHÔNG có phê duyệt: phải bị từ chối. */
    public List<String> runSelfDeclared(Connection c, String file) throws Exception {
        try (Statement st = c.createStatement()) {
            st.execute("SET @target_db = '" + db + "', @backup_verified = 'YES', @i_understand_data_loss = 'YES', @ls_run_id = NULL");
        }
        return execute(c, file, null);
    }

    /** Chạy script với phê duyệt một lần – tương đương phần cuối của db_migrate.py. */
    public List<String> runApproved(Connection c, String file) throws Exception {
        String runId = UUID.randomUUID().toString().replace("-", "");
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO ls_migration_guard.approval VALUES "
                + "(?, ?, DATABASE(), @@server_uuid, 'junit', ?, NOW(6), ?, CURRENT_USER(), NOW(6), NOW(6) + INTERVAL 1 MINUTE, NULL)")) {
            ps.setString(1, runId);
            ps.setString(2, file.substring(0, file.indexOf("__")));
            ps.setString(3, "0".repeat(64));
            ps.setInt(4, file.startsWith("U") ? 1 : 0);
            ps.executeUpdate();
        }
        return execute(c, file, runId);
    }

    /** Tách câu lệnh như mysql client (hiểu DELIMITER), chạy trong cùng một phiên, dừng ở lỗi đầu tiên. */
    private List<String> execute(Connection c, String file, String runId) throws Exception {
        List<String> out = new ArrayList<>();
        try (Statement st = c.createStatement()) {
            if (runId != null) st.execute("SET @target_db = '" + db + "', @ls_run_id = '" + runId + "'");
            String delimiter = ";";
            StringBuilder cur = new StringBuilder();
            for (String line : Files.readString(SCRIPTS.resolve(file), StandardCharsets.UTF_8).split("\\R")) {
                String t = line.trim();
                if (t.startsWith("DELIMITER ")) {
                    delimiter = t.substring("DELIMITER ".length()).trim();
                    continue;
                }
                if (t.isEmpty() || t.startsWith("--")) continue;
                cur.append(line).append('\n');
                if (!t.endsWith(delimiter)) continue;
                String stmt = cur.toString().trim();
                cur.setLength(0);
                if (st.execute(stmt.substring(0, stmt.length() - delimiter.length()))) {
                    try (ResultSet rs = st.getResultSet()) {
                        while (rs.next()) out.add(rs.getString(1));
                    }
                }
            }
        }
        return out;
    }

    @Override
    public void close() throws SQLException {
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("DELETE FROM ls_migration_guard.approval WHERE target_db = '" + db + "'");
            st.execute("DROP DATABASE `" + db + "`");
        }
    }
}
