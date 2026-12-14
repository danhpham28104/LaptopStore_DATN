package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.config.schema.SchemaReadinessGuard;
import com.laptopstore.laptopstore.dto.PromotionRequest;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.MySqlItSandbox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [DEMO-5D bổ sung] Kiểm thử V5C1A_1 + runtime đầy đủ (giá chiến dịch, Smart Voucher, đặt đơn + giữ/trừ/hoàn kho,
 * idempotency, đối soát thanh toán, bảo toàn snapshot đơn cũ) trên MySQL 8 InnoDB cô lập.
 */
@EnabledIfSystemProperty(named = "it.mysql.url", matches = "jdbc:mysql:.+")
class Demo5DMySqlSandboxRuntimeOptInTest {

    private MySqlItSandbox sandbox;

    @BeforeEach
    void createOwnDatabase() throws SQLException {
        sandbox = new MySqlItSandbox();
    }

    @AfterEach
    void dropOwnDatabase() throws SQLException {
        if (sandbox != null) sandbox.close();
    }

    private ConfigurableApplicationContext boot(String ddl, String guard) {
        return new SpringApplicationBuilder(LaptopstoreApplication.class).run(
                "--spring.datasource.url=" + sandbox.url,
                "--spring.datasource.username=" + MySqlItSandbox.USER,
                "--spring.datasource.password=" + MySqlItSandbox.PASS,
                "--spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
                "--spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.MySQLDialect",
                "--spring.jpa.hibernate.ddl-auto=" + ddl,
                "--app.schema.guard.mode=" + guard,
                "--app.seed.demo=false",
                "--demo.admin.enabled=false",
                "--app.rag.sync-on-startup=false",
                "--server.port=0",
                "--spring.main.banner-mode=off");
    }

