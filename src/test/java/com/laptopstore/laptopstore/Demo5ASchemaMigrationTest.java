package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.SalesMetricsService;
import com.laptopstore.laptopstore.config.schema.DemoH2SchemaMigrator;
import com.laptopstore.laptopstore.config.schema.DemoH2SchemaMigrator.Outcome;
import com.laptopstore.laptopstore.config.schema.H2MixedCaseDialect;
import com.laptopstore.laptopstore.config.schema.SchemaReadinessGuard;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** [DEMO-5A] Nâng cấp file H2 demo từ DEMO-4F lên 5A (file tạm, không đụng target/demo_test_db). */
class Demo5ASchemaMigrationTest {

    @TempDir Path tmp;

    private static String url(Path db) {
        return "jdbc:h2:file:" + db.toAbsolutePath() + ";MODE=MySQL;DATABASE_TO_UPPER=false";
    }

    private ConfigurableApplicationContext boot(Path db, String ddl, boolean migrate) {
        return new SpringApplicationBuilder(LaptopstoreApplication.class).run(
                "--spring.datasource.url=" + url(db), "--spring.datasource.username=sa", "--spring.datasource.password=",
                "--spring.datasource.driver-class-name=org.h2.Driver", "--spring.jpa.hibernate.ddl-auto=" + ddl,
                "--spring.jpa.properties.hibernate.dialect=" + H2MixedCaseDialect.class.getName(),
                "--app.schema.h2-migrations.enabled=" + migrate, "--app.schema.h2-migrations.backup-dir=" + tmp.resolve("backups"),
                "--app.schema.guard.mode=fail", "--app.seed.demo=false", "--demo.admin.enabled=false", "--app.rag.sync-on-startup=false",
                "--app.upload.dir=" + tmp.resolve("uploads"), "--spring.main.banner-mode=off", "--server.port=0");
    }

    private static Connection open(Path db) throws SQLException {
        return DriverManager.getConnection(url(db), "sa", "");
    }

