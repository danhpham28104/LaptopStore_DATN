package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.PaymentStatusCheckService;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import com.laptopstore.laptopstore.entity.Voucher;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * [DEMO-5C-4] Kiểm thử màn hình Admin đối soát thanh toán (/admin/reconciliation), API tra cứu/lọc,
 * chốt amountDue theo đơn đã đặt, phân quyền D-11 và tái sử dụng trang chi tiết đơn 5C-1.
 */
class Demo5C4AdminReconciliationTest extends Demo5ASupport {

    private static final String PAGE = "/admin/reconciliation";
    private static final String API = "/admin/api/reconciliation";

    @Autowired
    private PaymentStatusCheckService payments;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;

    private static com.laptopstore.laptopstore.dto.PromotionRequest.Target brandTarget(com.laptopstore.laptopstore.entity.Brand b) {
        return new com.laptopstore.laptopstore.dto.PromotionRequest.Target("BRAND", b.getId());
    }

    private Order createSepayOrder(Product p) {
        Order o = orderService.createOrderInstant(buyer, p, null, 1, "Khach 5C4", "1 Le Loi", "0901234567", PaymentMethod.SEPAY, null);
        jdbc.update("UPDATE orders SET otp_verified = true, payment_deadline = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now().plusMinutes(15)), o.getId());
        return orderRepository.findById(o.getId()).orElseThrow();
    }

    private JsonNode getJson(String path, String role) throws Exception {
        MvcResult r = perform(get(API + path).with(user("u_" + role).roles(role)));
        assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString());
        return json.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    @Test
    void c4_01_mvcPageAndSidebarPermissionsAndReadOnlyGuarantees() throws Exception {
        // ADMIN & SALE truy cập được /admin/reconciliation và thấy link trong sidebar
        for (String role : List.of("ADMIN", "SALE")) {
            MvcResult res = perform(get(PAGE).with(user("u_" + role).roles(role)));
            assertEquals(200, res.getResponse().getStatus());
            String html = res.getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertTrue(html.contains("admin-reconciliation.js"));
            assertTrue(html.contains("/admin/reconciliation"));
            assertTrue(html.contains("Chi tiết đơn hàng"));
            assertFalse(html.contains("DEMO-5A-E"));
        }

        // WAREHOUSE không truy cập được /admin/reconciliation và sidebar ở /admin/products cũng ẩn link đối soát
        MvcResult whProducts = perform(get("/admin/products").with(user("wh5c4").roles("WAREHOUSE")));
        assertEquals(200, whProducts.getResponse().getStatus());
        assertFalse(whProducts.getResponse().getContentAsString(StandardCharsets.UTF_8).contains("/admin/reconciliation"));

        int anon = perform(get(PAGE)).getResponse().getStatus();
        assertTrue(anon == 302 || anon == 401);
    }

    @ParameterizedTest
    @ValueSource(strings = {"WAREHOUSE", "USER"})
    void c4_02_unauthorizedRolesAreRejectedOnMvcAndLookupApi(String role) throws Exception {
        assertEquals(403, perform(get(PAGE).with(user("u_" + role).roles(role))).getResponse().getStatus());
        assertEquals(403, perform(get(API + "/lookup").param("q", "1").with(user("u_" + role).roles(role))).getResponse().getStatus());
    }

    @Test
    void c4_03_fixedAmountDueAfterPromoPauseAndPartialThenFullTopUpAndReadOnly() throws Exception {
        // Tạo đơn SEPAY giá 21.394.620 đ (28.990.000 đ -> Brand 18% còn 23.771.800 đ -> Voucher 10% còn 21.394.620 đ)
        Product tuf = newProduct("TUF5C4", 28_990_000L, 10, category, 10);
        ProductVariant tufVar = newVariant(tuf, 10);
        PromotionView brand18 = running("PERCENT", "18", 20, brandTarget(brand));
        Voucher v10 = newVoucher("PERCENT", 10, null, 10);

        Order created = orderService.createOrderInstant(
                buyer, tuf, tufVar, 1, "Khach 5C4", "1 Le Loi", "0901234567", PaymentMethod.SEPAY, v10.getCode());
        long orderId = created.getId();
        jdbc.update("UPDATE orders SET otp_verified = true, payment_deadline = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now().plusMinutes(15)), orderId);
        Order order = orderRepository.findById(orderId).orElseThrow();
        money("21394620", order.getTotalAmount());

        // Tạm dừng chiến dịch hãng -> giá SP hiện tại tăng lên 26.091.000 đ, nhưng đối soát đơn cũ PHẢI giữ 21.394.620 đ
        promotions.pause(brand18.id(), "admin5c4");
        money("26091000", priceOf(tuf));

        Counts snapBefore = counts();
        JsonNode notRec = getJson("/lookup?q=" + order.getOrderCode(), "SALE");
        assertEquals("NOT_RECEIVED", notRec.get("state").asText());
        assertEquals(21_394_620L, notRec.get("amountDue").asLong());
        assertEquals(0L, notRec.get("amountReceived").asLong());
        assertEquals(0, notRec.get("transactions").size());
        assertEquals(snapBefore, counts(), "Tra cứu đối soát chỉ đọc, không được ghi dữ liệu");

        // Khoản 1: chuyển thiếu 10.000.000 đ -> thiếu 11.394.620 đ
        assertEquals("UNDERPAID", payments.handlePaymentWebhook(order.getOrderCode(), "TX5C4-1-" + sfx, "SUCCESS", 10_000_000).outcome());
        JsonNode filtered = getJson("?state=UNDERPAID&q=" + order.getOrderCode(), "SALE");
        assertEquals(1, filtered.get("totalItems").asInt());
        assertEquals(11_394_620L, filtered.get("items").get(0).get("amountMissing").asLong());

        // Khoản 2: chuyển nốt 11.394.620 đ -> tổng 21.394.620 đ -> tự xác nhận SETTLED & CHO_XAC_NHAN
        assertEquals("PAID", payments.handlePaymentWebhook(order.getOrderCode(), "TX5C4-2-" + sfx, "SUCCESS", 11_394_620).outcome());
        JsonNode settled = getJson("/orders/" + orderId, "ADMIN");
        assertEquals("SETTLED", settled.get("state").asText());
        assertEquals("CHO_XAC_NHAN", settled.get("orderStatus").asText());
        assertEquals(21_394_620L, settled.get("amountDue").asLong());
        assertEquals(21_394_620L, settled.get("amountReceived").asLong());
        assertEquals(0L, settled.get("amountMissing").asLong());
        assertEquals(2, settled.get("transactions").size());

        // Endpoint tra cứu validate đầu vào sai / không thấy
        assertEquals(400, perform(get(API + "/lookup").param("q", "   ").with(user("a").roles("ADMIN"))).getResponse().getStatus());
        assertEquals(404, perform(get(API + "/lookup").param("q", "DH-KHONG-TON-TAI").with(user("a").roles("ADMIN"))).getResponse().getStatus());
    }

    @Test
    void c4_04_overpaidD11EnforcedOnUiPostAndCodNeedsReviewAndUnmatchedAndOrderDetailReuse() throws Exception {
        Product p = newProduct("OV5C4", 1_000_000L, 0, category, 10);
        Order over = createSepayOrder(p);
        assertEquals("OVERPAID", payments.handlePaymentWebhook(over.getOrderCode(), "OV1-" + sfx, "SUCCESS", 1_500_000).outcome());

        // SALE thấy ACCEPT bị khóa theo D-11 và gọi thẳng POST /update-status bị 403
        JsonNode saleView = getJson("/orders/" + over.getId(), "SALE");
        assertEquals("OVERPAID", saleView.get("state").asText());
        assertEquals(500_000L, saleView.get("amountExcess").asLong());
        assertFalse(saleView.get("actions").get(0).get("enabled").asBoolean());
        assertEquals(403, perform(post("/admin/orders/update-status/" + over.getId())
                .param("status", "CHO_XAC_NHAN")
                .param("redirectTo", "reconciliation")
                .with(user("sale5c4").roles("SALE")).with(csrf())).getResponse().getStatus());
        assertEquals(OrderStatus.CHO_THANH_TOAN, orderRepository.findById(over.getId()).orElseThrow().getOrderStatus());

        // ADMIN chấp nhận thanh toán đơn thừa tiền -> redirect /admin/reconciliation?orderId=... & chuyển SETTLED_WITH_EXCESS
        MvcResult adminAccept = perform(post("/admin/orders/update-status/" + over.getId())
                .param("status", "CHO_XAC_NHAN")
                .param("redirectTo", "reconciliation")
                .param("note", "Duyet thua tien 5C4")
                .with(user("admin5c4").roles("ADMIN")).with(csrf()));
        assertEquals(302, adminAccept.getResponse().getStatus());
        assertEquals("/admin/reconciliation?orderId=" + over.getId(), adminAccept.getResponse().getRedirectedUrl());
        assertNotNull(adminAccept.getFlashMap().get("successMessage"));

        JsonNode afterAccept = getJson("/orders/" + over.getId(), "ADMIN");
        assertEquals("SETTLED_WITH_EXCESS", afterAccept.get("state").asText());
        assertEquals("CHO_XAC_NHAN", afterAccept.get("orderStatus").asText());
        assertEquals(500_000L, afterAccept.get("amountToRefund").asLong());
        assertTrue(afterAccept.get("history").toString().contains("Admin: admin5c4"));
        assertTrue(afterAccept.get("history").toString().contains("Duyet thua tien 5C4"));

        // Gửi lại thao tác CHO_XAC_NHAN lần 2 (idempotent no-op) -> không làm lỗi 500 hay ghi hỏng dữ liệu
        MvcResult replay = perform(post("/admin/orders/update-status/" + over.getId())
                .param("status", "CHO_XAC_NHAN")
                .param("redirectTo", "reconciliation")
                .with(user("admin5c4").roles("ADMIN")).with(csrf()));
        assertEquals(302, replay.getResponse().getStatus());
        assertEquals(OrderStatus.CHO_XAC_NHAN, orderRepository.findById(over.getId()).orElseThrow().getOrderStatus());
        assertEquals(1_500_000L, paymentRepository.findByOrder_Id(over.getId()).getReceivedAmount().longValue());

        // Trang chi tiết đơn 5C-1 tái sử dụng cho thấy link đối soát, nhãn tiếng Việt và tiền cần hoàn
        String detailHtml = perform(get("/admin/orders/" + over.getId()).with(user("admin5c4").roles("ADMIN")))
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(detailHtml.contains("/admin/reconciliation?orderId=" + over.getId()));
        assertTrue(detailHtml.contains("Chuyển khoản SePay"));
        assertTrue(detailHtml.contains("Nhận thừa"));
        assertTrue(detailHtml.contains("500.000 ₫"));

        // Đơn COD nhận chuyển khoản -> webhook trả outcome INVALID_ORDER_STATE nhưng vẫn ghi sổ & đưa đơn sang NEEDS_REVIEW
        Order cod = orderService.createOrderInstant(buyer, p, null, 1, "Cod", "1 Le Loi", "0901234567", PaymentMethod.COD, null);
        assertEquals("INVALID_ORDER_STATE", payments.handlePaymentWebhook(cod.getOrderCode(), "COD1-" + sfx, "SUCCESS", 1_000_000).outcome());
        JsonNode codView = getJson("/orders/" + cod.getId(), "ADMIN");
        assertEquals("NEEDS_REVIEW", codView.get("state").asText());
        assertTrue(codView.get("reason").asText().contains("COD"));

        // Giao dịch UNMATCHED (webhook trả ORDER_NOT_FOUND nhưng vẫn lưu sổ payment_transaction với outcome=UNMATCHED)
        assertEquals("ORDER_NOT_FOUND", payments.handlePaymentWebhook("SAI-" + sfx, "UNM5C4-" + sfx, "SUCCESS", 321_000).outcome());
        JsonNode unmatched = getJson("/unmatched?size=100", "SALE");
        assertTrue(unmatched.toString().contains("UNM5C4-" + sfx));
        assertTrue(unmatched.toString().contains("UNMATCHED"));
    }
}
