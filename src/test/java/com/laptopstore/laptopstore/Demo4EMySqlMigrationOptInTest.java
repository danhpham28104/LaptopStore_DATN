package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * [DEMO-4E-B] Kiểm thử migration trên <b>MySQL THỬ NGHIỆM</b> – chỉ chạy khi được bật rõ ràng:
 *
 * <pre>
 * mvn test -Dtest=Demo4EMySqlMigrationOptInTest \
 *   -Dit.mysql.url=jdbc:mysql://127.0.0.1:3307/laptopstore_test4e -Dit.mysql.user=... -Dit.mysql.password=...
 * </pre>
 *
 * <p><b>Test này XÓA và TẠO LẠI toàn bộ bảng</b> của database được chỉ định. Vì vậy nó từ chối chạy nếu tên database
 * không chứa "test" hoặc là {@code laptopstore_db}. Không bao giờ trỏ vào database thật.</p>
 */
@EnabledIfSystemProperty(named = "it.mysql.url", matches = "jdbc:mysql:.+")
class Demo4EMySqlMigrationOptInTest {

    private static final String URL = System.getProperty("it.mysql.url", "");
    private static final String USER = System.getProperty("it.mysql.user", "");
    private static final String PASS = System.getProperty("it.mysql.password", "");
    private static final Path SCRIPTS = Path.of("database", "migrations", "mysql");

    private static String dbName() {
        String noParams = URL.split("\\?")[0];
        return noParams.substring(noParams.lastIndexOf('/') + 1);
    }

    private static void assertSafeTarget() {
        String db = dbName().toLowerCase(Locale.ROOT);
        assumeTrue(db.contains("test") && !db.equals("laptopstore_db"),
                "Từ chối: database '" + db + "' không phải database thử nghiệm (tên phải chứa 'test')");
    }

    private ConfigurableApplicationContext boot(String ddlAuto, String guardMode) {
        return new SpringApplicationBuilder(LaptopstoreApplication.class).run(
                "--spring.datasource.url=" + URL,
                "--spring.datasource.username=" + USER,
                "--spring.datasource.password=" + PASS,
                "--spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                "--spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.MySQLDialect",
                "--spring.jpa.hibernate.ddl-auto=" + ddlAuto,
                "--app.schema.guard.mode=" + guardMode,
                "--app.schema.h2-migrations.enabled=true", // cố ý bật: migrator phải TỪ CHỐI vì không phải H2
                "--app.seed.demo=false", "--demo.admin.enabled=false", "--app.rag.sync-on-startup=false",
                "--server.port=0", "--spring.main.banner-mode=off");
    }

    private static Connection open() throws SQLException {
        return DriverManager.getConnection(URL, USER, PASS);
    }

    /** Chạy file .sql qua JDBC giống mysql client: bỏ dòng chú thích, tách theo ';' cuối dòng, cùng một phiên. */
    private static List<String> runScript(Connection c, String file, String... presetVars) throws Exception {
        List<String> messages = new ArrayList<>();
        try (Statement st = c.createStatement()) {
            for (String v : presetVars) st.execute(v);
            String sql = Files.readString(SCRIPTS.resolve(file), StandardCharsets.UTF_8);
            StringBuilder cur = new StringBuilder();
            for (String line : sql.split("\\R")) {
                if (line.trim().startsWith("--") || line.isBlank()) continue;
                cur.append(line).append('\n');
                if (line.trim().endsWith(";")) {
                    String stmt = cur.toString().trim();
                    stmt = stmt.substring(0, stmt.length() - 1);
                    cur.setLength(0);
                    for (String part : stmt.split(";\\s*(?=(PREPARE|EXECUTE|DEALLOCATE)\\b)")) {
                        if (st.execute(part.trim())) {
                            try (ResultSet rs = st.getResultSet()) {
                                while (rs.next()) messages.add(rs.getString(1));
                            }
                        }
                    }
                }
            }
        }
        return messages;
    }

