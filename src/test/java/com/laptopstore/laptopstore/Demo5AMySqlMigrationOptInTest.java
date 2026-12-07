package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.config.schema.SchemaReadinessGuard;
import com.laptopstore.laptopstore.dto.PromotionRequest;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * [DEMO-5A] V5A_1 / V5A_2 / U5A / 00_check_schema_5a và giới hạn lượt trên <b>MySQL THỬ NGHIỆM</b> (InnoDB thật). Cách bật và
 * cảnh báo như {@link Demo4FMySqlMigrationOptInTest}: test XÓA và TẠO LẠI mọi bảng, từ chối database không có chữ "test".
 */
@EnabledIfSystemProperty(named = "it.mysql.url", matches = "jdbc:mysql:.+")
class Demo5AMySqlMigrationOptInTest {

    private static final String URL = System.getProperty("it.mysql.url", "");
    private static final String USER = System.getProperty("it.mysql.user", "");
    private static final String PASS = System.getProperty("it.mysql.password", "");

    private static String dbName() {
        String s = URL.split("\\?")[0];
        return s.substring(s.lastIndexOf('/') + 1);
    }

    private static ConfigurableApplicationContext boot(String ddl, String guard) {
        return new SpringApplicationBuilder(LaptopstoreApplication.class).run(
                "--spring.datasource.url=" + URL, "--spring.datasource.username=" + USER, "--spring.datasource.password=" + PASS,
                "--spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                "--spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.MySQLDialect",
                "--spring.jpa.hibernate.ddl-auto=" + ddl, "--app.schema.guard.mode=" + guard, "--app.seed.demo=false",
                "--demo.admin.enabled=false", "--app.rag.sync-on-startup=false", "--server.port=0", "--spring.main.banner-mode=off");
    }

    private static Connection open() throws SQLException {
        return DriverManager.getConnection(URL, USER, PASS);
    }

    private static List<String> run(Connection c, String file, String... vars) throws Exception {
        List<String> out = new ArrayList<>();
        try (Statement st = c.createStatement()) {
            for (String v : vars) st.execute(v);
            StringBuilder cur = new StringBuilder();
            for (String line : Files.readString(Path.of("database", "migrations", "mysql", file)).split("\\R")) {
                if (line.isBlank() || line.trim().startsWith("--")) continue;
                cur.append(line).append('\n');
                if (!line.trim().endsWith(";")) continue;
                String stmt = cur.toString().trim();
                cur.setLength(0);
                for (String part : stmt.substring(0, stmt.length() - 1).split(";\\s*(?=(PREPARE|EXECUTE|DEALLOCATE)\\b)")) {
                    if (st.execute(part.trim())) {
                        try (ResultSet rs = st.getResultSet()) { while (rs.next()) out.add(rs.getString(1)); }
                    }
                }
            }
        }
        return out;
    }

