package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.AdminOrderWorkflowService;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.SalesMetricsService;
import com.laptopstore.laptopstore.dto.SalesSummaryDto;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [DEMO-4E-C] Backend giá nhập: phân quyền, kiểm tra dữ liệu (không 500), phân biệt 0 / chưa có dữ liệu,
 * không ghi đè giá vốn đã chốt, Product vs ProductVariant, costStatus/costCoverage nhất quán.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4EImportPriceTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private AdminOrderWorkflowService workflowService;
    @Autowired private SalesMetricsService salesMetricsService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderItemRepository orderItemRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private JdbcTemplate jdbc;

    private String suffix;
    private Brand brand;
    private User buyer;
    /** Ngày riêng cho mỗi test để số liệu SalesMetrics không lẫn dữ liệu test khác. */
    private LocalDate day;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        Role role = roleRepository.findByName("ROLE_USER").orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        brand = new Brand();
        brand.setName("BRAND_4EC_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);
        User u = new User();
        u.setUsername("buyer_4ec_" + suffix);
        u.setEmail(u.getUsername() + "@test.local");
        u.setFullName("Buyer 4EC");
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(role));
        buyer = userRepository.save(u);
        day = LocalDate.of(2031, 1, 1).plusDays(ThreadLocalRandom.current().nextInt(0, 3000));
    }

    // ───────────────────────── helpers ─────────────────────────

    private Product product(String code, long price) {
        Product p = new Product();
        p.setProductCode("EC_" + code + "_" + suffix);
        p.setName("Laptop4EC " + code + " " + suffix);
        p.setModel("MOD4EC-" + code + "-" + suffix);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(10);
        p.setStock(20);
        p.setReservedStock(0);
        p.setActive(true);
        p.setBrand(brand);
        return productRepository.save(p);
    }

    private ProductVariant variant(Product p, String storage) {
        ProductVariant v = new ProductVariant(p, "Black", storage, 10);
        v.setReservedStock(0);
        return variantRepository.save(v);
    }

    private Order confirmedOrder(Product p, ProductVariant v) {
        Order o = orderService.createOrderInstant(buyer, p, v, 1, "B", "Addr", "0901234567", PaymentMethod.COD, null);
        Order fresh = orderRepository.findById(o.getId()).orElseThrow();
        fresh.setOtpVerified(true);
        orderRepository.save(fresh);
        workflowService.changeStatus(o.getId(), OrderStatus.DA_XAC_NHAN, "Admin", null);
        jdbc.update("UPDATE orders SET created_at = ? WHERE id = ?", day.atTime(10, 0), o.getId());
        return orderRepository.findById(o.getId()).orElseThrow();
    }

    private BigDecimal unitCostOf(Order o) {
        return orderItemRepository.findByOrder_Id(o.getId()).get(0).getUnitCost();
    }

    private ResultActions putPrice(String role, Long productId, String json) throws Exception {
        return mockMvc.perform(put("/admin/products/" + productId + "/import-price").with(csrf())
                .with(user("u_" + role.toLowerCase()).roles(role))
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions putVariantPrice(Long productId, Long variantId, String json) throws Exception {
        return mockMvc.perform(put("/admin/products/" + productId + "/variants/" + variantId + "/import-price").with(csrf())
                .with(user("u_admin").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private BigDecimal importPrice(Product p) {
        return productRepository.findById(p.getId()).orElseThrow().getImportPrice();
    }

    private SalesSummaryDto summary() {
        return salesMetricsService.summarize(day, day);
    }

    private static void eq(String expected, BigDecimal actual) {
        assertNotNull(actual, "expected " + expected + " but was null");
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    // ───────────────────────── tests ─────────────────────────

    @Test
    void eC01_onlyAdminAndWarehouseCanReadOrUpdateImportPrice() throws Exception {
        Product p = product("RBAC", 20_000_000);
        String body = "{\"importPrice\":\"15000000\"}";

        putPrice("SALE", p.getId(), body).andExpect(status().isForbidden());
        putPrice("USER", p.getId(), body).andExpect(status().isForbidden());
        mockMvc.perform(get("/admin/products/" + p.getId() + "/import-price").with(user("s").roles("SALE")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/admin/products/" + p.getId() + "/import-price"))
                .andExpect(status().is3xxRedirection()); // chưa đăng nhập -> /login
        // Thiếu CSRF -> 403 dù là ADMIN
        mockMvc.perform(put("/admin/products/" + p.getId() + "/import-price").with(user("a").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        assertNull(importPrice(p), "Không request bị từ chối nào được ghi");

        putPrice("WAREHOUSE", p.getId(), body).andExpect(status().isOk())
                .andExpect(jsonPath("$.importPrice").value(15000000.00))
                .andExpect(jsonPath("$.importPriceStatus").value("SET"));
        putPrice("ADMIN", p.getId(), "{\"importPrice\":15500000}").andExpect(status().isOk());
        eq("15500000", importPrice(p));
        mockMvc.perform(get("/admin/products/" + p.getId() + "/import-price").with(user("w").roles("WAREHOUSE")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.costSource").value("PRODUCT"));
    }

    @Test
    void eC02_invalidInputsReturn400WithCodeAndNeverChangeData() throws Exception {
        Product p = product("VAL", 20_000_000);
        putPrice("ADMIN", p.getId(), "{\"importPrice\":\"12000000\"}").andExpect(status().isOk());

        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("{\"importPrice\":\"-1\"}", "NEGATIVE");
        cases.put("{\"importPrice\":-5000}", "NEGATIVE");
        cases.put("{\"importPrice\":\"abc\"}", "INVALID_FORMAT");
        cases.put("{\"importPrice\":\"15.000.000\"}", "INVALID_FORMAT");
        cases.put("{\"importPrice\":\"15,000,000\"}", "INVALID_FORMAT");
        cases.put("{\"importPrice\":\"1e9\"}", "INVALID_FORMAT");
        cases.put("{\"importPrice\":\"NaN\"}", "INVALID_FORMAT");
        cases.put("{\"importPrice\":\"100.123\"}", "INVALID_FORMAT");
        cases.put("{\"importPrice\":100.123}", "TOO_MANY_DECIMALS");
        cases.put("{\"importPrice\":\"123456789012345678\"}", "INVALID_FORMAT");
        cases.put("{\"importPrice\":1e30}", "TOO_LARGE");
        cases.put("{\"importPrice\":true}", "INVALID_FORMAT");
        cases.put("{\"importPrice\":{\"x\":1}}", "INVALID_FORMAT");
        cases.put("{\"importPrice\":\"\"}", "REQUIRED");
        cases.put("{\"importPrice\":null}", "REQUIRED");
        cases.put("{}", "REQUIRED");
        cases.put("{\"importPrice\":\"0\"}", "ZERO_NOT_CONFIRMED");
        cases.put("{\"importPrice\":\"100\",\"clear\":true}", "CONFLICT");
        cases.put("{\"importPrice\":", "MALFORMED_JSON");
        cases.put("not-json", "MALFORMED_JSON");
        for (Map.Entry<String, String> c : cases.entrySet()) {
            putPrice("ADMIN", p.getId(), c.getKey())
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value(c.getValue()))
                    .andExpect(jsonPath("$.message", not(emptyOrNullString())));
            eq("12000000", importPrice(p));
        }
        // Không có body
        mockMvc.perform(put("/admin/products/" + p.getId() + "/import-price").with(csrf()).with(user("a").roles("ADMIN"))
                .contentType(MediaType.APPLICATION_JSON)).andExpect(status().isBadRequest());
        // Mã không hợp lệ / không tồn tại
        mockMvc.perform(put("/admin/products/abc/import-price").with(csrf()).with(user("a").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"importPrice\":\"1\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("INVALID_ID"));
        putPrice("ADMIN", 999_999_999L, "{\"importPrice\":\"1\"}")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("NOT_FOUND"));
        mockMvc.perform(get("/admin/products/999999999/import-price").with(user("a").roles("ADMIN")))
                .andExpect(status().isNotFound());
        eq("12000000", importPrice(p));
    }

    @Test
    void eC03_zeroIsAKnownCostDistinctFromMissing() throws Exception {
        Product p = product("ZERO", 10_000_000);
        mockMvc.perform(get("/admin/products/" + p.getId() + "/import-price").with(user("a").roles("ADMIN")))
                .andExpect(jsonPath("$.importPriceStatus").value("MISSING"))
                .andExpect(jsonPath("$.effectiveImportPrice").value(nullValue()))
                .andExpect(jsonPath("$.costSource").value("NONE"));

        putPrice("ADMIN", p.getId(), "{\"importPrice\":\"0\",\"confirmZero\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.importPriceStatus").value("ZERO"))
                .andExpect(jsonPath("$.effectiveImportPrice").value(0.0))
                .andExpect(jsonPath("$.costSource").value("PRODUCT"))
                .andExpect(jsonPath("$.warnings", hasItem(containsString("0 ₫"))));
        eq("0", importPrice(p));

        putPrice("ADMIN", p.getId(), "{\"clear\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.importPriceStatus").value("MISSING"))
                .andExpect(jsonPath("$.importPrice").value(nullValue()));
        assertNull(importPrice(p), "Xóa = quay về chưa có dữ liệu (NULL), không phải 0");
    }

    @Test
    void eC04_updatingImportPriceNeverTouchesSalePriceStockOrVoucher() throws Exception {
        Product p = product("SAFE", 30_000_000);
        Voucher vc = new Voucher();
        vc.setCode("V4EC_" + suffix);
        vc.setDiscountType("FIXED");
        vc.setDiscountValue(new BigDecimal("500000"));
        vc.setMinOrderValue(BigDecimal.ZERO);
        vc.setQuantity(7);
        vc.setStartDate(LocalDateTime.now().minusDays(1));
        vc.setEndDate(LocalDateTime.now().plusDays(5));
        vc.setActive(true);
        vc = voucherRepository.save(vc);
        Product before = productRepository.findById(p.getId()).orElseThrow();

        putPrice("ADMIN", p.getId(), "{\"importPrice\":\"21000000.50\"}").andExpect(status().isOk());

        Product after = productRepository.findById(p.getId()).orElseThrow();
        eq("21000000.50", after.getImportPrice());
        assertEquals(0, before.getPrice().compareTo(after.getPrice()), "Giá bán giữ nguyên");
        assertEquals(before.getSalePercent(), after.getSalePercent(), "% giảm giữ nguyên");
        assertEquals(0, before.getFinalPrice().compareTo(after.getFinalPrice()));
        assertEquals(before.getStock(), after.getStock());
        assertEquals(before.getReservedStock(), after.getReservedStock());
        assertEquals(before.isActive(), after.isActive());
        assertEquals(before.getName(), after.getName());
        Voucher vAfter = voucherRepository.findById(vc.getId()).orElseThrow();
        assertEquals(7, vAfter.getQuantity());
        assertEquals(0, new BigDecimal("500000").compareTo(vAfter.getDiscountValue()));
    }

    @Test
    void eC05_lockedUnitCostIsNeverOverwrittenAndStatusesStayConsistent() throws Exception {
        Product p = product("LOCK", 20_000_000); // giá bán sau giảm 10% = 18tr
        ProductVariant v = variant(p, "512GB");

        // (1) Đơn xác nhận khi CHƯA có giá nhập -> unit_cost NULL, kỳ báo cáo NO_DATA, độ phủ 0
        Order early = confirmedOrder(p, v);
        assertNull(unitCostOf(early));
        SalesSummaryDto s1 = summary();
        assertEquals(SalesSummaryDto.CostStatus.NO_DATA, s1.getCostStatus());
        eq("0", s1.getCostCoveragePercent());
        assertNull(s1.getGrossProfit(), "Không coi giá vốn thiếu là 0");

        // (2) Admin nhập giá 15tr -> đơn cũ dùng giá hiện hành: ESTIMATED, phủ 100%, KHÔNG ghi vào unit_cost
        putPrice("ADMIN", p.getId(), "{\"importPrice\":\"15000000\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.revenueItemsWithoutLockedCost").value(1))
                .andExpect(jsonPath("$.revenueItemsWithLockedCost").value(0));
        assertNull(unitCostOf(early), "Không tự bịa/chốt giá vốn cho đơn cũ");
        SalesSummaryDto s2 = summary();
        assertEquals(SalesSummaryDto.CostStatus.ESTIMATED, s2.getCostStatus());
        eq("100", s2.getCostCoveragePercent());
        eq("15000000", s2.getCogs());
        eq("3000000", s2.getGrossProfit());

        // (3) Đơn mới xác nhận khi giá 15tr -> chốt 15tr
        Order locked = confirmedOrder(p, v);
        eq("15000000", unitCostOf(locked));

        // (4) Đổi giá nhập 17tr: đơn đã chốt giữ 15tr; đơn chưa chốt ước tính theo 17tr
        putPrice("ADMIN", p.getId(), "{\"importPrice\":\"17000000\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.revenueItemsWithLockedCost").value(1))
                .andExpect(jsonPath("$.revenueItemsWithoutLockedCost").value(1));
        eq("15000000", unitCostOf(locked));
        assertNull(unitCostOf(early));
        SalesSummaryDto s3 = summary();
        assertEquals(SalesSummaryDto.CostStatus.ESTIMATED, s3.getCostStatus(), "Còn 1 dòng ước tính");
        eq("100", s3.getCostCoveragePercent());
        eq("32000000", s3.getCogs()); // 15 (chốt) + 17 (ước tính)

        // (5) Xóa giá nhập: dòng chốt vẫn 15tr; dòng chưa chốt thành thiếu giá vốn -> INCOMPLETE, phủ 50%
        putPrice("ADMIN", p.getId(), "{\"clear\":true}").andExpect(status().isOk());
        eq("15000000", unitCostOf(locked));
        SalesSummaryDto s4 = summary();
        assertEquals(SalesSummaryDto.CostStatus.INCOMPLETE, s4.getCostStatus());
        eq("50", s4.getCostCoveragePercent());
        eq("15000000", s4.getCogs());

        // (6) Giá vốn 0 (đã xác nhận) cho dòng chưa chốt -> có giá vốn (0), phủ 100%, ESTIMATED
        putPrice("ADMIN", p.getId(), "{\"importPrice\":0,\"confirmZero\":true}").andExpect(status().isOk());
        SalesSummaryDto s5 = summary();
        assertEquals(SalesSummaryDto.CostStatus.ESTIMATED, s5.getCostStatus());
        eq("100", s5.getCostCoveragePercent());
        eq("15000000", s5.getCogs());
        eq("21000000", s5.getGrossProfit()); // 36tr doanh thu - 15tr
    }

    @Test
    void eC06_variantLevelCostTakesPriorityOverProductLevel() throws Exception {
        Product p = product("VAR", 40_000_000);
        ProductVariant v16 = variant(p, "16GB-512GB");
        ProductVariant v32 = variant(p, "32GB-1TB");

        putPrice("ADMIN", p.getId(), "{\"importPrice\":\"25000000\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.hasVariants").value(true))
                .andExpect(jsonPath("$.variantsUsingProductPrice").value(2))
                .andExpect(jsonPath("$.warnings", hasItem(containsString("dùng chung giá nhập"))));

        putVariantPrice(p.getId(), v32.getId(), "{\"importPrice\":\"31000000\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.variants[?(@.variantId == " + v32.getId() + ")].costSource").value("VARIANT"))
                .andExpect(jsonPath("$.variants[?(@.variantId == " + v16.getId() + ")].costSource").value("PRODUCT"))
                .andExpect(jsonPath("$.variantsUsingProductPrice").value(1));

        eq("25000000", unitCostOf(confirmedOrder(p, v16)));
        eq("31000000", unitCostOf(confirmedOrder(p, v32)));

        // Biến thể không thuộc sản phẩm -> 404, không đổi gì
        Product other = product("OTHER", 10_000_000);
        putVariantPrice(other.getId(), v16.getId(), "{\"importPrice\":\"1\"}")
                .andExpect(status().isNotFound());
        assertNull(variantRepository.findById(v16.getId()).orElseThrow().getImportPrice());
        // Kiểm tra dữ liệu áp dụng y hệt cho biến thể
        putVariantPrice(p.getId(), v16.getId(), "{\"importPrice\":\"-3\"}")
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("NEGATIVE"));
    }
}