    private static boolean hasColumn(Connection c, String table, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM information_schema.COLUMNS "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?")) {
            ps.setString(1, table);
            ps.setString(2, column);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getLong(1) > 0; }
        }
    }

    private static List<String> uniqueIndexesOnOrderCode(Connection c) throws SQLException {
        List<String> r = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT INDEX_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = 'orders' AND NON_UNIQUE = 0 GROUP BY INDEX_NAME "
                        + "HAVING COUNT(*) = 1 AND MAX(COLUMN_NAME) = 'order_code'")) {
            while (rs.next()) r.add(rs.getString(1));
        }
        return r;
    }

    private static String snapshot(Connection c) throws SQLException {
        StringBuilder sb = new StringBuilder();
        for (String q : List.of("SELECT id, order_code, total_amount, order_status FROM orders ORDER BY id",
                "SELECT id, order_id, quantity, price, line_total FROM orderitem ORDER BY id",
                "SELECT id, order_id, amount, method, status FROM payment ORDER BY id")) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(q)) {
                int n = rs.getMetaData().getColumnCount();
                while (rs.next()) { for (int i = 1; i <= n; i++) sb.append(rs.getString(i)).append('|'); sb.append('\n'); }
            }
        }
        return sb.toString();
    }

    private static void seedOrders(ConfigurableApplicationContext ctx) {
        RoleRepository roles = ctx.getBean(RoleRepository.class);
        Role r = roles.findByName("ROLE_USER").orElseGet(() -> roles.save(new Role(null, "ROLE_USER")));
        User u = new User();
        u.setUsername("mysql4e");
        u.setEmail("mysql4e@test.local");
        u.setFullName("MySQL 4E");
        u.setPhone("0901234567");
        u.setPassword(ctx.getBean(PasswordEncoder.class).encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(r));
        u = ctx.getBean(UserRepository.class).save(u);
        Brand b = new Brand();
        b.setName("MYSQL4E");
        b.setActive(true);
        b = ctx.getBean(BrandRepository.class).save(b);
        Product p = new Product();
        p.setProductCode("MYSQL4E");
        p.setName("Laptop MySQL 4E");
        p.setModel("MYSQL4E");
        p.setPrice(new BigDecimal("15000000"));
        p.setSalePercent(0);
        p.setStock(10);
        p.setReservedStock(0);
        p.setActive(true);
        p.setBrand(b);
        p = ctx.getBean(ProductRepository.class).save(p);
        ProductVariant v = new ProductVariant(p, "Black", "512GB", 10);
        v.setReservedStock(0);
        v = ctx.getBean(ProductVariantRepository.class).save(v);
        OrderService os = ctx.getBean(OrderService.class);
        os.createOrderInstant(u, p, v, 1, "A", "1 Le Loi", "0901234567", PaymentMethod.COD, null);
        os.createOrderInstant(u, p, v, 2, "A", "1 Le Loi", "0901234567", PaymentMethod.SEPAY, null);
    }

    @Test
    void eB10_mysqlLegacySchemaIsBlockedThenUpgradedByScriptsIdempotently() throws Exception {
        assertSafeTarget();
        String target = "SET @target_db = '" + dbName() + "'";

        // 1) Dựng schema đầy đủ trên DB thử nghiệm (create) + dữ liệu, rồi đưa về trạng thái "trước DEMO-4B"
        try (ConfigurableApplicationContext ctx = boot("create", "off")) {
            seedOrders(ctx);
        }
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("ALTER TABLE orderitem DROP COLUMN unit_cost");
            for (String idx : uniqueIndexesOnOrderCode(c)) st.execute("ALTER TABLE orders DROP INDEX `" + idx + "`");
            assertFalse(hasColumn(c, "orderitem", "unit_cost"));
            assertTrue(uniqueIndexesOnOrderCode(c).isEmpty());
        }
        String before;
        try (Connection c = open()) { before = snapshot(c); }

        // 2) Cấu hình MySQL mặc định mới (ddl-auto=none + guard fail): ứng dụng KHÔNG khởi động, KHÔNG tự ALTER
        Exception startup = assertThrows(Exception.class, () -> boot("none", "fail").close());
        String msg = rootMessage(startup);
        assertTrue(msg.contains("orderitem.unit_cost"), msg);
        assertTrue(msg.contains("UNIQUE(orders.order_code)"), msg);
        try (Connection c = open()) {
            assertFalse(hasColumn(c, "orderitem", "unit_cost"), "Không có thay đổi schema tự động");
            assertEquals(before, snapshot(c));
        }

        // 3) Script có chốt chặn: thiếu @target_db → dừng, không đổi gì
        try (Connection c = open()) {
            SQLException stop = assertThrows(SQLException.class, () -> runScript(c, "V4E_1__orderitem_unit_cost.sql"));
            assertTrue(stop.getMessage().contains("__STOP__"), stop.getMessage());
            assertFalse(hasColumn(c, "orderitem", "unit_cost"));
        }

        // 4) Áp dụng V4E_1, V4E_2
        try (Connection c = open()) {
            List<String> m1 = runScript(c, "V4E_1__orderitem_unit_cost.sql", target);
            assertTrue(m1.stream().anyMatch(s -> s.startsWith("V4E_1 APPLIED")), m1.toString());
            List<String> m2 = runScript(c, "V4E_2__orders_order_code_unique.sql", target);
            assertTrue(m2.stream().anyMatch(s -> s.startsWith("V4E_2 APPLIED")), m2.toString());
            assertTrue(hasColumn(c, "orderitem", "unit_cost"));
            assertEquals(List.of("uk_orders_order_code"), uniqueIndexesOnOrderCode(c));
            assertEquals(before, snapshot(c), "Không mất/sửa Order, OrderItem, Payment");
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                    "SELECT COLUMN_TYPE, IS_NULLABLE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() "
                            + "AND TABLE_NAME='orderitem' AND COLUMN_NAME='unit_cost'")) {
                rs.next();
                assertEquals("decimal(19,2)", rs.getString(1));
                assertEquals("YES", rs.getString(2));
            }
        }

        // 5) Chạy lại lần hai: no-op
        try (Connection c = open()) {
            assertTrue(runScript(c, "V4E_1__orderitem_unit_cost.sql", target).stream().anyMatch(s -> s.startsWith("V4E_1 ALREADY_PRESENT")));
            assertTrue(runScript(c, "V4E_2__orders_order_code_unique.sql", target).stream().anyMatch(s -> s.startsWith("V4E_2 ALREADY_PRESENT")));
            assertEquals(before, snapshot(c));
        }

        // 6) Ứng dụng khởi động bình thường với ddl-auto=none; migrator H2 từ chối MySQL
        try (ConfigurableApplicationContext ctx = boot("none", "fail")) {
            var report = ctx.getBean(com.laptopstore.laptopstore.config.schema.DemoH2SchemaMigrator.class).getLastReport();
            assertFalse(report.ran(), "Migrator H2 không được chạy trên MySQL");
            assertTrue(ctx.getBean(com.laptopstore.laptopstore.config.schema.SchemaReadinessGuard.class).check().ok());
        }

        // 7) Kiểm tra chỉ đọc chạy được
        try (Connection c = open()) {
            List<String> check = runScript(c, "00_check_schema_4e.sql");
            assertTrue(check.stream().anyMatch(s -> s != null && s.startsWith("OK  orderitem.unit_cost")), check.toString());
            assertTrue(check.stream().anyMatch(s -> s != null && s.startsWith("OK  UNIQUE(orders.order_code)")), check.toString());
        }
    }

    @Test
    void eB11_mysqlUniqueMigrationStopsOnDuplicateCodesWithoutTouchingData() throws Exception {
        assertSafeTarget();
        String target = "SET @target_db = '" + dbName() + "'";
        try (ConfigurableApplicationContext ctx = boot("create", "off")) {
            seedOrders(ctx);
        }
        try (Connection c = open(); Statement st = c.createStatement()) {
            for (String idx : uniqueIndexesOnOrderCode(c)) st.execute("ALTER TABLE orders DROP INDEX `" + idx + "`");
            st.execute("UPDATE orders SET order_code = (SELECT x.code FROM (SELECT MIN(order_code) code FROM orders) x)");
            String before = snapshot(c);
            SQLException stop = assertThrows(SQLException.class, () -> runScript(c, "V4E_2__orders_order_code_unique.sql", target));
            assertTrue(stop.getMessage().contains("__STOP__orders_dang_co_order_code_trung"), stop.getMessage());
            assertEquals(before, snapshot(c));
            assertTrue(uniqueIndexesOnOrderCode(c).isEmpty());
        }
        // Rollback script cần xác nhận mất dữ liệu
        try (Connection c = open()) {
            SQLException stop = assertThrows(SQLException.class, () -> runScript(c, "U4E__rollback_4e.sql", target));
            assertTrue(stop.getMessage().contains("i_understand_data_loss"), stop.getMessage());
            assertTrue(hasColumn(c, "orderitem", "unit_cost"));
            List<String> res = runScript(c, "U4E__rollback_4e.sql", target, "SET @i_understand_data_loss = 'YES'");
            assertFalse(hasColumn(c, "orderitem", "unit_cost"), res.toString());
        }
    }

    private static String rootMessage(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable x = t; x != null; x = x.getCause()) sb.append(x.getMessage()).append(" | ");
        return sb.toString();
    }
}
