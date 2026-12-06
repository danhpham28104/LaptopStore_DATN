package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.AdminOrderWorkflowService;
import com.laptopstore.laptopstore.Service.AnalyticsService;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.ReturnRequestService;
import com.laptopstore.laptopstore.Service.SalesMetricsService;
import com.laptopstore.laptopstore.dto.DashboardOverviewDto;
import com.laptopstore.laptopstore.dto.RevenueTrendDto;
import com.laptopstore.laptopstore.dto.SalesSummaryDto;
import com.laptopstore.laptopstore.dto.SalesSummaryDto.CostStatus;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * GD2 DEMO-4B – Đối soát công thức doanh thu/lợi nhuận với dữ liệu nhỏ tính tay được.
 * Mỗi test đặt đơn vào một ngày riêng trong quá khứ (năm 2011+) để không lẫn với đơn của test khác trên H2.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4Group4BTest {

    private static final AtomicInteger DAY_SEQ = new AtomicInteger();

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private AdminOrderWorkflowService workflowService;
    @Autowired private ReturnRequestService returnRequestService;
    @Autowired private SalesMetricsService salesMetricsService;
    @Autowired private AnalyticsService analyticsService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderItemRepository orderItemRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordEncoder passwordEncoder;

    private String suffix;
    private Brand brand;
    private User buyer;
    private LocalDate day;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        // Ngày riêng cho mỗi test, cách nhau 10 ngày, không trùng ngày hiện tại của các test khác
        day = LocalDate.of(2011, 1, 1).plusDays(10L * DAY_SEQ.incrementAndGet());
        Role roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        brand = new Brand();
        brand.setName("BRAND_4B_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);
        User u = new User();
        u.setUsername("buyer_4b_" + suffix);
        u.setEmail("buyer_4b_" + suffix + "@test.local");
        u.setFullName("Buyer 4B");
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(roleUser));
        buyer = userRepository.save(u);
    }

    // ───────────────────────── helpers ─────────────────────────

    private Product product(String code, long price, Long importPrice) {
        Product p = new Product();
        p.setProductCode(code + "_" + suffix);
        p.setName("Laptop4B " + code + " " + suffix);
        p.setModel("MOD4B-" + code + "-" + suffix);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(0);
        p.setStock(20);
        p.setReservedStock(0);
        p.setActive(true);
        p.setBrand(brand);
        p.setImportPrice(importPrice != null ? BigDecimal.valueOf(importPrice) : null);
        return productRepository.save(p);
    }

    private ProductVariant variant(Product p) {
        ProductVariant v = new ProductVariant(p, "Gray", "512GB", 20);
        v.setReservedStock(0);
        return variantRepository.save(v);
    }

    private Order place(Product p, ProductVariant v, int qty, PaymentMethod m, String voucher) {
        Order o = orderService.createOrderInstant(buyer, p, v, qty, "Buyer", "Addr", "0901234567", m, voucher);
        Order fresh = orderRepository.findById(o.getId()).orElseThrow();
        fresh.setOtpVerified(true);
        return orderRepository.save(fresh);
    }

    private void moveTo(Long orderId, LocalDate date) {
        jdbc.update("UPDATE orders SET created_at = ? WHERE id = ?", date.atTime(10, 0), orderId);
    }

    private void go(Long id, OrderStatus... path) {
        for (OrderStatus s : path) workflowService.changeStatus(id, s, "Admin", null);
    }

    private static final OrderStatus[] TO_DELIVERED = {
            OrderStatus.DA_XAC_NHAN, OrderStatus.CHUAN_BI_HANG, OrderStatus.DANG_GIAO_HANG, OrderStatus.DA_GIAO_HANG};

    private static BigDecimal m(long millions) { return BigDecimal.valueOf(millions * 1_000_000L); }

    private static void eq(BigDecimal expected, BigDecimal actual, String msg) {
        assertNotNull(actual, msg + " (null)");
        assertEquals(0, expected.compareTo(actual), msg + ": expected " + expected + " but was " + actual);
    }

    /**
     * Bộ dữ liệu đối soát (xem bảng trong 11_DEMO4_Implementation_Report.md):
     * P1 giá 20tr, nhập 15tr | P2 giá 10tr, CHƯA có giá nhập | P3 giá 5tr, nhập 3tr.
     * Ngày D:   A = COD P1×1 + voucher 1tr -> đã giao (COD đã thu)          -> 19tr
     *           B = SePay Demo P3×2, đã thanh toán (mô phỏng) -> đã xác nhận -> 10tr
     *           E = COD P1×1 -> hủy (không tính)                            -> 20tr
     *           G = COD P3×1 -> chờ xác nhận (không tính)                    -> 5tr
     * Ngày D+1: C = COD P2×1 -> đã xác nhận, chưa thu, THIẾU giá vốn         -> 10tr
     *           F = COD P3×1 -> đã giao rồi được duyệt trả hàng (không tính)  -> 5tr
     */
    private record Fixture(Product p1, Product p2, Product p3, LocalDate d0, LocalDate d1) {}

    private Fixture buildReconciliationData() {
        Product p1 = product("P1", 20_000_000, 15_000_000L);
        Product p2 = product("P2", 10_000_000, null);
        Product p3 = product("P3", 5_000_000, 3_000_000L);
        ProductVariant v1 = variant(p1), v2 = variant(p2), v3 = variant(p3);

        Voucher vc = new Voucher();
        vc.setCode("V4B_" + suffix);
        vc.setDiscountType("FIXED");
        vc.setDiscountValue(m(1));
        vc.setMinOrderValue(BigDecimal.ZERO);
        vc.setQuantity(5);
        vc.setStartDate(LocalDateTime.now().minusDays(1));
        vc.setEndDate(LocalDateTime.now().plusDays(5));
        vc.setActive(true);
        voucherRepository.save(vc);

        LocalDate d0 = day, d1 = day.plusDays(1);

        Order a = place(p1, v1, 1, PaymentMethod.COD, vc.getCode());
        go(a.getId(), TO_DELIVERED);
        moveTo(a.getId(), d0);

        Order b = place(p3, v3, 2, PaymentMethod.SEPAY, null);
        orderService.confirmQrPayment(b.getId(), "SePayDemo");
        Payment pb = paymentRepository.findById(orderRepository.findById(b.getId()).orElseThrow().getPayment().getId()).orElseThrow();
        pb.setSimulatedDemo(true);
        paymentRepository.save(pb);
        go(b.getId(), OrderStatus.DA_XAC_NHAN);
        moveTo(b.getId(), d0);

        Order e = place(p1, v1, 1, PaymentMethod.COD, null);
        go(e.getId(), OrderStatus.DA_HUY);
        moveTo(e.getId(), d0);

        Order g = place(p3, v3, 1, PaymentMethod.COD, null);
        moveTo(g.getId(), d0);

        Order c = place(p2, v2, 1, PaymentMethod.COD, null);
        go(c.getId(), OrderStatus.DA_XAC_NHAN);
        moveTo(c.getId(), d1);

        Order f = place(p3, v3, 1, PaymentMethod.COD, null);
        go(f.getId(), TO_DELIVERED);
        ReturnRequest rr = returnRequestService.createReturnRequest(f.getId(), buyer.getId(), "Lỗi bàn phím");
        returnRequestService.approveReturnRequest(rr.getId(), "OK", "Admin");
        moveTo(f.getId(), d1);

        return new Fixture(p1, p2, p3, d0, d1);
    }

    // ───────────────────────── tests ─────────────────────────

    @Test
    void reconciliationTableMatchesHandCalculation() {
        Fixture fx = buildReconciliationData();
        SalesSummaryDto s = salesMetricsService.summarize(fx.d0(), fx.d1());

        // Đếm đơn
        assertEquals(6, s.getTotalOrders());
        assertEquals(3, s.getRevenueOrders(), "A, B, C");
        assertEquals(1, s.getPendingOrders(), "G");
        assertEquals(1, s.getCancelledOrders(), "E");
        assertEquals(1, s.getReturnedOrders(), "F");

        // Doanh thu: voucher chỉ trừ 1 lần
        eq(m(40), s.getGrossSales(), "grossSales = 20+10+10");
        eq(m(1), s.getTotalDiscount(), "discount");
        eq(m(39), s.getNetRevenue(), "netRevenue = 40 - 1");
        eq(m(19), s.getDeliveredRevenue(), "đã giao = A");
        eq(m(20), s.getInProgressRevenue(), "đang xử lý = B + C");
        eq(m(29), s.getCollectedRevenue(), "đã thu = A(COD đã giao) + B(SePay)");
        eq(m(10), s.getUncollectedCodRevenue(), "COD chưa thu = C");
        eq(m(29), s.getRevenueByPaymentMethod().get("COD"), "COD");
        eq(m(10), s.getRevenueByPaymentMethod().get("SEPAY"), "SEPAY");
        eq(m(10), s.getSimulatedPaymentRevenue(), "mô phỏng = B");
        assertEquals(1, s.getSimulatedPaymentOrders());
        eq(m(20), s.getCancelledAmount(), "E");
        eq(m(5), s.getReturnedAmount(), "F");
        eq(m(5), s.getPendingAmount(), "G");

        // Bán hàng
        assertEquals(4, s.getItemsSold(), "1 + 2 + 1");
        eq(m(13), s.getAverageOrderValue(), "39 / 3");

        // Giá vốn & lợi nhuận: C thiếu giá vốn -> KHÔNG coi là 0
        assertEquals(CostStatus.INCOMPLETE, s.getCostStatus());
        assertEquals(3, s.getUnitsWithSnapshotCost());
        assertEquals(1, s.getUnitsMissingCost());
        assertTrue(s.getProductsMissingCost().contains(fx.p2().getName()));
        eq(new BigDecimal("75.00"), s.getCostCoveragePercent(), "3/4");
        eq(m(21), s.getCogs(), "15 + 2×3");
        eq(m(29), s.getCostedNetRevenue(), "A 19 + B 10");
        eq(m(8), s.getGrossProfit(), "29 - 21");
        eq(new BigDecimal("27.59"), s.getGrossMarginPercent(), "8/29");
        eq(new BigDecimal("16.67"), s.getCancellationRatePercent(), "1/6");

        // Theo ngày
        assertEquals(2, s.getDaily().size());
        SalesSummaryDto.TrendPoint t0 = s.getDaily().get(0), t1 = s.getDaily().get(1);
        eq(m(29), t0.getNetRevenue(), "D");
        assertEquals(2, t0.getRevenueOrders());
        assertEquals(3, t0.getItemsSold());
        eq(m(8), t0.getGrossProfit(), "lợi nhuận D");
        eq(m(10), t1.getNetRevenue(), "D+1 (F đã hoàn trả không tính)");
        assertNull(t1.getGrossProfit(), "D+1 không có đơn vị nào có giá vốn");
        assertEquals(1, t1.getUnitsMissingCost());

        // Theo sản phẩm: số liệu riêng từng sản phẩm, sắp xếp theo số lượng
        List<SalesSummaryDto.ProductSales> ps = s.getProducts();
        assertEquals(List.of(fx.p3().getId(), fx.p1().getId(), fx.p2().getId()),
                ps.stream().map(SalesSummaryDto.ProductSales::getProductId).toList());
        assertEquals(2, ps.get(0).getUnitsSold());
        eq(m(10), ps.get(0).getNetRevenue(), "P3");
        eq(m(4), ps.get(0).getGrossProfit(), "P3 lợi nhuận");
        assertEquals(CostStatus.EXACT, ps.get(0).getCostStatus());
        eq(m(19), ps.get(1).getNetRevenue(), "P1 sau voucher");
        eq(m(4), ps.get(1).getGrossProfit(), "P1 lợi nhuận 19 - 15");
        assertEquals(CostStatus.NO_DATA, ps.get(2).getCostStatus());
        assertNull(ps.get(2).getGrossProfit());
    }

    @Test
    void dashboardAnalyticsAndApiUseSameNumbers() throws Exception {
        Fixture fx = buildReconciliationData();
        String from = fx.d0().toString(), to = fx.d1().toString();

        var mv = mockMvc.perform(get("/admin").param("startDate", from).param("endDate", to)
                        .with(user("admin_4b").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(model().attribute("successOrders", 3L))
                .andExpect(model().attribute("cancelledOrders", 1L))
                .andExpect(model().attribute("returnedOrders", 1L))
                .andExpect(model().attribute("costStatus", "INCOMPLETE"))
                .andReturn().getModelAndView();
        assertNotNull(mv);
        eq(m(39), (BigDecimal) mv.getModel().get("rangeRevenue"), "dashboard rangeRevenue");
        eq(m(1), (BigDecimal) mv.getModel().get("totalDiscount"), "dashboard totalDiscount");
        eq(m(21), (BigDecimal) mv.getModel().get("totalCogs"), "dashboard totalCogs");
        eq(m(8), (BigDecimal) mv.getModel().get("grossProfit"), "dashboard grossProfit (không trừ voucher 2 lần)");
        @SuppressWarnings("unchecked")
        List<BigDecimal> daily = (List<BigDecimal>) mv.getModel().get("dailyRevenue");
        eq(m(29), daily.get(0), "biểu đồ ngày D");
        eq(m(10), daily.get(1), "biểu đồ ngày D+1");

        DashboardOverviewDto ov = analyticsService.getDashboardOverview(fx.d0(), fx.d1());
        eq(m(39), ov.getTotalRevenue(), "overview revenue");
        assertEquals(3L, ov.getPaidOrdersCount());
        assertEquals(4L, ov.getItemsSold());
        eq(m(8), ov.getGrossProfit(), "overview profit (không trừ voucher lần 2)");
        assertNull(ov.getConversionRate(), "Không có sự kiện xem sản phẩm -> không bịa tỷ lệ chuyển đổi");

        List<RevenueTrendDto> trend = analyticsService.getRevenueTrend(fx.d0(), fx.d1(), "day");
        assertEquals(2, trend.size());
        eq(m(29), trend.get(0).getRevenue(), "trend D");
        List<RevenueTrendDto> monthly = analyticsService.getRevenueTrend(fx.d0(), fx.d1(), "month");
        BigDecimal monthSum = monthly.stream().map(RevenueTrendDto::getRevenue).reduce(BigDecimal.ZERO, BigDecimal::add);
        eq(m(39), monthSum, "tổng theo tháng = tổng kỳ");

        var brands = analyticsService.getSalesByBrand(fx.d0(), fx.d1());
        var mine = brands.stream().filter(b -> b.getBrandName().equals(brand.getName())).findFirst().orElseThrow();
        eq(m(39), mine.getRevenue(), "doanh thu thương hiệu = doanh thu thuần");
        assertEquals(4L, mine.getUnitsSold());

        mockMvc.perform(get("/admin/api/analytics/sales-summary").param("from", from).param("to", to)
                        .with(user("admin_4b").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.netRevenue").value(39_000_000))
                .andExpect(jsonPath("$.grossProfit").value(8_000_000))
                .andExpect(jsonPath("$.costStatus").value("INCOMPLETE"));
        mockMvc.perform(get("/admin/api/analytics/sales-summary").with(user("sale_4b").roles("SALE")))
                .andExpect(status().isForbidden());
    }

    @Test
    void costSnapshotIsStableAndOldOrdersAreFlaggedEstimated() {
        Product p = product("SNAP", 10_000_000, 7_000_000L);
        ProductVariant v = variant(p);
        Order o = place(p, v, 1, PaymentMethod.COD, null);
        go(o.getId(), OrderStatus.DA_XAC_NHAN);
        moveTo(o.getId(), day);

        OrderItem item = orderItemRepository.findByOrder_Id(o.getId()).get(0);
        eq(m(7), item.getUnitCost(), "giá vốn chốt khi xác nhận");

        // Admin đổi giá nhập sau đó -> lợi nhuận đơn cũ KHÔNG đổi
        p = productRepository.findById(p.getId()).orElseThrow();
        p.setImportPrice(m(8));
        productRepository.save(p);
        SalesSummaryDto s1 = salesMetricsService.summarize(day, day);
        assertEquals(CostStatus.EXACT, s1.getCostStatus());
        eq(m(3), s1.getGrossProfit(), "10 - 7");

        // Mô phỏng đơn cũ trước DEMO-4B (chưa có unit_cost) -> dùng giá nhập hiện tại, gắn cờ ESTIMATED
        jdbc.update("UPDATE orderitem SET unit_cost = NULL WHERE id = ?", item.getId());
        SalesSummaryDto s2 = salesMetricsService.summarize(day, day);
        assertEquals(CostStatus.ESTIMATED, s2.getCostStatus());
        assertEquals(1, s2.getUnitsWithEstimatedCost());
        eq(m(2), s2.getGrossProfit(), "10 - 8 (ước tính)");
        assertFalse(s2.isProfitExact());
    }

    @Test
    void multiItemOrderDiscountIsAllocatedProportionallyAndSumsExactly() {
        Product p1 = product("MA", 20_000_000, 15_000_000L);
        Product p3 = product("MB", 5_000_000, 3_000_000L);

        Order o = new Order();
        o.setOrderCode("DH4B-" + suffix);
        o.setUser(buyer);
        o.setReceiverName("B");
        o.setReceiverPhone("0901234567");
        o.setShippingAddress("Addr");
        o.setOrderStatus(OrderStatus.HOAN_THANH);
        o.setInventoryDeducted(true);
        OrderItem i1 = new OrderItem(null, 1, m(20), o, p1, null);
        i1.setUnitCost(m(15));
        OrderItem i2 = new OrderItem(null, 1, m(5), o, p3, null);
        i2.setUnitCost(m(3));
        o.addItem(i1);
        o.addItem(i2);
        o.setDiscount(new BigDecimal("2500000"));
        o.setTotalAmount(new BigDecimal("22500000"));
        Payment pay = new Payment();
        pay.setOrder(o);
        pay.setMethod(PaymentMethod.COD);
        pay.setStatus(PaymentStatus.PAID);
        pay.setAmount(new BigDecimal("22500000"));
        o.setPayment(pay);
        o = orderRepository.save(o);
        moveTo(o.getId(), day);

        SalesSummaryDto s = salesMetricsService.summarize(day, day);
        eq(new BigDecimal("22500000"), s.getNetRevenue(), "net");
        var byId = s.getProducts().stream().collect(java.util.stream.Collectors.toMap(
                SalesSummaryDto.ProductSales::getProductId, x -> x));
        // 2.5tr × 20/25 = 2tr -> P1 net 18tr; P3 nhận phần còn lại 22.5 - 18 = 4.5tr
        eq(m(18), byId.get(p1.getId()).getNetRevenue(), "P1 sau phân bổ");
        eq(new BigDecimal("4500000"), byId.get(p3.getId()).getNetRevenue(), "P3 sau phân bổ");
        eq(new BigDecimal("4500000"), s.getGrossProfit(), "22.5 - 18");
        assertEquals(CostStatus.EXACT, s.getCostStatus());
    }

    @Test
    void emptyPeriodReturnsNullsNotZerosForRatios() {
        LocalDate empty = LocalDate.of(1999, 1, 1);
        SalesSummaryDto s = salesMetricsService.summarize(empty, empty);
        assertEquals(0, s.getTotalOrders());
        assertEquals(CostStatus.NO_SALES, s.getCostStatus());
        assertNull(s.getGrossProfit());
        assertNull(s.getGrossMarginPercent());
        assertNull(s.getAverageOrderValue());
        assertNull(s.getCancellationRatePercent());
        assertNull(s.getCostCoveragePercent());
    }
}
