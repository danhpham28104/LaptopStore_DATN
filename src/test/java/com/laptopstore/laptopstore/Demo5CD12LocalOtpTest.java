package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.OnlinePaymentGate;
import com.laptopstore.laptopstore.config.LocalOtpGate;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import com.laptopstore.laptopstore.entity.User;
import com.laptopstore.laptopstore.entity.Voucher;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5CSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [DEMO-5C / D-12] Kiểm thử OTP thử nghiệm cục bộ trên profile thường:
 * ràng buộc loopback khi khởi động, cô lập phiên/chủ đơn, giữ nguyên cổng thanh toán và kế toán kho COD + voucher.
 */
@ExtendWith(OutputCaptureExtension.class)
class Demo5CD12LocalOtpTest extends Demo5CSupport {

    @Autowired private ObjectMapper json;
    @Autowired private PasswordEncoder encoder;
    @Autowired private OnlinePaymentGate onlinePaymentGate;

    @ParameterizedTest
    @CsvSource({
            "false, '', disabled, true",
            "false, '0.0.0.0', disabled, true",
            "true, '', disabled, false",
            "true, '0.0.0.0', disabled, false",
            "true, '::', disabled, false",
            "true, '*', disabled, false",
            "true, '192.168.1.10', disabled, false",
            "true, '127.0.0.1', sepay, false",
            "true, '127.0.0.1', ' SePay ', false",
            "true, '127.0.0.1', disabled, true",
            "true, '::1', disabled, true",
            "true, '[::1]', disabled, true",
            "true, 'localhost', demo, true"
    })
    void d12_01_startupGateRequiresActualLoopbackAndNonSepay(
            boolean enabled, String address, String mode, boolean shouldStart) {
        LocalOtpGate gate = new LocalOtpGate();
        ReflectionTestUtils.setField(gate, "localOtpEnabled", enabled);
        ReflectionTestUtils.setField(gate, "serverAddress", address);
        ReflectionTestUtils.setField(gate, "webhookMode", mode);

        if (shouldStart) {
            assertDoesNotThrow(gate::validateStartupConfig);
            assertEquals(enabled, gate.isLocalOtpEnabled());
        } else {
            assertThrows(IllegalStateException.class, gate::validateStartupConfig);
            assertFalse(gate.isLocalOtpEnabled());
        }
    }

    @Test
    void d12_02_paymentGateRemainsClosedWhenLocalOtpEnabledInNormalMode() {
        isolated(false);
        demoOtp(false);
        demoPayment(false);
        webhook("disabled", "");
        localOtp(true, "127.0.0.1");

        assertFalse(otpService.isDemoModeEnabled());
        assertTrue(otpService.isLocalTestOtpEnabled());
        assertEquals(OnlinePaymentGate.Mode.CLOSED, onlinePaymentGate.mode());
        assertThrows(OnlinePaymentGate.OnlinePaymentClosedException.class,
                () -> onlinePaymentGate.requireAllowed(PaymentMethod.SEPAY));
    }

    private static final String D12_PHONE = "0977654321";

    @Test
    void d12_03_localOtpSessionSecurityLockoutAndNoPlaintextLeak(CapturedOutput out) throws Exception {
        isolated(false);
        demoOtp(false);
        webhook("disabled", "");
        localOtp(true, "127.0.0.1");

        Order order = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1,
                "Khach D12", "123 Nguyen Hue", D12_PHONE, PaymentMethod.COD, null);
        User other = newUser("other");
        MockHttpSession buyerSession = new MockHttpSession();

