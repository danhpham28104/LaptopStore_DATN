package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.OrderStatusHistoryRepository;
import com.laptopstore.laptopstore.Repository.PaymentTransactionRepository;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import com.laptopstore.laptopstore.support.Demo5CSupport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * [DEMO-5C-1] Kiểm thử tự động cho 6 lỗi giao diện C1-01 .. C1-06.
 */
class Demo5C1UiBugfixTest extends Demo5CSupport {

    @Autowired private OrderStatusHistoryRepository historyRepository;
    @Autowired private PaymentTransactionRepository paymentTransactionRepository;

    private Order createCodOrder(Product p, ProductVariant v, boolean otpVerified) {
        Order o = orderService.createOrderInstant(
                buyer, p, v, 1,
                "Khach 5C1", "1 Le Loi, Q1, HCM", "0901234567",
                PaymentMethod.COD, null
        );
        if (otpVerified) {
            o.setOtpVerified(true);
            o = orderRepository.save(o);
        }
        return o;
    }

    // ────────────────────────── C1-01 ──────────────────────────

    @Test
    @DisplayName("C1-01: /admin/orders hiển thị form chuyển trạng thái cho đơn hợp lệ và ẩn với đơn kết thúc")
    void c101_adminOrdersRendersDropdownForActiveAndHidesForTerminal() throws Exception {
        Order active = createCodOrder(laptop, laptopVariant, true);
        Order cancelled = createCodOrder(laptop, laptopVariant, true);
        cancelled.setOrderStatus(OrderStatus.DA_HUY);
        cancelled = orderRepository.save(cancelled);

        String html = mockMvc.perform(get("/admin/orders/search")
                        .param("q", active.getOrderCode())
                        .with(user("admin5c1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertTrue(html.contains("/admin/orders/update-status/" + active.getId()),
                "Đơn CHO_XAC_NHAN phải hiển thị form chuyển trạng thái trong /admin/orders");
        assertTrue(html.contains("value=\"DA_XAC_NHAN\""),
                "Dropdown phải có lựa chọn DA_XAC_NHAN");
        assertTrue(html.contains("value=\"DA_HUY\""),
                "Dropdown phải có lựa chọn DA_HUY");

        String cancelledHtml = mockMvc.perform(get("/admin/orders/search")
                        .param("q", cancelled.getOrderCode())
                        .with(user("admin5c1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertFalse(cancelledHtml.contains("/admin/orders/update-status/" + cancelled.getId()),
                "Đơn DA_HUY không được hiển thị form chuyển trạng thái");
    }

    @Test
    @DisplayName("C1-01: Chuyển trạng thái hợp lệ lưu DB sau tải lại; chuyển sai quy tắc hoặc chưa OTP bị Backend chặn")
    void c101_validTransitionPersistsAndBackendRejectsInvalidOrUnverifiedOtp() throws Exception {
        Order unverified = createCodOrder(laptop, laptopVariant, false);
        mockMvc.perform(post("/admin/orders/update-status/" + unverified.getId())
                        .param("status", "DA_XAC_NHAN")
                        .with(csrf())
                        .with(user("admin5c1").roles("ADMIN")))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMessage"));

        assertEquals(OrderStatus.CHO_XAC_NHAN,
                orderRepository.findById(unverified.getId()).orElseThrow().getOrderStatus(),
                "Đơn chưa OTP không được chuyển sang DA_XAC_NHAN");

        Order verified = createCodOrder(laptop, laptopVariant, true);
        // Nhảy cóc CHO_XAC_NHAN -> HOAN_THANH bị Backend chặn
        mockMvc.perform(post("/admin/orders/update-status/" + verified.getId())
                        .param("status", "HOAN_THANH")
                        .with(csrf())
                        .with(user("admin5c1").roles("ADMIN")))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMessage"));

        assertEquals(OrderStatus.CHO_XAC_NHAN,
                orderRepository.findById(verified.getId()).orElseThrow().getOrderStatus());

        // Chuyển hợp lệ CHO_XAC_NHAN -> DA_XAC_NHAN
        mockMvc.perform(post("/admin/orders/update-status/" + verified.getId())
                        .param("status", "DA_XAC_NHAN")
                        .with(csrf())
                        .with(user("admin5c1").roles("ADMIN")))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("successMessage"));

        assertEquals(OrderStatus.DA_XAC_NHAN,
                orderRepository.findById(verified.getId()).orElseThrow().getOrderStatus(),
                "Trạng thái hợp lệ phải được lưu bền vững sau khi tải lại");
    }

    // ────────────────────────── C1-02 ──────────────────────────

    @Test
    @DisplayName("C1-02: Sản phẩm không có biến thể hiển thị nút Mua ngay không ép chọn biến thể và đặt đơn thành công không tạo biến thể giả")
    void c102_productWithoutVariantsCanBuyNowEndToEnd() throws Exception {
        Product noVar = newProduct("NOVAR", 24_990_000, 0, category, 5);
        assertTrue(variantRepository.findAll().stream().noneMatch(v -> v.getProduct().getId().equals(noVar.getId())));

        // 1. Trang chi tiết sản phẩm không bắt buộc biến thể
        String detailHtml = mockMvc.perform(get("/product/" + noVar.getId())
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertTrue(detailHtml.contains("data-has-variants=\"false\""),
                "Sản phẩm không biến thể phải đánh dấu data-has-variants=false trên nút Mua ngay");
        assertFalse(detailHtml.contains("id=\"colorOptions\""),
                "Sản phẩm không biến thể không hiển thị khung chọn màu trống");

        // 2. Mở trang checkout Mua ngay không cần variantId
        MvcResult buyNowPage = mockMvc.perform(get("/checkout/buy-now")
                        .param("productId", String.valueOf(noVar.getId()))
                        .param("quantity", "2")
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(view().name("checkout_buynow"))
                .andReturn();

        String idemKey = (String) buyNowPage.getModelAndView().getModel().get("idempotencyKey");
        assertNotNull(idemKey);

        // 3. Đặt hàng COD không variantId
        mockMvc.perform(post("/checkout/place")
                        .param("productId", String.valueOf(noVar.getId()))
                        .param("quantity", "2")
                        .param("addressId", String.valueOf(address.getId()))
                        .param("paymentMethod", "COD")
                        .param("expectedUnitPrice", "24990000")
                        .param("idempotencyKey", idemKey)
                        .with(csrf())
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/otp/verify?orderId=*"));

        // Không tạo biến thể giả
        assertTrue(variantRepository.findAll().stream().noneMatch(v -> v.getProduct().getId().equals(noVar.getId())),
                "Không được tạo biến thể giả khi mua ngay sản phẩm không biến thể");
    }

    @Test
    @DisplayName("C1-02: Sản phẩm không biến thể hết hàng hoặc số lượng không hợp lệ bị chặn đúng quy tắc; sản phẩm có biến thể vẫn giữ nguyên")
    void c102_outOfStockInvalidQtyAndWithVariants() throws Exception {
        Product oos = newProduct("OOS", 15_000_000, 0, category, 0);

        mockMvc.perform(get("/checkout/buy-now")
                        .param("productId", String.valueOf(oos.getId()))
                        .param("quantity", "1")
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/product/" + oos.getId()))
                .andExpect(flash().attributeExists("error"));

        Product inStock = newProduct("INSTOCK", 15_000_000, 0, category, 3);
        mockMvc.perform(get("/checkout/buy-now")
                        .param("productId", String.valueOf(inStock.getId()))
                        .param("quantity", "0")
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/product/" + inStock.getId()))
                .andExpect(flash().attributeExists("error"));

        // Sản phẩm có biến thể vẫn có data-has-variants="true"
        String withVarHtml = mockMvc.perform(get("/product/" + laptop.getId())
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(withVarHtml.contains("data-has-variants=\"true\""));
        assertTrue(withVarHtml.contains("id=\"colorOptions\""));
    }

    // ────────────────────────── C1-03 ──────────────────────────

    @Test
    @DisplayName("C1-03: Trang chi tiết đơn Admin hiển thị lịch sử trạng thái, người thao tác, tổng tiền/đã nhận/còn thiếu và sổ giao dịch")
    void c103_adminOrderDetailShowsHistoryActorAndReconciliation() throws Exception {
        Product p = newProduct("C103", 17_990_000, 0, category, 5);
        Order o = createCodOrder(p, null, true);

        Payment pay = o.getPayment();
        pay.setMethod(PaymentMethod.SEPAY);
        pay.setStatus(PaymentStatus.PENDING);
        pay.setReceivedAmount(new BigDecimal("5000000"));
        paymentRepository.save(pay);

        String txnId = "TXN-C103-" + UUID.randomUUID().toString().substring(0, 8);
        PaymentTransaction txRow = new PaymentTransaction(txnId, "SEPAY", new BigDecimal("5000000"), o.getOrderCode());
        txRow.attach(o, "UNDERPAID", new BigDecimal("5000000"));
        paymentTransactionRepository.save(txRow);

        historyRepository.save(new OrderStatusHistory(
                o, OrderStatus.CHO_THANH_TOAN.name(), OrderStatus.CHO_XAC_NHAN.name(),
                "Admin: qa_reviewer", "Ghi nhận kiểm tra đối soát"
        ));

        long txCountBefore = paymentTransactionRepository.count();

        String html = mockMvc.perform(get("/admin/orders/" + o.getId())
                        .with(user("admin5c1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertTrue(html.contains("adminOrderHistoryTable"), "Phải có bảng lịch sử trạng thái");
        assertTrue(html.contains("Admin: qa_reviewer"), "Phải hiển thị người thao tác thực tế");
        assertTrue(html.contains("Ghi nhận kiểm tra đối soát"), "Phải hiển thị ghi chú lịch sử");
        assertTrue(html.contains("17.990.000 ₫"), "Phải hiển thị tổng tiền đơn");
        assertTrue(html.contains("5.000.000 ₫"), "Phải hiển thị số tiền đã nhận");
        assertTrue(html.contains("12.990.000 ₫"), "Phải hiển thị số tiền còn thiếu");
        assertTrue(html.contains(txnId), "Phải hiển thị giao dịch từ payment_transaction");
        assertEquals(txCountBefore, paymentTransactionRepository.count(),
                "Xem chi tiết Admin chỉ đọc, không được thay đổi payment_transaction");
    }

    // ────────────────────────── C1-04 ──────────────────────────

    @Test
    @DisplayName("C1-04: Giao diện khách hàng thay mã kỹ thuật SEPAY/PENDING/TXN=... bằng nhãn tiếng Việt")
    void c104_customerOrderDetailUsesVietnameseLabelsNoRawCodes() throws Exception {
        // Kiểm tra enum PaymentStatus giữ nguyên tên enum nhưng có nhãn tiếng Việt
        for (PaymentStatus st : PaymentStatus.values()) {
            assertNotNull(st.getDisplayName());
            assertFalse(st.getDisplayName().isBlank());
            assertNotEquals(st.name(), st.getDisplayName());
        }

        Product p = newProduct("C104", 24_990_000, 0, category, 5);
        Order o = createCodOrder(p, null, true);
        Payment pay = o.getPayment();
        pay.setMethod(PaymentMethod.SEPAY);
        pay.setStatus(PaymentStatus.PENDING);
        pay.setReconciliationNote("Đã nhận 5.000.000 ₫ (TXN=SEPAY-RAW-99999)");
        paymentRepository.save(pay);

        historyRepository.save(new OrderStatusHistory(
                o, OrderStatus.CHO_THANH_TOAN.name(), OrderStatus.CHO_XAC_NHAN.name(),
                "System", "Thanh toán SePay thật đã xác nhận khớp số tiền qua Webhook (TXN=SEPAY-RAW-99999)."
        ));

        String html = mockMvc.perform(get("/orders/" + o.getId())
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertTrue(html.contains("Chuyển khoản SePay"), "Phải hiển thị nhãn tiếng Việt cho phương thức SEPAY");
        assertTrue(html.contains("Chờ thanh toán"), "Phải hiển thị nhãn tiếng Việt cho trạng thái PENDING");
        assertFalse(html.contains("TXN=SEPAY-RAW-99999"), "Không được lộ mã kỹ thuật TXN=... trên giao diện khách");
        assertFalse(html.contains(">SEPAY<"), "Không được hiển thị badge thô SEPAY cho khách");
        assertFalse(html.contains(">PENDING<"), "Không được hiển thị badge thô PENDING cho khách");
        assertFalse(html.contains(">REFUND_PENDING<"), "Không được hiển thị badge thô REFUND_PENDING cho khách");
    }

    // ────────────────────────── C1-06 ──────────────────────────

    @Test
    @DisplayName("C1-06: Định dạng tiền tệ VND thống nhất dùng dấu chấm theo locale vi-VN (24.990.000 ₫)")
    void c106_vndFormattingConsistentAcrossCustomerAndAdminPages() throws Exception {
        Product p = newProduct("C106", 24_990_000, 0, category, 5);
        Order o = createCodOrder(p, null, true);

        String productHtml = mockMvc.perform(get("/product/" + p.getId())
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(productHtml.contains("24.990.000 ₫"));
        assertFalse(productHtml.contains("24,990,000 ₫"));

        String customerOrderHtml = mockMvc.perform(get("/orders/" + o.getId())
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(customerOrderHtml.contains("24.990.000 ₫"));
        assertFalse(customerOrderHtml.contains("24,990,000 ₫"));

        String adminOrdersHtml = mockMvc.perform(get("/admin/orders/search")
                        .param("q", o.getOrderCode())
                        .with(user("admin5c1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(adminOrdersHtml.contains("24.990.000 ₫"));
        assertFalse(adminOrdersHtml.contains("24,990,000 ₫"));

        String adminDetailHtml = mockMvc.perform(get("/admin/orders/" + o.getId())
                        .with(user("admin5c1").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(adminDetailHtml.contains("24.990.000 ₫"));
        assertFalse(adminDetailHtml.contains("24,990,000 ₫"));
    }
}
