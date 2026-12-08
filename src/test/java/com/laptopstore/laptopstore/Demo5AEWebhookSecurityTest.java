package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Controller.SePayWebhookController;
import com.laptopstore.laptopstore.Service.PaymentService;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.util.ReflectionUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * [DEMO-5A-E] Bảo mật webhook: khóa mẫu công khai, cấu hình thiếu/sai, giả mạo, phát lại, payload hỏng, log.
 *
 * <p>Giao thức thật theo developer.sepay.vn/en/sepay-webhooks/xac-thuc: {@code X-SePay-Signature: sha256=hex(HMAC(secret, timestamp + "." + body))}
 * và {@code X-SePay-Timestamp} (giây). Các khóa trong file này chỉ dùng cho test. Không tham chiếu lớp mới lúc biên dịch để chạy được trên 84b4343.</p>
 */
@ExtendWith(OutputCaptureExtension.class)
class Demo5AEWebhookSecurityTest extends Demo5ASupport {

    private static final String MAIN = "/payment/webhook/sepay", LEGACY = "/api/sepay/webhook";
    private static final String STRONG = "k7Qz-91xVb_4hTnLw8RfYc2P";
    private static final String PUBLIC_SAMPLE = "YOUR_SEPAY_WEBHOOK_SECRET_KEY";
    private static final String TEST_DEFAULT = "test-webhook-secret";

    @Autowired private ApplicationContext ctx;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PaymentService paymentService;

    @AfterEach
    void restore() {
        configure("demo", TEST_DEFAULT);
        ReflectionTestUtils.setField(AopTestUtils.<Object>getUltimateTargetObject(paymentService), "demoPaymentEnabled", false);
    }

    private void configure(String mode, String secret) {
        ReflectionTestUtils.setField(paymentService, "webhookSecret", secret);
        if (!ctx.containsBean("sepayWebhookAuthenticator")) return; // 84b4343: chỉ có một khóa, không có chế độ
        ReflectionTestUtils.setField(paymentService, "webhookMode", mode);
        Object auth = ctx.getBean("sepayWebhookAuthenticator");
        ReflectionTestUtils.setField(auth, "mode", mode);
        ReflectionTestUtils.setField(auth, "secret", secret);
    }

    /** [DEMO-5C-0] Webhook đóng thì không còn tạo được đơn chuyển khoản: tạo đơn lúc còn mở rồi trả lại đúng cấu hình của từng test. */
    private Order sepay() {
        Object mode = ReflectionTestUtils.getField(AopTestUtils.<Object>getUltimateTargetObject(paymentService), "webhookMode");
        Object secret = ReflectionTestUtils.getField(AopTestUtils.<Object>getUltimateTargetObject(paymentService), "webhookSecret");
        configure("demo", TEST_DEFAULT);
        try {
            return newSepayOrder();
        } finally {
            configure((String) mode, (String) secret);
        }
    }

    private Order newSepayOrder() {
        Order o = orderService.createOrderInstant(buyer, newProduct("W" + Math.abs(System.nanoTime() % 1_000_000), 1_000_000, 0, null, 10), null, 1,
                "A", "B", "0901234567", PaymentMethod.SEPAY, null);
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", o.getId());
        return o;
    }

