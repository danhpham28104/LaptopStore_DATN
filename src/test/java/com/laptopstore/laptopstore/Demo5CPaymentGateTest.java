package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5CSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** [DEMO-5C-0, P0-1] Chưa nhận được tiền thật an toàn thì khách không được bắt đầu luồng chuyển khoản, không thấy QR/tài khoản. COD luôn dùng được. */
class Demo5CPaymentGateTest extends Demo5CSupport {

    private static final String CLOSED_NOTICE = "Chuyển khoản QR đang tạm đóng";

    private String html(String path, String... params) throws Exception {
        MvcResult r = open(path, params);
        assertEquals(200, r.getResponse().getStatus(), path + " -> " + r.getResponse().getRedirectedUrl());
        return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private MvcResult open(String path, String... params) throws Exception {
        var req = get(path).with(user(buyer.getUsername()).roles("USER"));
        for (int i = 0; i < params.length; i += 2) req.param(params[i], params[i + 1]);
        return perform(req);
    }

    /** Đơn SePay đã qua OTP, được tạo lúc cổng còn mở. */
    private Order oldOrder(PaymentMethod m) {
        Order o = orderService.createOrderInstant(buyer, newProduct("G" + Math.abs(System.nanoTime() % 1_000_000), 1_000_000, 0, null, 10), null, 1,
                "A", "B", "0901234567", m, null);
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", o.getId());
        return o;
    }

    private void assertNoBankInfo(String html) {
        for (String s : new String[]{"example.test/qr", "qr.sepay.vn", "TEST_VA", "TEST_BANK", ACCOUNT, "Quét mã QR để thanh toán", "Thông tin chuyển khoản"}) {
            assertFalse(html.contains(s), "không được lộ: " + s);
        }
    }

    // ───────────── các cấu hình phải ĐÓNG ─────────────

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            // mode, khóa, cờ demo thanh toán, cô lập, đã kiểm chứng, tài khoản
            "disabled,-,false,false,false,0000111122",                       // mặc định của dự án
            "disabled,k7Qz-91xVb_4hTnLw8RfYc2P,false,false,true,0000111122", // có khóa nhưng không mở
            "'',k7Qz-91xVb_4hTnLw8RfYc2P,false,false,true,0000111122",
            "SePay-live,k7Qz-91xVb_4hTnLw8RfYc2P,false,false,true,0000111122", // gõ sai chế độ
            "sepay,-,false,false,true,0000111122",                           // thiếu khóa
            "sepay,YOUR_SEPAY_WEBHOOK_SECRET_KEY,false,false,true,0000111122",
            "sepay,short,false,false,true,0000111122",
            "sepay,k7Qz-91xVb_4hTnLw8RfYc2P,false,false,false,0000111122",   // cấu hình đủ nhưng CHƯA kiểm chứng với SePay thật
            "sepay,k7Qz-91xVb_4hTnLw8RfYc2P,false,false,true,-",             // không có tài khoản nhận
            "sepay,k7Qz-91xVb_4hTnLw8RfYc2P,false,false,true,DEMO_VA_1",     // tài khoản mẫu
            "sepay,k7Qz-91xVb_4hTnLw8RfYc2P,true,true,false,0000111122",     // tiền thật: cờ demo không cứu được
            "disabled,-,true,false,false,0000111122",                        // bật nhầm cờ demo ngoài môi trường cô lập
            "demo,k7Qz-91xVb_4hTnLw8RfYc2P,false,false,false,0000111122",    // webhook demo ngoài môi trường cô lập
            "disabled,-,false,true,false,0000111122"})
    void g01_moi_cau_hinh_chua_an_toan_deu_dong(String mode, String secret, boolean demo, boolean isolated, boolean verified, String acc) throws Exception {
        Order old = oldOrder(PaymentMethod.SEPAY);
        Order oldQr = oldOrder(PaymentMethod.QR_CODE);
        webhook(mode, secret);
        demoPayment(demo);
        isolated(isolated);
        verified(verified);
        account(acc, BANK);

        // 1. Giao diện: không có lựa chọn chuyển khoản, có COD và lời giải thích
        addToCart(buyer, laptop, laptopVariant, 1);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        for (String html : new String[]{html("/checkout"), html("/checkout/buy-now", "productId", laptop.getId().toString(), "variantId", laptopVariant.getId().toString())}) {
            assertFalse(html.contains("value=\"SEPAY\""), "không được chọn SePay");
            assertTrue(html.contains("value=\"COD\"") && html.contains(CLOSED_NOTICE));
            assertNoBankInfo(html);
        }

        // 2. Backend: POST thủ công bị chặn, không ghi gì
        Counts before = counts();
        for (String m : new String[]{"SEPAY", "QR_CODE"}) {
            MvcResult cart = perform(post("/checkout/place").session(s).with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                    .param("addressId", address.getId().toString()).param("paymentMethod", m).param("checkoutToken", token));
            assertRejected(cart, before);
            assertEquals("/checkout", cart.getResponse().getRedirectedUrl());
            assertTrue(cart.getFlashMap().get("error").toString().contains(CLOSED_NOTICE), cart.getFlashMap().toString());
            MvcResult now = perform(post("/checkout/place").with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                    .param("productId", laptop.getId().toString()).param("variantId", laptopVariant.getId().toString()).param("quantity", "1")
                    .param("addressId", address.getId().toString()).param("paymentMethod", m)
                    .param("expectedUnitPrice", page.unitPrice()).param("idempotencyKey", page.key()));
            assertRejected(now, before);
            assertTrue(now.getResponse().getRedirectedUrl().startsWith("/checkout/buy-now?productId=" + laptop.getId()), now.getResponse().getRedirectedUrl());
            PaymentMethod pm = PaymentMethod.valueOf(m);
            assertThrows(IllegalStateException.class, () -> orderService.createOrderInstant(buyer, laptop, laptopVariant, 1, "A", "B", "0901234567", pm, null),
                    "chốt chặn ở service");
            assertThrows(IllegalStateException.class, () -> orderService.createOrderFromCart(buyer, "A", "B", "0901234567", pm, null));
        }
        assertEquals(before, counts());
        assertEquals(0, reserved(laptopVariant));
        assertEquals(Integer.valueOf(1), tx.<Integer>execute(t -> cartService.getOrCreateCart(userRepository.findById(buyer.getId()).orElseThrow()).getItems().size()),
                "giỏ hàng còn nguyên");

        // 3. Đơn cũ / URL trực tiếp / tải lại / phiên cũ: không QR, không tài khoản, không ghi gì vào thanh toán
        for (Order o : new Order[]{old, oldQr}) {
            for (int i = 0; i < 2; i++) {
                MvcResult r = open("/checkout/sepay", "orderId", o.getId().toString());
                assertEquals("/orders/" + o.getId(), r.getResponse().getRedirectedUrl());
            }
            String detail = html("/orders/" + o.getId());
            assertNoBankInfo(detail);
            assertTrue(detail.contains("Vui lòng KHÔNG chuyển khoản"), "phải dặn khách không chuyển tiền");
            assertNull(paymentRepository.findByOrder_Id(o.getId()).getQrCodeUrl());
            assertEquals(403, perform(post("/payment/demo/simulate").param("orderId", o.getId().toString()).with(user(buyer.getUsername()).roles("USER")).with(csrf())).getResponse().getStatus());
        }

        // 4. COD vẫn đặt được, dùng lại đúng phiên/khóa vừa bị từ chối
        assertEquals("CHO_XAC_NHAN", orderOf(perform(placeCart(s, buyer, address, token))).getOrderStatus().name());
        Order cod = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)));
        assertEquals(PaymentMethod.COD, paymentRepository.findByOrder_Id(cod.getId()).getMethod());
    }

    /** Khóa Mua ngay đã thành đơn lúc còn mở: gửi lại sau khi đóng vẫn trả đơn cũ, không tạo thêm, không dẫn tới QR. */
    @Test
    void g02_gui_lai_yeu_cau_cu_sau_khi_dong() throws Exception {
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        var req = new Object() {
            MvcResult send() throws Exception {
                return perform(post("/checkout/place").with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                        .param("productId", laptop.getId().toString()).param("variantId", laptopVariant.getId().toString()).param("quantity", "1")
                        .param("addressId", address.getId().toString()).param("paymentMethod", "SEPAY")
                        .param("expectedUnitPrice", page.unitPrice()).param("idempotencyKey", page.key()));
            }
        };
        Order o = orderOf(req.send());
        webhook("disabled", "");
        Counts before = counts();
        assertEquals(o.getId(), orderOf(req.send()).getId());
        assertEquals(before, counts());
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", o.getId());
        assertEquals("/checkout/sepay?orderId=" + o.getId(), open("/otp/verify", "orderId", o.getId().toString()).getResponse().getRedirectedUrl());
        assertEquals("/orders/" + o.getId(), open("/checkout/sepay", "orderId", o.getId().toString()).getResponse().getRedirectedUrl());
    }

    // ───────────── DEMO ─────────────

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void g03_demo_van_dung_duoc_va_khac_han_tien_that(boolean simulator) throws Exception {
        demoPayment(simulator);
        addToCart(buyer, laptop, laptopVariant, 1);
        for (String html : new String[]{html("/checkout"), html("/checkout/buy-now", "productId", laptop.getId().toString())}) {
            assertTrue(html.contains("value=\"SEPAY\"") && html.contains("MÔ PHỎNG") && !html.contains(CLOSED_NOTICE));
        }
        Order o = oldOrder(PaymentMethod.SEPAY);
        String html = html("/checkout/sepay", "orderId", o.getId().toString());
        assertNoBankInfo(html);
        assertTrue(html.contains("KHÔNG CHUYỂN KHOẢN THẬT"));
        assertEquals(simulator, html.contains("id=\"btnSimulateDemoSuccess\""));
        assertNull(paymentRepository.findByOrder_Id(o.getId()).getQrCodeUrl(), "không lưu QR của tài khoản mẫu");
        assertNull(paymentRepository.findByOrder_Id(o.getId()).getQrCodeData());
        assertEquals(simulator ? 302 : 403, perform(post("/payment/demo/simulate").param("orderId", o.getId().toString()).param("outcome", "SUCCESS")
                .with(user(buyer.getUsername()).roles("USER")).with(csrf())).getResponse().getStatus());
        Payment p = paymentRepository.findByOrder_Id(o.getId());
        assertEquals(simulator, p.getStatus().isPaid());
        assertEquals(simulator, p.isSimulatedDemo());
    }

    // ───────────── đủ điều kiện ─────────────

    @Test
    void g04_chi_hien_QR_khi_moi_dieu_kien_tien_that_deu_dat() throws Exception {
        realPayment();
        addToCart(buyer, laptop, laptopVariant, 1);
        String checkout = html("/checkout");
        assertTrue(checkout.contains("value=\"SEPAY\"") && !checkout.contains("MÔ PHỎNG"));
        Order o = oldOrder(PaymentMethod.SEPAY);
        String html = html("/checkout/sepay", "orderId", o.getId().toString());
        assertTrue(html.contains("acc=" + ACCOUNT) && html.contains("amount=1000000") && html.contains(o.getOrderCode()));
        assertFalse(html.contains("id=\"demoPaymentPanel\"") || html.contains("btnSimulateDemoSuccess"));
    }

    // ───────────── URL trực tiếp ─────────────

    @ParameterizedTest
    @ValueSource(strings = {"CHO_XAC_NHAN", "CHO_THANH_TOAN"}) // đơn COD cũ từng có thể nằm ở "chờ thanh toán" (xem markOtpVerified)
    void g05_don_COD_khong_mo_duoc_trang_QR(String status) throws Exception {
        realPayment();
        Order o = oldOrder(PaymentMethod.COD);
        jdbc.update("UPDATE orders SET order_status = ? WHERE id = ?", status, o.getId());
        assertEquals("/orders/" + o.getId(), open("/checkout/sepay", "orderId", o.getId().toString()).getResponse().getRedirectedUrl());
        assertNull(jdbc.queryForObject("SELECT payment_deadline FROM orders WHERE id = ?", Object.class, o.getId()), "không được gắn hạn thanh toán cho đơn COD");
        assertNull(paymentRepository.findByOrder_Id(o.getId()).getQrCodeUrl());
    }

    @Test
    void g06_URL_la_khong_500_khong_lo_don_nguoi_khac() throws Exception {
        realPayment();
        Order o = oldOrder(PaymentMethod.SEPAY);
        for (String id : new String[]{"999999999", "-1"}) {
            MvcResult r = open("/checkout/sepay", "orderId", id);
            assertEquals(302, r.getResponse().getStatus(), id);
        }
        for (String id : new String[]{"abc", ""}) {
            assertTrue(open("/checkout/sepay", "orderId", id).getResponse().getStatus() < 500, id);
        }
        MvcResult other = perform(get("/checkout/sepay").param("orderId", o.getId().toString()).with(user(newUser("khac").getUsername()).roles("USER")));
        assertEquals("/orders?error=unauthorized", other.getResponse().getRedirectedUrl());
        for (String m : new String[]{"VNPAY", "sepay", ""}) {
            assertTrue(perform(post("/checkout/place").with(csrf()).with(user(buyer.getUsername()).roles("USER")).param("addressId", address.getId().toString())
                    .param("paymentMethod", m)).getResponse().getStatus() < 500, m);
        }
    }

    /** Không được mở nhận tiền thật bằng file cấu hình đi kèm mã nguồn. */
    @Test
    void g07_cau_hinh_di_kem_ma_nguon_khong_bao_gio_mo_tien_that() throws Exception {
        var main = new java.util.Properties();
        var demo = new java.util.Properties();
        try (var a = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("src/main/resources/application.properties"));
             var b = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("src/main/resources/application-demo-test.properties"))) {
            main.load(a);
            demo.load(b);
        }
        assertEquals("${SEPAY_REAL_PAYMENT_VERIFIED:false}", main.getProperty("payment.sepay.real-payment-verified"));
        assertEquals("${SEPAY_WEBHOOK_MODE:disabled}", main.getProperty("payment.sepay.webhook.mode"));
        for (String k : new String[]{"app.demo.isolated", "app.demo.otp.enabled", "app.demo.payment.enabled"}) {
            assertEquals("false", main.getProperty(k, "false"), k);
            assertEquals("true", demo.getProperty(k), k);
        }
    }
}
