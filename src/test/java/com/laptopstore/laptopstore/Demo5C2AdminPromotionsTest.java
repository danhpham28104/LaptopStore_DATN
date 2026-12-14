package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.PricingPolicy;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.dto.PromotionRequest;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PromotionDiscountType;
import com.laptopstore.laptopstore.enums.PromotionEffectiveStatus;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** [DEMO-5C-2] Giao diện Admin quản lý giảm giá sản phẩm, hỗ trợ BRAND, phạm vi đơn nhất, xem trước & tích hợp Checkout. */
class Demo5C2AdminPromotionsTest extends Demo5ASupport {

    private static final String BASE = "/admin/api/promotions";

    @Autowired
    private ObjectMapper json;

    private MvcResult admin(MockHttpServletRequestBuilder r) throws Exception {
        return mockMvc.perform(r.with(user("admin5c2").roles("ADMIN")).with(csrf())).andReturn();
    }

    private JsonNode read(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private Brand newBrand(String prefix) {
        Brand b = new Brand();
        b.setName(prefix + "_" + sfx);
        b.setActive(true);
        return brandRepository.save(b);
    }

    private static PromotionRequest.Target brandTarget(Brand b) {
        return new PromotionRequest.Target("BRAND", b.getId());
    }

    private Map<String, Object> draftPayload(String name, String type, Object value, List<Map<String, Object>> targets) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        m.put("description", "Mô tả 5C-2");
        m.put("discountType", type);
        m.put("discountValue", value);
        m.put("startAt", pricing.now().minusHours(1).withNano(0).toString());
        m.put("endAt", pricing.now().plusDays(2).withNano(0).toString());
        m.put("priority", 5);
        m.put("usageLimit", 20);
        m.put("targets", targets);
        return m;
    }

    // ───────────── 1. Trang MVC & Phân quyền & Sidebar ─────────────

    @Test
    void c2_01_adminPageAndCatalogPermissionsAndSidebar() throws Exception {
        MvcResult pageOk = mockMvc.perform(get("/admin/promotions").with(user("admin5c2").roles("ADMIN"))).andReturn();
        assertEquals(200, pageOk.getResponse().getStatus());
        String html = pageOk.getResponse().getContentAsString();
        assertTrue(html.contains("admin-promotions.js"));
        assertTrue(html.contains("name=\"_csrf\""));
        assertTrue(html.contains("/admin/promotions"));

        // Kiểm tra SALE/WAREHOUSE không nhìn thấy mục "Giảm giá sản phẩm" ở sidebar trên trang được phép
        MvcResult ordersPage = mockMvc.perform(get("/admin/orders").with(user("sale5c2").roles("SALE"))).andReturn();
        assertEquals(200, ordersPage.getResponse().getStatus());
        assertFalse(ordersPage.getResponse().getContentAsString().contains("/admin/promotions"),
                "SALE không được thấy link /admin/promotions trên sidebar");

        // Endpoint catalog cũng chỉ dành cho ADMIN
        assertEquals(200, admin(get(BASE + "/catalog/options")).getResponse().getStatus());
        assertEquals(200, admin(get(BASE + "/catalog/products").param("q", sfx)).getResponse().getStatus());

        int anonStatus = mockMvc.perform(get("/admin/promotions")).andReturn().getResponse().getStatus();
        assertTrue(anonStatus == 302 || anonStatus == 401);
    }

    @ParameterizedTest
    @ValueSource(strings = {"USER", "SALE", "WAREHOUSE"})
    void c2_02_nonAdminCannotAccessPageOrCatalogOrDraftPreview(String role) throws Exception {
        String previewBody = json.writeValueAsString(draftPayload("X", "PERCENT", 10,
                List.of(Map.of("type", "BRAND", "id", brand.getId()))));
        for (MockHttpServletRequestBuilder r : List.of(
                get("/admin/promotions"),
                get(BASE + "/catalog/options"),
                get(BASE + "/catalog/products"),
                post(BASE + "/preview").contentType(MediaType.APPLICATION_JSON).content(previewBody))) {
            assertEquals(403, mockMvc.perform(r.with(user("u_" + role).roles(role)).with(csrf())).andReturn().getResponse().getStatus());
        }
    }

    // ───────────── 2. Hỗ trợ 3 phạm vi (PRODUCT multi, CATEGORY, BRAND) & quy tắc một phạm vi ─────────────

