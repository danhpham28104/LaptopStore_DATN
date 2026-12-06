package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.AdminOrderWorkflowService;
import com.laptopstore.laptopstore.Service.InventoryAnalyticsService;
import com.laptopstore.laptopstore.Service.InventoryMetricsService;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.dto.InventoryAnalyticsDto;
import com.laptopstore.laptopstore.dto.InventorySummaryDto;
import com.laptopstore.laptopstore.dto.InventorySummaryDto.ProductStock;
import com.laptopstore.laptopstore.dto.InventorySummaryDto.StockStatus;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * GD2 DEMO-4C – KPI tồn kho/bán hàng theo từng sản phẩm, dữ liệu nhỏ tính tay được (H2).
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4Group4CTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private AdminOrderWorkflowService workflowService;
    @Autowired private InventoryMetricsService inventoryMetricsService;
    @Autowired private InventoryAnalyticsService inventoryAnalyticsService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String suffix;
    private Brand brand;
    private User buyer;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        Role roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        brand = new Brand();
        brand.setName("BRAND_4C_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);
        User u = new User();
        u.setUsername("buyer_4c_" + suffix);
        u.setEmail("buyer_4c_" + suffix + "@test.local");
        u.setFullName("Buyer 4C");
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(roleUser));
        buyer = userRepository.save(u);
    }

    private Product product(String code, long price, Long importPrice, boolean active) {
        Product p = new Product();
        p.setProductCode(code + "_" + suffix);
        p.setName("Laptop4C " + code + " " + suffix);
        p.setModel("MOD4C-" + code + "-" + suffix);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(0);
        p.setStock(10);
        p.setReservedStock(0);
        p.setActive(active);
        p.setBrand(brand);
        p.setImportPrice(importPrice != null ? BigDecimal.valueOf(importPrice) : null);
        return productRepository.save(p);
    }

    private ProductVariant variant(Product p, int stock) {
        ProductVariant v = new ProductVariant(p, "Silver", "1TB", stock);
        v.setReservedStock(0);
        return variantRepository.save(v);
    }

    private Order place(Product p, ProductVariant v, int qty) {
        Order o = orderService.createOrderInstant(buyer, p, v, qty, "B", "Addr", "0901234567", PaymentMethod.COD, null);
        Order fresh = orderRepository.findById(o.getId()).orElseThrow();
        fresh.setOtpVerified(true);
        return orderRepository.save(fresh);
    }

    private ProductStock row(InventorySummaryDto s, Product p) {
        return s.getProducts().stream().filter(r -> r.getProductId().equals(p.getId())).findFirst().orElseThrow();
    }

    @Test
    void perProductSalesAndStockAreComputedFromThatProductOnly() {
        Product x = product("X", 20_000_000, 15_000_000L, true);
        ProductVariant vx = variant(x, 10);
        Product y = product("Y", 10_000_000, null, true);
        variant(y, 10);

        Order sold = place(x, vx, 3);
        workflowService.changeStatus(sold.getId(), OrderStatus.DA_XAC_NHAN, "Admin", null); // trừ kho 3
        Order cancelled = place(x, vx, 1);
        workflowService.changeStatus(cancelled.getId(), OrderStatus.DA_HUY, "Admin", null);  // không tính
        place(x, vx, 1);                                                                       // đang giữ 1

        InventorySummaryDto s = inventoryMetricsService.summarize();
        ProductStock rx = row(s, x);
        assertEquals(7, rx.getPhysical(), "10 - 3 đã xuất");
        assertEquals(1, rx.getReserved(), "1 đơn chờ xác nhận");
        assertEquals(6, rx.getAvailable(), "7 - 1");
        assertEquals(3, rx.getSold7d(), "chỉ đơn tính doanh thu, không tính đơn hủy/chờ");
        assertEquals(3, rx.getSold30d());
        assertEquals(0.1, rx.getAvgDailySales30d(), 1e-9, "3 / 30");
        assertEquals(60.0, rx.getDaysOfCover(), 1e-9, "6 / 0.1");
        assertEquals(33.33, rx.getSellThrough30dPercent(), 1e-9, "3 / (3 + 6)");
        assertEquals(0, new BigDecimal("105000000").compareTo(rx.getStockValueAtCost()), "7 × 15tr");
        assertEquals(StockStatus.NORMAL, rx.getStatus());

        // Y không bán: KHÔNG nhận doanh số toàn cửa hàng, số ngày còn bán = chưa đủ dữ liệu
        ProductStock ry = row(s, y);
        assertEquals(0, ry.getSold30d());
        assertNull(ry.getDaysOfCover());
        assertNull(ry.getStockValueAtCost(), "chưa có giá nhập -> không bịa giá trị tồn");

        // Trang phân tích tồn kho dùng cùng số liệu
        InventoryAnalyticsDto ax = inventoryAnalyticsService.getAllInventoryMetrics().stream()
                .filter(d -> d.getProductId().equals(x.getId())).findFirst().orElseThrow();
        assertEquals(7, ax.getCurrentStock());
        assertEquals(6, ax.getAvailableStock());
        assertEquals(3L, ax.getSoldLast30Days());
        assertEquals(60.0, ax.getDaysOfInventory(), 1e-9);
        InventoryAnalyticsDto ay = inventoryAnalyticsService.getAllInventoryMetrics().stream()
                .filter(d -> d.getProductId().equals(y.getId())).findFirst().orElseThrow();
        assertEquals(0L, ay.getSoldLast30Days(), "không còn gán tổng doanh số cửa hàng cho từng sản phẩm");
        assertNull(ay.getDaysOfInventory(), "không còn giá trị giả 999");
    }

    @Test
    void lowStockUsesAvailableStockAndActiveProductsOnly() {
        Product low = product("LOW", 10_000_000, 8_000_000L, true);
        ProductVariant vl = variant(low, 6);
        place(low, vl, 2); // vật lý 6, giữ 2 -> khả dụng 4 ≤ 5
        Product hidden = product("HID", 10_000_000, 8_000_000L, false);
        variant(hidden, 1);

        InventorySummaryDto s = inventoryMetricsService.summarize();
        ProductStock rl = row(s, low);
        assertEquals(6, rl.getPhysical());
        assertEquals(4, rl.getAvailable());
        assertEquals(StockStatus.LOW_STOCK, rl.getStatus(), "đánh giá theo tồn KHẢ DỤNG");
        assertFalse(row(s, hidden).isActive());

        assertTrue(inventoryAnalyticsService.getLowStockIntelligence().stream()
                .anyMatch(d -> d.getProductId().equals(low.getId()) && d.getCurrentStock() == 4));
        assertTrue(inventoryAnalyticsService.getLowStockIntelligence().stream()
                .noneMatch(d -> d.getProductId().equals(hidden.getId())), "sản phẩm ẩn không gây cảnh báo bán hàng");
    }

    @Test
    void classificationRulesDoNotInventSlowMoversWithoutHistory() {
        ProductStock r = new ProductStock();
        r.setAvailable(0);
        InventoryMetricsService.classify(r, true, 5);
        assertEquals(StockStatus.OUT_OF_STOCK, r.getStatus());

        r.setAvailable(5);
        InventoryMetricsService.classify(r, true, 5);
        assertEquals(StockStatus.LOW_STOCK, r.getStatus());

        r.setAvailable(12);
        r.setSold30d(60);
        r.setSold90d(60);
        r.setDaysOfCover(6.0);
        InventoryMetricsService.classify(r, true, 5);
        assertEquals(StockStatus.AT_RISK, r.getStatus());

        r.setDaysOfCover(null);
        r.setSold30d(0);
        r.setSold90d(0);
        InventoryMetricsService.classify(r, true, 5);
        assertEquals(StockStatus.SLOW_MOVING, r.getStatus(), "đủ 90 ngày lịch sử, không bán");
        InventoryMetricsService.classify(r, false, 5);
        assertEquals(StockStatus.INSUFFICIENT_DATA, r.getStatus(), "chưa đủ lịch sử -> không gắn nhãn bán chậm");
    }

    @Test
    void dashboardAndInventoryApiShareDefinitionsAndRespectRoles() throws Exception {
        Product p = product("DASH", 10_000_000, 7_000_000L, true);
        variant(p, 3);

        var mv = mockMvc.perform(get("/admin").with(user("admin_4c").roles("ADMIN")))
                .andExpect(status().isOk())
                .andReturn().getModelAndView();
        assertNotNull(mv);
        InventorySummaryDto inv = (InventorySummaryDto) mv.getModel().get("inventorySummary");
        assertEquals(inv.getPhysicalStock(), mv.getModel().get("stockCount"));
        assertEquals(inv.getAvailableStock(), mv.getModel().get("availableStock"));
        assertEquals(inv.getLowStockCount() + inv.getOutOfStockCount(), mv.getModel().get("lowStockCount"));
        assertTrue(inv.getAvailableStock() <= inv.getPhysicalStock(), "khả dụng không vượt tồn vật lý");

        mockMvc.perform(get("/admin/api/analytics/inventory/summary").with(user("wh_4c").roles("WAREHOUSE")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.physicalStock").isNumber())
                .andExpect(jsonPath("$.bestSellers").isArray())
                .andExpect(jsonPath("$.slowMovers").isArray());
        mockMvc.perform(get("/admin/api/analytics/inventory/summary").with(user("sale_4c").roles("SALE")))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/admin/api/analytics/inventory/summary").with(user("cust_4c").roles("USER")))
                .andExpect(status().isForbidden());
    }
}
