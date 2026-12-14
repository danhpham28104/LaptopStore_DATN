package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.config.schema.DemoH2SchemaMigrator;
import com.laptopstore.laptopstore.config.schema.H2MixedCaseDialect;
import com.laptopstore.laptopstore.config.schema.SchemaReadinessGuard;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import jakarta.persistence.EntityManagerFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.crypto.password.PasswordEncoder;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * [DEMO-4E-B] Migration schema H2 demo có thể tái thực hiện.
 *
 * <p>Mỗi kịch bản khởi động <b>toàn bộ ứng dụng</b> (cổng ngẫu nhiên) trên một file H2 tạm trong thư mục {@code @TempDir}
 * với cấu hình giống profile {@code demo-test} – KHÔNG kích hoạt profile {@code demo-test} để tuyệt đối không mở
 * file demo thật ở {@code ./target/demo_test_db}. Không có kịch bản nào kết nối MySQL.</p>
 */
@SpringBootTest
class Demo4ESchemaMigrationTest {

    @Autowired private SchemaReadinessGuard guard;
    @Autowired private EntityManagerFactory entityManagerFactory;

    @TempDir Path tmp;

    // ───────────────────────── boot helpers ─────────────────────────

    private static String url(Path dbBase) {
        return "jdbc:h2:file:" + dbBase.toAbsolutePath().toString().replace('\\', '/') + ";MODE=MySQL;DATABASE_TO_UPPER=false";
    }

    /** Cấu hình giống demo-test SAU DEMO-4E (dialect mới + migration + guard fail). */
    private ConfigurableApplicationContext bootNew(Path dbBase, boolean seed) {
        return boot(dbBase, seed,
                "--spring.jpa.properties.hibernate.dialect=" + H2MixedCaseDialect.class.getName(),
                "--app.schema.h2-migrations.enabled=true",
                "--app.schema.h2-migrations.backup-dir=" + tmp.resolve("backups").toAbsolutePath(),
                "--app.schema.guard.mode=fail");
    }

    /** Cấu hình demo-test TRƯỚC DEMO-4E (H2Dialect, không migration) – dùng để tái hiện lỗi gốc. */
    private ConfigurableApplicationContext bootOld(Path dbBase, boolean seed) {
        return boot(dbBase, seed,
                "--spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
                "--app.schema.h2-migrations.enabled=false",
                "--app.schema.guard.mode=warn");
    }

    private ConfigurableApplicationContext boot(Path dbBase, boolean seed, String... extra) {
        List<String> args = new ArrayList<>(List.of(
                "--spring.datasource.url=" + url(dbBase),
                "--spring.datasource.username=sa",
                "--spring.datasource.password=",
                "--spring.datasource.driver-class-name=org.h2.Driver",
                "--spring.jpa.hibernate.ddl-auto=update",
                "--app.seed.demo=" + seed,
                "--demo.admin.enabled=false",
                "--app.rag.sync-on-startup=false",
                "--app.upload.dir=" + tmp.resolve("uploads").toAbsolutePath(),
                "--spring.task.scheduling.pool.size=1",
                "--spring.main.banner-mode=off",
                "--server.port=0"));
        // [DEMO-4F-B] Tham số truyền thêm ghi đè mặc định cùng khóa (Spring gộp trùng thành "a,b")
        for (String e : extra) {
            String key = e.substring(0, e.indexOf('=') + 1);
            args.removeIf(a -> a.startsWith(key));
        }
        args.addAll(List.of(extra));
        return new SpringApplicationBuilder(LaptopstoreApplication.class)
                .web(WebApplicationType.SERVLET)
                .run(args.toArray(String[]::new));
    }

    private static Connection open(Path dbBase) throws SQLException {
        return DriverManager.getConnection(url(dbBase), "sa", "");
    }

