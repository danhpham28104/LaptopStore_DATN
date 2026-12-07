package com.laptopstore.laptopstore.config.schema;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * [DEMO-4E-B] Migration có kiểm soát cho <b>file H2 demo</b> (profile {@code demo-test}).
 *
 * <h3>Nguyên tắc</h3>
 * <ul>
 *   <li><b>Chỉ chạy trên H2.</b> Nếu kết nối không phải H2 (ví dụ MySQL {@code laptopstore_db}), lớp này từ chối và
 *       không thực thi bất kỳ câu lệnh nào – kể cả tạo bảng lịch sử.</li>
 *   <li><b>Chạy trước Hibernate</b> (EntityManagerFactory phụ thuộc bean này) để Hibernate thấy schema đã đủ.</li>
 *   <li><b>Lặp lại an toàn:</b> mỗi bước kiểm tra điều kiện trước (bảng/cột/chỉ mục đã có chưa), chạy lần hai
 *       là no-op. Kết quả ghi vào bảng {@code demo_schema_history}.</li>
 *   <li><b>Không xóa/sửa dữ liệu.</b> Chỉ thêm cột cho phép NULL, thêm ràng buộc unique và (DEMO-4F) tạo bảng mới
 *       {@code checkout_idempotency}.</li>
 *   <li><b>Sao lưu trước khi đổi:</b> nếu có ít nhất một bước sẽ thực sự thay đổi schema, chạy
 *       {@code BACKUP TO '<dir>/demo_before_<version>_<time>.zip'} (lệnh online của H2) trước.</li>
 *   <li>Trên DB mới (bảng chưa tồn tại), bỏ qua: Hibernate sẽ tạo bảng đầy đủ cột từ entity.</li>
 * </ul>
 */
public class DemoH2SchemaMigrator {

    private static final Logger log = LoggerFactory.getLogger(DemoH2SchemaMigrator.class);
    public static final String HISTORY_TABLE = "demo_schema_history";

    public enum Outcome { APPLIED, ALREADY_PRESENT, SKIPPED_NEW_DATABASE }

    public record StepResult(String version, String description, Outcome outcome) {}

    public record Report(boolean ran, String refusedReason, List<StepResult> steps, Path backupFile) {
        public boolean anyApplied() {
            return steps.stream().anyMatch(s -> s.outcome() == Outcome.APPLIED);
        }
    }

    /** Một bước migration: kiểm tra trạng thái, áp dụng nếu cần. */
    interface Step {
        String version();
        String description();
        /** null = bảng chưa tồn tại (DB mới); true = đã thỏa; false = cần áp dụng. */
        Boolean isSatisfied(Connection c) throws SQLException;
        void apply(Connection c) throws SQLException;
    }

    private final DataSource dataSource;
    private final Path backupDir;

    public DemoH2SchemaMigrator(DataSource dataSource, Path backupDir) {
        this.dataSource = dataSource;
        this.backupDir = backupDir;
    }