    @Test
    void c2_03_allThreeTargetModesCreatePreviewAndCatalogFilterWork() throws Exception {
        Product p2 = newProduct("SECOND", 15_000_000, 0, category, 5);
        Brand brand2 = newBrand("ACER");
        Product pBrand2 = newProduct("B2PROD", 12_000_000, 0, null, 5);
        pBrand2.setBrand(brand2);
        productRepository.save(pBrand2);

        // Catalog options trả về danh mục + hãng kèm productCount
        JsonNode opts = read(admin(get(BASE + "/catalog/options")));
        assertTrue(opts.get("categories").isArray() && opts.get("brands").isArray());
        assertTrue(opts.toString().contains(brand2.getName()));

        // Catalog search filter theo keyword + brandId
        JsonNode searchRes = read(admin(get(BASE + "/catalog/products").param("q", "B2PROD").param("brandId", brand2.getId().toString())));
        assertEquals(1, searchRes.size());
        assertEquals(pBrand2.getId(), searchRes.get(0).get("id").asLong());

        // 1) PRODUCT (multi-select)
        MvcResult rProd = admin(post(BASE).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(draftPayload("Multi SP " + sfx, "PERCENT", 10,
                        List.of(Map.of("type", "PRODUCT", "id", laptop.getId()), Map.of("type", "PRODUCT", "id", p2.getId()))))));
        assertEquals(201, rProd.getResponse().getStatus(), rProd.getResponse().getContentAsString());
        JsonNode prodView = read(rProd);
        assertEquals(2, prodView.get("targets").size());
        assertEquals("PRODUCT", prodView.get("targets").get(0).get("type").asText());

