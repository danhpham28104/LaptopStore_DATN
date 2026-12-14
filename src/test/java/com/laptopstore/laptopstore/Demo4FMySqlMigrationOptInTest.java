package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderPlacementService;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.MySqlItSandbox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.sql.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [DEMO-4F-B] Kiểm thử V4F_1 / U4F / 00_check_schema_4f và chống trùng Mua ngay trên <b>MySQL THỬ NGHIỆM</b>
 * (InnoDB thật) – chỉ chạy khi được bật rõ ràng:
 *
 * <pre>
 * mvn test -Dtest=Demo4FMySqlMigrationOptInTest \
 *   -Dit.mysql.url=jdbc:mysql://127.0.0.1:3307/laptopstore_test4e -Dit.mysql.user=... -Dit.mysql.password=...
 * </pre>
 *
 * <p>Mỗi test dùng database riêng tự tạo tự xóa ({@link MySqlItSandbox}); database ghi trong URL không bị đụng tới.</p>
 */
@EnabledIfSystemProperty(named = "it.mysql.url", matches = "jdbc:mysql:.+")
class Demo4FMySqlMigrationOptInTest {

    private MySqlItSandbox sandbox;

    @BeforeEach
    void createOwnDatabase() throws SQLException {
        sandbox = new MySqlItSandbox();
    }

    @AfterEach
    void dropOwnDatabase() throws SQLException {
        if (sandbox != null) sandbox.close();
    }

    private ConfigurableApplicationContext boot(String ddlAuto, String guardMode) {
        return new SpringApplicationBuilder(LaptopstoreApplication.class).run(
                "--spring.datasource.url=" + sandbox.url,
                "--spring.datasource.username=" + MySqlItSandbox.USER,
                "--spring.datasource.password=" + MySqlItSandbox.PASS,
                "--spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                "--spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.MySQLDialect",
                "--spring.jpa.hibernate.ddl-auto=" + ddlAuto,
                "--app.schema.guard.mode=" + guardMode,
                "--app.schema.h2-migrations.enabled=true", // cố ý bật: migrator phải TỪ CHỐI vì không phải H2
                "--app.seed.demo=false", "--demo.admin.enabled=false", "--app.rag.sync-on-startup=false",
                "--server.port=0", "--spring.main.banner-mode=off");
    }