    private static String snapshot(Connection c) throws SQLException {
        StringBuilder sb = new StringBuilder();
        for (String q : List.of("SELECT id, order_code, total_amount, order_status FROM orders ORDER BY id",
                "SELECT id, order_id, quantity, price, line_total, unit_cost FROM orderitem ORDER BY id",
                "SELECT id, order_id, amount, status FROM payment ORDER BY id")) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(q)) {
                while (rs.next()) for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) sb.append(rs.getString(i)).append('|');
            }
        }
        return sb.toString();
    }

    private static User user(ConfigurableApplicationContext ctx, String name) {
        RoleRepository roles = ctx.getBean(RoleRepository.class);
        Role r = roles.findByName("ROLE_USER").orElseGet(() -> roles.save(new Role(null, "ROLE_USER")));
        User u = new User();
        u.setUsername(name);
        u.setEmail(name + "@test.local");
        u.setFullName("M5A");
        u.setPhone("0901234567");
        u.setPassword("x");
        u.setEnabled(true);
        u.setRoles(Set.of(r));
        return ctx.getBean(UserRepository.class).save(u);
    }

    @Test
    void n01_pre5aSchemaIsBlockedThenUpgradedByScriptsAndLimitHoldsOnInnoDb() throws Exception {
        assumeTrue(dbName().toLowerCase(Locale.ROOT).contains("test") && !dbName().equals("laptopstore_db"));
        String target = "SET @target_db = '" + dbName() + "'";
        Long productId;
        try (ConfigurableApplicationContext ctx = boot("create", "off")) {
            Product p = new Product();
            p.setProductCode("M5A");
            p.setName("Laptop M5A");
            p.setModel("M5A");
            p.setPrice(new BigDecimal("10000000"));
            p.setStock(50);
            p.setActive(true);
            p = ctx.getBean(ProductRepository.class).save(p);
            productId = p.getId();
            ctx.getBean(OrderService.class).createOrderInstant(user(ctx, "m5a"), p, null, 1, "A", "B", "0901234567", PaymentMethod.COD, null);
        }
        try (Connection c = open(); Statement st = c.createStatement()) {
            for (String t : List.of("promotion_usage", "promotion_target", "promotion_campaign")) st.execute("DROP TABLE " + t);
            for (String col : List.of("list_unit_price", "regular_unit_price", "promotion_id")) st.execute("ALTER TABLE orderitem DROP COLUMN " + col);
        }
        String before;
        try (Connection c = open()) { before = snapshot(c); }

        assertThrows(Exception.class, () -> boot("none", "fail").close(), "Thiếu bảng: không khởi động");
        try (Connection c = open()) {
            assertTrue(run(c, "00_check_schema_5a.sql").stream().filter(s -> s.startsWith("THIEU")).count() == 3);
            for (String f : List.of("V5A_1__promotion_tables.sql", "V5A_2__orderitem_price_basis.sql", "U5A__rollback_5a.sql")) {
                assertTrue(assertThrows(SQLException.class, () -> run(c, f)).getMessage().contains("__STOP__"), f);
            }
        }
        try (Connection c = open()) {
            assertTrue(run(c, "V5A_1__promotion_tables.sql", target).get(0).startsWith("V5A_1 APPLIED"));
            assertTrue(run(c, "V5A_2__orderitem_price_basis.sql", target).get(0).startsWith("V5A_2 APPLIED: them cot=3"));
            assertTrue(run(c, "V5A_1__promotion_tables.sql", target).get(0).startsWith("V5A_1 ALREADY_PRESENT"));
            assertTrue(run(c, "V5A_2__orderitem_price_basis.sql", target).get(0).startsWith("V5A_2 ALREADY_PRESENT"));
            assertEquals(3, run(c, "00_check_schema_5a.sql").stream().filter(s -> s.startsWith("OK")).count());
            assertEquals(before, snapshot(c));
        }

        int limit = 3, buyers = 8;
        try (ConfigurableApplicationContext ctx = boot("none", "fail")) {
            assertTrue(ctx.getBean(SchemaReadinessGuard.class).check().ok());
            PromotionCampaignService ps = ctx.getBean(PromotionCampaignService.class);
            var now = ctx.getBean(PricingService.class).now();
            PromotionView v = ps.create(new PromotionRequest("Khuyến mãi tiếng Việt", null, "PERCENT", BigDecimal.TEN, now.minusHours(1),
                    now.plusHours(1), 0, limit, List.of(new PromotionRequest.Target("PRODUCT", productId)), null), "t");
            ps.activate(v.id(), "t");
            Product p = ctx.getBean(ProductRepository.class).findById(productId).orElseThrow();
            List<User> us = new ArrayList<>();
            for (int i = 0; i < buyers; i++) us.add(user(ctx, "m5a_" + i));
            ExecutorService pool = Executors.newFixedThreadPool(buyers);
            CyclicBarrier go = new CyclicBarrier(buyers);
            List<Future<Boolean>> fs = new ArrayList<>();
            for (User u : us) {
                fs.add(pool.submit(() -> {
                    go.await(20, TimeUnit.SECONDS);
                    try {
                        ctx.getBean(OrderPlacementService.class).placeInstantIdempotent(u, p, null, 1, "A", "B", "0901234567",
                                PaymentMethod.COD, null, new BigDecimal("9000000"), null, UUID.randomUUID().toString(), "h");
                        return true;
                    } catch (CheckoutSnapshotService.CheckoutSnapshotMismatchException rejected) {
                        return false;
                    }
                }));
            }
            int ok = 0;
            for (Future<Boolean> f : fs) if (f.get(60, TimeUnit.SECONDS)) ok++;
            pool.shutdown();
            assertEquals(limit, ok);
            assertEquals(limit, ps.get(v.id()).usedCount());
            assertEquals(limit, ctx.getBean(PromotionUsageRepository.class).countByCampaignId(v.id()));
            assertEquals(1 + limit, ctx.getBean(ProductRepository.class).findById(productId).orElseThrow().getReservedStock());
        }

        try (Connection c = open()) {
            assertTrue(assertThrows(SQLException.class, () -> run(c, "U5A__rollback_5a.sql", target)).getMessage().contains("i_understand_data_loss"));
            String withPromo = snapshot(c);
            run(c, "U5A__rollback_5a.sql", target, "SET @i_understand_data_loss = 'YES'");
            assertEquals(withPromo, snapshot(c), "Hoàn tác không đụng số tiền của đơn");
            assertEquals(3, run(c, "00_check_schema_5a.sql").stream().filter(s -> s.startsWith("THIEU")).count());
        }
    }
}