    private static Map<String, Object> column(Connection c, String table, String column) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT DATA_TYPE, NUMERIC_PRECISION, NUMERIC_SCALE, IS_NULLABLE "
                + "FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA='PUBLIC' AND TABLE_NAME=? AND COLUMN_NAME=?")) {
            ps.setString(1, table);
            ps.setString(2, column);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                Map<String, Object> m = new HashMap<>();
                m.put("type", rs.getString(1));
                m.put("precision", rs.getInt(2));
                m.put("scale", rs.getInt(3));
                m.put("nullable", rs.getString(4));
                return m;
            }
        }
    }

    private static long count(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String snapshot(Connection c) throws SQLException {
        StringBuilder sb = new StringBuilder();
        for (String q : List.of(
                "SELECT id, order_code, total_amount, order_status FROM orders ORDER BY id",
                "SELECT id, order_id, product_id, quantity, price, line_total FROM orderitem ORDER BY id",
                "SELECT id, order_id, amount, method, status FROM payment ORDER BY id")) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(q)) {
                int n = rs.getMetaData().getColumnCount();
                while (rs.next()) {
                    for (int i = 1; i <= n; i++) sb.append(rs.getString(i)).append('|');
                    sb.append('\n');
                }
            }
            sb.append("--\n");
        }
        return sb.toString();
    }

    private static List<String> history(Connection c) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT version, outcome FROM " + DemoH2SchemaMigrator.HISTORY_TABLE + " ORDER BY version")) {
            while (rs.next()) rows.add(rs.getString(1) + "=" + rs.getString(2));
        }
        return rows;
    }

    private long backups() throws Exception {
        Path dir = tmp.resolve("backups");
        if (!Files.isDirectory(dir)) return 0;
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> p.toString().endsWith(".zip")).count();
        }
    }

    private static long alreadyExistsErrors(Path dbBase) throws Exception {
        Path trace = Path.of(dbBase.toAbsolutePath() + ".trace.db");
        if (!Files.exists(trace)) return 0;
        return Files.readAllLines(trace).stream().filter(l -> l.contains("Table \"") && l.contains("already exists")).count();
    }

    private static List<String> alreadyExistsLines(Path dbBase) {
        try {
            Path trace = Path.of(dbBase.toAbsolutePath() + ".trace.db");
            return Files.readAllLines(trace).stream().filter(l -> l.contains("Table \"") && l.contains("already exists")).toList();
        } catch (Exception e) {
            return List.of(e.toString());
        }
    }

    /** Tạo dữ liệu thật qua service: 2 đơn (COD + SePay) kèm OrderItem và Payment. */
    private static void createOrders(ConfigurableApplicationContext ctx, String sfx) {
        RoleRepository roles = ctx.getBean(RoleRepository.class);
        UserRepository users = ctx.getBean(UserRepository.class);
        BrandRepository brands = ctx.getBean(BrandRepository.class);
        ProductRepository products = ctx.getBean(ProductRepository.class);
        ProductVariantRepository variants = ctx.getBean(ProductVariantRepository.class);
        OrderService orders = ctx.getBean(OrderService.class);
        PasswordEncoder enc = ctx.getBean(PasswordEncoder.class);

        Role r = roles.findByName("ROLE_USER").orElseGet(() -> roles.save(new Role(null, "ROLE_USER")));
        User u = new User();
        u.setUsername("mig_" + sfx);
        u.setEmail("mig_" + sfx + "@test.local");
        u.setFullName("Mig");
        u.setPhone("0901234567");
        u.setPassword(enc.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(r));
        u = users.save(u);
        Brand b = new Brand();
        b.setName("MIG_" + sfx);
        b.setActive(true);
        b = brands.save(b);
        Product p = new Product();
        p.setProductCode("MIG_" + sfx);
        p.setName("Laptop MIG " + sfx);
        p.setModel("MIG-" + sfx);
        p.setPrice(new BigDecimal("15000000"));
        p.setSalePercent(0);
        p.setStock(10);
        p.setReservedStock(0);
        p.setActive(true);
        p.setBrand(b);
        p = products.save(p);
        ProductVariant v = new ProductVariant(p, "Black", "512GB", 10);
        v.setReservedStock(0);
        v = variants.save(v);
        orders.createOrderInstant(u, p, v, 1, "A", "1 Le Loi", "0901234567", PaymentMethod.COD, null);
        orders.createOrderInstant(u, p, v, 2, "A", "1 Le Loi", "0901234567", PaymentMethod.SEPAY, null);
    }

    // ───────────────────────── kịch bản ─────────────────────────

    @Test
    void eB01_freshDemoDatabaseFromScratchThenSecondRunIsNoop() throws Exception {
        Path db = tmp.resolve("fresh/laptopstore_demo_test");
        try (ConfigurableApplicationContext ctx = bootNew(db, true)) {
            DemoH2SchemaMigrator.Report r = ctx.getBean(DemoH2SchemaMigrator.class).getLastReport();
            assertTrue(r.ran());
            assertTrue(r.steps().stream().allMatch(s -> s.outcome() == DemoH2SchemaMigrator.Outcome.SKIPPED_NEW_DATABASE),
                    "DB mới: bảng chưa có, để Hibernate tạo đầy đủ");
            assertTrue(ctx.getBean(SchemaReadinessGuard.class).check().ok());
        }
        try (Connection c = open(db)) {
            Map<String, Object> col = column(c, "orderitem", "unit_cost");
            assertNotNull(col, "Hibernate phải tạo cột unit_cost");
            assertEquals("DECIMAL", col.get("type").toString().replace("NUMERIC", "DECIMAL"));
            assertEquals(19, col.get("precision"));
            assertEquals(2, col.get("scale"));
            assertEquals("YES", col.get("nullable"));
            assertTrue(count(c, "SELECT COUNT(*) FROM product") > 0, "Seeder demo đã tạo dữ liệu");
        }
        // Lần chạy thứ hai: không lỗi, không sao lưu, chỉ ghi nhận ALREADY_PRESENT
        try (ConfigurableApplicationContext ctx = bootNew(db, true)) {
            assertFalse(ctx.getBean(DemoH2SchemaMigrator.class).getLastReport().anyApplied());
        }
        try (Connection c = open(db)) {
            assertEquals(List.of("4E.1=ALREADY_PRESENT", "4E.2=ALREADY_PRESENT", "4F.1=ALREADY_PRESENT",
                    "5A.1=ALREADY_PRESENT", "5A.2=ALREADY_PRESENT", "5AE.1=ALREADY_PRESENT", "5C1A.1=ALREADY_PRESENT"), history(c)); // [DEMO-4F-B][DEMO-5A][DEMO-5C-1A]
        }
        assertEquals(0, backups(), "Không thay đổi schema thì không tạo bản sao lưu");
        assertEquals(0, alreadyExistsErrors(db), () -> "Dialect mới: Hibernate không còn cố CREATE lại bảng đã có: " + alreadyExistsLines(db));
    }

    @Test
    void eB02_oldDemo3FileIsUpgradedWithoutDataLossAndRerunIsIdempotent() throws Exception {
        Path db = tmp.resolve("old/laptopstore_demo_test");

        // 1) Dựng file "DEMO-3": schema do Hibernate tạo, có đơn/OrderItem/Payment, rồi gỡ cột unit_cost như file cũ
        try (ConfigurableApplicationContext ctx = bootOld(db, false)) {
            createOrders(ctx, "old");
        }
        try (Connection c = open(db); Statement st = c.createStatement()) {
            st.execute("ALTER TABLE orderitem DROP COLUMN unit_cost");
        }
        String before;
        try (Connection c = open(db)) {
            assertNull(column(c, "orderitem", "unit_cost"));
            assertEquals(2, count(c, "SELECT COUNT(*) FROM orders"));
            assertEquals(2, count(c, "SELECT COUNT(*) FROM payment"));
            before = snapshot(c);
        }

        // 2) Tái hiện lỗi gốc: cấu hình cũ (H2Dialect + ddl-auto=update) KHÔNG thêm được cột
        long errorsBefore = alreadyExistsErrors(db);
        try (ConfigurableApplicationContext ignored = bootOld(db, false)) {
            // khởi động được nhưng schema vẫn thiếu
        }
        try (Connection c = open(db)) {
            assertNull(column(c, "orderitem", "unit_cost"), "Lỗi gốc: Hibernate update không ALTER bảng chữ thường");
        }
        assertTrue(alreadyExistsErrors(db) > errorsBefore, "Lỗi gốc: Hibernate cố CREATE TABLE lại các bảng đã có");

        // 3) Cấu hình DEMO-4E: migration sao lưu rồi thêm cột, dữ liệu giữ nguyên
        long errorsAfterOld = alreadyExistsErrors(db);
        try (ConfigurableApplicationContext ctx = bootNew(db, false)) {
            DemoH2SchemaMigrator.Report r = ctx.getBean(DemoH2SchemaMigrator.class).getLastReport();
            assertEquals(DemoH2SchemaMigrator.Outcome.APPLIED, r.steps().get(0).outcome());
            assertNotNull(r.backupFile());
            assertTrue(Files.size(r.backupFile()) > 0, "Có bản sao lưu trước khi đổi schema");
        }
        try (Connection c = open(db)) {
            Map<String, Object> col = column(c, "orderitem", "unit_cost");
            assertNotNull(col);
            assertEquals(19, col.get("precision"));
            assertEquals(2, col.get("scale"));
            assertEquals("YES", col.get("nullable"));
            assertEquals(before, snapshot(c), "Không mất/sửa Order, OrderItem, Payment");
            assertEquals(2, count(c, "SELECT COUNT(*) FROM orderitem WHERE unit_cost IS NULL"),
                    "Dòng cũ giữ NULL (sẽ được tính ESTIMATED), không bịa giá vốn");
            assertEquals(List.of("4E.1=APPLIED", "4E.2=ALREADY_PRESENT", "4F.1=ALREADY_PRESENT",
                    "5A.1=ALREADY_PRESENT", "5A.2=ALREADY_PRESENT", "5AE.1=ALREADY_PRESENT", "5C1A.1=ALREADY_PRESENT"), history(c)); // [DEMO-4F-B][DEMO-5A][DEMO-5C-1A]
        }
        assertEquals(errorsAfterOld, alreadyExistsErrors(db), "Không phát sinh lỗi CREATE TABLE mới");
        assertEquals(1, backups());

        // 4) Chạy lại lần hai: không đổi gì, không sao lưu thêm, lịch sử giữ bản ghi APPLIED ban đầu
        try (ConfigurableApplicationContext ctx = bootNew(db, false)) {
            assertFalse(ctx.getBean(DemoH2SchemaMigrator.class).getLastReport().anyApplied());
        }
        try (Connection c = open(db)) {
            assertEquals(before, snapshot(c));
            assertEquals(List.of("4E.1=APPLIED", "4E.2=ALREADY_PRESENT", "4F.1=ALREADY_PRESENT",
                    "5A.1=ALREADY_PRESENT", "5A.2=ALREADY_PRESENT", "5AE.1=ALREADY_PRESENT", "5C1A.1=ALREADY_PRESENT"), history(c)); // [DEMO-4F-B][DEMO-5A][DEMO-5C-1A]
        }
        assertEquals(1, backups());
    }

    @Test
    void eB03_uniqueOrderCodeMigrationAddsConstraintButNeverTouchesDuplicateData() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url(tmp.resolve("uq/db")));
        ds.setUser("sa");
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE orders (id BIGINT PRIMARY KEY, order_code VARCHAR(50))");
            st.execute("CREATE TABLE orderitem (id BIGINT PRIMARY KEY, unit_cost DECIMAL(19,2))");
            st.execute("INSERT INTO orders VALUES (1, 'DH20261207-1111'), (2, 'DH20261207-1111'), (3, 'DH20261207-2222')");
        }
        DemoH2SchemaMigrator migrator = new DemoH2SchemaMigrator(ds, tmp.resolve("uq-backups"));
        IllegalStateException ex = assertThrows(IllegalStateException.class, migrator::migrate);
        assertTrue(ex.getMessage().contains("DH20261207-1111"), ex.getMessage());
        try (Connection c = ds.getConnection()) {
            assertEquals(3, count(c, "SELECT COUNT(*) FROM orders"), "Không tự xóa/sửa đơn trùng");
        }

        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("UPDATE orders SET order_code='DH20261207-3333' WHERE id=2"); // người vận hành tự xử lý trùng
        }
        DemoH2SchemaMigrator.Report r = migrator.migrate();
        assertEquals(DemoH2SchemaMigrator.Outcome.ALREADY_PRESENT, r.steps().get(0).outcome());
        assertEquals(DemoH2SchemaMigrator.Outcome.APPLIED, r.steps().get(1).outcome());
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            assertThrows(SQLException.class,
                    () -> st.execute("INSERT INTO orders VALUES (4, 'DH20261207-1111')"),
                    "Sau migration DB phải từ chối mã trùng");
        }
        assertFalse(migrator.migrate().anyApplied(), "Chạy lại là no-op");
    }

    @Test
    void eB04_migratorRefusesNonH2DatabaseWithoutExecutingAnyStatement() throws Exception {
        DataSource ds = mock(DataSource.class);
        Connection con = mock(Connection.class);
        DatabaseMetaData md = mock(DatabaseMetaData.class);
        when(ds.getConnection()).thenReturn(con);
        when(con.getMetaData()).thenReturn(md);
        when(md.getDatabaseProductName()).thenReturn("MySQL");
        when(md.getURL()).thenReturn("jdbc:mysql://localhost:3306/laptopstore_db");

        DemoH2SchemaMigrator.Report r = new DemoH2SchemaMigrator(ds, tmp.resolve("never")).migrate();

        assertFalse(r.ran());
        assertTrue(r.refusedReason().contains("không phải H2"));
        verify(con, never()).createStatement();
        verify(con, never()).prepareStatement(anyString());
        verify(md, never()).getTables(any(), any(), any(), any());
        assertFalse(Files.exists(tmp.resolve("never")), "Không tạo bản sao lưu");
    }

    @Test
    void eB05_schemaGuardPassesOnCompleteSchemaAndFailsFastOnMissingColumn() throws Exception {
        SchemaReadinessGuard.Result ok = guard.check();
        assertTrue(ok.ok(), ok.describeProblems());
        Map<String, Set<String>> req = guard.requiredColumns();
        assertTrue(req.get("orderitem").contains("unit_cost"), "Danh sách bắt buộc lấy từ metamodel Hibernate");
        assertTrue(req.containsKey("orders") && req.get("orders").contains("order_code"));
        assertTrue(ok.columnsChecked() > 100);

        // DB thiếu cột unit_cost & thiếu UNIQUE(order_code) – guard chỉ đọc, báo lỗi rõ ràng
        JdbcDataSource partial = new JdbcDataSource();
        partial.setURL("jdbc:h2:mem:guard_partial;MODE=MySQL;DATABASE_TO_UPPER=false;DB_CLOSE_DELAY=-1");
        partial.setUser("sa");
        try (Connection c = partial.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE orderitem (id BIGINT PRIMARY KEY, price DECIMAL(19,2))");
            st.execute("CREATE TABLE orders (id BIGINT PRIMARY KEY, order_code VARCHAR(50))");
        }
        SchemaReadinessGuard partialGuard = new SchemaReadinessGuard(partial, entityManagerFactory);
        SchemaReadinessGuard.Result bad = partialGuard.check();
        assertFalse(bad.ok());
        assertTrue(bad.missingColumns().contains("orderitem.unit_cost"));
        assertFalse(bad.orderCodeUnique());
        assertTrue(bad.missingTables().contains("payment"));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> partialGuard.enforce(SchemaReadinessGuard.Mode.FAIL));
        assertTrue(ex.getMessage().contains("18_DEMO4E_Database_Migration_Guide.md"));
        assertNotNull(partialGuard.enforce(SchemaReadinessGuard.Mode.WARN), "warn: chỉ ghi log");
        assertNull(partialGuard.enforce(SchemaReadinessGuard.Mode.OFF));
        try (Connection c = partial.getConnection()) {
            assertNull(column(c, "orderitem", "unit_cost"), "Guard không bao giờ tự sửa schema");
        }
    }

    @Test
    void eB06_dialectOnlySwitchesCasingWhenH2ReportsNoCase() throws Exception {
        try (Connection lower = DriverManager.getConnection("jdbc:h2:mem:d1;DATABASE_TO_UPPER=false", "sa", "");
             Connection upper = DriverManager.getConnection("jdbc:h2:mem:d2", "sa", "")) {
            assertTrue((Boolean) org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    H2MixedCaseDialect.class, "reportsNoUnquotedCase", lower.getMetaData()));
            assertFalse((Boolean) org.springframework.test.util.ReflectionTestUtils.invokeMethod(
                    H2MixedCaseDialect.class, "reportsNoUnquotedCase", upper.getMetaData()));
        }
    }

    // ───────────────────────── [DEMO-4F-B] bảng checkout_idempotency ─────────────────────────

    @Test
    void fB01_pre4fDemoFileGetsIdempotencyTableWithBackupAndStrictBootRefusesMissingTable() throws Exception {
        Path db = tmp.resolve("pre4f/laptopstore_demo_test");
        try (ConfigurableApplicationContext ctx = bootNew(db, false)) {
            createOrders(ctx, "p4f");
        }
        // File demo trước DEMO-4F: chưa có bảng checkout_idempotency
        try (Connection c = open(db); Statement st = c.createStatement()) {
            st.execute("DROP TABLE checkout_idempotency");
        }
        String before;
        try (Connection c = open(db)) {
            before = snapshot(c);
        }

        // Như MySQL (ddl-auto=none, không migration): guard chặn khởi động, KHÔNG tự tạo bảng
        Exception refused = assertThrows(Exception.class, () -> boot(db, false,
                "--spring.jpa.hibernate.ddl-auto=none",
                "--spring.jpa.properties.hibernate.dialect=" + H2MixedCaseDialect.class.getName(),
                "--app.schema.h2-migrations.enabled=false",
                "--app.schema.guard.mode=fail").close());
        StringBuilder chain = new StringBuilder();
        for (Throwable t = refused; t != null; t = t.getCause()) chain.append(t.getMessage()).append(" | ");
        assertTrue(chain.toString().contains("checkout_idempotency"), chain.toString());
        try (Connection c = open(db)) {
            assertEquals(0, count(c, "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME='checkout_idempotency'"),
                    "Guard chỉ đọc – không tạo bảng");
        }

        // Cấu hình demo-test: migration 4F.1 sao lưu rồi tạo bảng + UNIQUE, dữ liệu cũ giữ nguyên
        try (ConfigurableApplicationContext ctx = bootNew(db, false)) {
            DemoH2SchemaMigrator.Report r = ctx.getBean(DemoH2SchemaMigrator.class).getLastReport();
            assertEquals(DemoH2SchemaMigrator.Outcome.APPLIED, r.steps().get(2).outcome());
            assertEquals("4F.1", r.steps().get(2).version());
            assertNotNull(r.backupFile());
            assertTrue(Files.size(r.backupFile()) > 0);
            assertTrue(ctx.getBean(SchemaReadinessGuard.class).check().ok());
        }
        try (Connection c = open(db); Statement st = c.createStatement()) {
            assertEquals(before, snapshot(c), "Không mất/sửa Order, OrderItem, Payment");
            assertTrue(history(c).contains("4F.1=APPLIED"));
            st.execute("INSERT INTO checkout_idempotency (user_id, idem_key, request_hash, created_at) "
                    + "VALUES (1, 'k-0000000000000001', 'h', CURRENT_TIMESTAMP)");
            assertThrows(SQLException.class, () -> st.execute("INSERT INTO checkout_idempotency (user_id, idem_key, request_hash, created_at) "
                    + "VALUES (1, 'k-0000000000000001', 'h2', CURRENT_TIMESTAMP)"), "UNIQUE(user_id, idem_key)");
            st.execute("INSERT INTO checkout_idempotency (user_id, idem_key, request_hash, created_at) "
                    + "VALUES (2, 'k-0000000000000001', 'h', CURRENT_TIMESTAMP)"); // user khác, cùng khóa: hợp lệ
        }
        // Chạy lại: no-op, không sao lưu thêm
        long backupsAfter = backups();
        try (ConfigurableApplicationContext ctx = bootNew(db, false)) {
            assertFalse(ctx.getBean(DemoH2SchemaMigrator.class).getLastReport().anyApplied());
        }
        assertEquals(backupsAfter, backups());
    }

    @Test
    void fB02_guardDetectsIdempotencyTableWithoutUniqueAndMigratorRefusesDuplicates() throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(url(tmp.resolve("idem/db")));
        ds.setUser("sa");
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TABLE orders (id BIGINT PRIMARY KEY, order_code VARCHAR(50) UNIQUE)");
            st.execute("CREATE TABLE orderitem (id BIGINT PRIMARY KEY, unit_cost DECIMAL(19,2))");
            st.execute("CREATE TABLE checkout_idempotency (id BIGINT PRIMARY KEY, user_id BIGINT NOT NULL, "
                    + "idem_key VARCHAR(64) NOT NULL, request_hash VARCHAR(64) NOT NULL, order_id BIGINT, created_at TIMESTAMP NOT NULL)");
            st.execute("INSERT INTO checkout_idempotency VALUES (1, 7, 'dup-key-000000001', 'a', NULL, CURRENT_TIMESTAMP), "
                    + "(2, 7, 'dup-key-000000001', 'b', NULL, CURRENT_TIMESTAMP)");
        }
        SchemaReadinessGuard.Result r = new SchemaReadinessGuard(ds, entityManagerFactory).check();
        assertFalse(r.idempotencyKeyUnique());
        assertTrue(r.describeProblems().contains("checkout_idempotency.user_id, idem_key"));

        DemoH2SchemaMigrator migrator = new DemoH2SchemaMigrator(ds, tmp.resolve("idem-backups"));
        IllegalStateException ex = assertThrows(IllegalStateException.class, migrator::migrate);
        assertTrue(ex.getMessage().contains("cặp trùng"), ex.getMessage());
        try (Connection c = ds.getConnection(); Statement st = c.createStatement()) {
            assertEquals(2, count(c, "SELECT COUNT(*) FROM checkout_idempotency"), "Không tự xóa dữ liệu trùng");
            st.execute("DELETE FROM checkout_idempotency WHERE id = 2"); // người vận hành tự xử lý
        }
        assertEquals(DemoH2SchemaMigrator.Outcome.APPLIED, migrator.migrate().steps().get(2).outcome());
        assertTrue(new SchemaReadinessGuard(ds, entityManagerFactory).check().idempotencyKeyUnique());
    }
}
