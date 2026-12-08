package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.PaymentStatusCheckService;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5CSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * [DEMO-5C-0, P0-2] Số tiền trong QR luôn do Backend quyết định lúc hiển thị; đơn đã có bất kỳ khoản tiền nào, đã đủ, thừa, hủy hay quá hạn thì không
 * còn QR. Chạy ở cấu hình "tiền thật" giả lập vì chỉ ở đó QR mới tồn tại.
 */
class Demo5CPartialPaymentTest extends Demo5CSupport {

    private static final long DUE = 17_990_000;

    @Autowired private PaymentStatusCheckService payments;
    @Autowired private ObjectMapper json;

    @BeforeEach
    void real() { realPayment(); }

    private Order sepay() {
        Order o = orderService.createOrderInstant(buyer, newProduct("Q" + Math.abs(System.nanoTime() % 1_000_000), DUE, 0, null, 10), null, 1,
                "A", "B", "0901234567", PaymentMethod.SEPAY, null);
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", o.getId());
        return o;
    }

    private void hook(Order o, Object k, long amount) { payments.handlePaymentWebhook(o.getOrderCode(), "Q" + k + "-" + sfx, "SUCCESS", amount); }

    private MvcResult open(String path, String... params) throws Exception {
        var req = get(path).with(user(buyer.getUsername()).roles("USER"));
        for (int i = 0; i < params.length; i += 2) req.param(params[i], params[i + 1]);
        return perform(req);
    }

    private MvcResult qrPage(Order o) throws Exception { return open("/checkout/sepay", "orderId", o.getId().toString()); }