    static List<Step> steps() {
        return List.of(
                new Step() {
                    public String version() { return "4E.1"; }
                    public String description() { return "orderitem.unit_cost DECIMAL(19,2) NULL (giá vốn chốt – DEMO-4B)"; }
                    public Boolean isSatisfied(Connection c) throws SQLException {
                        String table = findTable(c, "orderitem");
                        if (table == null) return null;
                        return findColumn(c, table, "unit_cost") != null;
                    }
                    public void apply(Connection c) throws SQLException {
                        String table = findTable(c, "orderitem");
                        try (Statement st = c.createStatement()) {
                            st.execute("ALTER TABLE " + quote(table) + " ADD COLUMN IF NOT EXISTS unit_cost DECIMAL(19,2) NULL");
                        }
                    }
                },
                new Step() {
                    public String version() { return "4E.2"; }
                    public String description() { return "UNIQUE (orders.order_code) – bảo đảm mã đơn không trùng (DEMO-4E-A)"; }
                    public Boolean isSatisfied(Connection c) throws SQLException {
                        String table = findTable(c, "orders");
                        if (table == null) return null;
                        return hasSingleColumnUniqueIndex(c, table, "order_code");
                    }
                    public void apply(Connection c) throws SQLException {
                        String table = findTable(c, "orders");
                        String column = findColumn(c, table, "order_code");
                        List<String> dups = new ArrayList<>();
                        try (Statement st = c.createStatement();
                             ResultSet rs = st.executeQuery("SELECT " + quote(column) + ", COUNT(*) FROM " + quote(table)
                                     + " WHERE " + quote(column) + " IS NOT NULL GROUP BY " + quote(column)
                                     + " HAVING COUNT(*) > 1")) {
                            while (rs.next()) dups.add(rs.getString(1) + " x" + rs.getLong(2));
                        }
                        if (!dups.isEmpty()) {
                            throw new IllegalStateException("Không thể thêm UNIQUE(orders.order_code): dữ liệu demo đang có mã trùng "
                                    + dups + ". Không tự sửa dữ liệu – xem 18_DEMO4E_Database_Migration_Guide.md mục xử lý trùng mã.");
                        }
                        try (Statement st = c.createStatement()) {
                            st.execute("ALTER TABLE " + quote(table) + " ADD CONSTRAINT uk_orders_order_code UNIQUE (" + quote(column) + ")");
                        }
                    }
                },
                new Step() {
                    public String version() { return "4F.1"; }
                    public String description() {
                        return "Bảng checkout_idempotency + UNIQUE(user_id, idem_key) – chống trùng Mua ngay (DEMO-4F-B)";
                    }
                    public Boolean isSatisfied(Connection c) throws SQLException {
                        if (findTable(c, "orders") == null) return null;           // DB mới: Hibernate tạo toàn bộ
                        String table = findTable(c, "checkout_idempotency");
                        return table != null && hasUniqueIndexOn(c, table, List.of("user_id", "idem_key"));
                    }
                    public void apply(Connection c) throws SQLException {
                        String table = findTable(c, "checkout_idempotency");
                        if (table == null) {
                            try (Statement st = c.createStatement()) {
                                st.execute("CREATE TABLE IF NOT EXISTS checkout_idempotency ("
                                        + "id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, "
                                        + "user_id BIGINT NOT NULL, "
                                        + "idem_key VARCHAR(64) NOT NULL, "
                                        + "request_hash VARCHAR(64) NOT NULL, "
                                        + "order_id BIGINT NULL, "
                                        + "created_at TIMESTAMP(6) NOT NULL, "
                                        + "CONSTRAINT uk_checkout_idem_user_key UNIQUE (user_id, idem_key))");
                            }
                            return;
                        }
                        // Bảng đã có (ví dụ Hibernate tạo) nhưng thiếu unique: không tự sửa dữ liệu trùng
                        String userCol = findColumn(c, table, "user_id");
                        String keyCol = findColumn(c, table, "idem_key");
                        try (Statement st = c.createStatement();
                             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM (SELECT " + quote(userCol) + ", " + quote(keyCol)
                                     + " FROM " + quote(table) + " GROUP BY " + quote(userCol) + ", " + quote(keyCol)
                                     + " HAVING COUNT(*) > 1) d")) {
                            rs.next();
                            if (rs.getLong(1) > 0) {
                                throw new IllegalStateException("Không thể thêm UNIQUE(checkout_idempotency.user_id, idem_key): có "
                                        + rs.getLong(1) + " cặp trùng. Không tự sửa dữ liệu – xem 23_DEMO4F_Database_Migration_Guide.md.");
                            }
                        }
                        try (Statement st = c.createStatement()) {
                            st.execute("ALTER TABLE " + quote(table) + " ADD CONSTRAINT uk_checkout_idem_user_key UNIQUE ("
                                    + quote(userCol) + ", " + quote(keyCol) + ")");
                        }
                    }
                }
        );
    }

    private volatile Report lastReport;

    /** Gọi khi khởi động (init-method của bean). */
    public void runAtStartup() {
        this.lastReport = migrate();
    }

    public Report getLastReport() {
        return lastReport;
    }

    public Report migrate() {
        try (Connection c = dataSource.getConnection()) {
            DatabaseMetaData md = c.getMetaData();
            String product = md.getDatabaseProductName();
            String url = md.getURL();
            if (!"H2".equalsIgnoreCase(product) || url == null || !url.startsWith("jdbc:h2:")) {
                String reason = "Từ chối migration demo: kết nối không phải H2 (" + product + "). Không thực thi câu lệnh nào.";
                log.error("[SchemaMigration] {}", reason);
                return new Report(false, reason, List.of(), null);
            }

            List<Step> all = steps();
            Map<Step, Boolean> state = new LinkedHashMap<>();
            for (Step s : all) state.put(s, s.isSatisfied(c));
            boolean willChange = state.values().stream().anyMatch(Boolean.FALSE::equals);

            Path backup = null;
            if (willChange) {
                backup = backup(c);
            }
            ensureHistoryTable(c);

            List<StepResult> results = new ArrayList<>();
            for (Map.Entry<Step, Boolean> e : state.entrySet()) {
                Step s = e.getKey();
                Outcome outcome;
                if (e.getValue() == null) {
                    outcome = Outcome.SKIPPED_NEW_DATABASE;
                } else if (e.getValue()) {
                    outcome = Outcome.ALREADY_PRESENT;
                } else {
                    s.apply(c);
                    if (!Boolean.TRUE.equals(s.isSatisfied(c))) {
                        throw new IllegalStateException("Migration " + s.version() + " đã chạy nhưng kiểm tra lại vẫn chưa đạt");
                    }
                    outcome = Outcome.APPLIED;
                    log.warn("[SchemaMigration] APPLIED {} – {}", s.version(), s.description());
                }
                if (outcome != Outcome.SKIPPED_NEW_DATABASE) {
                    recordHistory(c, s, outcome);
                }
                results.add(new StepResult(s.version(), s.description(), outcome));
            }
            log.info("[SchemaMigration] H2 demo: {}", results);
            return new Report(true, null, results, backup);
        } catch (SQLException ex) {
            throw new IllegalStateException("Migration schema H2 demo thất bại: " + ex.getMessage(), ex);
        }
    }

