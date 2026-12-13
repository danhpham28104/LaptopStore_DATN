import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;

import org.springframework.security.crypto.bcrypt.BCrypt;

/**
 * [D-12 / Presentation Env] Nhap du lieu san pham CHI-DOC tu MySQL (laptopstore_db)
 * sang ban H2 trinh dien doc lap nam ngoai thu muc target/.
 *
 * - KHONG ghi bat ky lenh nao vao MySQL (conn.setReadOnly(true) + chi SELECT).
 * - Bao toan ID va kiem tra khoa ngoai, reset reserved_stock=0 tren H2 trinh dien vi
 *   don hang giao dich goc cua MySQL khong duoc chuyen sang.
 * - Khoi tao lai identity/auto_increment va kiem tra toan bo duong dan anh.
 */
public class PresentationDbImporter {

    public static void main(String[] args) throws Exception {
        if (args.length < 5) {
            System.err.println("Usage: PresentationDbImporter <mysqlUrl> <mysqlUser> <mysqlPass> <h2Url> <rawDefaultPassword>");
            System.exit(2);
        }
        String mysqlUrl = args[0];
        String mysqlUser = args[1];
        String mysqlPass = args[2];
        String h2Url = args[3];
        String rawPass = args[4];
        if (rawPass == null || rawPass.isBlank()) {
            throw new IllegalArgumentException("Default presentation password must not be empty");
        }
        String bcryptHash = BCrypt.hashpw(rawPass, BCrypt.gensalt(10));

        try (Connection mysql = DriverManager.getConnection(mysqlUrl, mysqlUser, mysqlPass);
             Connection h2 = DriverManager.getConnection(h2Url, "sa", "")) {

            mysql.setReadOnly(true);
            mysql.setAutoCommit(false);
            h2.setAutoCommit(false);

            try {
                cleanPresentationH2(h2);

                int brandCount = copyTableReadOnly(mysql, h2, "brand", false);
                int catCount = copyTableReadOnly(mysql, h2, "category", false);
                int prodCount = copyTableReadOnly(mysql, h2, "product", true);
                int varCount = copyTableReadOnly(mysql, h2, "product_variant", true);

                restartIdentity(h2, "brand");
                restartIdentity(h2, "category");
                restartIdentity(h2, "product");
                restartIdentity(h2, "product_variant");

                verifyForeignKeys(h2);
                verifyImages(h2);
                seedPresentationAccountsAndPromos(h2, bcryptHash);

                h2.commit();
                System.out.printf(
                        "[PresentationImporter] DONE -> brand=%d, category=%d, product=%d, product_variant=%d%n",
                        brandCount, catCount, prodCount, varCount);
            } catch (Exception e) {
                h2.rollback();
                throw e;
            }
        }
    }

    private static void cleanPresentationH2(Connection h2) throws SQLException {
        String[] cleanupOrder = {
                "order_status_history", "payment_transaction", "payment", "return_requests",
                "reviews", "orderitem", "orders", "cartitem", "cart", "wishlist",
                "promotion_usage", "promotion_target", "promotion_campaign",
                "voucher_usage", "user_voucher", "voucher",
                "stock_log", "otp_verification", "checkout_idempotency",
                "ai_chat_history", "analytics_event", "product_view_history", "product_view",
                "address", "user_roles", "users", "roles",
                "product_variant", "product", "category", "brand"
        };
        try (Statement st = h2.createStatement()) {
            st.execute("SET REFERENTIAL_INTEGRITY FALSE");
            for (String table : cleanupOrder) {
                try {
                    st.executeUpdate("DELETE FROM `" + table + "`");
                } catch (SQLException ignored) {
                    // Table may not exist in older schemas
                }
            }
            st.execute("SET REFERENTIAL_INTEGRITY TRUE");
        }
    }

