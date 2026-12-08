package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.PaymentService;
import com.laptopstore.laptopstore.Service.PaymentStatusCheckService;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** [DEMO-5A-E] API đối soát chỉ đọc (số liệu, phân quyền, hợp đồng lỗi) và nút mô phỏng SePay DEMO. */
class Demo5AEReconciliationApiTest extends Demo5ASupport {

    private static final String API = "/admin/api/reconciliation";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PaymentStatusCheckService payments;
    @Autowired private PaymentService paymentService;
    @Autowired private ObjectMapper json;

    @AfterEach
    void demoOff() { demo(false); }

    private void demo(boolean on) {
        ReflectionTestUtils.setField(AopTestUtils.<Object>getUltimateTargetObject(paymentService), "demoPaymentEnabled", on);
    }

    private Order sepay() {
        Product p = newProduct("R" + Math.abs(System.nanoTime() % 1_000_000), 1_000_000, 0, null, 10);
        return order(p, PaymentMethod.SEPAY);
    }

    private Order order(Product p, PaymentMethod m) {
        Order o = orderService.createOrderInstant(buyer, p, null, 1, "Nguyen Van Bi Mat", "So 1 Duong Rieng", "0909999888", m, null);
        jdbc.update("UPDATE orders SET otp_verified = true, payment_deadline = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now().plusMinutes(10)), o.getId());
        return o;
    }

    private String hook(Order o, String k, long amount) {
        return payments.handlePaymentWebhook(o.getOrderCode(), "API" + k + "-" + sfx, "SUCCESS", amount).outcome();
    }

    private JsonNode api(String path) throws Exception {
        MvcResult r = perform(get(API + path).with(user("s").roles("SALE")));
        String body = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals(200, r.getResponse().getStatus(), body);
        for (String secret : List.of("Bi Mat", "Duong Rieng", "0909999888", buyer.getEmail())) assertFalse(body.contains(secret), secret);
        return json.readTree(body);
    }

    private JsonNode view(Order o) throws Exception { return api("/orders/" + o.getId()); }

    private static void assertMoney(JsonNode v, long due, long received, long missing, long excess, long refund) {
        assertEquals(List.of(due, received, missing, excess, refund), List.of(v.get("amountDue").asLong(), v.get("amountReceived").asLong(),
                v.get("amountMissing").asLong(), v.get("amountExcess").asLong(), v.get("amountToRefund").asLong()), v.toString());
    }

    private static List<String> actions(JsonNode v) {
        List<String> out = new ArrayList<>();
        v.get("actions").forEach(a -> out.add(a.get("code").asText() + (a.get("enabled").asBoolean() ? "" : "(khóa)")));
        return out;
    }

    private List<Long> listed(String query) throws Exception {
        List<Long> ids = new ArrayList<>();
        api("?size=100" + query).get("items").forEach(i -> ids.add(i.get("orderId").asLong()));
        return ids;
    }

    @Test
    void r01_moi_trang_thai_doi_soat_co_so_lieu_dung() throws Exception {
        Order none = sepay(), under = sepay(), over = sepay(), paid = sepay(), extra = sepay(), late = sepay(), cod = order(newProduct("RC", 1_000_000, 0, null, 10), PaymentMethod.COD);
        hook(under, "u", 400_000);
        hook(over, "o", 1_500_000);
        hook(paid, "p", 1_000_000);
        hook(extra, "e1", 1_000_000);
        hook(extra, "e2", 200_000);
        orderService.cancelOrder(late.getId());
        hook(late, "l", 700_000);
        hook(late, "l2", 600_000);
        hook(cod, "c", 1_000_000);

        JsonNode v = view(none);
        assertEquals("NOT_RECEIVED", v.get("state").asText());
        assertMoney(v, 1_000_000, 0, 1_000_000, 0, 0);
        assertEquals(List.of(), actions(v));

        v = view(under);
        assertEquals("UNDERPAID", v.get("state").asText());
        assertMoney(v, 1_000_000, 400_000, 600_000, 0, 0);
        assertEquals(List.of("WAIT_TOP_UP", "CANCEL_FOR_REFUND"), actions(v));
        assertTrue(v.get("needsStaff").asBoolean() && v.get("inventoryHeld").asBoolean() && !v.get("holdUntil").isNull() && !v.get("lastReceivedAt").isNull());
        assertEquals("PENDING/CHO_THANH_TOAN", v.get("paymentStatus").asText() + "/" + v.get("orderStatus").asText());
        assertEquals("APIu-" + sfx, v.get("transactions").get(0).get("transactionId").asText());
        assertEquals("UNDERPAID", v.get("transactions").get(0).get("outcome").asText());

        v = view(over);
        assertEquals("OVERPAID", v.get("state").asText());
        assertMoney(v, 1_000_000, 1_500_000, 0, 500_000, 0); // nhân viên chưa quyết định: chưa kết luận phải hoàn bao nhiêu
        assertEquals(List.of("ACCEPT(khóa)", "CANCEL_FOR_REFUND"), actions(v)); // D-11: SALE chỉ xem

        v = view(paid);
        assertEquals("SETTLED", v.get("state").asText());
        assertFalse(v.get("needsStaff").asBoolean());
        assertTrue(v.get("history").size() >= 1);

        v = view(extra);
        assertEquals("SETTLED_WITH_EXCESS", v.get("state").asText());
        assertMoney(v, 1_000_000, 1_200_000, 0, 200_000, 200_000);

        v = view(late);
        assertEquals("REFUND_PENDING", v.get("state").asText());
        assertMoney(v, 1_000_000, 1_300_000, 0, 0, 1_300_000); // đơn đã hủy: không có "thừa", toàn bộ phải hoàn
        assertEquals(List.of("REFUND_OUTSIDE"), actions(v));
        assertFalse(v.get("inventoryHeld").asBoolean());

        v = view(cod);
        assertEquals("NEEDS_REVIEW", v.get("state").asText());
        assertEquals("COD", v.get("paymentMethod").asText());

        List<Long> ids = listed("");
        for (Order o : List.of(under, over, extra, late, cod)) assertTrue(ids.contains(o.getId()), o.getOrderCode());
        for (Order o : List.of(none, paid)) assertFalse(ids.contains(o.getId()), o.getOrderCode());
        ids = listed("&state=UNDERPAID");
        assertTrue(ids.contains(under.getId()) && !ids.contains(over.getId()));
    }

    @Test
    void r02_sau_khi_nhan_vien_chap_nhan_tien_thua_van_hien_can_hoan() throws Exception {
        Order o = sepay();
        hook(o, "o", 1_500_000);
        perform(post("/admin/orders/update-status/" + o.getId()).param("status", "CHO_XAC_NHAN").with(user("s").roles("ADMIN")).with(csrf())); // D-11
        JsonNode v = view(o);
        assertEquals("SETTLED_WITH_EXCESS/PAID", v.get("state").asText() + "/" + v.get("paymentStatus").asText());
        assertMoney(v, 1_000_000, 1_500_000, 0, 500_000, 500_000);
        JsonNode last = v.get("history").get(v.get("history").size() - 1);
        assertEquals("CHO_XAC_NHAN/Admin: s", last.get("to").asText() + "/" + last.get("by").asText());
    }

    @Test
    void r03_het_hang_thi_nut_chap_nhan_bi_khoa_kem_ly_do() throws Exception {
        Order o = sepay();
        hook(o, "a", 400_000);
        jdbc.update("UPDATE orders SET payment_deadline = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now().minusMinutes(16)), o.getId());
        payments.cleanupOverduePayments();
        Long pid = onlyItem(o).getProduct().getId();
        jdbc.update("UPDATE product SET stock = 0 WHERE id = ?", pid);
        assertEquals("OUT_OF_STOCK", hook(o, "b", 600_000));
        JsonNode v = view(o);
        assertEquals("NEEDS_REVIEW", v.get("state").asText());
        assertEquals(List.of("ACCEPT(khóa)", "CANCEL_FOR_REFUND"), actions(v));
        assertTrue(!v.get("inventoryHeld").asBoolean() && v.get("holdUntil").isNull());
        jdbc.update("UPDATE product SET stock = 1 WHERE id = ?", pid);
        assertEquals(List.of("ACCEPT", "CANCEL_FOR_REFUND"), actions(view(o)));
    }

    @Test
    void r04_don_cu_khong_co_so_giao_dich_van_xem_duoc() throws Exception {
        Order o = sepay(), old = sepay();
        jdbc.update("UPDATE payment SET received_amount = 400000, reconciliation_note = 'ghi chu cu (TXN=OLD1)' WHERE order_id = ?", o.getId());
        JsonNode v = view(o);
        assertEquals("UNDERPAID", v.get("state").asText());
        assertEquals(0, v.get("transactions").size());
        assertEquals("ghi chu cu (TXN=OLD1)", v.get("note").asText());
        assertTrue(v.get("lastReceivedAt").isNull());
        assertEquals("DUPLICATE", payments.handlePaymentWebhook(o.getOrderCode(), "OLD1", "SUCCESS", 400_000).outcome(), "giao dịch ghi trước 5A-E");
        jdbc.update("UPDATE payment SET status = 'REFUND_PENDING', received_amount = NULL WHERE order_id = ?", old.getId());
        assertMoney(view(old), 1_000_000, 0, 0, 0, 1_000_000);
        assertTrue(listed("&state=REFUND_PENDING").contains(old.getId()));
    }

    /** Tiền về cho đơn đã khép lại về mặt thanh toán không bao giờ được biến mất khỏi danh sách cần xử lý. */
    @Test
    void r10_tien_den_sau_khi_da_hoan_hoac_da_tra_luon_hien_de_kiem_tra() throws Exception {
        Order sepayRefunded = sepay(), codRefunded = order(newProduct("RX", 1_000_000, 0, null, 10), PaymentMethod.COD), oldPaid = sepay(), quiet = sepay();
        for (Order o : List.of(sepayRefunded, codRefunded)) {
            jdbc.update("UPDATE orders SET order_status = 'DA_HOAN_TIEN' WHERE id = ?", o.getId());
            jdbc.update("UPDATE payment SET status = 'REFUNDED', received_amount = NULL WHERE order_id = ?", o.getId());
        }
        for (Order o : List.of(oldPaid, quiet)) { // đơn thanh toán trước khi có cột received_amount
            jdbc.update("UPDATE orders SET order_status = 'DA_XAC_NHAN' WHERE id = ?", o.getId());
            jdbc.update("UPDATE payment SET status = 'PAID', received_amount = NULL WHERE order_id = ?", o.getId());
        }
        assertFalse(listed("").contains(quiet.getId()));
        hook(sepayRefunded, "x1", 300_000);
        hook(codRefunded, "x2", 1_000_000);
        hook(oldPaid, "x3", 200_000);
        for (Order o : List.of(sepayRefunded, codRefunded, oldPaid)) {
            assertEquals("NEEDS_REVIEW", view(o).get("state").asText());
            assertTrue(listed("").contains(o.getId()));
        }
        assertEquals("REFUNDED/PAID", paymentRepository.findByOrder_Id(sepayRefunded.getId()).getStatus() + "/" + paymentRepository.findByOrder_Id(oldPaid.getId()).getStatus());
    }

    @Test
    void r05_tien_khong_khop_don() throws Exception {
        payments.handlePaymentWebhook("SAI-" + sfx, "UNM-" + sfx, "SUCCESS", 123_456);
        JsonNode found = null;
        for (JsonNode n : api("/unmatched?size=100").get("items")) if (n.get("transactionId").asText().equals("UNM-" + sfx)) found = n;
        assertNotNull(found);
        assertEquals("123456/UNMATCHED/SAI-" + sfx, found.get("amount").asLong() + "/" + found.get("outcome").asText() + "/" + found.get("orderCodeReceived").asText());
    }

    @Test
    void r06_phan_quyen() throws Exception {
        Order o = sepay();
        hook(o, "u", 1);
        for (String path : List.of("", "/orders/" + o.getId(), "/unmatched")) {
            for (String role : List.of("ADMIN", "SALE")) assertEquals(200, perform(get(API + path).with(user("x").roles(role))).getResponse().getStatus());
            for (String role : List.of("WAREHOUSE", "USER")) {
                MvcResult r = perform(get(API + path).with(user(buyer.getUsername()).roles(role)));
                assertNotEquals(200, r.getResponse().getStatus(), role + path);
                assertFalse(r.getResponse().getContentAsString().contains("amountReceived"));
            }
            assertNotEquals(200, perform(get(API + path)).getResponse().getStatus());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"?state=KHONG_CO", "?page=abc", "?size=x", "/orders/abc", "/unmatched?page=99999999999999"})
    void r07_tham_so_sai_tra_400(String path) throws Exception {
        MvcResult r = perform(get(API + path).with(user("s").roles("SALE")));
        assertEquals(400, r.getResponse().getStatus());
        assertEquals("INVALID_PARAMETER", json.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8)).get("code").asText());
    }

