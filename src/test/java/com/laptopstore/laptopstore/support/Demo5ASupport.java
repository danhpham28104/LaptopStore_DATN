package com.laptopstore.laptopstore.support;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.dto.PromotionRequest;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** [DEMO-5A] Dữ liệu và thao tác HTTP dùng chung. Mọi dữ liệu mang hậu tố ngẫu nhiên, campaign chỉ nhắm sản phẩm của chính test. */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class Demo5ASupport {

    @Autowired protected MockMvc mockMvc;
    @Autowired protected PricingService pricing;
    @Autowired protected PromotionCampaignService promotions;
    @Autowired protected PromotionCampaignRepository campaignRepository;
    @Autowired protected PromotionUsageRepository usageRepository;
    @Autowired protected CartService cartService;
    @Autowired protected OrderService orderService;
    @Autowired protected UserRepository userRepository;
    @Autowired protected RoleRepository roleRepository;
    @Autowired protected BrandRepository brandRepository;
    @Autowired protected CategoryRepository categoryRepository;
    @Autowired protected ProductRepository productRepository;
    @Autowired protected ProductVariantRepository variantRepository;
    @Autowired protected AddressRepository addressRepository;
    @Autowired protected OrderRepository orderRepository;
    @Autowired protected OrderItemRepository orderItemRepository;
    @Autowired protected PaymentRepository paymentRepository;
    @Autowired protected VoucherRepository voucherRepository;
    @Autowired protected VoucherUsageRepository voucherUsageRepository;
    @Autowired protected StockLogRepository stockLogRepository;
    @Autowired protected CartRepository cartRepository;
    @Autowired protected CartItemRepository cartItemRepository;
    @Autowired protected TransactionTemplate tx;

    protected String sfx;
    protected Category category;
    protected Brand brand;
    protected User buyer;
    protected Address address;
    /** 20.000.000, không giảm sẵn, thuộc {@link #category}, có biến thể. */
    protected Product laptop;
    protected ProductVariant laptopVariant;

    @BeforeEach
    void baseSetUp() {
        sfx = UUID.randomUUID().toString().substring(0, 8);
        Brand b = new Brand();
        b.setName("B5A_" + sfx);
        b.setActive(true);
        brand = brandRepository.save(b);
        category = newCategory("CAT");
        buyer = newUser("buyer");
        address = newAddress(buyer);
        laptop = newProduct("LAP", 20_000_000, 0, category, 50);
        laptopVariant = newVariant(laptop, 50);
    }

    @AfterEach
    void baseTearDown() {
        pricing.setClockForTest(null);
    }

    // ───────────── dữ liệu ─────────────

    protected Category newCategory(String code) {
        return categoryRepository.save(new Category(null, "DM " + code + " " + sfx, "dm-" + code.toLowerCase() + "-" + sfx));
    }

    protected User newUser(String prefix) {
        Role role = roleRepository.findByName("ROLE_USER").orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        User u = new User();
        u.setUsername(prefix + "_" + UUID.randomUUID().toString().substring(0, 12));
        u.setEmail(u.getUsername() + "@test.local");
        u.setFullName("Khach 5A");
        u.setPhone("0901234567");
        u.setPassword("{noop}x");
        u.setEnabled(true);
        u.setRoles(Set.of(role));
        return userRepository.save(u);
    }

    protected Address newAddress(User owner) {
        Address a = new Address();
        a.setFullName("Khach 5A");
        a.setPhone("0901234567");
        a.setAddressLine("1 Le Loi");
        a.setWard("P1");
        a.setDistrict("Q1");
        a.setCity("HCM");
        a.setUser(owner);
        return addressRepository.save(a);
    }

    protected Product newProduct(String code, long price, int salePercent, Category c, int stock) {
        Product p = new Product();
        p.setProductCode("P5A_" + code + "_" + sfx);
        p.setName("SP 5A " + code + " " + sfx);
        p.setModel("P5A-" + code + "-" + sfx);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(salePercent);
        p.setStock(stock);
        p.setReservedStock(0);
        p.setImportPrice(new BigDecimal("12000000"));
        p.setActive(true);
        p.setBrand(brand);
        p.setCategory(c);
        return productRepository.save(p);
    }

    protected ProductVariant newVariant(Product p, int stock) {
        ProductVariant v = new ProductVariant(p, "Black", "512GB", stock);
        v.setReservedStock(0);
        return variantRepository.save(v);
    }

    protected Voucher newVoucher(String type, long value, Long minOrder, int qty) {
        Voucher v = new Voucher();
        v.setCode("V5A_" + sfx);
        v.setDiscountType(type);
        v.setDiscountValue(BigDecimal.valueOf(value));
        v.setMinOrderValue(minOrder == null ? null : BigDecimal.valueOf(minOrder));
        v.setQuantity(qty);
        v.setStartDate(LocalDateTime.now().minusDays(1));
        v.setEndDate(LocalDateTime.now().plusDays(5));
        v.setActive(true);
        return voucherRepository.save(v);
    }

    protected static PromotionRequest.Target productTarget(Product p) { return new PromotionRequest.Target("PRODUCT", p.getId()); }
    protected static PromotionRequest.Target categoryTarget(Category c) { return new PromotionRequest.Target("CATEGORY", c.getId()); }

    protected PromotionRequest request(String type, String value, Integer limit, int priority, Long version, PromotionRequest.Target... t) {
        LocalDateTime now = pricing.now();
        return new PromotionRequest("KM " + type + value + " " + sfx, "Mô tả", type, new BigDecimal(value),
                now.minusHours(1), now.plusDays(2), priority, limit, List.of(t), version);
    }

    /** Tạo và kích hoạt, hiệu lực từ 1 giờ trước tới 2 ngày sau. */
    protected PromotionView running(String type, String value, Integer limit, PromotionRequest.Target... t) {
        return promotions.activate(promotions.create(request(type, value, limit, 0, null, t), "test").id(), "test");
    }

    protected PromotionCampaign campaign(Long id) {
        return campaignRepository.findWithTargets(id).orElseThrow();
    }

    protected int used(PromotionView v) {
        return campaign(v.id()).getUsedCount();
    }

    /** Dịch đồng hồ khuyến mãi (không đụng đồng hồ voucher/đơn hàng). */
    protected void shiftClock(Duration d) {
        pricing.setClockForTest(Clock.offset(Clock.systemUTC(), d));
    }

    protected BigDecimal priceOf(Product p) {
        return tx.execute(s -> pricing.effectivePrice(productRepository.findById(p.getId()).orElseThrow()));
    }

    protected static void money(String expected, BigDecimal actual) {
        assertNotNull(actual, "kỳ vọng " + expected + " nhưng null");
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "kỳ vọng " + expected + ", thực tế " + actual);
    }

    protected void addToCart(User u, Product p, ProductVariant v, int qty) {
        tx.executeWithoutResult(st -> cartService.addToCart(
                cartService.getOrCreateCart(userRepository.findById(u.getId()).orElseThrow()),
                productRepository.findById(p.getId()).orElseThrow(),
                v == null ? null : variantRepository.findById(v.getId()).orElseThrow(), qty));
    }

    protected int reserved(ProductVariant v) {
        return variantRepository.findById(v.getId()).orElseThrow().getReservedStock();
    }

    // ───────────── HTTP khách hàng ─────────────

    protected String openCheckout(MockHttpSession s, User u) throws Exception {
        MvcResult r = mockMvc.perform(get("/checkout").session(s).with(user(u.getUsername()).roles("USER"))).andReturn();
        assertEquals(200, r.getResponse().getStatus());
        return r.getModelAndView().getModel().get("checkoutToken").toString();
    }

    protected MockHttpServletRequestBuilder placeCart(MockHttpSession s, User u, Address a, String token) {
        return post("/checkout/place").session(s).with(csrf()).with(user(u.getUsername()).roles("USER"))
                .param("addressId", a.getId().toString()).param("paymentMethod", "COD").param("checkoutToken", token);
    }

    public record BuyNowPage(String key, String unitPrice) {}

    protected BuyNowPage openBuyNow(User u, Product p, ProductVariant v) throws Exception {
        MockHttpServletRequestBuilder req = get("/checkout/buy-now").with(user(u.getUsername()).roles("USER"))
                .param("productId", p.getId().toString());
        if (v != null) req = req.param("variantId", v.getId().toString());
        MvcResult r = mockMvc.perform(req).andReturn();
        assertEquals(200, r.getResponse().getStatus());
        Map<String, Object> m = r.getModelAndView().getModel();
        return new BuyNowPage(m.get("idempotencyKey").toString(), ((BigDecimal) m.get("expectedUnitPrice")).toPlainString());
    }

    protected MockHttpServletRequestBuilder placeBuyNow(User u, Address a, Product p, ProductVariant v, BuyNowPage page) {
        MockHttpServletRequestBuilder req = post("/checkout/place").with(csrf()).with(user(u.getUsername()).roles("USER"))
                .param("productId", p.getId().toString()).param("quantity", "1").param("addressId", a.getId().toString())
                .param("paymentMethod", "COD").param("expectedUnitPrice", page.unitPrice()).param("idempotencyKey", page.key());
        return v == null ? req : req.param("variantId", v.getId().toString());
    }

    protected MvcResult perform(MockHttpServletRequestBuilder r) throws Exception {
        return mockMvc.perform(r).andReturn();
    }

    protected static boolean placed(MvcResult r) {
        assertNotEquals(500, r.getResponse().getStatus(), "Không được HTTP 500");
        assertEquals(302, r.getResponse().getStatus());
        return r.getResponse().getRedirectedUrl().startsWith("/otp/verify?orderId=");
    }

    protected Order orderOf(MvcResult r) {
        assertTrue(placed(r), "Phải tạo đơn: " + r.getResponse().getRedirectedUrl() + " | " + r.getFlashMap());
        String url = r.getResponse().getRedirectedUrl();
        return orderRepository.findById(Long.valueOf(url.substring(url.indexOf('=') + 1))).orElseThrow();
    }

    protected OrderItem onlyItem(Order o) {
        List<OrderItem> items = orderItemRepository.findByOrder_Id(o.getId());
        assertEquals(1, items.size());
        return items.get(0);
    }

    /** Ảnh chụp mọi bảng mà một lần đặt hàng có thể ghi. */
    public record Counts(long orders, long items, long payments, long stockLogs, long voucherUsages, long promotionUsages) {}

    protected Counts counts() {
        return new Counts(orderRepository.count(), orderItemRepository.count(), paymentRepository.count(),
                stockLogRepository.count(), voucherUsageRepository.count(), usageRepository.count());
    }

    /** Từ chối đúng cách: yêu cầu xác nhận lại, không 500, không ghi gì. */
    protected void assertRejected(MvcResult r, Counts before) {
        assertFalse(placed(r), "Không được tạo đơn");
        assertTrue(r.getFlashMap().get("error") != null || r.getFlashMap().get("priceChangeWarning") != null,
                "Phải có thông báo cho khách: " + r.getFlashMap());
        assertEquals(before, counts(), "Không được ghi bất kỳ dữ liệu nào");
    }
}