    private static String hmac(String secret, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static long now() { return System.currentTimeMillis() / 1000; }

    private static MockHttpServletRequestBuilder json(String path, String body) {
        return post(path).contentType(MediaType.APPLICATION_JSON).content(body.getBytes(StandardCharsets.UTF_8));
    }

    /** Như SePay thật. */
    private static MockHttpServletRequestBuilder official(String path, String secret, long ts, String body) {
        return json(path, body).header("X-SePay-Timestamp", ts).header("X-SePay-Signature", "sha256=" + hmac(secret, ts + "." + body));
    }

    /** Chữ ký kiểu cũ của dự án (chỉ ký body): chỉ còn dùng cho demo cục bộ. */
    private static MockHttpServletRequestBuilder demo(String path, String secret, String body) {
        return json(path, body).header("X-SePay-Signature", hmac(secret, body));
    }

    private String body(Order o, Object id) {
        return "{\"id\":\"W" + id + "-" + sfx + "\",\"orderCode\":\"" + o.getOrderCode() + "\",\"amount\":1000000}";
    }

    private String legacyBody(Order o, Object id) {
        return "{\"id\":\"W" + id + "-" + sfx + "\",\"description\":\"" + o.getOrderCode() + "\",\"trans_amount\":1000000}";
    }

    private int http(MockHttpServletRequestBuilder r) throws Exception { return perform(r).getResponse().getStatus(); }

    private void assertUntouched(Order o) {
        Payment p = paymentRepository.findByOrder_Id(o.getId());
        assertEquals("CHO_THANH_TOAN/PENDING/null/null", jdbc.queryForObject("SELECT order_status FROM orders WHERE id = ?", String.class, o.getId())
                + "/" + p.getStatus() + "/" + p.getReceivedAmount() + "/" + p.getReconciliationNote());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM payment_transaction WHERE transaction_id LIKE ?", Integer.class, "%-" + sfx));
    }

    private void assertPaid(Order o) {
        assertTrue(paymentRepository.findByOrder_Id(o.getId()).getStatus().isPaid());
    }

    // ───────────── cấu hình ─────────────

    @Test
    void w01_file_cau_hinh_khong_con_khoa_mau_va_mac_dinh_dong() throws Exception {
        String main = Files.readString(Path.of("src/main/resources/application.properties"));
        assertFalse(main.contains(PUBLIC_SAMPLE));
        assertTrue(main.contains("\npayment.sepay.webhook-secret=${SEPAY_WEBHOOK_SECRET:}"));
        assertTrue(main.contains("\npayment.sepay.webhook.mode=${SEPAY_WEBHOOK_MODE:disabled}"));
        String demo = Files.readString(Path.of("src/main/resources/application-demo-test.properties"));
        assertTrue(demo.contains("\npayment.sepay.webhook.mode=demo"));
        assertFalse(demo.contains("webhook-secret="), "không ghi khóa nào vào file cấu hình");
    }

    @ParameterizedTest
    @ValueSource(strings = {"sepay", "demo", "disabled"})
    void w02_khoa_mau_cong_khai_khong_bao_gio_xac_thuc_duoc(String mode) throws Exception {
        configure(mode, PUBLIC_SAMPLE);
        Order o = sepay();
        assertEquals(503, http(demo(MAIN, PUBLIC_SAMPLE, body(o, 1))));
        assertEquals(503, http(official(MAIN, PUBLIC_SAMPLE, now(), body(o, 2))));
        int st = http(demo(LEGACY, PUBLIC_SAMPLE, legacyBody(o, 3)));
        assertTrue(st == 503 || st == 403, "HTTP " + st);
        assertUntouched(o);
    }

    @ParameterizedTest
    @ValueSource(strings = {"disabled", "", "real", "production", "true", "off"})
    void w03_che_do_tat_hoac_la_thi_dong_du_chu_ky_dung(String mode) throws Exception {
        configure(mode, STRONG);
        Order o = sepay();
        assertEquals(503, http(official(MAIN, STRONG, now(), body(o, 1))));
        assertEquals(503, http(demo(MAIN, STRONG, body(o, 2))));
        assertNotEquals(200, http(demo(LEGACY, STRONG, legacyBody(o, 3))));
        assertUntouched(o);
    }

    @ParameterizedTest
    @ValueSource(strings = {"   ", "short-k3y", "your-sepay-key-0192837465", "CHANGE_ME_0192837465ab", "qa-local-only-0192837465", "test-webhook-secret",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "example-0192837465-abcdef", "demo-0192837465-abcdefgh"})
    void w04_tien_that_khong_chap_nhan_khoa_yeu_hoac_khoa_mau(String secret) throws Exception {
        configure("sepay", secret);
        Order o = sepay();
        assertEquals(503, http(official(MAIN, secret, now(), body(o, 1))));
        assertUntouched(o);
    }

    // ───────────── giao thức thật ─────────────

    @Test
    void w05_dung_giao_thuc_va_payload_trong_tai_lieu_SePay() throws Exception {
        configure("sepay", STRONG);
        Order o = sepay();
        long id = System.nanoTime();
        String b = "{\"id\":" + id + ",\"gateway\":\"Vietcombank\",\"transactionDate\":\"2026-12-08 10:00:00\",\"accountNumber\":\"0123499999\","
                + "\"code\":\"" + o.getOrderCode() + "\",\"content\":\"Nguyễn Văn A chuyển tiền " + o.getOrderCode() + "\",\"transferType\":\"in\","
                + "\"transferAmount\":1000000,\"accumulated\":19077000,\"subAccount\":null,\"referenceCode\":\"MBVCB.3278907687\",\"description\":\"\"}";
        MvcResult r = perform(official(MAIN, STRONG, now(), b));
        assertEquals(200, r.getResponse().getStatus());
        assertTrue(r.getResponse().getContentAsString().contains("\"success\":true"));
        assertPaid(o);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM payment_transaction WHERE transaction_id = ?", Integer.class, String.valueOf(id)));
        r = perform(official(MAIN, STRONG, now() + 1, b)); // SePay gửi lại: cùng id, chữ ký mới
        assertTrue(r.getResponse().getContentAsString().contains("DUPLICATE"));
        assertEquals(1_000_000, paymentRepository.findByOrder_Id(o.getId()).getReceivedAmount().longValueExact());
    }

    @ParameterizedTest
    @CsvSource({"-290,200", "290,200", "-310,401", "310,401", "-86400,401", "999999999,401"})
    void w06_chong_phat_lai_theo_thoi_gian(long skew, int expected) throws Exception {
        configure("sepay", STRONG);
        Order o = sepay();
        assertEquals(expected, http(official(MAIN, STRONG, now() + skew, body(o, 1))));
        if (expected == 401) assertUntouched(o); else assertPaid(o);
    }

    @Test
    void w07_moi_kieu_gia_mao_deu_bi_401() throws Exception {
        configure("sepay", STRONG);
        Order o = sepay();
        String b = body(o, 1), good = hmac(STRONG, now() + "." + b);
        long ts = now();
        assertEquals(401, http(json(MAIN, b)), "không có gì");
        assertEquals(401, http(official(MAIN, "sai-khoa-0192837465-abc", ts, b)), "sai khóa");
        assertEquals(401, http(demo(MAIN, STRONG, b)), "chữ ký kiểu demo không dùng được cho tiền thật");
        assertEquals(401, http(json(MAIN, b).header("X-SePay-Signature", "sha256=" + good)), "thiếu timestamp");
        assertEquals(401, http(json(MAIN, b).header("X-SePay-Timestamp", ts)), "thiếu chữ ký");
        for (String sig : List.of("", "sha256=", hmac(STRONG, ts + "." + b), "sha1=" + hmac(STRONG, ts + "." + b), "sha256=" + hmac(STRONG, ts + "." + b) + "00",
                "sha256=" + hmac(STRONG, ts + "." + b).substring(2), "sha256=" + hmac(STRONG, b), "sha256=" + hmac(STRONG, ts + b))) {
            assertEquals(401, http(json(MAIN, b).header("X-SePay-Timestamp", ts).header("X-SePay-Signature", sig)), sig);
        }
        for (String t : List.of("", " ", "abc", "-1", "1e9", ts + ".5", "99999999999999999999", ts + "000")) {
            assertEquals(401, http(json(MAIN, b).header("X-SePay-Timestamp", t).header("X-SePay-Signature", "sha256=" + hmac(STRONG, t + "." + b))), "ts=" + t);
        }
        String sig = "sha256=" + hmac(STRONG, ts + "." + b);
        assertEquals(401, http(json(MAIN, b.replace("1000000", "9000000")).header("X-SePay-Timestamp", ts).header("X-SePay-Signature", sig)), "sửa số tiền");
        assertEquals(401, http(json(MAIN, b + " ").header("X-SePay-Timestamp", ts).header("X-SePay-Signature", sig)), "thêm một byte");
        assertEquals(401, http(json(MAIN, b).header("X-SePay-Timestamp", ts + 1).header("X-SePay-Signature", sig)), "sửa thời gian");
        assertUntouched(o);
        assertEquals(200, http(json(MAIN, b).header("X-SePay-Timestamp", ts).header("X-SePay-Signature", sig)), "đối chứng: bản gốc");
        assertPaid(o);
    }

    // ───────────── đường phụ ─────────────

    @Test
    void w08_endpoint_phu_dong_khi_nhan_tien_that() throws Exception {
        configure("sepay", STRONG);
        Order o = sepay();
        assertEquals(403, http(official(LEGACY, STRONG, now(), legacyBody(o, 1))));
        assertEquals(403, http(demo(LEGACY, STRONG, legacyBody(o, 2))));
        assertUntouched(o);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Authorization", "X-SePay-Secret"})
    void w09_khong_con_duong_vong_bang_khoa_cu_o_endpoint_phu(String header) throws Exception {
        configure("demo", TEST_DEFAULT);
        Object c = ctx.getBean(SePayWebhookController.class);
        if (ReflectionUtils.findField(SePayWebhookController.class, "secretKey") != null) ReflectionTestUtils.setField(c, "secretKey", "oldkey"); // 84b4343
        Order o = sepay();
        assertEquals(401, http(json(LEGACY, legacyBody(o, 1)).header(header, header.equals("Authorization") ? "bat ky oldkey o giua" : "oldkey")));
        assertUntouched(o);
    }

    @ParameterizedTest
    @ValueSource(strings = {"remote", "X-Forwarded-For", "Forwarded", "X-Real-IP"})
    void w10_che_do_demo_chi_nhan_tu_chinh_may_nay(String kind) throws Exception {
        configure("demo", TEST_DEFAULT);
        Order o = sepay();
        for (MockHttpServletRequestBuilder r : List.of(demo(MAIN, TEST_DEFAULT, body(o, 1)), official(MAIN, TEST_DEFAULT, now(), body(o, 2)),
                demo(LEGACY, TEST_DEFAULT, legacyBody(o, 3)))) {
            if (kind.equals("remote")) r.with(q -> { q.setRemoteAddr("203.0.113.9"); return q; });
            else r.header(kind, kind.equals("Forwarded") ? "for=203.0.113.9" : "203.0.113.9");
            assertEquals(401, http(r));
        }
        assertUntouched(o);
        assertEquals(200, http(demo(MAIN, TEST_DEFAULT, body(o, 4))), "đối chứng: từ máy này");
        assertPaid(o);
    }

    @Test
    void w11_nut_mo_phong_bi_khoa_khi_nhan_tien_that() throws Exception {
        Order o = sepay();
        configure("sepay", STRONG);
        ReflectionTestUtils.setField(AopTestUtils.<Object>getUltimateTargetObject(paymentService), "demoPaymentEnabled", true);
        assertFalse(paymentService.isDemoPaymentEnabled());
        assertEquals(403, http(post("/payment/demo/simulate").param("orderId", o.getId().toString()).param("outcome", "SUCCESS")
                .with(user(buyer.getUsername()).roles("USER")).with(csrf())));
        assertUntouched(o);
    }

    // ───────────── phương thức và payload ─────────────

    @ParameterizedTest
    @ValueSource(strings = {"GET", "PUT", "DELETE", "PATCH"})
    void w12_chi_nhan_POST(String method) throws Exception {
        Order o = sepay();
        for (String path : List.of(MAIN, LEGACY)) {
            String b = path.equals(MAIN) ? body(o, 1) : legacyBody(o, 1);
            assertEquals(405, http(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(HttpMethod.valueOf(method), path).contentType(MediaType.APPLICATION_JSON).content(b)
                    .header("X-SePay-Signature", hmac(TEST_DEFAULT, b)).with(csrf())), path);
        }
        assertUntouched(o);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "\"chữ\"", "1", "{", "{\"id\":{\"a\":1},\"orderCode\":\"CODE\",\"amount\":1000000}",
            "{\"id\":[\"X\"],\"orderCode\":\"CODE\",\"amount\":1000000}", "{\"id\":true,\"orderCode\":\"CODE\",\"amount\":1000000}",
            "{\"id\":\"W1-SFX\",\"orderCode\":\"CODE\",\"amount\":9000000000000000000}", "{\"id\":\"W1-SFX\",\"orderCode\":\"CODE\",\"amount\":{\"v\":1000000}}"})
    void w13_payload_hong_da_ky_dung_van_bi_400(String raw) throws Exception {
        Order o = sepay();
        String b = raw.replace("CODE", o.getOrderCode()).replace("SFX", sfx);
        assertEquals(400, http(demo(MAIN, TEST_DEFAULT, b)), b);
        String lb = b.replace("\"orderCode\"", "\"description\"").replace("\"amount\"", "\"trans_amount\"");
        assertEquals(400, http(demo(LEGACY, TEST_DEFAULT, lb)), lb);
        assertUntouched(o);
    }

    @Test
    void w14_body_qua_lon_bi_tu_choi_truoc_khi_xu_ly() throws Exception {
        Order o = sepay();
        String b = body(o, 1).replace("}", ",\"x\":\"" + "a".repeat(70_000) + "\"}");
        assertEquals(413, http(demo(MAIN, TEST_DEFAULT, b)));
        assertEquals(413, http(demo(LEGACY, TEST_DEFAULT, legacyBody(o, 1).replace("}", ",\"x\":\"" + "a".repeat(70_000) + "\"}"))));
        assertUntouched(o);
    }

    @Test
    void w15_phat_lai_qua_hai_endpoint_chi_tinh_mot_lan() throws Exception {
        Order o = sepay();
        assertEquals(200, http(demo(MAIN, TEST_DEFAULT, body(o, 1))));
        for (int i = 0; i < 3; i++) {
            assertEquals(200, http(demo(MAIN, TEST_DEFAULT, body(o, 1))));
            assertEquals(200, http(demo(LEGACY, TEST_DEFAULT, legacyBody(o, 1))));
            assertEquals(200, http(official(MAIN, TEST_DEFAULT, now(), body(o, 1).replace("1000000", "500000"))));
        }
        assertEquals(1_000_000, paymentRepository.findByOrder_Id(o.getId()).getReceivedAmount().longValueExact());
    }

    @Test
    void w16_log_khong_co_khoa_chu_ky_hay_noi_dung_chuyen_khoan(CapturedOutput log) throws Exception {
        Order o = sepay();
        String name = "NGUYEN VAN KIN " + sfx;
        String unmatched = "{\"id\":\"W9-" + sfx + "\",\"content\":\"" + name + " chuyen tien\",\"accountNumber\":\"0123499999\",\"accumulated\":19077000,\"transferAmount\":7000}";
        String legacyUnmatched = "{\"id\":\"W8-" + sfx + "\",\"description\":\"" + name + "\",\"trans_amount\":7000}";
        perform(demo(MAIN, TEST_DEFAULT, unmatched));
        perform(demo(LEGACY, TEST_DEFAULT, legacyUnmatched));
        perform(demo(MAIN, TEST_DEFAULT, body(o, 1)));
        perform(demo(MAIN, "sai-khoa", body(o, 2)));
        perform(demo(MAIN, TEST_DEFAULT, "{\"id\":\"" + name + "\", hong"));
        perform(demo(LEGACY, TEST_DEFAULT, "{\"id\":\"" + name + "\", hong"));
        String out = log.getAll();
        for (String secret : List.of(TEST_DEFAULT, "sai-khoa", name, "0123499999", "19077000", hmac(TEST_DEFAULT, unmatched), hmac(TEST_DEFAULT, body(o, 1)),
                hmac("sai-khoa", body(o, 2)))) {
            assertFalse(out.contains(secret), "log lộ: " + secret);
        }
        assertTrue(out.contains("W9-" + sfx), "vẫn còn mã giao dịch để tra cứu");
    }
}