        // Owner sees local OTP banner, NOT demo OTP banner
        String pageHtml = mockMvc.perform(get("/otp/verify").param("orderId", order.getId().toString())
                        .session(buyerSession).with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(pageHtml.contains("id=\"localOtpBanner\""));
        assertTrue(pageHtml.contains("Mã xác thực"));
        assertFalse(pageHtml.contains("id=\"demoOtpBanner\""));
        assertFalse(Pattern.compile("/otp/(send|resend|verify)\\?").matcher(pageHtml).find());

        // Other user is redirected / 403
        mockMvc.perform(get("/otp/verify").param("orderId", order.getId().toString())
                        .with(user(other.getUsername()).roles("USER")))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(post("/otp/send").param("orderId", order.getId().toString())
                        .with(user(other.getUsername()).roles("USER")).with(csrf()))
                .andExpect(status().isForbidden());

        // Owner sends OTP -> receives localOtpCode, never demoOtpCode, cached in LOCAL_OTP_CODE_CACHE
        MvcResult sendRes = mockMvc.perform(post("/otp/send").param("orderId", order.getId().toString())
                        .session(buyerSession).with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                .andReturn();
        assertEquals(200, sendRes.getResponse().getStatus());
        JsonNode sendBody = json.readTree(sendRes.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertTrue(sendBody.path("localOtpMode").asBoolean());
        assertFalse(sendBody.path("demoMode").asBoolean());
        assertTrue(sendBody.path("demoOtpCode").isMissingNode());
        String code = sendBody.path("localOtpCode").asText();
        assertTrue(code.matches("\\d{6}"), sendBody.toString());
        assertNotNull(buyerSession.getAttribute("LOCAL_OTP_CODE_CACHE"));
        assertNull(buyerSession.getAttribute("DEMO_OTP_CODE_CACHE"));

        // Re-check cooldown rejects strict resend before 60s
        MvcResult cooldownRes = mockMvc.perform(post("/otp/resend").param("orderId", order.getId().toString())
                        .session(buyerSession).with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                .andReturn();
        assertEquals(400, cooldownRes.getResponse().getStatus());

        // DB holds BCrypt hash (never plaintext), application logs hold neither OTP nor full phone
        var hashes = jdbc.queryForList("SELECT otp_hash FROM otp_verification WHERE order_id = ?",
                String.class, order.getId());
        assertEquals(1, hashes.size());
        assertNotEquals(code, hashes.get(0));
        assertTrue(encoder.matches(code, hashes.get(0)));
        String log = out.getAll();
        assertFalse(log.contains(D12_PHONE));
        assertFalse(log.contains(code));

        // 5 wrong attempts lock out the OTP (commits attemptCount despite OtpValidationException)
        String wrong = "000000".equals(code) ? "111111" : "000000";
        for (int i = 0; i < 5; i++) {
            MvcResult bad = mockMvc.perform(post("/otp/verify")
                            .param("orderId", order.getId().toString())
                            .param("code", wrong)
                            .session(buyerSession).with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                    .andReturn();
            assertEquals(400, bad.getResponse().getStatus());
        }
        String statusAfter5 = jdbc.queryForObject("SELECT status FROM otp_verification WHERE order_id = ?",
                String.class, order.getId());
        assertEquals("FAILED", statusAfter5);

        // Even the previously valid code can no longer verify once locked
        MvcResult afterLock = mockMvc.perform(post("/otp/verify")
                        .param("orderId", order.getId().toString())
                        .param("code", code)
                        .session(buyerSession).with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                .andReturn();
        assertEquals(400, afterLock.getResponse().getStatus());

        // Bypass resend cooldown in DB to simulate resend after wait -> verify once -> single-use rejects replay
        jdbc.update("UPDATE otp_verification SET last_resend_at = DATEADD('SECOND', -65, CURRENT_TIMESTAMP) WHERE order_id = ?",
                order.getId());
        MvcResult resendRes = mockMvc.perform(post("/otp/resend").param("orderId", order.getId().toString())
                        .session(buyerSession).with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                .andReturn();
        assertEquals(200, resendRes.getResponse().getStatus());
        String code2 = json.readTree(resendRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("localOtpCode").asText();
        assertTrue(code2.matches("\\d{6}"));

        MvcResult verifyOk = mockMvc.perform(post("/otp/verify")
                        .param("orderId", order.getId().toString())
                        .param("code", code2)
                        .session(buyerSession).with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                .andReturn();
        assertEquals(200, verifyOk.getResponse().getStatus());
        assertTrue(orderRepository.findById(order.getId()).orElseThrow().getOtpVerified());

        // Single-use: second verify fails
        MvcResult replayVerify = mockMvc.perform(post("/otp/verify")
                        .param("orderId", order.getId().toString())
                        .param("code", code2)
                        .session(buyerSession).with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                .andReturn();
        assertEquals(400, replayVerify.getResponse().getStatus());
        assertFalse(out.getAll().contains(code2));
        assertFalse(out.getAll().contains(D12_PHONE));
    }

    @Test
    void d12_04_codEndToEndInventoryVoucherAccountingAndReplaySafety() throws Exception {
        isolated(false);
        demoOtp(false);
        demoPayment(false);
        webhook("disabled", "");
        localOtp(true, "127.0.0.1");

        // Prepare fresh product (stock=5) & variant (stock=5) & PUBLIC voucher (used=0)
        Product p = newProduct("D12COD", 20_000_000, 0, category, 5);
        ProductVariant v = newVariant(p, 5);
        Voucher voucher = newVoucher("PERCENT", 10, null, 10);

        // Step 0: Initial counts
        assertEquals(5, productRepository.findById(p.getId()).orElseThrow().getStock());
        assertEquals(0, productRepository.findById(p.getId()).orElseThrow().getReservedStock());
        assertEquals(5, variantRepository.findById(v.getId()).orElseThrow().getStock());
        assertEquals(0, variantRepository.findById(v.getId()).orElseThrow().getReservedStock());
        assertEquals(5, variantRepository.findById(v.getId()).orElseThrow().getAvailableStock());
        assertEquals(10, voucherRepository.findById(voucher.getId()).orElseThrow().getQuantity());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM voucher_usage WHERE voucher_id = ?", Integer.class, voucher.getId()));

        // Step 1: Buyer places COD order (qty=2) with idempotencyKey & voucher (confirmPriceChange=false with exact expectedDiscount)
        BuyNowPage page = openBuyNow(buyer, p, v);
        MockHttpSession buyerSession = new MockHttpSession();
        // Open BuyNow with quantity=2 directly so 5C-1A calculates expectedDiscount for qty=2 cleanly, or override expectedDiscount
        var bn2 = mockMvc.perform(get("/checkout/buy-now")
                        .param("productId", p.getId().toString())
                        .param("variantId", v.getId().toString())
                        .param("quantity", "2")
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn();
        String bnHtml = bn2.getResponse().getContentAsString(StandardCharsets.UTF_8);
        String idem2 = java.util.UUID.randomUUID().toString();
        MvcResult placeRes1 = mockMvc.perform(post("/checkout/place")
                        .session(buyerSession)
                        .with(user(buyer.getUsername()).roles("USER")).with(csrf())
                        .param("productId", p.getId().toString())
                        .param("variantId", v.getId().toString())
                        .param("quantity", "2")
                        .param("addressId", address.getId().toString())
                        .param("paymentMethod", "COD")
                        .param("voucherCode", voucher.getCode())
                        .param("expectedUnitPrice", page.unitPrice())
                        .param("expectedDiscount", "4000000")
                        .param("idempotencyKey", idem2))
                .andReturn();
        Order created = orderOf(placeRes1);
        assertNotNull(created);
        assertEquals(OrderStatus.CHO_XAC_NHAN, created.getOrderStatus());
        assertFalse(Boolean.TRUE.equals(created.getOtpVerified()));
        assertFalse(created.isInventoryDeducted());

        // Inventory after placement: physical stock 5, reserved +2, available 3; voucher quantity 10->9, usage +1
        assertEquals(5, productRepository.findById(p.getId()).orElseThrow().getStock());
        assertEquals(2, productRepository.findById(p.getId()).orElseThrow().getReservedStock());
        assertEquals(5, variantRepository.findById(v.getId()).orElseThrow().getStock());
        assertEquals(2, variantRepository.findById(v.getId()).orElseThrow().getReservedStock());
        assertEquals(3, variantRepository.findById(v.getId()).orElseThrow().getAvailableStock());
        assertEquals(9, voucherRepository.findById(voucher.getId()).orElseThrow().getQuantity());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM voucher_usage WHERE voucher_id = ?", Integer.class, voucher.getId()));

        // Replay exact same checkout request (same idempotencyKey): no 2nd order, no extra reserve, no extra voucher burn
        MvcResult placeRes2 = mockMvc.perform(post("/checkout/place")
                        .session(buyerSession)
                        .with(user(buyer.getUsername()).roles("USER")).with(csrf())
                        .param("productId", p.getId().toString())
                        .param("variantId", v.getId().toString())
                        .param("quantity", "2")
                        .param("addressId", address.getId().toString())
                        .param("paymentMethod", "COD")
                        .param("voucherCode", voucher.getCode())
                        .param("expectedUnitPrice", page.unitPrice())
                        .param("expectedDiscount", "4000000")
                        .param("idempotencyKey", idem2))
                .andReturn();
        assertEquals(created.getId(), orderOf(placeRes2).getId());
        assertEquals(2, variantRepository.findById(v.getId()).orElseThrow().getReservedStock());
        assertEquals(9, voucherRepository.findById(voucher.getId()).orElseThrow().getQuantity());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM voucher_usage WHERE voucher_id = ?", Integer.class, voucher.getId()));

        // Step 2: Send + verify local OTP
        MvcResult sendRes = mockMvc.perform(post("/otp/send").param("orderId", created.getId().toString())
                        .session(buyerSession).with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                .andReturn();
        assertEquals(200, sendRes.getResponse().getStatus());
        String localCode = json.readTree(sendRes.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("localOtpCode").asText();
        MvcResult verifyRes = mockMvc.perform(post("/otp/verify")
                        .param("orderId", created.getId().toString())
                        .param("code", localCode)
                        .session(buyerSession).with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                .andReturn();
        assertEquals(200, verifyRes.getResponse().getStatus());
        assertTrue(orderRepository.findById(created.getId()).orElseThrow().getOtpVerified());
        // Physical still 5, reserved still 2 before Admin confirms
        assertEquals(5, variantRepository.findById(v.getId()).orElseThrow().getStock());
        assertEquals(2, variantRepository.findById(v.getId()).orElseThrow().getReservedStock());
        assertEquals(3, variantRepository.findById(v.getId()).orElseThrow().getAvailableStock());

        // Step 3: Admin confirms order -> stock deducted (5->3), reserved released (2->0), available stays 3
        MvcResult confirm1 = perform(post("/admin/orders/update-status/" + created.getId())
                .param("status", "DA_XAC_NHAN")
                .with(user("admin").roles("ADMIN")).with(csrf()));
        assertEquals(302, confirm1.getResponse().getStatus());

        Order afterConfirm = orderRepository.findById(created.getId()).orElseThrow();
        assertEquals(OrderStatus.DA_XAC_NHAN, afterConfirm.getOrderStatus());
        assertTrue(afterConfirm.isInventoryDeducted());
        assertEquals(3, productRepository.findById(p.getId()).orElseThrow().getStock());
        assertEquals(0, productRepository.findById(p.getId()).orElseThrow().getReservedStock());
        assertEquals(3, variantRepository.findById(v.getId()).orElseThrow().getStock());
        assertEquals(0, variantRepository.findById(v.getId()).orElseThrow().getReservedStock());
        assertEquals(3, variantRepository.findById(v.getId()).orElseThrow().getAvailableStock());

        // Replay Admin confirm -> idempotent, NO double stock deduction
        MvcResult confirm2 = perform(post("/admin/orders/update-status/" + created.getId())
                .param("status", "DA_XAC_NHAN")
                .with(user("admin").roles("ADMIN")).with(csrf()));
        assertEquals(302, confirm2.getResponse().getStatus());
        assertEquals(3, productRepository.findById(p.getId()).orElseThrow().getStock());
        assertEquals(0, productRepository.findById(p.getId()).orElseThrow().getReservedStock());
        assertEquals(3, variantRepository.findById(v.getId()).orElseThrow().getStock());
        assertEquals(9, voucherRepository.findById(voucher.getId()).orElseThrow().getQuantity());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM voucher_usage WHERE voucher_id = ?", Integer.class, voucher.getId()));
    }
}
