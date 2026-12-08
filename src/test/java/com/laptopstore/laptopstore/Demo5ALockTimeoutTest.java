package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * [DEMO-5A hardening, R8] Một dòng dữ liệu bị giữ khóa QUÁ LÂU: mọi thao tác phải rollback sạch, trả thông báo dễ hiểu nói rõ là
 * chưa làm, không HTTP 500, không báo thành công giả – và thử lại sau đó phải được.
 */
class Demo5ALockTimeoutTest extends Demo5ASupport {

    /** Rút ngắn thời gian chờ khóa (H2 mặc định 2 giây, MySQL 50 giây) để test không phải chờ lâu. */
    @DynamicPropertySource
    static void shortLockWait(DynamicPropertyRegistry r) {
        boolean mysql = System.getProperty("spring.datasource.url", "").startsWith("jdbc:mysql");
        r.add("spring.datasource.hikari.connection-init-sql",
                () -> mysql ? "SET SESSION innodb_lock_wait_timeout = 1" : "SET LOCK_TIMEOUT 700");
    }

    @Autowired private JdbcTemplate jdbc;
    private ExecutorService pool;

    @BeforeEach
    void start() { pool = Executors.newFixedThreadPool(2); }

    @AfterEach
    void stop() { pool.shutdownNow(); }