    private static int copyTableReadOnly(Connection mysql, Connection h2, String table, boolean resetReservedStock)
            throws SQLException {
        Set<String> h2Cols = new LinkedHashSet<>();
        try (PreparedStatement ps = h2.prepareStatement(
                "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA='PUBLIC' AND LOWER(TABLE_NAME)=LOWER(?) ORDER BY ORDINAL_POSITION")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    h2Cols.add(rs.getString(1).toLowerCase(Locale.ROOT));
                }
            }
        }

        List<String> cols = new ArrayList<>();
        try (Statement st = mysql.createStatement();
             ResultSet rs = st.executeQuery("SELECT * FROM `" + table + "` ORDER BY id")) {
            ResultSetMetaData md = rs.getMetaData();
            for (int i = 1; i <= md.getColumnCount(); i++) {
                String c = md.getColumnName(i).toLowerCase(Locale.ROOT);
                if (h2Cols.contains(c)) {
                    cols.add(c);
                }
            }
            String colList = String.join(", ", cols.stream().map(c -> "`" + c + "`").toList());
            String placeholders = String.join(", ", Collections.nCopies(cols.size(), "?"));
            String insertSql = "INSERT INTO `" + table + "` (" + colList + ") VALUES (" + placeholders + ")";

            int count = 0;
            int resetCount = 0;
            int resetSum = 0;
            try (PreparedStatement ins = h2.prepareStatement(insertSql)) {
                while (rs.next()) {
                    for (int i = 0; i < cols.size(); i++) {
                        String c = cols.get(i);
                        Object val = rs.getObject(c);
                        if (resetReservedStock && "reserved_stock".equals(c)) {
                            int oldRes = val == null ? 0 : ((Number) val).intValue();
                            if (oldRes > 0) {
                                resetCount++;
                                resetSum += oldRes;
                            }
                            val = 0;
                        }
                        ins.setObject(i + 1, val);
                    }
                    ins.addBatch();
                    count++;
                    if (count % 100 == 0) {
                        ins.executeBatch();
                    }
                }
                ins.executeBatch();
            }
            if (resetReservedStock) {
                System.out.printf(
                        "[PresentationImporter] %s: imported=%d rows, reset reserved_stock->0 on %d row(s) (sum=%d) because MySQL orders are excluded.%n",
                        table, count, resetCount, resetSum);
            } else {
                System.out.printf("[PresentationImporter] %s: imported=%d rows.%n", table, count);
            }
            return count;
        }
    }

    private static void restartIdentity(Connection h2, String table) throws SQLException {
        long nextId = 1;
        try (Statement st = h2.createStatement();
             ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(id), 0) + 1 FROM `" + table + "`")) {
            if (rs.next()) {
                nextId = Math.max(1L, rs.getLong(1));
            }
        }
        try (Statement st = h2.createStatement()) {
            st.execute("ALTER TABLE `" + table + "` ALTER COLUMN id RESTART WITH " + nextId);
        }
        System.out.printf("[PresentationImporter] %s: identity restarted at %d%n", table, nextId);
    }

    private static void verifyForeignKeys(Connection h2) throws SQLException {
        int orphanBrand = scalarInt(h2, "SELECT COUNT(*) FROM product p LEFT JOIN brand b ON p.brand_id = b.id WHERE p.brand_id IS NOT NULL AND b.id IS NULL");
        int orphanCat = scalarInt(h2, "SELECT COUNT(*) FROM product p LEFT JOIN category c ON p.category_id = c.id WHERE p.category_id IS NOT NULL AND c.id IS NULL");
        int orphanVar = scalarInt(h2, "SELECT COUNT(*) FROM product_variant v LEFT JOIN product p ON v.product_id = p.id WHERE p.id IS NULL");
        if (orphanBrand > 0 || orphanCat > 0 || orphanVar > 0) {
            throw new IllegalStateException("FK integrity check failed: orphanBrand=" + orphanBrand + ", orphanCat=" + orphanCat + ", orphanVar=" + orphanVar);
        }
        System.out.println("[PresentationImporter] FK integrity verified: 0 orphans.");
    }

    private static void verifyImages(Connection h2) throws SQLException {
        Path staticRoot = Paths.get("src/main/resources/static");
        Path uploadsRoot = Paths.get("local_demo_data/presentation_uploads");
        Path legacyUploadsRoot = Paths.get("uploads");
        int total = 0;
        int missing = 0;
        List<String> samples = new ArrayList<>();

        try (Statement st = h2.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT images FROM product WHERE images IS NOT NULL AND images <> ''")) {
                while (rs.next()) {
                    for (String part : rs.getString(1).split(",")) {
                        String t = part.trim();
                        if (t.isEmpty()) continue;
                        total++;
                        if (!imageExists(staticRoot, uploadsRoot, legacyUploadsRoot, t)) {
                            missing++;
                            if (samples.size() < 10) samples.add(t);
                        }
                    }
                }
            }
            try (ResultSet rs = st.executeQuery("SELECT image FROM product_variant WHERE image IS NOT NULL AND image <> ''")) {
                while (rs.next()) {
                    String t = rs.getString(1).trim();
                    if (t.isEmpty()) continue;
                    total++;
                    if (!imageExists(staticRoot, uploadsRoot, legacyUploadsRoot, t)) {
                        missing++;
                        if (samples.size() < 10) samples.add(t);
                    }
                }
            }
            try (ResultSet rs = st.executeQuery("SELECT logo FROM brand WHERE logo IS NOT NULL AND logo <> ''")) {
                while (rs.next()) {
                    String t = "/images/brands/" + rs.getString(1).trim();
                    total++;
                    if (!imageExists(staticRoot, uploadsRoot, legacyUploadsRoot, t)) {
                        missing++;
                        if (samples.size() < 10) samples.add(t);
                    }
                }
            }
        }
        System.out.printf("[PresentationImporter] Image check: total=%d, missing=%d, samples=%s%n", total, missing, samples);
        if (missing > 0) {
            throw new IllegalStateException("Missing image assets detected: " + samples);
        }
    }

    private static boolean imageExists(Path staticRoot, Path uploadsRoot, Path legacyUploadsRoot, String urlPath) {
        String rel = urlPath.startsWith("/") ? urlPath.substring(1) : urlPath;
        String sub = rel.replaceFirst("^images/", "");
        return Files.exists(staticRoot.resolve(rel))
                || Files.exists(uploadsRoot.resolve(sub))
                || Files.exists(legacyUploadsRoot.resolve(sub));
    }

    private static void seedPresentationAccountsAndPromos(Connection h2, String bcryptHash) throws SQLException {
        // 1. Roles
        long rAdmin = insertRole(h2, "ROLE_ADMIN", "Quan tri vien");
        long rSale = insertRole(h2, "ROLE_SALE", "Nhan vien ban hang");
        long rWh = insertRole(h2, "ROLE_WAREHOUSE", "Nhan vien kho");
        long rUser = insertRole(h2, "ROLE_USER", "Khach hang");

        // 2. Accounts (presentation only; password encoded via generated BCrypt hash)
        long uAdmin = insertUser(h2, "admin", "admin@techstore.com", "Admin Trinh Dien", "0900000001", bcryptHash);
        long uSale = insertUser(h2, "sale_demo", "sale_demo@techstore.com", "Sale Trinh Dien", "0900000002", bcryptHash);
        long uWh = insertUser(h2, "warehouse_demo", "warehouse_demo@techstore.com", "Kho Trinh Dien", "0900000003", bcryptHash);
        long uBuyer = insertUser(h2, "khach_demo", "khach_demo@techstore.com", "Nguyen Van Demo", "0901234567", bcryptHash);

        linkUserRole(h2, uAdmin, rAdmin);
        linkUserRole(h2, uSale, rSale);
        linkUserRole(h2, uWh, rWh);
        linkUserRole(h2, uBuyer, rUser);

        // 3. Default shipping address for khach_demo
        try (PreparedStatement ps = h2.prepareStatement(
                "INSERT INTO address (user_id, full_name, phone, address_line, ward, district, city, is_default) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setLong(1, uBuyer);
            ps.setString(2, "Nguyen Van Demo");
            ps.setString(3, "0901234567");
            ps.setString(4, "268 Ly Thuong Kiet");
            ps.setString(5, "Phuong 14");
            ps.setString(6, "Quan 10");
            ps.setString(7, "TP Ho Chi Minh");
            ps.setBoolean(8, true);
            ps.executeUpdate();
        }

        // 4. Vouchers (PUBLIC for smart voucher demo)
        Timestamp now = Timestamp.valueOf(LocalDateTime.now().minusDays(1));
        Timestamp end = Timestamp.valueOf(LocalDateTime.now().plusDays(60));
        insertVoucher(h2, "WELCOME10", "PERCENT", new BigDecimal("10"), null, new BigDecimal("2500000"), 100, now, end, "Giam 10% (toi da 2.500.000 d) don chao mung");
        insertVoucher(h2, "DEMO500K", "AMOUNT", new BigDecimal("500000"), new BigDecimal("10000000"), null, 100, now, end, "Giam 500.000 d cho don tu 10 trieu");

        // 5. Paused BRAND campaign on ASUS (brand_id=4) ready to activate live in /admin/promotions
        Long asusId = scalarLong(h2, "SELECT id FROM brand WHERE LOWER(name) = 'asus' LIMIT 1");
        if (asusId != null) {
            Timestamp cStart = Timestamp.valueOf(LocalDateTime.now().minusHours(1));
            Timestamp cEnd = Timestamp.valueOf(LocalDateTime.now().plusDays(14));
            try (PreparedStatement ps = h2.prepareStatement(
                    "INSERT INTO promotion_campaign (name, description, discount_type, discount_value, status, start_at, end_at, usage_limit, used_count, priority, created_at, created_by, updated_at, updated_by, version) "
                            + "VALUES (?, ?, 'PERCENT', 15.00, 'PAUSED', ?, ?, 50, 0, 10, CURRENT_TIMESTAMP, 'system_seed', CURRENT_TIMESTAMP, 'system_seed', 0)",
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, "Uu dai trinh dien Laptop ASUS 15%");
                ps.setString(2, "Chien dich san sang cho buoi bao ve (kich hoat truc tiep tai /admin/promotions)");
                ps.setTimestamp(3, cStart);
                ps.setTimestamp(4, cEnd);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (keys.next()) {
                        long campId = keys.getLong(1);
                        try (PreparedStatement tps = h2.prepareStatement(
                                "INSERT INTO promotion_target (campaign_id, target_type, target_id) VALUES (?, 'BRAND', ?)")) {
                            tps.setLong(1, campId);
                            tps.setLong(2, asusId);
                            tps.executeUpdate();
                        }
                    }
                }
            }
        }
        System.out.println("[PresentationImporter] Seeded presentation roles, accounts (admin, sale_demo, warehouse_demo, khach_demo), vouchers, and paused ASUS campaign.");
    }

    private static long insertRole(Connection h2, String name, String desc) throws SQLException {
        try (PreparedStatement ps = h2.prepareStatement(
                "INSERT INTO roles (name, description) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setString(2, desc);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static long insertUser(Connection h2, String username, String email, String fullName, String phone, String hash)
            throws SQLException {
        try (PreparedStatement ps = h2.prepareStatement(
                "INSERT INTO users (username, email, full_name, phone, password, enabled, is_deleted, created_at, updated_at) VALUES (?, ?, ?, ?, ?, TRUE, FALSE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, username);
            ps.setString(2, email);
            ps.setString(3, fullName);
            ps.setString(4, phone);
            ps.setString(5, hash);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static void linkUserRole(Connection h2, long userId, long roleId) throws SQLException {
        try (PreparedStatement ps = h2.prepareStatement("INSERT INTO user_roles (user_id, role_id) VALUES (?, ?)")) {
            ps.setLong(1, userId);
            ps.setLong(2, roleId);
            ps.executeUpdate();
        }
    }

    private static void insertVoucher(Connection h2, String code, String type, BigDecimal value,
                                      BigDecimal minOrder, BigDecimal maxDisc, int qty,
                                      Timestamp start, Timestamp end, String desc) throws SQLException {
        try (PreparedStatement ps = h2.prepareStatement(
                "INSERT INTO voucher (code, discount_type, discount_value, min_order_value, max_discount_amount, quantity, start_date, end_date, active, visibility, description, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, TRUE, 'PUBLIC', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)")) {
            ps.setString(1, code);
            ps.setString(2, type);
            ps.setBigDecimal(3, value);
            ps.setBigDecimal(4, minOrder);
            ps.setBigDecimal(5, maxDisc);
            ps.setInt(6, qty);
            ps.setTimestamp(7, start);
            ps.setTimestamp(8, end);
            ps.setString(9, desc);
            ps.executeUpdate();
        }
    }

    private static int scalarInt(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static Long scalarLong(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : null;
        }
    }
}