    private Connection open() throws SQLException {
        return sandbox.open();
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

    private static boolean hasTable(Connection c) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'checkout_idempotency'")) {
            rs.next();
            return rs.getLong(1) > 0;
        }
    }

    private static List<String> idemUniqueIndexes(Connection c) throws SQLException {
        List<String> r = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT INDEX_NAME FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = 'checkout_idempotency' AND NON_UNIQUE = 0 GROUP BY INDEX_NAME "
                        + "HAVING COUNT(*) = 2 AND SUM(COLUMN_NAME = 'user_id') = 1 AND SUM(COLUMN_NAME = 'idem_key') = 1")) {
            while (rs.next()) r.add(rs.getString(1));
        }
        return r;
    }

    @Test
    void fB10_mysqlPre4fSchemaIsBlockedThenUpgradedByScriptsAndBuyNowIsIdempotentOnInnoDb() throws Exception {

        // 1) Schema đầy đủ + dữ liệu, rồi đưa về trạng thái "trước DEMO-4F" (chưa có bảng checkout_idempotency)
        try (ConfigurableApplicationContext ctx = boot("create", "off")) {
            seedOrders(ctx);
        }
        try (Connection c = open(); Statement st = c.createStatement()) {
            st.execute("DROP TABLE checkout_idempotency");
            assertFalse(hasTable(c));
        }
        String before;
        try (Connection c = open()) { before = snapshot(c); }

        // 2) Cấu hình MySQL mặc định (ddl-auto=none + guard fail): KHÔNG khởi động, KHÔNG tự tạo bảng
        Exception startup = assertThrows(Exception.class, () -> boot("none", "fail").close());
        assertTrue(rootMessage(startup).contains("checkout_idempotency"), rootMessage(startup));
        try (Connection c = open()) {
            assertFalse(hasTable(c), "Hibernate/guard không được tự tạo bảng trên MySQL");
            assertEquals(before, snapshot(c));
        }

        // 3) Chốt chặn @target_db
        try (Connection c = open()) {
            SQLException stop = assertThrows(SQLException.class, () -> sandbox.run(c, "V4F_1__checkout_idempotency.sql"));
            assertTrue(stop.getMessage().toLowerCase(Locale.ROOT).contains("__stop__"), stop.getMessage());
            assertFalse(hasTable(c));
        }

        // 4) Áp dụng V4F_1, chạy lại là no-op, dữ liệu cũ không đổi
        try (Connection c = open()) {
            List<String> m = sandbox.runApproved(c, "V4F_1__checkout_idempotency.sql");
            assertTrue(m.stream().anyMatch(s -> s.startsWith("V4F_1 APPLIED: da tao bang")), m.toString());
            assertTrue(hasTable(c));
            assertEquals(List.of("uk_checkout_idem_user_key"), idemUniqueIndexes(c));
            List<String> again = sandbox.runApproved(c, "V4F_1__checkout_idempotency.sql");
            assertTrue(again.stream().anyMatch(s -> s.startsWith("V4F_1 ALREADY_PRESENT")), again.toString());
            assertEquals(before, snapshot(c), "Không mất/sửa Order, OrderItem, Payment");
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                    "SELECT ENGINE FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'checkout_idempotency'")) {
                rs.next();
                assertEquals("InnoDB", rs.getString(1));
            }
        }

        // 5) Ứng dụng khởi động với ddl-auto=none; chống trùng chạy trên InnoDB thật
        try (ConfigurableApplicationContext ctx = boot("none", "fail")) {
            assertTrue(ctx.getBean(com.laptopstore.laptopstore.config.schema.SchemaReadinessGuard.class).check().ok());
            OrderPlacementService placement = ctx.getBean(OrderPlacementService.class);
            User u = ctx.getBean(UserRepository.class).findByUsername("mysql4e").orElseThrow();
            Product p = ctx.getBean(ProductRepository.class).findAll().stream()
                    .filter(x -> "MYSQL4E".equals(x.getProductCode())).findFirst().orElseThrow();
            ProductVariant v = ctx.getBean(ProductVariantRepository.class).findAll().stream()
                    .filter(x -> x.getProduct().getId().equals(p.getId())).findFirst().orElseThrow();
            String key = UUID.randomUUID().toString();
            String hash = OrderPlacementService.requestHash(u.getId(), p.getId(), v.getId(), 1, PaymentMethod.COD, 1L, null, null);
            int reservedBefore = ctx.getBean(ProductVariantRepository.class).findById(v.getId()).orElseThrow().getReservedStock();

            java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
            java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<Object>> fs = new ArrayList<>();
            try {
                for (int i = 0; i < 4; i++) {
                    fs.add(pool.submit(() -> {
                        go.await();
                        try {
                            return placement.placeInstantIdempotent(u, p, v, 1, "A", "1 Le Loi", "0901234567",
                                    PaymentMethod.COD, null, null, null, key, hash).order().getId();
                        } catch (OrderPlacementService.IdempotencyInProgressException inProgress) {
                            return "IN_PROGRESS";
                        }
                    }));
                }
                go.countDown();
                Set<Object> ids = new HashSet<>();
                for (var f : fs) {
                    Object r = f.get(60, java.util.concurrent.TimeUnit.SECONDS);
                    if (!"IN_PROGRESS".equals(r)) ids.add(r);
                }
                assertEquals(1, ids.size(), "InnoDB: cùng khóa -> đúng một đơn " + ids);
            } finally {
                pool.shutdownNow();
            }
            assertEquals(reservedBefore + 1,
                    ctx.getBean(ProductVariantRepository.class).findById(v.getId()).orElseThrow().getReservedStock());
            assertEquals(1, ctx.getBean(CheckoutIdempotencyRepository.class).countByUserIdAndIdemKey(u.getId(), key));
        }

        // 6) Kiểm tra chỉ đọc
        try (Connection c = open()) {
            List<String> check = sandbox.run(c, "00_check_schema_4f.sql");
            assertTrue(check.stream().anyMatch(s -> s != null && s.startsWith("OK  bang checkout_idempotency")), check.toString());
            assertTrue(check.stream().anyMatch(s -> s != null && s.startsWith("OK  UNIQUE(checkout_idempotency")), check.toString());
        }

        // 7) Hoàn tác cần xác nhận mất dữ liệu; chỉ xóa đúng bảng mới
        try (Connection c = open()) {
            SQLException stop = assertThrows(SQLException.class, () -> sandbox.runSelfDeclared(c, "U4F__rollback_4f.sql"));
            assertTrue(stop.getMessage().contains("i_understand_data_loss"), stop.getMessage());
            assertTrue(hasTable(c));
            String withIdemOrder = snapshot(c);
            sandbox.runApproved(c, "U4F__rollback_4f.sql");
            assertFalse(hasTable(c));
            assertEquals(withIdemOrder, snapshot(c), "U4F không đụng orders/orderitem/payment");
        }
    }

    @Test
    void fB11_mysqlIdempotencyMigrationStopsOnDuplicateKeysWithoutTouchingData() throws Exception {
        try (ConfigurableApplicationContext ctx = boot("create", "off")) {
            seedOrders(ctx);
        }
        try (Connection c = open(); Statement st = c.createStatement()) {
            for (String idx : idemUniqueIndexes(c)) st.execute("ALTER TABLE checkout_idempotency DROP INDEX `" + idx + "`");
            st.execute("INSERT INTO checkout_idempotency (user_id, idem_key, request_hash, created_at) VALUES "
                    + "(1, 'dup-key-000000001', 'a', NOW(6)), (1, 'dup-key-000000001', 'b', NOW(6))");
            SQLException stop = assertThrows(SQLException.class, () -> sandbox.runApproved(c, "V4F_1__checkout_idempotency.sql"));
            assertTrue(stop.getMessage().toLowerCase(Locale.ROOT).contains("__stop__checkout_idempotency_co_cap_trung"), stop.getMessage());
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM checkout_idempotency")) {
                rs.next();
                assertEquals(2, rs.getLong(1), "Không tự xóa dữ liệu trùng");
            }
            assertTrue(idemUniqueIndexes(c).isEmpty());
            st.execute("DELETE FROM checkout_idempotency WHERE request_hash = 'b'"); // người vận hành tự xử lý
            List<String> m = sandbox.runApproved(c, "V4F_1__checkout_idempotency.sql");
            assertTrue(m.stream().anyMatch(s -> s.startsWith("V4F_1 APPLIED: da them uk_checkout_idem_user_key")), m.toString());
            assertEquals(List.of("uk_checkout_idem_user_key"), idemUniqueIndexes(c));
        }
    }

    private static String rootMessage(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable x = t; x != null; x = x.getCause()) sb.append(x.getMessage()).append(" | ");
        return sb.toString();
    }
}