    private MvcResult whileLocked(String table, Object id, MockHttpServletRequestBuilder req) {
        return tx.execute(s -> {
            jdbc.queryForList("SELECT id FROM " + table + " WHERE id = ? FOR UPDATE", id);
            try {
                return pool.submit(() -> perform(req)).get(60, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static void assertNoSqlLeak(Object message) {
        assertNotNull(message);
        assertFalse(message.toString().matches("(?is).*(select |update |insert |jdbc|sql|lock wait|timeout trying).*"), message.toString());
    }

    @ParameterizedTest
    @CsvSource({"cart,promotion_campaign", "cart,product", "cart,voucher", "cart,product_variant",
            "buy-now,promotion_campaign", "buy-now,product", "buy-now,voucher", "buy-now,product_variant"})
    void t01_dat_hang_khi_du_lieu_bi_khoa_lau(String kind, String table) throws Exception {
        PromotionView km = running("PERCENT", "10", 5, productTarget(laptop));
        Voucher voucher = newVoucher("FIXED", 100_000, null, 3);
        Long id = switch (table) {
            case "product" -> laptop.getId();
            case "voucher" -> voucher.getId();
            case "product_variant" -> laptopVariant.getId();
            default -> km.id();
        };
        MockHttpServletRequestBuilder req;
        if (kind.equals("cart")) {
            addToCart(buyer, laptop, laptopVariant, 1);
            MockHttpSession s = new MockHttpSession();
            req = placeCart(s, buyer, address, openCheckout(s, buyer));
        } else {
            req = placeBuyNow(buyer, address, laptop, laptopVariant, openBuyNow(buyer, laptop, laptopVariant));
        }
        req = req.param("voucherCode", voucher.getCode()).param("expectedDiscount", "100000");
        Counts before = counts();
        MvcResult r = whileLocked(table, id, req);
        assertFalse(placed(r), "không được báo thành công: " + r.getResponse().getRedirectedUrl());
        assertTrue(String.valueOf(r.getFlashMap().get("error")).contains("CHƯA"), r.getFlashMap().toString());
        assertNoSqlLeak(r.getFlashMap().get("error"));
        assertEquals(before, counts());
        assertEquals(0, reserved(laptopVariant));
        assertEquals(0, used(km));
        assertEquals(3, voucherRepository.findById(voucher.getId()).orElseThrow().getQuantity());
        // thả khóa, gửi lại đúng form đó: phải đặt được
        orderOf(perform(req));
        assertEquals(1, reserved(laptopVariant));
        assertEquals(1, used(km));
        assertEquals(1, orderRepository.findByUser_Id(buyer.getId()).size());
    }

    @Test
    void t02_admin_va_khach_thao_tac_don_dang_bi_khoa() throws Exception {
        Order o = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1, "A", "B", "0901234567", PaymentMethod.COD, null);
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", o.getId());
        for (String locked : List.of("orders", "product")) {
            Long id = locked.equals("orders") ? o.getId() : laptop.getId();
            MvcResult adm = whileLocked(locked, id, post("/admin/orders/update-status/" + o.getId()).param("status", "DA_XAC_NHAN")
                    .with(user("adm").roles("ADMIN")).with(csrf()));
            assertNull(adm.getFlashMap().get("successMessage"));
            assertNoSqlLeak(adm.getFlashMap().get("errorMessage"));
            MvcResult cus = whileLocked(locked, id, post("/orders/cancel/" + o.getId()).with(user(buyer.getUsername()).roles("USER")).with(csrf()));
            String url = java.net.URLDecoder.decode(cus.getResponse().getRedirectedUrl(), StandardCharsets.UTF_8);
            assertTrue(url.contains("cancelError") && url.contains("CHƯA"), url);
            assertNoSqlLeak(url);
        }
        assertEquals("CHO_XAC_NHAN", orderRepository.findById(o.getId()).orElseThrow().getOrderStatus().name());
        assertEquals(1, reserved(laptopVariant));
    }

    @Test
    void t03_webhook_khi_don_bi_khoa_bao_gui_lai_va_gui_lai_thi_duoc() throws Exception {
        for (String path : List.of("/payment/webhook/sepay", "/api/sepay/webhook")) {
            Order o = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1, "A", "B", "0901234567", PaymentMethod.SEPAY, null);
            long amount = o.getTotalAmount().longValue();
            String body = "{\"id\":\"T" + o.getId() + sfx + "\",\"orderCode\":\"" + o.getOrderCode() + "\",\"description\":\"" + o.getOrderCode()
                    + "\",\"amount\":" + amount + ",\"trans_amount\":" + amount + "}";
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec("test-webhook-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            MockHttpServletRequestBuilder hook = post(path).contentType(MediaType.APPLICATION_JSON).content(body)
                    .header("X-SePay-Signature", HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8))));
            assertEquals(503, whileLocked("orders", o.getId(), hook).getResponse().getStatus(), path);
            assertEquals(PaymentStatus.PENDING, paymentRepository.findByOrder_Id(o.getId()).getStatus());
            assertEquals(200, perform(hook).getResponse().getStatus());
            assertEquals(PaymentStatus.PAID, paymentRepository.findByOrder_Id(o.getId()).getStatus(), path);
        }
    }

    @Test
    void t04_kiem_tra_thanh_toan_va_don_dep_khong_loi_khi_don_bi_khoa() throws Exception {
        Order o = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1, "A", "B", "0901234567", PaymentMethod.SEPAY, null);
        jdbc.update("UPDATE orders SET payment_deadline = ? WHERE id = ?", java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(5)), o.getId());
        MvcResult r = whileLocked("orders", o.getId(), get("/payment/check").param("orderId", o.getId().toString())
                .with(user(buyer.getUsername()).roles("USER")));
        assertEquals(200, r.getResponse().getStatus());
        assertTrue(r.getResponse().getContentAsString().contains("CHO_THANH_TOAN"));
    }

    @Test
    void t05_api_khuyen_mai_va_thao_tac_khac_tra_503_ro_rang() throws Exception {
        PromotionView km = running("PERCENT", "10", 5, productTarget(laptop));
        MvcResult r = whileLocked("promotion_campaign", km.id(), post("/admin/api/promotions/" + km.id() + "/pause").with(user("a").roles("ADMIN")).with(csrf()));
        assertEquals(503, r.getResponse().getStatus(), r.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertTrue(r.getResponse().getContentAsString(StandardCharsets.UTF_8).contains("\"BUSY\""));
        assertNoSqlLeak(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
        MvcResult imp = whileLocked("product", laptop.getId(), post("/admin/stock/import").param("productId", laptop.getId().toString())
                .param("variantId", laptopVariant.getId().toString()).param("type", "IMPORT").param("quantity", "5").with(user("adm").roles("ADMIN")).with(csrf()));
        assertEquals(503, imp.getResponse().getStatus());
        assertEquals(50, variantRepository.findById(laptopVariant.getId()).orElseThrow().getStock());
    }

    /** [DEMO-5A-E] Tiền về cho đơn đã nhả hàng giữ, nhưng sản phẩm đang bị khóa lâu: rollback cả bằng chứng lẫn trạng thái, gửi lại thì đủ. */
    @Test
    void t06_webhook_phai_giu_lai_hang_ma_san_pham_bi_khoa() throws Exception {
        Order o = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1, "A", "B", "0901234567", PaymentMethod.SEPAY, null);
        String first = "{\"id\":\"A" + sfx + "\",\"orderCode\":\"" + o.getOrderCode() + "\",\"amount\":5000000}";
        assertEquals(200, perform(signed(first)).getResponse().getStatus());
        jdbc.update("UPDATE orders SET payment_deadline = ? WHERE id = ?", java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(16)), o.getId());
        orderService.cancelIfPaymentOverdue(o.getId());
        assertEquals(0, reserved(laptopVariant));
        MockHttpServletRequestBuilder second = signed("{\"id\":\"B" + sfx + "\",\"orderCode\":\"" + o.getOrderCode() + "\",\"amount\":15000000}");
        assertEquals(503, whileLocked("product", laptop.getId(), second).getResponse().getStatus());
        assertEquals(5_000_000, paymentRepository.findByOrder_Id(o.getId()).getReceivedAmount().longValueExact());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM payment_transaction WHERE order_id = ?", Integer.class, o.getId()));
        assertEquals(200, perform(second).getResponse().getStatus());
        assertEquals(PaymentStatus.PAID, paymentRepository.findByOrder_Id(o.getId()).getStatus());
        assertEquals(20_000_000, paymentRepository.findByOrder_Id(o.getId()).getReceivedAmount().longValueExact());
        assertEquals(1, reserved(laptopVariant));
    }

    private MockHttpServletRequestBuilder signed(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-webhook-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return post("/payment/webhook/sepay").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-SePay-Signature", HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8))));
    }
}