    private Path backup(Connection c) throws SQLException {
        try {
            Files.createDirectories(backupDir);
        } catch (Exception io) {
            throw new IllegalStateException("Không tạo được thư mục sao lưu " + backupDir + ": " + io.getMessage(), io);
        }
        String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        // Tên giữ tiền tố demo_before_4E_ như DEMO-4E (tài liệu 18/23 và script kiểm tra tìm theo mẫu này)
        Path file = backupDir.resolve("demo_before_4E_" + ts + ".zip").toAbsolutePath();
        try (Statement st = c.createStatement()) {
            // Dấu '/' cho mọi hệ điều hành: tránh '\\' của đường dẫn Windows bị hiểu là ký tự thoát trong chuỗi SQL
            st.execute("BACKUP TO '" + file.toString().replace('\\', '/').replace("'", "''") + "'");
        }
        log.warn("[SchemaMigration] Đã sao lưu H2 demo trước khi đổi schema: {}", file);
        return file;
    }

    private static void ensureHistoryTable(Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS " + HISTORY_TABLE + " ("
                    + "version VARCHAR(20) NOT NULL PRIMARY KEY, "
                    + "description VARCHAR(255) NOT NULL, "
                    + "outcome VARCHAR(30) NOT NULL, "
                    + "applied_at TIMESTAMP NOT NULL)");
        }
    }

    private static void recordHistory(Connection c, Step s, Outcome outcome) throws SQLException {
        try (PreparedStatement check = c.prepareStatement("SELECT COUNT(*) FROM " + HISTORY_TABLE + " WHERE version = ?")) {
            check.setString(1, s.version());
            try (ResultSet rs = check.executeQuery()) {
                rs.next();
                if (rs.getLong(1) > 0) return; // giữ bản ghi đầu tiên (lần áp dụng thật)
            }
        }
        try (PreparedStatement ins = c.prepareStatement("INSERT INTO " + HISTORY_TABLE
                + " (version, description, outcome, applied_at) VALUES (?, ?, ?, ?)")) {
            ins.setString(1, s.version());
            ins.setString(2, s.description());
            ins.setString(3, outcome.name());
            ins.setTimestamp(4, Timestamp.valueOf(LocalDateTime.now()));
            ins.executeUpdate();
        }
    }

    // ───────────── metadata helpers (không phân biệt hoa/thường, trả về tên thực tế lưu trong DB) ─────────────

    static String findTable(Connection c, String logicalName) throws SQLException {
        DatabaseMetaData md = c.getMetaData();
        try (ResultSet rs = md.getTables(c.getCatalog(), c.getSchema(), "%", new String[]{"TABLE", "BASE TABLE"})) {
            while (rs.next()) {
                String name = rs.getString("TABLE_NAME");
                if (name.equalsIgnoreCase(logicalName)) return name;
            }
        }
        return null;
    }

    static String findColumn(Connection c, String table, String logicalColumn) throws SQLException {
        try (ResultSet rs = c.getMetaData().getColumns(c.getCatalog(), c.getSchema(), table, "%")) {
            while (rs.next()) {
                String name = rs.getString("COLUMN_NAME");
                if (name.equalsIgnoreCase(logicalColumn)) return name;
            }
        }
        return null;
    }

    static boolean hasSingleColumnUniqueIndex(Connection c, String table, String logicalColumn) throws SQLException {
        Map<String, List<String>> uniqueIndexes = new HashMap<>();
        try (ResultSet rs = c.getMetaData().getIndexInfo(c.getCatalog(), c.getSchema(), table, true, false)) {
            while (rs.next()) {
                String idx = rs.getString("INDEX_NAME");
                String col = rs.getString("COLUMN_NAME");
                if (idx != null && col != null) uniqueIndexes.computeIfAbsent(idx, k -> new ArrayList<>()).add(col);
            }
        }
        return uniqueIndexes.values().stream()
                .anyMatch(cols -> cols.size() == 1 && cols.get(0).equalsIgnoreCase(logicalColumn));
    }

    /** [DEMO-4F-B] Có chỉ mục unique gồm ĐÚNG tập cột này (không phân biệt thứ tự, hoa/thường)? */
    static boolean hasUniqueIndexOn(Connection c, String table, List<String> logicalColumns) throws SQLException {
        Map<String, Set<String>> uniqueIndexes = new HashMap<>();
        try (ResultSet rs = c.getMetaData().getIndexInfo(c.getCatalog(), c.getSchema(), table, true, false)) {
            while (rs.next()) {
                String idx = rs.getString("INDEX_NAME");
                String col = rs.getString("COLUMN_NAME");
                if (idx != null && col != null) {
                    uniqueIndexes.computeIfAbsent(idx, k -> new HashSet<>()).add(col.toLowerCase(Locale.ROOT));
                }
            }
        }
        Set<String> wanted = new HashSet<>();
        for (String l : logicalColumns) wanted.add(l.toLowerCase(Locale.ROOT));
        return uniqueIndexes.values().stream().anyMatch(wanted::equals);
    }

    static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }
}