    /** Mọi cột mà DEMO-4F đã có ở các bảng giao dịch. */
    private static String snapshot(Connection c) throws SQLException {
        StringBuilder sb = new StringBuilder();
        for (String q : List.of("SELECT id, order_code, total_amount, discount, order_status FROM orders ORDER BY id",
                "SELECT id, order_id, product_id, variant_id, quantity, price, line_total, unit_cost FROM orderitem ORDER BY id",
                "SELECT id, order_id, amount, method, status FROM payment ORDER BY id",
                "SELECT id, price, sale_percent, stock, reserved_stock, import_price FROM product ORDER BY id")) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(q)) {
                while (rs.next()) {
                    for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) sb.append(rs.getString(i)).append('|');
                    sb.append('\n');
                }
            }
        }
        return sb.toString();
    }

    private static void makePre5a(Path db) throws SQLException {
        try (Connection c = open(db); Statement st = c.createStatement()) {
            st.execute("DROP TABLE promotion_usage");
            st.execute("DROP TABLE promotion_target");
            st.execute("DROP TABLE promotion_campaign");
            for (String col : List.of("list_unit_price", "regular_unit_price", "promotion_id")) {
                st.execute("ALTER TABLE orderitem DROP COLUMN " + col);
            }
        }
    }

    private static void seed(ConfigurableApplicationContext ctx) {
        RoleRepository roles = ctx.getBean(RoleRepository.class);
        Role r = roles.findByName("ROLE_USER").orElseGet(() -> roles.save(new Role(null, "ROLE_USER")));
        User u = new User();
        u.setUsername("mig5a");
        u.setEmail("mig5a@test.local");
        u.setFullName("Mig");
        u.setPhone("0901234567");
        u.setPassword("x");
        u.setEnabled(true);
        u.setRoles(Set.of(r));
        u = ctx.getBean(UserRepository.class).save(u);
        Product p = new Product();
        p.setProductCode("MIG5A");
        p.setName("Laptop MIG5A");
        p.setModel("MIG5A");
        p.setPrice(new BigDecimal("15000000"));
        p.setSalePercent(10);
        p.setStock(10);
        p.setActive(true);
        p = ctx.getBean(ProductRepository.class).save(p);
        ctx.getBean(OrderService.class).createOrderInstant(u, p, null, 2, "A", "B", "0901234567", PaymentMethod.COD, null);
    }

    private long backups() throws Exception {
        if (!Files.isDirectory(tmp.resolve("backups"))) return 0;
        try (Stream<Path> s = Files.list(tmp.resolve("backups"))) { return s.count(); }
    }

    private static Map<String, Outcome> outcomes(DemoH2SchemaMigrator.Report r) {
        Map<String, Outcome> m = new LinkedHashMap<>();
        r.steps().forEach(s -> m.put(s.version(), s.outcome()));
        return m;
    }

    @Test
    void m01_demo4fFileIsBackedUpUpgradedKeepsDataAndRerunIsNoop() throws Exception {
        Path db = tmp.resolve("demo/db");
        try (ConfigurableApplicationContext ctx = boot(db, "update", true)) { seed(ctx); }
        makePre5a(db);
        String before;
        try (Connection c = open(db)) { before = snapshot(c); }

        // Như MySQL (ddl-auto=none, không migration): guard chặn khởi động, không tự tạo gì
        Exception refused = assertThrows(Exception.class, () -> boot(db, "none", false).close());
        StringBuilder chain = new StringBuilder();
        for (Throwable t = refused; t != null; t = t.getCause()) chain.append(t.getMessage());
        for (String s : List.of("promotion_campaign", "promotion_target", "promotion_usage", "orderitem.promotion_id",
                "orderitem.list_unit_price", "29_DEMO5A")) assertTrue(chain.toString().contains(s), s + " | " + chain);
        try (Connection c = open(db)) { assertEquals(before, snapshot(c)); }

        // Migration đủ dùng một mình (ddl-auto=none sau migration vẫn qua guard) – không dựa vào Hibernate update
        try (ConfigurableApplicationContext ctx = boot(db, "none", true)) {
            DemoH2SchemaMigrator.Report r = ctx.getBean(DemoH2SchemaMigrator.class).getLastReport();
            assertEquals(Outcome.APPLIED, outcomes(r).get("5A.1"));
            assertEquals(Outcome.APPLIED, outcomes(r).get("5A.2"));
            assertEquals(Outcome.ALREADY_PRESENT, outcomes(r).get("4F.1"));
            assertTrue(Files.size(r.backupFile()) > 0);
            assertTrue(ctx.getBean(SchemaReadinessGuard.class).check().ok());
        }
        assertEquals(1, backups());
        try (Connection c = open(db); Statement st = c.createStatement()) {
            assertEquals(before, snapshot(c), "Không mất/sửa dữ liệu cũ");
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM orderitem WHERE list_unit_price IS NOT NULL OR regular_unit_price IS NOT NULL OR promotion_id IS NOT NULL")) {
                rs.next();
                assertEquals(0, rs.getLong(1), "Đơn cũ giữ NULL, không suy diễn giá");
            }
            st.execute("INSERT INTO promotion_usage (campaign_id, order_id, user_id, units, discount_amount, created_at) VALUES (1,1,1,1,1,CURRENT_TIMESTAMP)");
            assertThrows(SQLException.class, () -> st.execute("INSERT INTO promotion_usage (campaign_id, order_id, user_id, units, discount_amount, created_at) VALUES (1,1,1,1,1,CURRENT_TIMESTAMP)"));
            st.execute("DELETE FROM promotion_usage");
        }

        // Cấu hình demo-test thật (update + migration): no-op, không sao lưu thêm; đơn mới và báo cáo vẫn chạy với đơn cũ NULL
        try (ConfigurableApplicationContext ctx = boot(db, "update", true)) {
            assertFalse(ctx.getBean(DemoH2SchemaMigrator.class).getLastReport().anyApplied());
            User u = ctx.getBean(UserRepository.class).findByUsername("mig5a").orElseThrow();
            Product p = ctx.getBean(ProductRepository.class).findByProductCodeIgnoreCase("MIG5A").orElseThrow();
            ctx.getBean(OrderService.class).createOrderInstant(u, p, null, 1, "A", "B", "0901234567", PaymentMethod.COD, null);
            assertEquals(2, ctx.getBean(SalesMetricsService.class).summarize(LocalDate.now().minusDays(1), LocalDate.now()).getTotalOrders());
        }
        assertEquals(1, backups());
    }

    @Test
    void m02_backupRestoresThePre5aFile() throws Exception {
        Path db = tmp.resolve("r/db");
        try (ConfigurableApplicationContext ctx = boot(db, "update", true)) { seed(ctx); }
        makePre5a(db);
        String before;
        try (Connection c = open(db)) { before = snapshot(c); }
        Path backup;
        try (ConfigurableApplicationContext ctx = boot(db, "update", true)) {
            backup = ctx.getBean(DemoH2SchemaMigrator.class).getLastReport().backupFile();
        }
        Path restored = tmp.resolve("restored");
        org.h2.tools.Restore.execute(backup.toString(), restored.toString(), "db");
        try (Connection c = open(restored.resolve("db")); Statement st = c.createStatement()) {
            assertEquals(before, snapshot(c));
            assertThrows(SQLException.class, () -> st.executeQuery("SELECT * FROM promotion_campaign"));
        }
    }

    @Test
    void m03_guardAndMigratorHandleUsageTableWithoutUniqueWithoutTouchingDuplicates() throws Exception {
        Path db = tmp.resolve("u/db");
        try (ConfigurableApplicationContext ctx = boot(db, "update", true)) { seed(ctx); }
        try (Connection c = open(db); Statement st = c.createStatement()) {
            st.execute("DROP TABLE promotion_usage");
            st.execute("CREATE TABLE promotion_usage (id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, campaign_id BIGINT NOT NULL, "
                    + "order_id BIGINT NOT NULL, user_id BIGINT NOT NULL, units INT NOT NULL, discount_amount DECIMAL(19,2) NOT NULL, created_at TIMESTAMP(6) NOT NULL)");
            st.execute("INSERT INTO promotion_usage (campaign_id, order_id, user_id, units, discount_amount, created_at) "
                    + "VALUES (1,1,1,1,1,CURRENT_TIMESTAMP), (1,1,1,1,1,CURRENT_TIMESTAMP)");
        }
        Exception refused = assertThrows(Exception.class, () -> boot(db, "none", false).close());
        assertTrue(Stream.iterate((Throwable) refused, Objects::nonNull, Throwable::getCause)
                .anyMatch(t -> String.valueOf(t.getMessage()).contains("UNIQUE(promotion_usage.campaign_id, order_id)")));
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url(db));
        ds.setUser("sa");
        DemoH2SchemaMigrator migrator = new DemoH2SchemaMigrator(ds, tmp.resolve("b2"));
        assertThrows(IllegalStateException.class, migrator::migrate);
        try (Connection c = open(db); Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM promotion_usage")) { rs.next(); assertEquals(2, rs.getLong(1)); }
            st.execute("DELETE FROM promotion_usage WHERE id = 2");
        }
        assertEquals(Outcome.APPLIED, outcomes(migrator.migrate()).get("5A.1"));
        boot(db, "none", false).close();
    }
}