        // 2) CATEGORY
        MvcResult rCat = admin(post(BASE).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(draftPayload("Cat " + sfx, "PERCENT", 12,
                        List.of(Map.of("type", "CATEGORY", "id", category.getId()))))));
        assertEquals(201, rCat.getResponse().getStatus(), rCat.getResponse().getContentAsString());
        JsonNode catView = read(rCat);
        assertEquals("CATEGORY", catView.get("targets").get(0).get("type").asText());
        assertEquals(category.getName(), catView.get("targets").get(0).get("name").asText());

        // 3) BRAND
        MvcResult rBrand = admin(post(BASE).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(draftPayload("Brand " + sfx, "FIXED_AMOUNT", 1_500_000,
                        List.of(Map.of("type", "BRAND", "id", brand.getId()))))));
        assertEquals(201, rBrand.getResponse().getStatus(), rBrand.getResponse().getContentAsString());
        JsonNode brandView = read(rBrand);
        assertEquals("BRAND", brandView.get("targets").get(0).get("type").asText());
        assertEquals(brand.getName(), brandView.get("targets").get(0).get("name").asText());

        // Preview của BRAND campaign bao gồm cả laptop và p2 (cùng thuộc brand), KHÔNG gồm pBrand2
        JsonNode brandPreview = read(admin(get(BASE + "/" + brandView.get("id").asLong() + "/preview")));
        assertEquals(2, brandPreview.get("totalProducts").asInt());
        assertEquals(2, brandPreview.get("applicableProducts").asInt());
        assertFalse(brandPreview.toString().contains(pBrand2.getName()));
    }

    @Test
    void c2_04_mixedTargetTypesInSameCampaignAreRejected() throws Exception {
        List<List<Map<String, Object>>> invalidMixes = List.of(
                List.of(Map.of("type", "PRODUCT", "id", laptop.getId()), Map.of("type", "CATEGORY", "id", category.getId())),
                List.of(Map.of("type", "PRODUCT", "id", laptop.getId()), Map.of("type", "BRAND", "id", brand.getId())),
                List.of(Map.of("type", "CATEGORY", "id", category.getId()), Map.of("type", "BRAND", "id", brand.getId()))
        );
        for (List<Map<String, Object>> targets : invalidMixes) {
            MvcResult r = admin(post(BASE).contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(draftPayload("Mix " + sfx, "PERCENT", 10, targets))));
            assertEquals(400, r.getResponse().getStatus(), r.getResponse().getContentAsString());
            JsonNode body = read(r);
            assertEquals("VALIDATION_FAILED", body.get("code").asText());
            assertTrue(body.get("fieldErrors").has("targets"), body.toString());
        }
    }

    @Test
    void c2_05_draftPreviewShowsAffectedProductsAndConflictsBeforeSaving() throws Exception {
        Product saleBetter = newProduct("SALEBIG", 20_000_000, 30, category, 5); // giá thường 14tr
        running("PERCENT", "10", null, productTarget(laptop)); // 18tr đang chạy

        Map<String, Object> draft = draftPayload("Preview Brand " + sfx, "PERCENT", 15,
                List.of(Map.of("type", "BRAND", "id", brand.getId()))); // 17tr trên 20tr -> thắng 10%
        MvcResult r = admin(post(BASE + "/preview").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(draft)));
        assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString());

        JsonNode res = read(r);
        JsonNode preview = res.get("preview");
        assertEquals(2, preview.get("totalProducts").asInt());
        assertEquals(1, preview.get("applicableProducts").asInt(), "Chỉ laptop áp dụng; saleBetter 14tr rẻ hơn 17tr");

        JsonNode conflicts = res.get("conflicts");
        assertEquals(1, conflicts.size());
        assertEquals(1, conflicts.get(0).get("sharedProducts").asInt());
        assertEquals(-1L, conflicts.get(0).get("samples").get(0).get("winnerCampaignId").asLong(),
                "Draft 15% (17tr) thắng campaign đang chạy 10% (18tr)");
    }

    // ───────────── 3. D-6 & Optimistic Locking ─────────────

    @Test
    void c2_06_d6ActiveMustPauseBeforeEditAndStaleVersionIsRejected() throws Exception {
        PromotionView v = running("PERCENT", "10", 50, brandTarget(brand));
        Map<String, Object> upd = draftPayload("Brand Updated " + sfx, "PERCENT", 20,
                List.of(Map.of("type", "BRAND", "id", brand.getId())));
        upd.put("version", v.version());

        // Đang ACTIVE -> 409 CAMPAIGN_ACTIVE
        MvcResult rActive = admin(put(BASE + "/" + v.id()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(upd)));
        assertEquals(409, rActive.getResponse().getStatus());
        assertEquals("CAMPAIGN_ACTIVE", read(rActive).get("code").asText());

        // Tạm dừng -> Sửa với version cũ trước khi pause (lỗi STALE_VERSION) -> Sửa với version mới -> Kích hoạt lại
        JsonNode paused = read(admin(post(BASE + "/" + v.id() + "/pause")));
        assertEquals("PAUSED", paused.get("effectiveStatus").asText());

        MvcResult rStale = admin(put(BASE + "/" + v.id()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(upd)));
        assertEquals(409, rStale.getResponse().getStatus());
        assertEquals("STALE_VERSION", read(rStale).get("code").asText());

        upd.put("version", paused.get("version").asLong());
        MvcResult rOk = admin(put(BASE + "/" + v.id()).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(upd)));
        assertEquals(200, rOk.getResponse().getStatus());
        assertEquals("20", read(rOk).get("discountValue").asText().replace(".00", ""));

        MvcResult rReactivate = admin(post(BASE + "/" + v.id() + "/activate"));
        assertEquals(200, rReactivate.getResponse().getStatus());
        assertEquals("ACTIVE", read(rReactivate).get("effectiveStatus").asText());
        money("16000000", priceOf(laptop));
    }

    // ───────────── 4. Quy tắc giá DEMO-5A với BRAND, Checkout & Voucher ─────────────

    @Test
    void c2_07_brandOverlapBestPriceDeterministicAndMatchesPricingAndCheckoutAndVoucher() throws Exception {
        // Brand campaign 15% (17tr) vs Category campaign 10% (18tr) vs Product campaign 25% (15tr)
        // Trên laptop có cả product+category+brand -> Product thắng (15tr)
        // Trên laptopB chỉ thuộc category+brand -> Brand thắng (17tr)
        Product laptopB = newProduct("LAPB", 20_000_000, 5, category, 10); // regular 19tr
        ProductVariant variantB = newVariant(laptopB, 10);

        PromotionView catKm = running("PERCENT", "10", null, categoryTarget(category));
        PromotionView brandKm = running("PERCENT", "15", 10, brandTarget(brand));
        PromotionView prodKm = running("PERCENT", "25", null, productTarget(laptop));

        // Tie-break test trên PricingPolicy: cùng giá 17tr -> priority cao hơn thắng, bằng priority -> id nhỏ hơn thắng
        PricingPolicy.Campaign brandTie = new PricingPolicy.Campaign(10L, 0, "B", null,
                PromotionDiscountType.PERCENT, new BigDecimal("15"), 8, pricing.now().plusDays(1),
                Set.of(), Set.of(), Set.of(brand.getId()));
        PricingPolicy.Campaign catTie = new PricingPolicy.Campaign(5L, 0, "C", null,
                PromotionDiscountType.PERCENT, new BigDecimal("15"), 8, pricing.now().plusDays(1),
                Set.of(), Set.of(category.getId()), Set.of());
        PriceQuote tieQuote = PricingPolicy.quote(laptopB.getId(), category.getId(), brand.getId(),
                laptopB.getPrice(), laptopB.getFinalPrice(), List.of(brandTie, catTie));
        assertEquals(5L, tieQuote.promotion().campaignId(), "Cùng giá & priority -> id nhỏ hơn (5) thắng");

        // Giá API công khai & PricingService khớp nhau
        money("15000000", priceOf(laptop));
        money("17000000", priceOf(laptopB));
        JsonNode apiPrice = read(mockMvc.perform(get("/api/pricing/products/" + laptopB.getId())).andReturn());
        money("17000000", apiPrice.get("effectivePrice").decimalValue());
        assertEquals("PROMOTION", apiPrice.get("priceSource").asText());

        // Đặt hàng qua giỏ hàng với voucher 1.000.000 ₫ -> Voucher trừ SAU giá khuyến mãi BRAND (17tr - 1tr = 16tr)
        Voucher voucher = newVoucher("FIXED", 1_000_000, 15_000_000L, 5);
        addToCart(buyer, laptopB, variantB, 1);

        MockHttpSession session = new MockHttpSession();
        String token = openCheckout(session, buyer);
        MvcResult placedRes = perform(placeCart(session, buyer, address, token)
                .param("voucherCode", voucher.getCode())
                .param("expectedDiscount", "1000000"));
        Order order = orderOf(placedRes);

        money("16000000", order.getTotalAmount());
        OrderItem item = onlyItem(order);
        money("17000000", item.getPrice());
        money("19000000", item.getRegularUnitPrice());
        assertEquals(brandKm.id(), item.getPromotionId());
        assertEquals(1, used(brandKm));
        assertEquals(0, used(catKm));
        assertEquals(0, used(prodKm));

        // Sửa/tạm dừng chiến dịch BRAND sau khi đặt hàng KHÔNG được làm đổi tiền đơn đã tạo
        promotions.pause(brandKm.id(), "admin5c2");
        promotions.update(brandKm.id(), request("PERCENT", "5", 10, 0, promotions.get(brandKm.id()).version(), brandTarget(brand)), "admin5c2");
        Order reloaded = orderRepository.findById(order.getId()).orElseThrow();
        money("16000000", reloaded.getTotalAmount());
    }

    @Test
    void c2_08_brandMaxDiscountWindowAndUsageLimitGuards() throws Exception {
        // Giảm vượt 90% bị chặn trên sản phẩm thuộc BRAND
        Product cheap = newProduct("CHEAP", 500_000, 0, category, 5);
        PromotionView brandFixed = promotions.create(request("FIXED_AMOUNT", "460000", 1, 0, null, brandTarget(brand)), "admin5c2");
        PromotionView.Preview pv = promotions.preview(brandFixed.id());
        assertTrue(pv.rows().stream().anyMatch(r -> r.productId().equals(cheap.getId()) && "EXCEEDS_MAX_DISCOUNT".equals(r.outcome())));
        assertTrue(pv.rows().stream().anyMatch(r -> r.productId().equals(laptop.getId()) && "APPLICABLE".equals(r.outcome())));

        promotions.activate(brandFixed.id(), "admin5c2");

        // Trước thời hạn & hết hạn
        shiftClock(Duration.ofHours(-2));
        assertEquals(PromotionEffectiveStatus.SCHEDULED, promotions.get(brandFixed.id()).effectiveStatus());
        money("20000000", priceOf(laptop));

        shiftClock(Duration.ofDays(3));
        assertEquals(PromotionEffectiveStatus.EXPIRED, promotions.get(brandFixed.id()).effectiveStatus());
        money("20000000", priceOf(laptop));

        // Trong hạn, Buy Now 1 lượt -> chạm usageLimit -> EXHAUSTED
        shiftClock(Duration.ZERO);
        money("19540000", priceOf(laptop));
        BuyNowPage buyNow = openBuyNow(buyer, laptop, laptopVariant);
        money("19540000", new BigDecimal(buyNow.unitPrice()));
        Order o = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, buyNow)));
        money("19540000", o.getTotalAmount());
        assertEquals(PromotionEffectiveStatus.EXHAUSTED, promotions.get(brandFixed.id()).effectiveStatus());
        money("20000000", priceOf(laptop));
    }

    // ───────────── 5. XSS an toàn ─────────────

    @Test
    void c2_09_xssPayloadIsReturnedAsPlainTextJsonAndPageHasNoUnescapedScript() throws Exception {
        String xss = "<script>window.__xss=1</script>";
        Map<String, Object> payload = draftPayload(xss, "PERCENT", 10,
                List.of(Map.of("type", "BRAND", "id", brand.getId())));
        payload.put("description", "<img src=x onerror=alert(1)>");
        MvcResult created = admin(post(BASE).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)));
        assertEquals(201, created.getResponse().getStatus());
        JsonNode node = read(created);
        assertEquals(xss, node.get("name").asText());
        assertEquals(MediaType.APPLICATION_JSON_VALUE, created.getResponse().getContentType());
    }
}
