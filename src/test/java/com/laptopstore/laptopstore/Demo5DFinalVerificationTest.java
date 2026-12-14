package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.RagIntegrationService;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5CSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [DEMO-5D] Kiểm chứng tổng thể trước trình diễn:
 * 1) Tài nguyên biểu tượng trang OTP & chống tràn ngang trang chi tiết đơn Admin;
 * 2) Hủy đơn trước khi xác nhận giải phóng tồn đang giữ & chặn đặt hàng khi giá đổi;
 * 3) Kiểm tra điều kiện RAG & hành vi fallback thân thiện khi FastAPI tắt.
 */
class Demo5DFinalVerificationTest extends Demo5CSupport {

    @Autowired private ObjectMapper json;

    @Test
    void d5_01_uiTemplatesIncludeBootstrapIconsAndNoOverflowWrappers() throws Exception {
        Order cod = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1,
                "Khach 5D", "1 Le Loi", "0901234567", PaymentMethod.COD, null);

        String otpHtml = mockMvc.perform(get("/otp/verify")
                        .param("orderId", cod.getId().toString())
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(otpHtml.contains("bootstrap-icons.css"),
                "Trang OTP phải nạp bootstrap-icons.css để hiển thị đủ biểu tượng trên header");

        String adminDetailHtml = mockMvc.perform(get("/admin/orders/" + cod.getId())
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(adminDetailHtml.contains("stepper-scroll"));
        assertTrue(adminDetailHtml.contains("overflow-x: clip"));
        assertTrue(adminDetailHtml.contains("d-flex align-items-center gap-2 flex-wrap"));
    }

    @Test
    void d5_02_cancelBeforeConfirmReleasesReservedStockAndPriceDriftBlocksStaleCheckout() throws Exception {
        Product p = newProduct("D5STK", 20_000_000, 0, category, 5);
        ProductVariant v = newVariant(p, 5);

        BuyNowPage page1 = openBuyNow(buyer, p, v);
        MockHttpSession session = new MockHttpSession();
        String idem1 = java.util.UUID.randomUUID().toString();
        MvcResult placeRes = mockMvc.perform(post("/checkout/place")
                        .session(session)
                        .with(user(buyer.getUsername()).roles("USER")).with(csrf())
                        .param("productId", p.getId().toString())
                        .param("variantId", v.getId().toString())
                        .param("quantity", "2")
                        .param("addressId", address.getId().toString())
                        .param("paymentMethod", "COD")
                        .param("expectedUnitPrice", page1.unitPrice())
                        .param("idempotencyKey", idem1))
                .andReturn();
        Order placed = orderOf(placeRes);
        assertNotNull(placed);
        assertEquals(OrderStatus.CHO_XAC_NHAN, placed.getOrderStatus());
        assertEquals(5, productRepository.findById(p.getId()).orElseThrow().getStock());
        assertEquals(2, productRepository.findById(p.getId()).orElseThrow().getReservedStock());
        assertEquals(3, variantRepository.findById(v.getId()).orElseThrow().getAvailableStock());

        // Admin hủy đơn trước khi xác nhận -> giải phóng hàng đang giữ, không trừ tồn vật lý
        MvcResult cancelRes = mockMvc.perform(post("/admin/orders/update-status/" + placed.getId())
                        .param("status", "DA_HUY")
                        .with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        assertEquals(OrderStatus.DA_HUY, orderRepository.findById(placed.getId()).orElseThrow().getOrderStatus());
        assertEquals(5, productRepository.findById(p.getId()).orElseThrow().getStock());
        assertEquals(0, productRepository.findById(p.getId()).orElseThrow().getReservedStock());
        assertEquals(5, variantRepository.findById(v.getId()).orElseThrow().getAvailableStock());

        // Giá thay đổi giữa lúc khách mở Checkout và lúc bấm đặt -> chặn tạo đơn, yêu cầu xác nhận lại giá
        BuyNowPage stalePage = openBuyNow(buyer, p, v);
        running("PERCENT", "15", 10, productTarget(p));
        int countBeforeDrift = (int) orderRepository.count();

        MvcResult driftRes = mockMvc.perform(placeBuyNow(buyer, address, p, v, stalePage)
                        .param("paymentMethod", "COD")
                        .param("confirmPriceChange", "false"))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        assertEquals(countBeforeDrift, orderRepository.count(), "Không được tạo đơn với giá cũ khi giá đã đổi");
        assertEquals(Boolean.TRUE, driftRes.getFlashMap().get("priceChanged"));
        assertEquals(0, variantRepository.findById(v.getId()).orElseThrow().getReservedStock());
    }

    @Test
    void d5_03_ragEligibilityAndFallbackWhenFastApiOffline() throws Exception {
        Product inactive = newProduct("D5OFF", 15_000_000, 0, category, 5);
        inactive.setActive(false);
        assertTrue(RagIntegrationService.isEligibleForRag(laptop));
        assertFalse(RagIntegrationService.isEligibleForRag(inactive));

        Product zeroPrice = newProduct("D5ZERO", 0, 0, category, 5);
        zeroPrice.setPrice(BigDecimal.ZERO);
        assertFalse(RagIntegrationService.isEligibleForRag(zeroPrice));

        MvcResult chatRes = mockMvc.perform(post("/api/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Tu van laptop ASUS duoi 25 trieu\"}")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode body = json.readTree(chatRes.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertTrue(body.path("fallback").asBoolean(), "FastAPI tắt phải trả fallback=true");
        assertFalse(body.path("llmUsed").asBoolean());
        String answer = body.path("answer").asText("");
        assertFalse(answer.isBlank());
        assertFalse(answer.contains("Exception") || answer.contains("StackTrace"));
    }
}
