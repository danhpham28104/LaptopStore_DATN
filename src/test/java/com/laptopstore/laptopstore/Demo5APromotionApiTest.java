package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.config.PricingViewHelper;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.servlet.DispatcherServlet;
import org.thymeleaf.spring6.view.ThymeleafViewResolver;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** [DEMO-5A] API quản trị, API giá công khai, phân quyền và kiểm tra dữ liệu vào. */
class Demo5APromotionApiTest extends Demo5ASupport {

    private static final String BASE = "/admin/api/promotions";
    @Autowired private ObjectMapper json;
    @Autowired private ThymeleafViewResolver viewResolver;
    @Autowired private org.springframework.context.ApplicationContext ctx;

    private MvcResult admin(MockHttpServletRequestBuilder r) throws Exception {
        return mockMvc.perform(r.with(user("admin5a").roles("ADMIN")).with(csrf())).andReturn();
    }

    private static MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder r, String content) {
        return r.contentType(MediaType.APPLICATION_JSON).content(content);
    }

    private JsonNode read(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    private Map<String, Object> valid() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", "Sale cuối năm " + sfx);
        m.put("description", "Giảm giá laptop");
        m.put("discountType", "PERCENT");
        m.put("discountValue", 10);
        m.put("startAt", pricing.now().minusHours(1).withNano(0).toString());
        m.put("endAt", pricing.now().plusDays(3).withNano(0).toString());
        m.put("usageLimit", 100);
        m.put("targets", List.of(Map.of("type", "PRODUCT", "id", laptop.getId())));
        return m;
    }

    private void assertError(MvcResult r, int status, String code) throws Exception {
        assertEquals(status, r.getResponse().getStatus(), r.getResponse().getContentAsString());
        assertEquals(code, read(r).get("code").asText());
        assertFalse(read(r).get("message").asText().isBlank());
    }

    // ───────────── CRUD ─────────────

    @Test
    void h01_fullAdminFlow() throws Exception {
        MvcResult c = admin(body(post(BASE), json.writeValueAsString(valid())));
        assertEquals(201, c.getResponse().getStatus(), c.getResponse().getContentAsString());
        JsonNode v = read(c);
        long id = v.get("id").asLong();
        assertEquals("DRAFT", v.get("effectiveStatus").asText());
        assertEquals("admin5a", v.get("createdBy").asText());
        assertEquals(laptop.getName(), v.get("targets").get(0).get("name").asText());
        assertEquals("Asia/Ho_Chi_Minh", v.get("timezone").asText());

        Map<String, Object> upd = valid();
        upd.put("discountValue", "12.5");
        upd.put("version", v.get("version").asLong());
        JsonNode u = read(admin(body(put(BASE + "/" + id), json.writeValueAsString(upd))));
        assertEquals(12.5, u.get("discountValue").asDouble());
        assertError(admin(body(put(BASE + "/" + id), json.writeValueAsString(upd))), 409, "STALE_VERSION");

        assertEquals("ACTIVE", read(admin(post(BASE + "/" + id + "/activate"))).get("effectiveStatus").asText());
        money("17500000", priceOf(laptop));
        upd.put("version", read(admin(get(BASE + "/" + id))).get("version").asLong());
        assertError(admin(body(put(BASE + "/" + id), json.writeValueAsString(upd))), 409, "CAMPAIGN_ACTIVE");

        Order o = orderService.createOrderInstant(buyer, laptop, laptopVariant, 2, "A", "B", "0901234567", PaymentMethod.COD, null);
        JsonNode usage = read(admin(get(BASE + "/" + id + "/usage")));
        assertEquals(1, usage.get("usedCount").asInt());
        assertEquals(99, usage.get("remainingUses").asInt());
        assertEquals(2, usage.get("units").asInt());
        assertEquals(5_000_000, usage.get("discountGiven").asLong());
        assertEquals(o.getId(), usage.get("rows").get(0).get("orderId").asLong());

        assertEquals(1, read(admin(get(BASE + "/" + id + "/preview"))).get("applicableProducts").asInt());
        assertTrue(read(admin(get(BASE + "/" + id + "/conflicts"))).isEmpty());
        JsonNode list = read(admin(get(BASE).param("q", sfx).param("status", "ACTIVE")));
        assertEquals(1, list.get("totalItems").asInt());
        assertEquals(id, list.get("items").get(0).get("id").asLong());
        assertEquals(0, read(admin(get(BASE).param("q", sfx).param("status", "DRAFT"))).get("totalItems").asInt());

        assertEquals("PAUSED", read(admin(post(BASE + "/" + id + "/pause"))).get("effectiveStatus").asText());
    }

    @Test
    void h02_clientCannotSetServerManagedFields() throws Exception {
        Map<String, Object> m = valid();
        m.put("status", "ACTIVE");
        m.put("usedCount", 999);
        m.put("createdBy", "hacker");
        m.put("id", 1);
        JsonNode v = read(admin(body(post(BASE), json.writeValueAsString(m))));
        assertEquals("DRAFT", v.get("status").asText());
        assertEquals(0, v.get("usedCount").asInt());
        assertEquals("admin5a", v.get("createdBy").asText());
    }

    // ───────────── phân quyền ─────────────

    @ParameterizedTest
    @ValueSource(strings = {"USER", "SALE", "WAREHOUSE"})
    void h03_onlyAdminMayReadOrManagePromotions(String role) throws Exception {
        PromotionView v = running("PERCENT", "10", null, productTarget(laptop));
        String b = json.writeValueAsString(valid());
        for (MockHttpServletRequestBuilder r : List.of(get(BASE), get(BASE + "/" + v.id()), body(post(BASE), b),
                body(put(BASE + "/" + v.id()), b), post(BASE + "/" + v.id() + "/activate"), post(BASE + "/" + v.id() + "/pause"),
                get(BASE + "/" + v.id() + "/usage"), get(BASE + "/" + v.id() + "/preview"), get(BASE + "/" + v.id() + "/conflicts"),
                get("/admin/promotions"))) {
            assertEquals(403, mockMvc.perform(r.with(user("x").roles(role)).with(csrf())).andReturn().getResponse().getStatus());
        }
        assertEquals("ACTIVE", campaign(v.id()).getStatus().name());
    }

    @Test
    void h04_anonymousAndMissingCsrfAreRefused() throws Exception {
        long before = campaignRepository.count();
        int anon = mockMvc.perform(body(post(BASE), json.writeValueAsString(valid())).with(csrf())).andReturn().getResponse().getStatus();
        assertTrue(anon == 302 || anon == 401 || anon == 403, "ẩn danh: " + anon);
        assertEquals(403, mockMvc.perform(body(post(BASE), json.writeValueAsString(valid()))
                .with(user("a").roles("ADMIN"))).andReturn().getResponse().getStatus(), "thiếu CSRF");
        assertEquals(before, campaignRepository.count());
    }

    // ───────────── dữ liệu sai ─────────────

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "name          | \"\"",
            "name          | \"   \"",
            "discountType  | \"BOGO\"",
            "discountType  | null",
            "discountValue | 0",
            "discountValue | -5",
            "discountValue | 90.01",
            "discountValue | 10.123",
            "discountValue | null",
            "discountValue | 1e400",
            "discountValue | 1e-400",
            "startAt       | null",
            "startAt       | \"1999-12-31T00:00:00\"",
            "endAt         | \"2001-01-01T00:00:00\"",
            "endAt         | \"+99999-01-01T00:00:00\"",
            "priority      | -1",
            "usageLimit    | 0",
            "usageLimit    | 1000001",
            "targets       | []",
            "targets       | null",
            "targets       | [null]",
            "targets       | [{\"type\":\"VARIANT\",\"id\":1}]",
            "targets       | [{\"type\":\"PRODUCT\"}]",
            "targets       | [{\"type\":\"PRODUCT\",\"id\":-1}]"
    })
    void h05_invalidFieldIsReportedByName(String field, String rawJson) throws Exception {
        com.fasterxml.jackson.databind.node.ObjectNode n = json.valueToTree(valid());
        String marker = "\"__X__\"";
        n.put(field, "__X__");
        MvcResult r = admin(body(post(BASE), n.toString().replace(marker, rawJson)));
        assertError(r, 400, "VALIDATION_FAILED");
        assertTrue(read(r).get("fieldErrors").has(field), read(r).toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "[]", "\"x\"", "", "{\"startAt\":\"hôm nay\"}", "{\"discountValue\":\"mười\"}", "{\"targets\":5}",
            "{\"usageLimit\":99999999999}"})
    void h06_malformedJsonIs400(String content) throws Exception {
        assertError(admin(body(post(BASE), content)), 400, "MALFORMED_JSON");
    }

    /** [hardening R7] Không được ÂM THẦM hiểu khác điều Admin gửi: giờ UTC thành giờ Việt Nam, 1.9 lượt thành 1 lượt. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "startAt    | \"2026-12-20T01:00:00Z\"",
            "startAt    | \"2026-12-20T01:00:00.000Z\"",
            "endAt      | \"2099-12-20T01:00:00+07:00\"",
            "endAt      | \"2099-12-20T01:00:00[Asia/Ho_Chi_Minh]\"",
            "endAt      | [2099,12,20,1,0]",
            "endAt      | 4102444800000",
            "usageLimit | 1.9",
            "usageLimit | 1.0",
            "usageLimit | \"1.9\"",
            "usageLimit | true",
            "priority   | 2.5",
            "version    | 0.9",
            "targets    | [{\"type\":\"PRODUCT\",\"id\":1.7}]"
    })
    void h10_ambiguousTypesAreRejectedNotCoerced(String field, String rawJson) throws Exception {
        com.fasterxml.jackson.databind.node.ObjectNode n = json.valueToTree(valid());
        n.put(field, "__X__");
        long before = campaignRepository.count();
        assertError(admin(body(post(BASE), n.toString().replace("\"__X__\"", rawJson))), 400, "MALFORMED_JSON");
        assertEquals(before, campaignRepository.count());
    }

    @Test
    void h11_normalInputStillAccepted() throws Exception {
        Map<String, Object> m = valid();
        m.put("startAt", "2026-12-20T08:00");           // <input type="datetime-local">
        m.put("endAt", "2099-12-20T08:00:00");
        m.put("usageLimit", "50");
        m.put("priority", "");
        MvcResult r = admin(body(post(BASE), json.writeValueAsString(m)));
        assertEquals(201, r.getResponse().getStatus(), r.getResponse().getContentAsString());
        assertEquals(50, read(r).get("usageLimit").asInt());
        assertTrue(read(r).get("startAt").asText().startsWith("2026-12-20T08:00"));
    }

    @Test
    void h12_usagePageNeverOverflows() throws Exception {
        PromotionView v = running("PERCENT", "10", null, productTarget(laptop));
        for (String page : List.of("99999999", "2147483647", "-2147483648")) {
            MvcResult r = admin(get(BASE + "/" + v.id() + "/usage").param("page", page));
            assertEquals(200, r.getResponse().getStatus(), page);
            assertEquals(0, read(r).get("rows").size());
        }
    }

    @Test
    void h07_badPathsAndMethodsNeverReturn500() throws Exception {
        assertError(admin(get(BASE + "/abc")), 400, "INVALID_PARAMETER");
        assertError(admin(get(BASE).param("status", "XYZ")), 400, "INVALID_PARAMETER");
        assertError(admin(get(BASE).param("page", "x")), 400, "INVALID_PARAMETER");
        assertError(admin(get(BASE + "/999999999")), 404, "NOT_FOUND");
        assertError(admin(post(BASE + "/999999999/activate")), 404, "NOT_FOUND");
        assertEquals(200, admin(get(BASE).param("page", "-5").param("size", "100000")).getResponse().getStatus());
        assertEquals(200, admin(get(BASE).param("page", "2147483647")).getResponse().getStatus());
        assertEquals(415, admin(post(BASE).contentType(MediaType.TEXT_PLAIN).content("x")).getResponse().getStatus());
        assertEquals(405, admin(delete(BASE + "/1")).getResponse().getStatus(), "không có thao tác xóa");
        Map<String, Object> noVersion = valid();
        PromotionView v = promotions.create(request("PERCENT", "10", null, 0, null, productTarget(laptop)), "a");
        assertError(admin(body(put(BASE + "/" + v.id()), json.writeValueAsString(noVersion))), 400, "VALIDATION_FAILED");
    }

    // ───────────── API công khai ─────────────

    private MvcResult publicPrice(Object id) throws Exception {
        return mockMvc.perform(get("/api/pricing/products/" + id)).andReturn();
    }

    @Test
    void h08_publicPriceIsAvailableToAnonymousAndLeaksNothingInternal() throws Exception {
        PromotionView v = running("PERCENT", "10", 987_654, productTarget(laptop));
        PromotionView secret = promotions.create(request("PERCENT", "80", null, 0, null, productTarget(laptop)), "boss");
        MvcResult r = publicPrice(laptop.getId());
        assertEquals(200, r.getResponse().getStatus());
        JsonNode n = read(r);
        money("20000000", n.get("regularPrice").decimalValue());
        money("18000000", n.get("effectivePrice").decimalValue());
        money("2000000", n.get("savings").decimalValue());
        assertEquals(10, n.get("savingsPercent").asInt());
        assertEquals("PROMOTION", n.get("priceSource").asText());
        assertEquals(v.name(), n.get("promotion").get("name").asText());
        assertTrue(n.get("promotion").get("secondsRemaining").asLong() > 0);
        Set<String> fields = new TreeSet<>();
        n.fieldNames().forEachRemaining(fields::add);
        n.get("promotion").fieldNames().forEachRemaining(fields::add);
        assertEquals(new TreeSet<>(Set.of("productId", "listPrice", "regularPrice", "effectivePrice", "savings", "savingsPercent",
                "priceSource", "promotion", "asOf", "timezone", "name", "description", "endsAt", "secondsRemaining")), fields,
                "Danh sách trắng: thêm trường mới phải được xem xét rò rỉ");
        String raw = r.getResponse().getContentAsString();
        for (String leak : List.of("12000000", "987654", secret.name(), "boss")) assertFalse(raw.contains(leak), leak);
    }

    @Test
    void h09_publicPriceOfHiddenOrInvalidProductIs4xx() throws Exception {
        Product hidden = newProduct("HID", 1_000_000, 0, null, 1);
        hidden.setActive(false);
        productRepository.save(hidden);
        assertEquals(404, publicPrice(hidden.getId()).getResponse().getStatus());
        assertEquals(404, publicPrice(-1).getResponse().getStatus());
        assertEquals(400, publicPrice("abc").getResponse().getStatus());
        MvcResult many = mockMvc.perform(get("/api/pricing/products").param("ids", hidden.getId() + "," + laptop.getId() + "," + laptop.getId())).andReturn();
        assertEquals(1, read(many).size());
        assertEquals(400, mockMvc.perform(get("/api/pricing/products").param("ids", "1,x")).andReturn().getResponse().getStatus());
        assertEquals(400, mockMvc.perform(get("/api/pricing/products")).andReturn().getResponse().getStatus());
        String tooMany = java.util.stream.IntStream.rangeClosed(1, 61).mapToObj(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        assertEquals(400, mockMvc.perform(get("/api/pricing/products").param("ids", tooMany)).andReturn().getResponse().getStatus());
        assertEquals(405, mockMvc.perform(post("/api/pricing/products/" + laptop.getId())).andReturn().getResponse().getStatus(), "chỉ đọc");
    }

    // ───────────── hợp đồng cho giao diện DEMO-5C ─────────────

    @Test
    void h10_templatesCanReadQuotesThroughThePricingBean() throws Exception {
        PromotionView v = running("PERCENT", "10", null, categoryTarget(category));
        Product other = newProduct("OTH", 5_000_000, 10, null, 1);
        MockHttpServletRequest req = new MockHttpServletRequest(new MockServletContext());
        req.setAttribute(DispatcherServlet.WEB_APPLICATION_CONTEXT_ATTRIBUTE, ctx);
        MockHttpServletResponse resp = new MockHttpServletResponse();
        Map<String, Object> model = new HashMap<>();
        model.put("products", List.of(laptop, other));
        viewResolver.resolveViewName("test/pricing_probe", Locale.ROOT).render(model, req, resp);
        String html = resp.getContentAsString();
        assertTrue(html.contains(laptop.getId() + "|20000000|18000000|true|" + v.name()), html);
        assertTrue(html.contains(other.getId() + "|4500000.00|4500000.00|false|;"), html);
        assertNotNull(ctx.getBean("pricing", PricingViewHelper.class));
    }

    @Test
    void h11_buyNowPageExposesQuoteForDisplay() throws Exception {
        running("PERCENT", "10", null, productTarget(laptop));
        MvcResult r = mockMvc.perform(get("/checkout/buy-now").param("productId", laptop.getId().toString())
                .with(user(buyer.getUsername()).roles("USER"))).andReturn();
        assertEquals(200, r.getResponse().getStatus());
        assertNotNull(r.getModelAndView().getModel().get("priceQuote"));
        assertTrue(r.getResponse().getContentAsString().contains("18.000.000"), "Trang Mua ngay hiện đúng giá sẽ trả");
    }
}