    @Test
    void r08_bien_va_chi_doc() throws Exception {
        MvcResult r = perform(get(API + "/orders/999999999").with(user("s").roles("SALE")));
        assertEquals(404, r.getResponse().getStatus());
        for (String q : List.of("?page=-5&size=0", "?page=2147483647&size=100000", "/unmatched?page=2147483647&size=-1")) {
            JsonNode v = api(q);
            assertTrue(v.get("size").asInt() >= 1 && v.get("size").asInt() <= 100, v.toString());
        }
        Order o = sepay();
        hook(o, "u", 400_000);
        for (var m : List.of(post(API), put(API + "/orders/" + o.getId()), delete(API + "/orders/" + o.getId()), patch(API + "/orders/" + o.getId()))) {
            int st = perform(m.with(user("a").roles("ADMIN")).with(csrf())).getResponse().getStatus();
            assertEquals(405, st);
        }
        assertEquals(400_000, paymentRepository.findByOrder_Id(o.getId()).getReceivedAmount().longValueExact());
    }

    @Test
    void r09_sepay_demo_ghi_so_va_khong_huy_don_da_co_tien() throws Exception {
        demo(true);
        Order ok = sepay(), money = sepay(), fail = sepay();
        simulate(ok, "SUCCESS");
        Payment p = paymentRepository.findByOrder_Id(ok.getId());
        assertEquals(PaymentStatus.PAID, p.getStatus());
        assertTrue(p.isSimulatedDemo());
        JsonNode t = view(ok).get("transactions").get(0);
        assertEquals("DEMO/PAID/" + p.getTransactionId(), t.get("source").asText() + "/" + t.get("outcome").asText() + "/" + t.get("transactionId").asText());
        simulate(ok, "SUCCESS");
        assertEquals(1, view(ok).get("transactions").size(), "bấm lại không ghi thêm tiền");
        hook(money, "m", 400_000);
        MvcResult r = simulate(money, "FAIL");
        assertTrue(String.valueOf(r.getFlashMap().get("errorMessage")).contains("đối soát"), r.getFlashMap().toString());
        assertEquals("UNDERPAID", view(money).get("state").asText());
        simulate(fail, "FAIL");
        assertEquals("DA_HUY", view(fail).get("orderStatus").asText());
    }

    private MvcResult simulate(Order o, String outcome) throws Exception {
        return perform(post("/payment/demo/simulate").param("orderId", o.getId().toString()).param("outcome", outcome)
                .with(user(buyer.getUsername()).roles("USER")).with(csrf()));
    }
}
