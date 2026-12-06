package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.BrandRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Repository.ProductVariantRepository;
import com.laptopstore.laptopstore.Service.ProductService;
import com.laptopstore.laptopstore.Service.RagIntegrationService;
import com.laptopstore.laptopstore.dto.ProductSyncRequest;
import com.laptopstore.laptopstore.entity.Brand;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import com.laptopstore.laptopstore.support.FakeRagServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * DEMO-3A – Đồng bộ dữ liệu RAG và xác minh dữ liệu AI trả về với DB hiện hành.
 * Dịch vụ FastAPI được thay bằng FakeRagServer (không cần Python/Gemini khi chạy mvn test).
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo3Group3ATest {

    static final FakeRagServer RAG = FakeRagServer.get();

    @DynamicPropertySource
    static void ragUrl(DynamicPropertyRegistry r) {
        r.add("rag.service.url", RAG::url);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private RagIntegrationService ragIntegrationService;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductService productService;
    @Autowired private TransactionTemplate tx;

    private String suffix;
    private Brand brand;

    @BeforeEach
    void setUp() {
        RAG.reset();
        suffix = UUID.randomUUID().toString().substring(0, 8);
        brand = new Brand();
        brand.setName("BRAND_3A_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);
    }

    private Product createProduct(String code, long price, int sale, boolean active, String ram) {
        Product p = new Product();
        p.setProductCode(code + "_" + suffix);
        p.setName("Laptop " + code + " " + suffix);
        p.setModel("M-" + code + "-" + suffix);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(sale);
        p.setActive(active);
        p.setRam(ram);
        p.setCpu("Intel Core i5-12450H");
        p.setGpu("RTX 4050");
        p.setDisplay("15.6\" FHD 144Hz");
        p.setImages("/images/products/" + code + ".png,/images/products/" + code + "-2.png");
        p.setBrand(brand);
        p = productRepository.save(p);
        ProductVariant v1 = new ProductVariant(p, "Black", "512GB", 5);
        v1.setReservedStock(1);
        ProductVariant v2 = new ProductVariant(p, "Gray", "1TB", 3);
        variantRepository.save(v1);
        variantRepository.save(v2);
        return p;
    }

    // ─── Mapping: không bịa dữ liệu ──────────────────────────────────────────

    @Test
    void parseRamTakesFirstGbValueInsteadOfConcatenatingDigits() {
        assertEquals(16, RagIntegrationService.parseRamGb("16GB DDR5 5600MHz"));
        assertEquals(16, RagIntegrationService.parseRamGb("16GB (2x8GB) DDR4 3200MHz"));
        assertEquals(8, RagIntegrationService.parseRamGb("8 GB"));
        assertEquals(32, RagIntegrationService.parseRamGb("32GB LPDDR5x 7467MHz"));
        assertEquals(16, RagIntegrationService.parseRamGb("16"));
        assertNull(RagIntegrationService.parseRamGb("Không rõ"));
        assertNull(RagIntegrationService.parseRamGb(null));
        assertNull(RagIntegrationService.parseRamGb("5600MHz"));
    }

    @Test
    void parseScreenSize() {
        assertEquals(15.6, RagIntegrationService.parseScreenSize("15.6\" FHD 144Hz"));
        assertEquals(14.0, RagIntegrationService.parseScreenSize("14 inch WUXGA"));
        assertEquals(13.6, RagIntegrationService.parseScreenSize("13.6\" Liquid Retina"));
        assertNull(RagIntegrationService.parseScreenSize("FHD 144Hz"));
        assertNull(RagIntegrationService.parseScreenSize(null));
    }

    @Test
    void mapToSyncRequestUsesRealDataOnly() {
        Product p = createProduct("MAP", 30_000_000, 10, true, "16GB DDR5 5600MHz");
        ProductSyncRequest req = tx.execute(s -> ragIntegrationService.mapToSyncRequest(productRepository.findById(p.getId()).orElseThrow()));
        assertNotNull(req);
        assertEquals(16, req.getRam());
        assertEquals(27_000_000d, req.getPrice());       // giá sau giảm
        assertEquals(7, req.getStock());                 // (5-1) + 3 = tồn khả dụng
        assertEquals("512GB / 1TB", req.getStorage());
        assertNull(req.getWeight());                     // không còn mặc định 1.8kg
        assertNull(req.getOperatingSystem());            // không đoán "Windows 11"
        assertEquals(15.6, req.getScreenSize());
        assertEquals("/product/" + p.getId(), req.getUrl());
        assertEquals("/images/products/MAP.png", req.getImageUrl());
    }

    // ─── Grounding: không tin dữ liệu vector cũ ──────────────────────────────

    @Test
    void chatResponseIsGroundedAgainstCurrentDatabase() throws Exception {
        Product active = createProduct("ACT", 20_000_000, 10, true, "16GB");
        Product hidden = createProduct("HID", 15_000_000, 0, false, "8GB");
        Product deleted = createProduct("DEL", 25_000_000, 0, true, "16GB");
        productService.delete(deleted.getId());

        String chatJson = "{\"answer\":\"Gợi ý\",\"confidenceScore\":0.8,\"citations\":[],\"missingInformation\":[],"
                + "\"recommendedProducts\":["
                + "{\"id\":" + active.getId() + ",\"name\":\"Tên bịa\",\"price\":1,\"url\":\"/evil\",\"imageUrl\":\"x\",\"reason\":\"r\",\"stock\":99},"
                + "{\"id\":" + hidden.getId() + ",\"name\":\"Ẩn\",\"price\":15000000,\"url\":\"/product/" + hidden.getId() + "\",\"imageUrl\":\"\",\"reason\":\"r\"},"
                + "{\"id\":" + deleted.getId() + ",\"name\":\"Đã xóa\",\"price\":25000000,\"url\":\"\",\"imageUrl\":\"\",\"reason\":\"r\"},"
                + "{\"id\":987654321,\"name\":\"Không tồn tại\",\"price\":1000,\"url\":\"\",\"imageUrl\":\"\",\"reason\":\"r\"}"
                + "]}";
        RAG.chatHandler = body -> new FakeRagServer.Reply(200, chatJson);

        String res = mockMvc.perform(post("/api/ai/chat").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"laptop gaming\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        JsonNode json = objectMapper.readTree(res);
        JsonNode recs = json.get("recommendedProducts");
        assertEquals(1, recs.size(), "Chỉ sản phẩm đang bán mới được giữ lại");
        JsonNode r = recs.get(0);
        assertEquals(active.getId().longValue(), r.get("id").asLong());
        assertEquals(active.getName(), r.get("name").asText());
        assertEquals(18_000_000d, r.get("price").asDouble());
        assertEquals("/product/" + active.getId(), r.get("url").asText());
        assertEquals("/images/products/ACT.png", r.get("imageUrl").asText());
        assertEquals(7, r.get("availableStock").asInt());
        assertTrue(r.get("inStock").asBoolean());
        assertFalse(r.has("availableStockFromVector"), "Trường nội bộ không được trả ra client");

        String notes = json.get("missingInformation").toString();
        assertTrue(notes.contains("không còn kinh doanh"));
        assertTrue(notes.contains("Giá hiển thị đã được cập nhật"));

        // Giá vector cũ -> tự đồng bộ lại đúng sản phẩm đó
        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline && RAG.calls("POST", "/api/sync-product").stream()
                .noneMatch(c -> c.path().equals("/api/sync-product"))) {
            Thread.sleep(50);
        }
        List<FakeRagServer.Recorded> pushes = RAG.calls("POST", "/api/sync-product").stream()
                .filter(c -> c.path().equals("/api/sync-product")).toList();
        assertEquals(1, pushes.size());
        assertTrue(pushes.get(0).body().contains("\"id\":" + active.getId()));
    }

    // ─── Admin đồng bộ: không báo thành công giả ─────────────────────────────

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void adminSyncReportsFailureHonestly() throws Exception {
        createProduct("FAIL", 10_000_000, 0, true, "8GB");
        RAG.reconcileHandler = body -> new FakeRagServer.Reply(200,
                "{\"success\":false,\"upserted\":0,\"unchanged\":0,\"failedIds\":[1],\"deletedIds\":[],"
                        + "\"invalidVectorIds\":[],\"vectorCountBefore\":0,\"vectorCountAfter\":0,"
                        + "\"missingAfter\":[1],\"hashMismatchAfter\":[]}");

        mockMvc.perform(post("/admin/products/sync-rag").with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/products?syncError=true"))
                .andExpect(flash().attributeExists("errorMessage"));

        RAG.reconcileHandler = body -> new FakeRagServer.Reply(500, "{\"error\":\"boom\"}");
        mockMvc.perform(post("/admin/products/sync-rag").with(csrf()))
                .andExpect(redirectedUrl("/admin/products?syncError=true"));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void adminSyncSendsOnlyEligibleProductsAndReportsSuccess() throws Exception {
        Product active = createProduct("OK", 10_000_000, 0, true, "8GB");
        Product hidden = createProduct("HIDE", 11_000_000, 0, false, "8GB");
        RAG.reconcileHandler = body -> new FakeRagServer.Reply(200,
                "{\"success\":true,\"upserted\":1,\"unchanged\":0,\"failedIds\":[],\"deletedIds\":[" + hidden.getId() + "],"
                        + "\"invalidVectorIds\":[\"product_0\"],\"vectorCountBefore\":3,\"vectorCountAfter\":1,"
                        + "\"missingAfter\":[],\"hashMismatchAfter\":[]}");

        mockMvc.perform(post("/admin/products/sync-rag").with(csrf()))
                .andExpect(redirectedUrl("/admin/products?syncSuccess=true"))
                .andExpect(flash().attributeExists("successMessage"));

        String sent = RAG.calls("POST", "/api/sync-product/reconcile").get(0).body();
        JsonNode payload = objectMapper.readTree(sent);
        assertTrue(payload.get("deleteMissing").asBoolean());
        List<Long> ids = new java.util.ArrayList<>();
        payload.get("products").forEach(n -> ids.add(n.get("id").asLong()));
        assertTrue(ids.contains(active.getId()));
        assertFalse(ids.contains(hidden.getId()), "Sản phẩm ẩn không được gửi sang AI");
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void legacyGetSyncDoesNotWrite() throws Exception {
        mockMvc.perform(get("/admin/products/sync-rag"))
                .andExpect(redirectedUrl("/admin/products"));
        assertTrue(RAG.calls("POST", "/api/sync-product").isEmpty());
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void hidingProductRemovesItFromRag() throws Exception {
        Product p = createProduct("TOG", 10_000_000, 0, true, "8GB");
        mockMvc.perform(post("/admin/products/bulk-toggle").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[" + p.getId() + "]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updated").value(1))
                .andExpect(jsonPath("$.ragSyncFailed").value(0));
        assertEquals(1, RAG.calls("DELETE", "/api/sync-product/" + p.getId()).size());

        // Hiện lại -> đồng bộ lại
        mockMvc.perform(post("/admin/products/bulk-toggle").with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"ids\":[" + p.getId() + "]}"));
        assertTrue(RAG.calls("POST", "/api/sync-product").stream()
                .anyMatch(c -> c.path().equals("/api/sync-product") && c.body().contains("\"id\":" + p.getId())));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void syncStatusDetectsMissingOrphanAndPriceMismatch() throws Exception {
        Product p = createProduct("ST", 20_000_000, 0, true, "16GB");
        RAG.vectorIndexHandler = body -> new FakeRagServer.Reply(200,
                "{\"count\":2,\"invalidVectorIds\":[],\"items\":["
                        + "{\"productId\":" + p.getId() + ",\"name\":\"x\",\"price\":19000000,\"stock\":7},"
                        + "{\"productId\":987654320,\"name\":\"orphan\",\"price\":1,\"stock\":0}]}");
        String res = mockMvc.perform(get("/admin/products/rag-sync-status"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode json = objectMapper.readTree(res);
        assertFalse(json.get("inSync").asBoolean());
        assertTrue(json.get("orphanInVector").toString().contains("987654320"));
        assertTrue(json.get("priceMismatch").toString().contains(String.valueOf(p.getId())));
    }
}
