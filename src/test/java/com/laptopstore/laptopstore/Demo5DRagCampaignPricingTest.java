package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.BrandRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Repository.PromotionCampaignRepository;
import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.dto.ChatResponseDto;
import com.laptopstore.laptopstore.dto.ProductSyncRequest;
import com.laptopstore.laptopstore.dto.PromotionRequest;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.Brand;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.support.FakeRagServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [DEMO-5D bổ sung / D-4] Xác minh Chatbot RAG (đồng bộ, kiểm tra chỉ mục, grounding thẻ/bảng so sánh/văn bản,
 * tự đồng bộ khi kích hoạt/tạm dừng/hết hạn chiến dịch) dùng ĐÚNG giá bán hiệu lực từ PricingService.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo5DRagCampaignPricingTest {

    static final FakeRagServer RAG = FakeRagServer.get();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("rag.service.url", RAG::url);
        r.add("app.rag.sync-on-startup", () -> "false");
        r.add("app.seed.demo", () -> "false");
    }

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private PromotionCampaignRepository campaignRepository;
    @Autowired private PromotionCampaignService campaignService;
    @Autowired private PricingService pricingService;
    @Autowired private RagIntegrationService ragIntegrationService;
    @Autowired private RagGroundingService ragGroundingService;
    @Autowired private TransactionTemplate tx;

    private Brand asus;
    private Product tufA15;
    private PromotionView brandCampaign;

    @BeforeEach
    void setUp() {
        RAG.reset();
        pricingService.setClockForTest(null);
        ragIntegrationService.recordSyncedCampaigns(null, List.of());

        asus = brandRepository.findAll().stream()
                .filter(b -> "ASUS-D4-TEST".equalsIgnoreCase(b.getName()))
                .findFirst()
                .orElseGet(() -> {
            Brand b = new Brand();
            b.setName("ASUS-D4-TEST");
            b.setActive(true);
            return brandRepository.save(b);
        });
        tufA15 = new Product();
        tufA15.setProductCode("D4-TUF-" + System.nanoTime());
        tufA15.setName("ASUS TUF Gaming A15 (2024)");
        tufA15.setModel("FA507");
        tufA15.setBrand(asus);
        tufA15.setPrice(new BigDecimal("28990000"));
        tufA15.setSalePercent(10); // giá thường = 26.091.000
        tufA15.setStock(10);
        tufA15.setReservedStock(0);
        tufA15.setActive(true);
        tufA15.setDeleted(false);
        tufA15 = productRepository.save(tufA15);

        LocalDateTime now = pricingService.now();
        brandCampaign = campaignService.create(new PromotionRequest(
                "KM Hang ASUS 15% D4", "Test D-4", "PERCENT",
                new BigDecimal("15"),
                now.minusHours(1), now.plusHours(4),
                10, 100,
                List.of(new PromotionRequest.Target("BRAND", asus.getId())),
                null
        ), "admin");
    }

    @AfterEach
    void tearDown() {
        pricingService.setClockForTest(null);
        if (brandCampaign != null) {
            campaignRepository.deleteById(brandCampaign.id());
        }
        if (tufA15 != null && tufA15.getId() != null) {
            productRepository.deleteById(tufA15.getId());
        }
    }

    @Test
    void d4_01_syncVerifyAndChatReflectActivePausedAndExpiredCampaignPrices() throws Exception {
        // 1) Trước kích hoạt (DRAFT): giá hiệu lực = giá thường 26.091.000
        ProductSyncRequest reqBefore = tx.execute(s -> ragIntegrationService.mapToSyncRequest(
                productRepository.findById(tufA15.getId()).orElseThrow()));
        assertEquals(26_091_000.0, reqBefore.getPrice(), 0.5);

        // 2) Kích hoạt chiến dịch 15% -> giá hiệu lực = 24.641.500
        campaignService.activate(brandCampaign.id(), "admin");
        ProductSyncRequest reqActive = tx.execute(s -> ragIntegrationService.mapToSyncRequest(
                productRepository.findById(tufA15.getId()).orElseThrow()));
        assertEquals(24_641_500.0, reqActive.getPrice(), 0.5);

        // verifyIndex phải phát hiện lệch giá nếu vector vẫn giữ 26.091.000
        RAG.vectorIndexHandler = body -> new FakeRagServer.Reply(200,
                "{\"count\":1,\"items\":[{\"productId\":" + tufA15.getId() + ",\"price\":26091000,\"stock\":10}],\"invalidVectorIds\":[]}");
        Map<String, Object> verifyStale = tx.execute(s -> ragIntegrationService.verifyIndex(
                List.of(productRepository.findById(tufA15.getId()).orElseThrow())));
        assertEquals(Boolean.FALSE, verifyStale.get("inSync"));
        assertFalse(((List<?>) verifyStale.get("priceMismatch")).isEmpty(), "Phải báo lệch giá so với 24.641.500");

        // Khi vector có đúng 24.641.500 -> verifyIndex báo inSync = true
        RAG.vectorIndexHandler = body -> new FakeRagServer.Reply(200,
                "{\"count\":1,\"items\":[{\"productId\":" + tufA15.getId() + ",\"price\":24641500,\"stock\":10}],\"invalidVectorIds\":[]}");
        Map<String, Object> verifyFresh = tx.execute(s -> ragIntegrationService.verifyIndex(
                List.of(productRepository.findById(tufA15.getId()).orElseThrow())));
        assertEquals(Boolean.TRUE, verifyFresh.get("inSync"));

        // 3) Giả lập vector còn giá cũ 26.091.000 khi chat -> Grounding tự sửa giá ở thẻ, bảng so sánh VÀ văn bản trả lời sang 24.641.500 (-15%)
        RAG.reset();
        ragIntegrationService.recordSyncedCampaigns(null, List.of());
        String staleChatJson = "{"
                + "\"answer\":\"ASUS TUF Gaming A15 (2024) hiện có giá 26.091.000đ.\","
                + "\"confidenceScore\":0.9,"
                + "\"citations\":[\"LaptopStore ID #" + tufA15.getId() + "\"],"
                + "\"missingInformation\":[],"
                + "\"recommendedProducts\":[{\"id\":" + tufA15.getId() + ",\"name\":\"ASUS TUF Gaming A15 (2024)\",\"price\":26091000,\"stock\":10,\"reason\":\"Giá 26.091.000đ\"}],"
                + "\"comparisonProducts\":[{\"id\":" + tufA15.getId() + ",\"name\":\"ASUS TUF Gaming A15 (2024)\",\"price\":26091000,\"stock\":10}]"
                + "}";
        RAG.chatHandler = body -> new FakeRagServer.Reply(200, staleChatJson);

        MvcResult r1 = mvc.perform(post("/api/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Tư vấn ASUS TUF Gaming A15 dưới 25 triệu\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode b1 = mapper.readTree(r1.getResponse().getContentAsString());

        // Pre-chat sync đã đẩy giá 24.641.500 lên FastAPI trước khi gọi /api/chat
        List<FakeRagServer.Recorded> syncCalls = RAG.calls("POST", "/api/sync-product");
        assertTrue(syncCalls.stream().anyMatch(c -> {
            try {
                JsonNode n = mapper.readTree(c.body());
                return n.path("id").asLong() == tufA15.getId()
                        && Math.abs(n.path("price").asDouble() - 24_641_500.0) < 0.5;
            } catch (Exception e) { return false; }
        }), "Trước khi chat phải đồng bộ giá chiến dịch 24.641.500 sang vector DB: " + syncCalls);

        // Thẻ gợi ý, bảng so sánh, lý do và văn bản trả lời đều khớp 24.641.500 (-15%)
        assertEquals(24_641_500.0, b1.path("recommendedProducts").get(0).path("price").asDouble(), 0.5);
        assertEquals(28_990_000.0, b1.path("recommendedProducts").get(0).path("originalPrice").asDouble(), 0.5);
        assertEquals(15, b1.path("recommendedProducts").get(0).path("salePercent").asInt());
        assertEquals(24_641_500.0, b1.path("comparisonProducts").get(0).path("price").asDouble(), 0.5);
        assertEquals(15, b1.path("comparisonProducts").get(0).path("salePercent").asInt());
        assertTrue(b1.path("answer").asText().contains("24.641.500"), "Answer phải được cập nhật từ 26.091.000 -> 24.641.500");
        assertTrue(b1.path("recommendedProducts").get(0).path("reason").asText().contains("24.641.500"));

        // 4) Tạm dừng chiến dịch -> pre-chat sync đẩy lại 26.091.000 và grounding trả 26.091.000 (-10%)
        campaignService.pause(brandCampaign.id(), "admin");
        RAG.reset();
        RAG.chatHandler = body -> new FakeRagServer.Reply(200, "{"
                + "\"answer\":\"ASUS TUF Gaming A15 (2024) hiện có giá 24.641.500đ.\","
                + "\"confidenceScore\":0.9,\"citations\":[],\"missingInformation\":[],"
                + "\"recommendedProducts\":[{\"id\":" + tufA15.getId() + ",\"name\":\"ASUS TUF Gaming A15 (2024)\",\"price\":24641500,\"stock\":10}],"
                + "\"comparisonProducts\":[]"
                + "}");

        MvcResult r2 = mvc.perform(post("/api/ai/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Giá ASUS TUF Gaming A15 hiện tại?\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode b2 = mapper.readTree(r2.getResponse().getContentAsString());
        assertEquals(26_091_000.0, b2.path("recommendedProducts").get(0).path("price").asDouble(), 0.5);
        assertEquals(10, b2.path("recommendedProducts").get(0).path("salePercent").asInt());
        assertTrue(b2.path("answer").asText().contains("26.091.000"));

        // 5) Kích hoạt lại rồi tua đồng hồ qua endAt (hết hạn tự nhiên không qua nút Admin) -> tự nhận diện & đồng bộ về 26.091.000
        campaignService.activate(brandCampaign.id(), "admin");
        ragGroundingService.syncChangedCampaignPricesIfNeeded();
        RAG.reset();
        Instant afterEnd = pricingService.now().plusHours(6).atZone(PricingService.ZONE).toInstant();
        pricingService.setClockForTest(Clock.fixed(afterEnd, PricingService.ZONE));

        ragGroundingService.syncChangedCampaignPricesIfNeeded();
        List<FakeRagServer.Recorded> expiredSyncs = RAG.calls("POST", "/api/sync-product");
        assertTrue(expiredSyncs.stream().anyMatch(c -> {
            try {
                JsonNode n = mapper.readTree(c.body());
                return n.path("id").asLong() == tufA15.getId()
                        && Math.abs(n.path("price").asDouble() - 26_091_000.0) < 0.5;
            } catch (Exception e) { return false; }
        }), "Khi chiến dịch hết hạn theo thời gian phải tự đồng bộ lại về 26.091.000: " + expiredSyncs);

        ChatResponseDto groundedAfterExpiry = ragGroundingService.ground(mapper.readValue(
                "{\"answer\":\"Giá 24.641.500đ\",\"recommendedProducts\":[{\"id\":" + tufA15.getId() + ",\"price\":24641500}]}",
                ChatResponseDto.class));
        assertEquals(26_091_000.0, groundedAfterExpiry.getRecommendedProducts().get(0).getPrice(), 0.5);
        assertEquals(10, groundedAfterExpiry.getRecommendedProducts().get(0).getSalePercent());
        assertTrue(groundedAfterExpiry.getAnswer().contains("26.091.000"));
    }
}
