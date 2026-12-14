package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.PaymentRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Repository.RoleRepository;
import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.PaymentStatusCheckService;
import com.laptopstore.laptopstore.config.schema.SchemaReadinessGuard;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.MySqlItSandbox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.math.BigDecimal;
import java.sql.*;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** [DEMO-5A-E] V5AE_1 / U5AE / 00_check_schema_5ae trên <b>MySQL THỬ NGHIỆM</b> (cách bật như {@link Demo4FMySqlMigrationOptInTest}). */
@EnabledIfSystemProperty(named = "it.mysql.url", matches = "jdbc:mysql:.+")
class Demo5AEMySqlMigrationOptInTest {

    private MySqlItSandbox sandbox;

    @BeforeEach
    void createOwnDatabase() throws SQLException { sandbox = new MySqlItSandbox(); }

    @AfterEach
    void dropOwnDatabase() throws SQLException { if (sandbox != null) sandbox.close(); }

    private ConfigurableApplicationContext boot(String ddl, String guard) {
        return new SpringApplicationBuilder(LaptopstoreApplication.class).run(
                "--spring.datasource.url=" + sandbox.url, "--spring.datasource.username=" + MySqlItSandbox.USER, "--spring.datasource.password=" + MySqlItSandbox.PASS,
                "--spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                "--spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.MySQLDialect",
                "--spring.jpa.hibernate.ddl-auto=" + ddl, "--app.schema.guard.mode=" + guard, "--app.seed.demo=false",
                "--demo.admin.enabled=false", "--app.rag.sync-on-startup=false", "--server.port=0", "--spring.main.banner-mode=off");
    }

    @Test
    void n01_schema_5A_bi_chan_roi_nang_cap_bang_script_va_chay_dung_tren_InnoDB() throws Exception {
        Order o;
        try (ConfigurableApplicationContext ctx = boot("create", "off")) {
            Role role = ctx.getBean(RoleRepository.class).save(new Role(null, "ROLE_X5AE"));
            User u = new User();
            u.setUsername("m5ae");
            u.setEmail("m5ae@test.local");
            u.setFullName("M5AE");
            u.setPhone("0901234567");
            u.setPassword("x");
            u.setEnabled(true);
            u.setRoles(Set.of(role));
            u = ctx.getBean(UserRepository.class).save(u);
            Product p = new Product();
            p.setProductCode("M5AE");
            p.setName("Laptop M5AE");
            p.setModel("M5AE");
            p.setPrice(new BigDecimal("1000000"));
            p.setStock(5);
            p.setActive(true);
            p = ctx.getBean(ProductRepository.class).save(p);
            o = ctx.getBean(OrderService.class).createOrderInstant(u, p, null, 1, "A", "B", "0901234567", PaymentMethod.SEPAY, null);
        }
        try (Connection c = sandbox.open(); Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT COLUMN_TYPE FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'status'")) {
                assertTrue(rs.next());
                System.out.println("[5A-E] payment.status do Hibernate tạo trên MySQL: " + rs.getString(1));
            }
            st.execute("DROP TABLE payment_transaction");
        }
        assertThrows(Exception.class, () -> boot("none", "fail").close(), "Thiếu bảng: không khởi động");
        try (Connection c = sandbox.open()) {
            assertEquals(1, sandbox.run(c, "00_check_schema_5ae.sql").stream().filter(s -> s.startsWith("THIEU")).count());
            assertTrue(assertThrows(SQLException.class, () -> sandbox.run(c, "V5AE_1__payment_transaction.sql")).getMessage().toLowerCase(java.util.Locale.ROOT).contains("__stop__"));
        }
        try (Connection c = sandbox.open()) {
            assertTrue(sandbox.runApproved(c, "V5AE_1__payment_transaction.sql").get(0).startsWith("V5AE_1 APPLIED"));
            assertTrue(sandbox.runApproved(c, "V5AE_1__payment_transaction.sql").get(0).startsWith("V5AE_1 ALREADY_PRESENT"));
            assertEquals(1, sandbox.run(c, "00_check_schema_5ae.sql").stream().filter(s -> s.startsWith("OK")).count());
        }
        try (ConfigurableApplicationContext ctx = boot("none", "fail")) {
            assertTrue(ctx.getBean(SchemaReadinessGuard.class).check().ok());
            PaymentStatusCheckService ps = ctx.getBean(PaymentStatusCheckService.class);
            assertEquals("UNDERPAID", ps.handlePaymentWebhook(o.getOrderCode(), "tx-a", "SUCCESS", 400_000).outcome());
            assertEquals("DUPLICATE", ps.handlePaymentWebhook(o.getOrderCode(), "tx-a", "SUCCESS", 400_000).outcome());
            assertEquals("ORDER_NOT_FOUND", ps.handlePaymentWebhook("mã lạ tiếng Việt", "TX-A", "SUCCESS", 1).outcome(), "khác hoa/thường là giao dịch khác");
            assertEquals("PAID", ps.handlePaymentWebhook(o.getOrderCode(), "tx-b", "SUCCESS", 600_000).outcome());
            assertEquals(1_000_000, ctx.getBean(PaymentRepository.class).findByOrder_Id(o.getId()).getReceivedAmount().longValueExact());
        }
        try (Connection c = sandbox.open()) {
            assertTrue(assertThrows(SQLException.class, () -> sandbox.runSelfDeclared(c, "U5AE__rollback_5ae.sql")).getMessage().contains("i_understand_data_loss"));
            sandbox.runApproved(c, "U5AE__rollback_5ae.sql");
            assertEquals(1, sandbox.run(c, "00_check_schema_5ae.sql").stream().filter(s -> s.startsWith("THIEU")).count());
        }
    }
}
