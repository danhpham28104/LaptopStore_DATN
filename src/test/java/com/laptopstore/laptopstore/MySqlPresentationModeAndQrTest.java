package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.PaymentTransactionRepository;
import com.laptopstore.laptopstore.Service.OnlinePaymentGate;
import com.laptopstore.laptopstore.Service.ReferenceQrGenerator;
import com.laptopstore.laptopstore.config.PresentationModeGuard;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.entity.User;
import com.laptopstore.laptopstore.entity.Voucher;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import com.laptopstore.laptopstore.support.Demo5CSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Kiểm thử chốt chặn chế độ trình bày MySQL ({@link PresentationModeGuard}),
 * sinh mã QR tham chiếu mô phỏng ({@link ReferenceQrGenerator}),
 * luồng thanh toán QR mô phỏng / chống trùng / phân quyền / hủy / hết hạn / COD.
 */
class MySqlPresentationModeAndQrTest extends Demo5CSupport {

    @Autowired private ReferenceQrGenerator referenceQrGenerator;
    @Autowired private OnlinePaymentGate onlinePaymentGate;
    @Autowired private PaymentTransactionRepository paymentTransactionRepository;
    @Autowired private com.laptopstore.laptopstore.Repository.ProductVariantRepository productVariantRepository;

    // ───────────────────────── 1. PresentationModeGuard ─────────────────────────

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            // presentationMysql, demoIso, demoOtp, demoPay, url, catalog, bind, webhook, verified, allowed, shouldAllow
            "true,true,true,true,jdbc:mysql://127.0.0.1:3306/laptopstore_presentation?useSSL=false,laptopstore_presentation,127.0.0.1,disabled,false,laptopstore_presentation,true",
            "true,true,true,true,jdbc:mysql://127.0.0.1:3306/laptopstore_presentation_test,laptopstore_presentation_test,localhost,disabled,false,'laptopstore_presentation,laptopstore_presentation_test',true",
            "true,true,true,true,jdbc:mysql://127.0.0.1:3306/laptopstore_db,laptopstore_db,127.0.0.1,disabled,false,'laptopstore_presentation,laptopstore_db',false",
            "true,true,true,true,jdbc:mysql://127.0.0.1:3306/laptopstore_presentation,laptopstore_db,127.0.0.1,disabled,false,laptopstore_presentation,false",
            "true,true,true,true,jdbc:mysql://127.0.0.1:3306/unknown_db,unknown_db,127.0.0.1,disabled,false,laptopstore_presentation,false",
            "true,true,true,true,jdbc:mysql://127.0.0.1:3306/laptopstore_presentation,laptopstore_presentation,0.0.0.0,disabled,false,laptopstore_presentation,false",
            "true,true,true,true,jdbc:mysql://127.0.0.1:3306/laptopstore_presentation,laptopstore_presentation,'',disabled,false,laptopstore_presentation,false",
            "true,true,true,true,jdbc:mysql://127.0.0.1:3306/laptopstore_presentation,laptopstore_presentation,127.0.0.1,sepay,false,laptopstore_presentation,false",
            "true,true,true,true,jdbc:mysql://127.0.0.1:3306/laptopstore_presentation,laptopstore_presentation,127.0.0.1,demo,false,laptopstore_presentation,false",
            "true,true,true,true,jdbc:mysql://127.0.0.1:3306/laptopstore_presentation,laptopstore_presentation,127.0.0.1,disabled,true,laptopstore_presentation,false",
            "false,true,false,false,jdbc:mysql://127.0.0.1:3306/laptopstore_db,laptopstore_db,127.0.0.1,disabled,false,laptopstore_presentation,false",
            "false,false,true,false,jdbc:mysql://127.0.0.1:3306/laptopstore_db,laptopstore_db,127.0.0.1,disabled,false,laptopstore_presentation,false",
            "false,false,false,true,jdbc:mysql://127.0.0.1:3306/laptopstore_db,laptopstore_db,127.0.0.1,disabled,false,laptopstore_presentation,false",
            "false,false,false,false,jdbc:mysql://127.0.0.1:3306/laptopstore_db,laptopstore_db,127.0.0.1,disabled,false,laptopstore_presentation,true",
            "false,true,true,true,jdbc:h2:mem:laptopstore_test;MODE=MySQL,-,0.0.0.0,demo,false,laptopstore_presentation,true"
    })
    void guard_enforcesSchemaAllowlistLoopbackAndDisabledRealWebhook(
            boolean presMysql, boolean demoIso, boolean demoOtp, boolean demoPay,
            String url, String catalog, String bind, String webhook, boolean verified,
            String allowed, boolean shouldAllow) {
        if (shouldAllow) {
            assertDoesNotThrow(() -> PresentationModeGuard.validateConfig(
                    presMysql, demoIso, demoOtp, demoPay, url, catalog, bind, webhook, verified, allowed));
        } else {
            assertThrows(IllegalStateException.class, () -> PresentationModeGuard.validateConfig(
                    presMysql, demoIso, demoOtp, demoPay, url, catalog, bind, webhook, verified, allowed));
        }
    }

    // ───────────────────────── 2. ReferenceQrGenerator ─────────────────────────

    @Test
    void referenceQr_encodesOrderReferenceWithoutBankOrVietQrData() {
        String payload = referenceQrGenerator.buildReferencePayload("DH20261214-8888", new BigDecimal("22591000.00"));
        assertEquals("LAPTOPSTORE-REF|ORDER=DH20261214-8888|AMOUNT=22591000|CURRENCY=VND", payload);
        for (String forbidden : new String[]{"000201", "A000000727", "qr.sepay.vn", "vietqr", "http://", "https://", "MBBank", "0984149067"}) {
            assertFalse(payload.toLowerCase().contains(forbidden.toLowerCase()), "Payload QR không được chứa: " + forbidden);
        }

        boolean[][] matrix = referenceQrGenerator.encode(payload);
        assertTrue(matrix.length >= 21 && (matrix.length - 17) % 4 == 0, "Kích thước ma trận QR phải đúng chuẩn ISO 18004");
        assertTrue(matrix[0][0] && matrix[0][6] && matrix[6][0] && matrix[6][6], "Finder top-left phải hợp lệ");
        assertTrue(matrix[matrix.length - 8][8], "Dark module chuẩn ISO 18004 phải hiện diện");

        String dataUri = referenceQrGenerator.generateSvgDataUri(payload);
        assertTrue(dataUri.startsWith("data:image/svg+xml;base64,"));
        String decodedSvg = new String(java.util.Base64.getDecoder().decode(dataUri.substring("data:image/svg+xml;base64,".length())), StandardCharsets.UTF_8);
        assertTrue(decodedSvg.startsWith("<svg") && decodedSvg.contains("<path d=") && decodedSvg.endsWith("</svg>"));
    }

    // ───────────────────────── 3. Full Simulated QR Flow, Idempotency & Security ─────────────────────────

    @Test
    void presentationMode_qrPaymentConfirmReplayOwnershipCancelExpiredAndCod() throws Exception {
        // Cấu hình giống profile mysql-presentation: webhook DISABLED, demo OTP + demo Payment BẬT, isolated BẬT
        webhook("disabled", "");
        isolated(true);
        demoOtp(true);
        demoPayment(true);
        verified(false);
        account("", "");

        assertEquals(OnlinePaymentGate.Mode.DEMO, onlinePaymentGate.mode());

        // Real webhook endpoints bị đóng (503)
        mockMvc.perform(post("/payment/webhook/sepay").contentType("application/json").content("{\"transactionId\":\"T1\",\"orderCode\":\"DH20261214-0001\",\"amount\":1000}"))
                .andExpect(status().isServiceUnavailable());

        // Checkout hiện cả COD và thanh toán QR (không dán nhãn SePay VietQR)
        addToCart(buyer, laptop, laptopVariant, 1);
        String checkoutHtml = mockMvc.perform(get("/checkout").with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(checkoutHtml.contains("value=\"COD\""));
        assertTrue(checkoutHtml.contains("value=\"SEPAY\""));
        assertTrue(checkoutHtml.contains("Thanh toán trực tuyến qua mã QR"));
        assertFalse(checkoutHtml.contains("SePay VietQR"));

        // Tạo voucher kiểm chứng
        Voucher voucher = new Voucher();
        voucher.setCode("PRESQR1M_" + sfx);
        voucher.setDiscountType("AMOUNT");
        voucher.setDiscountValue(new BigDecimal("1000000"));
        voucher.setMinOrderValue(new BigDecimal("1000000"));
        voucher.setQuantity(5);
        voucher.setActive(true);
        voucher.setVisibility("PUBLIC");
        voucher.setStartDate(LocalDateTime.now().minusDays(1));
        voucher.setEndDate(LocalDateTime.now().plusDays(7));
        voucher = voucherRepository.save(voucher);

        int stockBefore = productVariantRepository.findById(laptopVariant.getId()).orElseThrow().getStock();
        Order order = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1,
                "Khach QR", "123 Le Loi", "0909123456", PaymentMethod.SEPAY, voucher.getCode());
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", order.getId());

        // Trang QR mô phỏng hiển thị ảnh SVG QR tham chiếu, mã đơn, số tiền chốt, thời hạn, nút xác nhận/hủy; không lộ STK/VietQR
        String qrHtml = mockMvc.perform(get("/checkout/sepay").param("orderId", order.getId().toString())
                .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(qrHtml.contains("id=\"simulatedQrImage\""));
        assertTrue(qrHtml.contains("data:image/svg+xml;base64,"));
        assertTrue(qrHtml.contains(order.getOrderCode()));
        assertTrue(qrHtml.contains("Xác nhận thanh toán"));
        assertTrue(qrHtml.contains("Hủy thanh toán"));
        assertFalse(qrHtml.contains("qr.sepay.vn"));
        assertFalse(qrHtml.contains("0984149067"));
        assertNull(paymentRepository.findByOrder_Id(order.getId()).getQrCodeUrl());

        // Tài khoản khác bị chặn truy cập trang QR, check API và POST xác nhận
        User stranger = newUser("stranger_qr");
        MvcResult otherPage = mockMvc.perform(get("/checkout/sepay").param("orderId", order.getId().toString())
                .with(user(stranger.getUsername()).roles("USER"))).andReturn();
        assertEquals("/orders?error=unauthorized", otherPage.getResponse().getRedirectedUrl());
        mockMvc.perform(get("/payment/check").param("orderId", order.getId().toString())
                .with(user(stranger.getUsername()).roles("USER")))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/payment/demo/simulate").param("orderId", order.getId().toString()).param("outcome", "SUCCESS")
                .with(user(stranger.getUsername()).roles("USER")).with(csrf()))
                .andExpect(status().isForbidden());

        // Thiếu CSRF bị chặn 403
        mockMvc.perform(post("/payment/demo/simulate").param("orderId", order.getId().toString()).param("outcome", "SUCCESS")
                .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isForbidden());

        // Xác nhận thanh toán mô phỏng 2 lần liên tiếp -> chỉ ghi 1 payment_transaction, không trừ thêm kho/voucher
        for (int i = 0; i < 2; i++) {
            MvcResult payRes = mockMvc.perform(post("/payment/demo/simulate")
                    .param("orderId", order.getId().toString())
                    .param("outcome", "SUCCESS")
                    .with(user(buyer.getUsername()).roles("USER"))
                    .with(csrf()))
                    .andExpect(status().is3xxRedirection())
                    .andReturn();
            assertEquals("/orders/" + order.getId(), payRes.getResponse().getRedirectedUrl());
        }

        Order paidOrder = orderRepository.findById(order.getId()).orElseThrow();
        Payment paidPayment = paymentRepository.findByOrder_Id(order.getId());
        assertEquals(OrderStatus.CHO_XAC_NHAN, paidOrder.getOrderStatus());
        assertEquals(PaymentStatus.PAID, paidPayment.getStatus());
        assertTrue(paidPayment.isSimulatedDemo());
        assertEquals(0, paidOrder.getTotalAmount().compareTo(paidPayment.getReceivedAmount()));
        assertEquals(1, paymentTransactionRepository.findByOrderIdOrderByIdAsc(order.getId()).size());
        assertEquals("DEMO", paymentTransactionRepository.findByOrderIdOrderByIdAsc(order.getId()).get(0).getSource());
        assertEquals(4, voucherRepository.findById(voucher.getId()).orElseThrow().getQuantity());
        assertEquals(1, voucherUsageRepository.countByVoucher_Id(voucher.getId()));

        // Admin xác nhận đơn -> trừ tồn vật lý đúng 1, giải phóng reserved_stock về 0
        orderService.updateOrderStatus(order.getId(), OrderStatus.DA_XAC_NHAN, "admin", "Xác nhận sau đối soát");
        assertEquals(stockBefore - 1, productVariantRepository.findById(laptopVariant.getId()).orElseThrow().getStock());
        assertEquals(0, productVariantRepository.findById(laptopVariant.getId()).orElseThrow().getReservedStock());

        // Hủy đơn chưa thanh toán (outcome=FAIL) -> giải phóng reserved_stock và hoàn voucher
        Order failOrder = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1,
                "Khach Huy", "123 Le Loi", "0909123456", PaymentMethod.SEPAY, voucher.getCode());
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", failOrder.getId());
        assertEquals(1, productVariantRepository.findById(laptopVariant.getId()).orElseThrow().getReservedStock());
        assertEquals(3, voucherRepository.findById(voucher.getId()).orElseThrow().getQuantity());

        mockMvc.perform(post("/payment/demo/simulate")
                .param("orderId", failOrder.getId().toString())
                .param("outcome", "FAIL")
                .with(user(buyer.getUsername()).roles("USER"))
                .with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertEquals(OrderStatus.DA_HUY, orderRepository.findById(failOrder.getId()).orElseThrow().getOrderStatus());
        assertEquals(0, productVariantRepository.findById(laptopVariant.getId()).orElseThrow().getReservedStock());
        assertEquals(4, voucherRepository.findById(voucher.getId()).orElseThrow().getQuantity());

        // Đơn quá hạn không xác nhận được mà tự hủy + hoàn giữ kho + hoàn voucher
        Order expiredOrder = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1,
                "Khach Het Han", "123 Le Loi", "0909123456", PaymentMethod.SEPAY, voucher.getCode());
        jdbc.update("UPDATE orders SET otp_verified = true, payment_deadline = ? WHERE id = ?",
                LocalDateTime.now().minusMinutes(5), expiredOrder.getId());
        mockMvc.perform(post("/payment/demo/simulate")
                .param("orderId", expiredOrder.getId().toString())
                .param("outcome", "SUCCESS")
                .with(user(buyer.getUsername()).roles("USER"))
                .with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertEquals(OrderStatus.DA_HUY, orderRepository.findById(expiredOrder.getId()).orElseThrow().getOrderStatus());
        assertEquals(0, productVariantRepository.findById(laptopVariant.getId()).orElseThrow().getReservedStock());
        assertEquals(4, voucherRepository.findById(voucher.getId()).orElseThrow().getQuantity());

        // COD vẫn hoạt động song song trong cùng chế độ trình bày và không thể gọi /payment/demo/simulate
        Order codOrder = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1,
                "Khach COD", "123 Le Loi", "0909123456", PaymentMethod.COD, null);
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", codOrder.getId());
        mockMvc.perform(post("/payment/demo/simulate")
                .param("orderId", codOrder.getId().toString())
                .param("outcome", "SUCCESS")
                .with(user(buyer.getUsername()).roles("USER"))
                .with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertFalse(paymentRepository.findByOrder_Id(codOrder.getId()).getStatus().isPaid());
        orderService.cancelOrder(codOrder.getId());
    }

    // ───────────────────────── 4. Static Properties Contract ─────────────────────────

    @Test
    void mysqlPresentationProperties_enforcesSafeDefaults() throws Exception {
        Properties props = new Properties();
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/application-mysql-presentation.properties"), StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        assertEquals("true", props.getProperty("app.presentation.mysql.enabled"));
        assertEquals("127.0.0.1", props.getProperty("server.address"));
        assertEquals("8080", props.getProperty("server.port"));
        assertEquals("none", props.getProperty("spring.jpa.hibernate.ddl-auto"));
        assertEquals("fail", props.getProperty("app.schema.guard.mode"));
        assertEquals("false", props.getProperty("app.seed.demo"));
        assertEquals("false", props.getProperty("app.local.otp.enabled"));
        assertEquals("true", props.getProperty("app.demo.isolated"));
        assertEquals("true", props.getProperty("app.demo.otp.enabled"));
        assertEquals("true", props.getProperty("app.demo.payment.enabled"));
        assertEquals("disabled", props.getProperty("payment.sepay.webhook.mode"));
        assertEquals("false", props.getProperty("payment.sepay.real-payment-verified"));
        assertFalse(props.getProperty("spring.datasource.url", "").toLowerCase().contains("laptopstore_db"));
        assertTrue(props.getProperty("spring.datasource.url", "").contains("laptopstore_presentation"));
    }
}
