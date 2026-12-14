package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.config.schema.SchemaReadinessGuard;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import com.laptopstore.laptopstore.enums.VoucherVisibility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Kiểm thử MySQL 8 InnoDB cô lập trên schema kiểm thử riêng ({@code laptopstore_presentation_test}):
 * <ul>
 *   <li>Chặn khởi động chế độ trình bày khi trỏ vào {@code laptopstore_db} trước bất kỳ thao tác ghi nào.</li>
 *   <li>Kiểm chứng nhận voucher đồng thời (2 luồng) trên MySQL 8 thật: chỉ tạo 1 {@code user_voucher},
 *       không trừ {@code voucher.quantity}, không ghi {@code voucher_usage}, không lỗi 500.</li>
 *   <li>Kiểm chứng luồng đặt đơn QR mô phỏng, xác nhận thanh toán, chống trùng và Admin xác nhận trừ kho trên MySQL 8.</li>
 * </ul>
 *
 * <p>Chạy opt-in với {@code -Dit.presentation.mysql.url=jdbc:mysql://127.0.0.1:3306/laptopstore_presentation_test...}
 * (KHÔNG BAO GIỜ chạy lên {@code laptopstore_db} hay {@code laptopstore_presentation}).</p>
 */
@EnabledIfSystemProperty(named = "it.presentation.mysql.url", matches = "jdbc:mysql://.+/laptopstore_presentation_test(\\?.*)?")
class MySqlPresentationIsolatedOptInTest {

    private String url() {
        String raw = System.getProperty("it.presentation.mysql.url");
        if (raw != null && !raw.contains("?")) {
            return raw + "?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Ho_Chi_Minh&allowPublicKeyRetrieval=true&useSSL=false";
        }
        return raw;
    }

    private String user() {
        return System.getProperty("it.presentation.mysql.user", "laptopstore_pres_user");
    }

    private String pass() {
        String p = System.getProperty("it.presentation.mysql.password", "");
        if (p.isBlank()) {
            p = System.getenv("PRESENTATION_DB_PASS");
        }
        return p == null ? "" : p;
    }

    private void resetTestSchema() throws Exception {
        String u = url();
        assertTrue(u.toLowerCase().contains("/laptopstore_presentation_test"), "Chỉ cho phép reset schema laptopstore_presentation_test");
        assertFalse(u.toLowerCase().contains("/laptopstore_db"), "Cấm tuyệt đối thao tác trên laptopstore_db");
        try (Connection c = DriverManager.getConnection(u, user(), pass()); Statement st = c.createStatement()) {
            st.execute("SET FOREIGN_KEY_CHECKS=0");
            try (var rs = st.executeQuery("SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE()")) {
                List<String> tables = new java.util.ArrayList<>();
                while (rs.next()) tables.add(rs.getString(1));
                for (String t : tables) {
                    st.execute("DROP TABLE IF EXISTS `" + t + "`");
                }
            }
            st.execute("SET FOREIGN_KEY_CHECKS=1");
        }
    }

    private ConfigurableApplicationContext boot(String targetUrl, String ddl, String guardMode) {
        return new SpringApplicationBuilder(LaptopstoreApplication.class)
                .profiles("mysql-presentation")
                .run(
                        "--server.address=127.0.0.1",
                        "--server.port=0",
                        "--spring.datasource.url=" + targetUrl,
                        "--spring.datasource.username=" + user(),
                        "--spring.datasource.password=" + pass(),
                        "--spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                        "--spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.MySQLDialect",
                        "--spring.jpa.hibernate.ddl-auto=" + ddl,
                        "--app.schema.guard.mode=" + guardMode,
                        "--app.seed.demo=false",
                        "--demo.admin.enabled=false",
                        "--app.rag.sync-on-startup=false",
                        "--spring.main.banner-mode=off"
                );
    }

    @Test
    void mysqlPresentation_guardBlocksSourceDb_andConcurrentVoucherClaimAndQrFlowPassOnInnoDb() throws Exception {
        // 1. Cố cấu hình trỏ tới laptopstore_db -> PresentationModeGuard phải chặn TRƯỚC bất kỳ thao tác ghi nào
        String forbiddenUrl = url().replace("laptopstore_presentation_test", "laptopstore_db");
        Exception blocked = assertThrows(Exception.class, () -> boot(forbiddenUrl, "none", "fail").close());
        String fullMsg = collectMessages(blocked);
        assertTrue(fullMsg.contains("PresentationGuard") && fullMsg.contains("laptopstore_db"),
                "Phải bị PresentationModeGuard chặn vì trỏ tới laptopstore_db, nhận: " + fullMsg);

        // 2. Dọn schema kiểm thử riêng & dựng schema sạch chuẩn 31 bảng
        resetTestSchema();
        try (ConfigurableApplicationContext initCtx = boot(url(), "create", "off")) {
            assertNotNull(initCtx);
        }

        // 3. Khởi động lại ở chế độ sản phẩm trình bày thật (ddl-auto=none, app.schema.guard.mode=fail)
        try (ConfigurableApplicationContext ctx = boot(url(), "none", "fail")) {
            SchemaReadinessGuard.Result guardRes = ctx.getBean(SchemaReadinessGuard.class).check();
            assertTrue(guardRes.ok(), "SchemaGuard trên MySQL test phải OK: " + guardRes.describeProblems());
            assertEquals(OnlinePaymentGate.Mode.DEMO, ctx.getBean(OnlinePaymentGate.class).mode());
            assertFalse(ctx.getBean(SepayWebhookAuthenticator.class).isOpen(), "Webhook thật phải bị vô hiệu");

            RoleRepository roleRepo = ctx.getBean(RoleRepository.class);
            Role roleUser = roleRepo.findByName("ROLE_USER").orElseGet(() -> roleRepo.save(new Role(null, "ROLE_USER")));

            User buyer = new User();
            buyer.setUsername("mysql_conc_buyer_" + UUID.randomUUID().toString().substring(0, 6));
            buyer.setEmail(buyer.getUsername() + "@test.local");
            buyer.setFullName("Khách Kiểm Thử MySQL");
            buyer.setPhone("0909888111");
            buyer.setPassword("encoded");
            buyer.setEnabled(true);
            buyer.setRoles(Set.of(roleUser));
            buyer = ctx.getBean(UserRepository.class).save(buyer);

            Voucher claimVoucher = new Voucher();
            claimVoucher.setCode("MYSQLCONC2M");
            claimVoucher.setDescription("Voucher kiểm thử nhận đồng thời trên MySQL");
            claimVoucher.setDiscountType("AMOUNT");
            claimVoucher.setDiscountValue(new BigDecimal("2000000"));
            claimVoucher.setMinOrderValue(new BigDecimal("5000000"));
            claimVoucher.setQuantity(10);
            claimVoucher.setActive(true);
            claimVoucher.setVisibility(VoucherVisibility.CLAIM_REQUIRED.name());
            claimVoucher.setStartDate(LocalDateTime.now().minusDays(1));
            claimVoucher.setEndDate(LocalDateTime.now().plusDays(7));
            claimVoucher.setUsageLimitPerUser(2);
            claimVoucher = ctx.getBean(VoucherRepository.class).save(claimVoucher);

            // 4. Kiểm chứng nhận voucher đồng thời (2 luồng song song trên MySQL 8 InnoDB)
            VoucherWalletService walletService = ctx.getBean(VoucherWalletService.class);
            UserVoucherRepository uvRepo = ctx.getBean(UserVoucherRepository.class);
            VoucherUsageRepository vuRepo = ctx.getBean(VoucherUsageRepository.class);
            VoucherRepository vRepo = ctx.getBean(VoucherRepository.class);

            final User claimBuyer = buyer;
            final Long voucherId = claimVoucher.getId();
            CyclicBarrier barrier = new CyclicBarrier(2);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Callable<VoucherWalletService.ClaimResult> task = () -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return walletService.claimVoucher(claimBuyer, voucherId);
                };
                Future<VoucherWalletService.ClaimResult> f1 = pool.submit(task);
                Future<VoucherWalletService.ClaimResult> f2 = pool.submit(task);
                VoucherWalletService.ClaimResult r1 = f1.get(15, TimeUnit.SECONDS);
                VoucherWalletService.ClaimResult r2 = f2.get(15, TimeUnit.SECONDS);

                assertTrue(r1.ok() && r2.ok() && r1.claimed() && r2.claimed(),
                        "Cả 2 luồng nhận đồng thời đều phải xử lý sạch không lỗi 500");
                int newlyClaimed = (r1.newlyClaimed() ? 1 : 0) + (r2.newlyClaimed() ? 1 : 0);
                int alreadyOwned = ("ALREADY_CLAIMED".equals(r1.status()) ? 1 : 0) + ("ALREADY_CLAIMED".equals(r2.status()) ? 1 : 0);
                assertEquals(1, newlyClaimed, "Phải có đúng 1 luồng ghi nhận mới");
                assertEquals(1, alreadyOwned, "Luồng còn lại phải nhận trạng thái đã sở hữu");
            } finally {
                pool.shutdownNow();
            }

            assertEquals(1L, uvRepo.countByVoucher_Id(voucherId), "Chỉ tạo đúng 1 bản ghi user_voucher");
            assertEquals(10, vRepo.findById(voucherId).orElseThrow().getQuantity(), "Không tiêu voucher.quantity lúc nhận");
            assertEquals(0L, vuRepo.countByVoucher_Id(voucherId), "Không ghi voucher_usage lúc nhận");

            // 5. Đặt đơn SEPAY dùng voucher vừa nhận -> xác nhận QR mô phỏng -> Admin xác nhận trừ kho
            Brand brand = new Brand();
            brand.setName("ASUS");
            brand.setActive(true);
            brand = ctx.getBean(BrandRepository.class).save(brand);

            Product p = new Product();
            p.setProductCode("MT-ASUS-01");
            p.setName("ASUS Test MySQL");
            p.setModel("TUF15");
            p.setBrand(brand);
            p.setPrice(new BigDecimal("25000000"));
            p.setSalePercent(0);
            p.setStock(5);
            p.setReservedStock(0);
            p.setActive(true);
            p = ctx.getBean(ProductRepository.class).save(p);

            ProductVariant pv = new ProductVariant();
            pv.setProduct(p);
            pv.setColor("Black");
            pv.setStorage("16GB/512GB");
            pv.setStock(5);
            pv.setReservedStock(0);
            pv = ctx.getBean(ProductVariantRepository.class).save(pv);

            OrderService orderService = ctx.getBean(OrderService.class);
            Order order = orderService.createOrderInstant(buyer, p, pv, 1,
                    "Khách Kiểm Thử MySQL", "123 Lê Lợi", "0909888111", PaymentMethod.SEPAY, "MYSQLCONC2M");
            assertEquals(0, new BigDecimal("23000000").compareTo(order.getTotalAmount()));
            assertEquals(9, vRepo.findById(voucherId).orElseThrow().getQuantity());
            assertEquals(1L, vuRepo.countByVoucher_Id(voucherId));

            // Ghi nhận thanh toán mô phỏng giống PaymentWebhookController
            PaymentStatusCheckService checkSvc = ctx.getBean(PaymentStatusCheckService.class);
            org.springframework.transaction.support.TransactionTemplate txTpl =
                    new org.springframework.transaction.support.TransactionTemplate(
                            ctx.getBean(org.springframework.transaction.PlatformTransactionManager.class));
            txTpl.executeWithoutResult(status -> {
                Order locked = orderService.lockOrder(order.getId());
                Payment pay = locked.getPayment();
                pay.setSimulatedDemo(true);
                pay.setStatus(PaymentStatus.PAID);
                pay.setTransactionId("DEMO_SEPAY_" + locked.getOrderCode() + "_TEST01");
                checkSvc.recordDemoPayment(locked, pay.getTransactionId());
                ctx.getBean(PaymentRepository.class).save(pay);
                orderService.confirmQrPayment(locked.getId(), "Hệ thống thanh toán");
            });

            assertEquals(OrderStatus.CHO_XAC_NHAN, ctx.getBean(OrderRepository.class).findById(order.getId()).orElseThrow().getOrderStatus());
            assertEquals(1, ctx.getBean(PaymentTransactionRepository.class).findByOrderIdOrderByIdAsc(order.getId()).size());

            // Admin xác nhận trừ kho
            orderService.updateOrderStatus(order.getId(), OrderStatus.DA_XAC_NHAN, "admin", "MySQL presentation test confirm");
            ProductVariant vAfter = ctx.getBean(ProductVariantRepository.class).findById(pv.getId()).orElseThrow();
            assertEquals(4, vAfter.getStock());
            assertEquals(0, vAfter.getReservedStock());
        } finally {
            resetTestSchema();
        }
    }

    private static String collectMessages(Throwable t) {
        StringBuilder sb = new StringBuilder();
        Throwable cur = t;
        while (cur != null) {
            if (cur.getMessage() != null) sb.append(cur.getMessage()).append(" | ");
            cur = cur.getCause();
        }
        return sb.toString();
    }
}