    private String detail(Order o) throws Exception {
        MvcResult r = open("/orders/" + o.getId());
        assertEquals(200, r.getResponse().getStatus());
        return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode check(Order o) throws Exception {
        return json.readTree(open("/payment/check", "orderId", o.getId().toString()).getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private void assertAmounts(JsonNode c, boolean qr, long received, long missing, long excess) {
        assertEquals(List.of(qr, DUE, received, missing, excess), List.of(c.path("qrAllowed").asBoolean(true), c.path("totalAmount").asLong(-1),
                c.path("receivedAmount").asLong(-1), c.path("missingAmount").asLong(-1), c.path("excessAmount").asLong(-1)), c.toString());
    }

    private void assertNoQr(Order o) throws Exception {
        MvcResult r = qrPage(o);
        assertEquals("/orders/" + o.getId(), r.getResponse().getRedirectedUrl());
        String html = detail(o);
        for (String s : List.of(ACCOUNT, "example.test/qr", "amount=")) assertFalse(html.contains(s), s);
    }

    @Test
    void q01_don_moi_QR_dung_so_tien_backend_bo_qua_tham_so_client() throws Exception {
        Order o = sepay();
        MvcResult r = open("/checkout/sepay", "orderId", o.getId().toString(), "amount", "1000", "totalAmount", "1", "qrUrl", "https://evil.test");
        String html = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(html.contains("amount=" + DUE) && html.contains("acc=" + ACCOUNT), html);
        assertFalse(html.contains("evil.test") || html.contains("amount=1000&"));
        assertAmounts(check(o), true, 0, DUE, 0);
    }

    @Test
    void q02_chuyen_thieu_thi_het_QR_va_thay_ro_tong_da_nhan_con_thieu() throws Exception {
        Order o = sepay();
        assertEquals(200, qrPage(o).getResponse().getStatus());
        hook(o, 1, 5_000_000);
        // trang QR đang mở sẵn của khách hỏi /payment/check: phải được lệnh ẩn QR, kèm số tiền do Backend tính
        JsonNode c = check(o);
        assertAmounts(c, false, 5_000_000, 12_990_000, 0);
        assertFalse(c.path("payable").asBoolean(true));
        assertTrue(c.path("customerNotice").asText().contains("12.990.000 ₫") && c.path("customerNotice").asText().contains("KHÔNG"), c.toString());
        assertNoQr(o);
        String html = detail(o);
        for (String s : List.of("17.990.000 ₫", "5.000.000 ₫", "12.990.000 ₫", "Đã nhận", "Còn thiếu", "Vui lòng KHÔNG chuyển")) assertTrue(html.contains(s), s);
    }

    @Test
    void q03_chuyen_bu_vua_du_thi_thanh_toan_xong_khong_con_moi_chuyen() throws Exception {
        Order o = sepay();
        hook(o, 1, 5_000_000);
        hook(o, 2, 12_990_000);
        JsonNode c = check(o);
        assertTrue(c.path("paid").asBoolean());
        assertAmounts(c, false, DUE, 0, 0);
        assertNoQr(o);
        assertFalse(detail(o).contains("Còn thiếu"));
    }

    @ParameterizedTest
    @CsvSource({"20000000,0", "5000000,15000000"})
    void q04_chuyen_thua_khong_cho_chuyen_them(long first, long second) throws Exception {
        Order o = sepay();
        hook(o, 1, first);
        if (second > 0) hook(o, 2, second);
        JsonNode c = check(o);
        assertAmounts(c, false, first + second, 0, first + second - DUE);
        assertNoQr(o);
        assertTrue(detail(o).contains("Vui lòng KHÔNG chuyển") && detail(o).contains("Chuyển thừa"));
    }

    @Test
    void q05_tra_du_roi_lai_chuyen_them() throws Exception {
        Order o = sepay();
        hook(o, 1, DUE);
        hook(o, 2, 1_000_000);
        JsonNode c = check(o);
        assertAmounts(c, false, DUE + 1_000_000, 0, 1_000_000);
        assertNoQr(o);
        assertTrue(detail(o).contains("Vui lòng KHÔNG chuyển"));
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 5_000_000})
    void q06_don_huy_khong_thanh_toan_tiep(long received) throws Exception {
        Order o = sepay();
        if (received > 0) hook(o, 1, received);
        orderService.cancelOrder(o.getId());
        assertAmounts(check(o), false, received, 0, received);
        assertNoQr(o);
        String html = detail(o);
        assertTrue(html.contains("Vui lòng KHÔNG chuyển"));
        assertEquals(received > 0, html.contains("5.000.000 ₫"));
        assertFalse(html.contains("Còn thiếu"));
    }

    @Test
    void q07_qua_han_chua_nhan_tien_khong_con_QR() throws Exception {
        Order o = sepay();
        jdbc.update("UPDATE orders SET payment_deadline = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now().minusSeconds(1)), o.getId());
        assertNoQr(o);
        assertFalse(check(o).path("qrAllowed").asBoolean(true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"FAILED", "REFUND_PENDING", "REFUNDED", "PAID", "SUCCESS"})
    void q08_giao_dich_da_khep_khong_con_QR(String st) throws Exception {
        Order o = sepay();
        jdbc.update("UPDATE payment SET status = ? WHERE order_id = ?", st, o.getId());
        assertNoQr(o);
        assertFalse(check(o).path("qrAllowed").asBoolean(true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"CHO_XAC_NHAN", "DA_XAC_NHAN", "DANG_GIAO_HANG", "HOAN_THANH"})
    void q09_don_da_qua_buoc_cho_thanh_toan_khong_con_QR(String st) throws Exception {
        Order o = sepay();
        jdbc.update("UPDATE orders SET order_status = ? WHERE id = ?", st, o.getId());
        assertNoQr(o);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 5_000_000})
    void q10_tai_lai_khong_tao_khoa_hay_giao_dich_moi(long received) throws Exception {
        Order o = sepay();
        if (received > 0) hook(o, 1, received);
        qrPage(o);
        Counts before = counts();
        Map<String, Object> pay = jdbc.queryForMap("SELECT * FROM payment WHERE order_id = ?", o.getId());
        Map<String, Object> ord = jdbc.queryForMap("SELECT * FROM orders WHERE id = ?", o.getId());
        String others = "SELECT (SELECT COUNT(*) FROM payment_transaction) + 1000000 * (SELECT COUNT(*) FROM checkout_idempotency)";
        Long rows = jdbc.queryForObject(others, Long.class);
        for (int i = 0; i < 5; i++) {
            qrPage(o);
            check(o);
            detail(o);
        }
        assertEquals(before, counts());
        assertEquals(rows, jdbc.queryForObject(others, Long.class));
        assertEquals(pay.toString(), jdbc.queryForMap("SELECT * FROM payment WHERE order_id = ?", o.getId()).toString());
        assertEquals(ord.toString(), jdbc.queryForMap("SELECT * FROM orders WHERE id = ?", o.getId()).toString());
    }

    /** QR lưu từ trước (số tiền cũ) không bao giờ được đem ra hiển thị. */
    @Test
    void q11_QR_cu_trong_database_khong_duoc_dung_lai() throws Exception {
        Order o = sepay();
        jdbc.update("UPDATE payment SET qr_code_url = 'https://old.test/qr?amount=99' WHERE order_id = ?", o.getId());
        assertFalse(qrPage(o).getResponse().getContentAsString(StandardCharsets.UTF_8).contains("old.test"));
        hook(o, 1, 5_000_000);
        assertFalse(detail(o).contains("old.test"));
        Payment p = paymentRepository.findByOrder_Id(o.getId());
        assertEquals(5_000_000, p.getReceivedAmount().longValueExact());
    }

    /** Khoản tiền thứ hai do Backend cộng dồn; hai khoản thiếu vẫn báo đúng phần còn thiếu. */
    @Test
    void q12_thieu_nhieu_lan() throws Exception {
        Order o = sepay();
        hook(o, 1, 5_000_000);
        hook(o, 1, 5_000_000); // cổng gửi lặp cùng mã giao dịch
        hook(o, 2, 990_000);
        assertAmounts(check(o), false, 5_990_000, 12_000_000, 0);
        assertTrue(detail(o).contains("12.000.000 ₫"));
    }

    /** Đơn COD không có khối "chuyển khoản" nào. */
    @Test
    void q13_don_COD_khong_bi_anh_huong() throws Exception {
        Order o = orderService.createOrderInstant(buyer, newProduct("CODQ", DUE, 0, null, 10), null, 1, "A", "B", "0901234567", PaymentMethod.COD, null);
        String html = detail(o);
        assertFalse(html.contains("KHÔNG chuyển") || html.contains("Còn thiếu") || html.contains("Đã nhận"));
    }
}