    @Test
    void mysql5d_v5c1aUpgradeAndFullRuntimeFlowOnInnoDb() throws Exception {
        Long userId, productId, variantId, legacyOrderId;
        // 1) Khởi tạo schema đầy đủ rồi hạ cấp phần 5C-1A để chứng minh SchemaGuard chặn + V5C1A_1 nâng cấp sạch
        try (ConfigurableApplicationContext ctx = boot("create", "off")) {
            RoleRepository roleRepo = ctx.getBean(RoleRepository.class);
            Role roleUser = roleRepo.findByName("ROLE_USER").orElseGet(() -> roleRepo.save(new Role(null, "ROLE_USER")));
            User u = new User();
            u.setUsername("mysql5d_buyer");
            u.setEmail("mysql5d_buyer@test.local");
            u.setFullName("MySQL 5D Buyer");
            u.setPhone("0909000555");
            u.setPassword("secret");
            u.setEnabled(true);
            u.setRoles(Set.of(roleUser));
            u = ctx.getBean(UserRepository.class).save(u);
            userId = u.getId();

            Brand brand = new Brand();
            brand.setName("ASUS");
            brand.setActive(true);
            brand = ctx.getBean(BrandRepository.class).save(brand);

            Product p = new Product();
            p.setProductCode("M5D-ASUS-TUF");
            p.setName("ASUS TUF Gaming A15 (2024)");
            p.setModel("FA507");
            p.setBrand(brand);
            p.setPrice(new BigDecimal("28990000"));
            p.setSalePercent(10);
            p.setStock(10);
            p.setReservedStock(0);
            p.setActive(true);
            p = ctx.getBean(ProductRepository.class).save(p);
            productId = p.getId();

            ProductVariant pv = new ProductVariant();
            pv.setProduct(p);
            pv.setStorage("16GB / 1TB");
            pv.setColor("Graphite Black");
            pv.setStock(10);
            pv.setReservedStock(0);
            pv = ctx.getBean(ProductVariantRepository.class).save(pv);
            variantId = pv.getId();

            // Tạo 1 đơn cũ để kiểm chứng sau migration dữ liệu snapshot không bị tự suy diễn/ghi đè
            Order legacy = ctx.getBean(OrderService.class).createOrderInstant(
                    u, p, pv, 1, "Legacy", "1 Le Loi", "0909000555", PaymentMethod.COD, null);
            legacyOrderId = legacy.getId();
        }

        // Xóa cấu trúc 5C-1A + đặt orderitem.list_unit_price = NULL như đơn cũ trước 5A
        try (Connection c = sandbox.open(); Statement st = c.createStatement()) {
            st.execute("UPDATE orderitem SET unit_cost = NULL, list_unit_price = NULL, regular_unit_price = NULL, promotion_id = NULL WHERE order_id = " + legacyOrderId);
            st.execute("DROP TABLE user_voucher");
            st.execute("ALTER TABLE voucher DROP COLUMN visibility");
        }

        assertThrows(Exception.class, () -> boot("none", "fail").close(), "Thiếu V5C1A_1: SchemaGuard phải chặn");

        try (Connection c = sandbox.open()) {
            assertTrue(assertThrows(SQLException.class, () -> sandbox.run(c, "V5C1A_1__voucher_visibility_and_user_voucher.sql"))
                    .getMessage().toLowerCase(Locale.ROOT).contains("__stop__"));
            assertTrue(sandbox.runApproved(c, "V5C1A_1__voucher_visibility_and_user_voucher.sql").get(0).startsWith("V5C1A_1 APPLIED"));
            assertTrue(sandbox.runApproved(c, "V5C1A_1__voucher_visibility_and_user_voucher.sql").get(0).startsWith("V5C1A_1 ALREADY_PRESENT"));
            assertEquals(2, sandbox.run(c, "00_check_schema_5c1a.sql").stream().filter(s -> s.startsWith("OK")).count());
        }

        // 2) Chạy runtime đầy đủ trên MySQL 8 InnoDB với ddl-auto=none + guard=fail
        try (ConfigurableApplicationContext ctx = boot("none", "fail")) {
            assertTrue(ctx.getBean(SchemaReadinessGuard.class).check().ok());

            // Kiểm chứng đơn cũ vẫn giữ NULL snapshot (không bị suy diễn từ giá sản phẩm hiện tại)
            OrderItem legacyItem = ctx.getBean(OrderItemRepository.class).findByOrder_Id(legacyOrderId).get(0);
            assertNull(legacyItem.getUnitCost());
            assertNull(legacyItem.getListUnitPrice());
            assertNull(legacyItem.getRegularUnitPrice());

            User buyer = ctx.getBean(UserRepository.class).findById(userId).orElseThrow();
            Product product = ctx.getBean(ProductRepository.class).findById(productId).orElseThrow();
            ProductVariant variant = ctx.getBean(ProductVariantRepository.class).findById(variantId).orElseThrow();

            // Tạo & kích hoạt chiến dịch hãng ASUS 15%: 28.990.000 -> 24.641.500
            PromotionCampaignService promoSvc = ctx.getBean(PromotionCampaignService.class);
            PromotionView promo = promoSvc.create(new PromotionRequest(
                    "ASUS 15% MySQL Sandbox", "KM hãng", "PERCENT",
                    new BigDecimal("15"),
                    LocalDateTime.now().minusHours(1), LocalDateTime.now().plusDays(1),
                    10, 50, List.of(new PromotionRequest.Target("BRAND", product.getBrand().getId())), null
            ), "admin");
            promoSvc.activate(promo.id(), "admin");

            PricingService pricing = ctx.getBean(PricingService.class);
            assertEquals(0, new BigDecimal("24641500").compareTo(pricing.effectivePrice(product)));

            // Tạo 2 voucher: PUBLIC 10% (WELCOME10) và PRIVATE 20% (của user khác -> buyer không được thấy/dùng)
            Voucher vPub = new Voucher();
            vPub.setCode("WELCOME10");
            vPub.setDiscountType("PERCENT");
            vPub.setDiscountValue(new BigDecimal("10"));
            vPub.setQuantity(10);
            vPub.setActive(true);
            vPub.setVisibility("PUBLIC");
            vPub = ctx.getBean(VoucherRepository.class).save(vPub);

            Voucher vPriv = new Voucher();
            vPriv.setCode("SECRET20");
            vPriv.setDiscountType("PERCENT");
            vPriv.setDiscountValue(new BigDecimal("20"));
            vPriv.setQuantity(10);
            vPriv.setActive(true);
            vPriv.setVisibility("PRIVATE");
            ctx.getBean(VoucherRepository.class).save(vPriv);

            VoucherService voucherSvc = ctx.getBean(VoucherService.class);
            var lines = List.of(new VoucherService.ProductLine(product, 1, pricing.effectivePrice(product)));
            var summary = voucherSvc.evaluateForCheckout(buyer, lines, null);
            assertNotNull(summary.bestOption());
            assertEquals("WELCOME10", summary.bestOption().code());
            assertEquals(0, new BigDecimal("22177350").compareTo(summary.bestOption().finalTotal()));
            assertFalse(summary.options().stream().anyMatch(o -> "SECRET20".equals(o.code())),
                    "Voucher PRIVATE chưa gán không được lộ");

            // Đặt đơn SePay idempotent (gửi trùng 2 lần cùng idemKey -> chỉ tạo 1 đơn)
            OrderPlacementService placement = ctx.getBean(OrderPlacementService.class);
            String idemKey = UUID.randomUUID().toString();
            BigDecimal expectedDiscount = summary.bestOption().actualDiscount();
            String hash = OrderPlacementService.requestHash(buyer.getId(), product.getId(), variant.getId(), 1,
                    PaymentMethod.SEPAY, null, "WELCOME10", expectedDiscount);
            var r1 = placement.placeInstantIdempotent(buyer, product, variant, 1, "Buyer", "1 Le Loi", "0909000555",
                    PaymentMethod.SEPAY, "WELCOME10", null, expectedDiscount, idemKey, hash);
            var r2 = placement.placeInstantIdempotent(buyer, product, variant, 1, "Buyer", "1 Le Loi", "0909000555",
                    PaymentMethod.SEPAY, "WELCOME10", null, expectedDiscount, idemKey, hash);
            assertEquals(r1.order().getId(), r2.order().getId(), "Idempotency InnoDB: cùng khóa -> đúng 1 đơn");
            assertEquals(0, new BigDecimal("22177350").compareTo(r1.order().getTotalAmount()));
            assertEquals(9, ctx.getBean(VoucherRepository.class).findById(vPub.getId()).orElseThrow().getQuantity());

            // Tồn kho đang giữ tăng đúng 1 (từ 1 của đơn legacy -> 2), vật lý vẫn 10
            ProductVariant vAfterPlace = ctx.getBean(ProductVariantRepository.class).findById(variantId).orElseThrow();
            assertEquals(10, vAfterPlace.getStock());
            assertEquals(2, vAfterPlace.getReservedStock());

            // Đối soát nhận thiếu + nhận đủ qua PaymentStatusCheckService
            PaymentStatusCheckService recon = ctx.getBean(PaymentStatusCheckService.class);
            assertEquals("UNDERPAID", recon.handlePaymentWebhook(r1.order().getOrderCode(), "MYSQL-TX-1", "SUCCESS", 10_000_000L).outcome());
            assertEquals("DUPLICATE", recon.handlePaymentWebhook(r1.order().getOrderCode(), "MYSQL-TX-1", "SUCCESS", 10_000_000L).outcome());
            assertEquals("PAID", recon.handlePaymentWebhook(r1.order().getOrderCode(), "MYSQL-TX-2", "SUCCESS", 12_177_350L).outcome());
            assertEquals(0, new BigDecimal("22177350").compareTo(
                    ctx.getBean(PaymentRepository.class).findByOrder_Id(r1.order().getId()).getReceivedAmount()));

            // Admin xác nhận đơn -> trừ vật lý 10 -> 9, giải phóng reserved 2 -> 1
            OrderService orderSvc = ctx.getBean(OrderService.class);
            orderSvc.updateOrderStatus(r1.order().getId(), OrderStatus.DA_XAC_NHAN, "admin", "MySQL sandbox verify");
            ProductVariant vAfterConfirm = ctx.getBean(ProductVariantRepository.class).findById(variantId).orElseThrow();
            assertEquals(9, vAfterConfirm.getStock());
            assertEquals(1, vAfterConfirm.getReservedStock());

            // Hủy đơn legacy (chưa xác nhận) -> vật lý giữ 9, giải phóng reserved 1 -> 0
            orderSvc.cancelOrder(legacyOrderId);
            ProductVariant vAfterCancel = ctx.getBean(ProductVariantRepository.class).findById(variantId).orElseThrow();
            assertEquals(9, vAfterCancel.getStock());
            assertEquals(0, vAfterCancel.getReservedStock());
        }
    }
}
