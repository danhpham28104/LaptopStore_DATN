package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.dto.*;
import com.laptopstore.laptopstore.enums.EventType;
import com.laptopstore.laptopstore.enums.OrderStatus;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;

import java.util.*;

/**
 * Service tổng hợp Business Intelligence (BI) & Analytics chuyên sâu cho Admin.
 */
@Service
@Transactional(readOnly = true)
public class AnalyticsService {

    private static final List<OrderStatus> SUCCESS_STATUSES = OrderStatus.SUCCESS_STATUSES;

    private static final List<OrderStatus> CANCELLED_STATUSES = OrderStatus.CANCELLED_STATUSES;

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final AnalyticsEventRepository analyticsEventRepository;
    private final OrderService orderService;
    private final ReviewService reviewService;
    private final SalesMetricsService salesMetricsService;

    public AnalyticsService(OrderRepository orderRepository,
                            OrderItemRepository orderItemRepository,
                            ProductRepository productRepository,
                            UserRepository userRepository,
                            AnalyticsEventRepository analyticsEventRepository,
                            OrderService orderService,
                            ReviewService reviewService,
                            SalesMetricsService salesMetricsService) {
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.productRepository = productRepository;
        this.userRepository = userRepository;
        this.analyticsEventRepository = analyticsEventRepository;
        this.orderService = orderService;
        this.reviewService = reviewService;
        this.salesMetricsService = salesMetricsService;
    }

    // ── 1. Dashboard Overview KPIs ───────────────────────────────────────────

    public DashboardOverviewDto getDashboardOverview(LocalDate from, LocalDate to) {
        LocalDateTime start = from.atStartOfDay();
        LocalDateTime end = to.atTime(LocalTime.MAX);

        // [DEMO-4B] Doanh thu/đơn/lợi nhuận từ SalesMetricsService (cùng định nghĩa với Dashboard)
        SalesSummaryDto sales = salesMetricsService.summarize(from, to);

        // New Customers (tạo tài khoản trong kỳ)
        long newCustomers = userRepository.findAll().stream()
                .filter(u -> u.getCreatedAt() != null && !u.getCreatedAt().isBefore(start) && !u.getCreatedAt().isAfter(end))
                .count();

        // Conversion Rate: CHỈ tính khi có dữ liệu sự kiện xem sản phẩm; không có -> null ("Chưa đủ dữ liệu"),
        // không thay bằng tỷ lệ đơn thành công/tổng đơn (khác bản chất).
        long uniqueViews = analyticsEventRepository.countDistinctSessionsByEventType(EventType.PRODUCT_VIEW, start, end);
        long paymentSuccessSessions = analyticsEventRepository.countDistinctSessionsByEventType(EventType.PAYMENT_SUCCESS, start, end);
        Double conversionRate = uniqueViews > 0
                ? Math.round((double) paymentSuccessSessions / uniqueViews * 100.0 * 100.0) / 100.0
                : null;

        Double cancellationRate = sales.getCancellationRatePercent() != null
                ? sales.getCancellationRatePercent().doubleValue() : 0.0;

        // Low stock count (threshold = 5)
        long lowStockCount = productRepository.countLowStockProducts(5);

        DashboardOverviewDto dto = new DashboardOverviewDto(
                sales.getNetRevenue(), sales.getRevenueOrders(), sales.getItemsSold(),
                sales.getAverageOrderValue() != null ? sales.getAverageOrderValue() : BigDecimal.ZERO,
                newCustomers, conversionRate, cancellationRate, lowStockCount,
                sales.getGrossProfit(), sales.getGrossMarginPercent()
        );
        dto.setSales(sales);
        return dto;
    }

    // ── 2. Revenue Trend ─────────────────────────────────────────────────────

    public List<RevenueTrendDto> getRevenueTrend(LocalDate from, LocalDate to, String groupBy) {
        // [DEMO-4B] groupBy=month -> theo tháng; groupBy=week -> theo tuần; mặc định theo ngày. Doanh thu thuần, chỉ đơn tính doanh thu.
        SalesSummaryDto sales = salesMetricsService.summarize(from, to);
        String mode = groupBy == null ? "day" : groupBy.trim().toLowerCase(Locale.ROOT);
        if ("week".equals(mode)) {
            return groupTrendByWeek(sales.getDaily(), from, to);
        }
        boolean monthly = "month".equals(mode);
        List<RevenueTrendDto> list = new ArrayList<>();
        for (SalesSummaryDto.TrendPoint p : monthly ? sales.getMonthly() : sales.getDaily()) {
            BigDecimal aov = p.getRevenueOrders() > 0
                    ? p.getNetRevenue().divide(BigDecimal.valueOf(p.getRevenueOrders()), 0, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
            list.add(new RevenueTrendDto(p.getPeriod(), p.getNetRevenue(), p.getRevenueOrders(), aov));
        }
        return list;
    }

    private List<RevenueTrendDto> groupTrendByWeek(List<SalesSummaryDto.TrendPoint> daily, LocalDate from, LocalDate to) {
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd/MM");
        Map<LocalDate, BigDecimal> revByWeek = new LinkedHashMap<>();
        Map<LocalDate, Long> ordersByWeek = new LinkedHashMap<>();

        for (SalesSummaryDto.TrendPoint p : daily) {
            LocalDate d = LocalDate.parse(p.getPeriod());
            LocalDate weekMonday = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            revByWeek.merge(weekMonday, p.getNetRevenue() != null ? p.getNetRevenue() : BigDecimal.ZERO, BigDecimal::add);
            ordersByWeek.merge(weekMonday, p.getRevenueOrders(), Long::sum);
        }

        List<RevenueTrendDto> list = new ArrayList<>();
        for (LocalDate weekMonday : revByWeek.keySet()) {
            LocalDate start = weekMonday.isBefore(from) ? from : weekMonday;
            LocalDate sunday = weekMonday.plusDays(6);
            LocalDate end = sunday.isAfter(to) ? to : sunday;
            String label = start.format(fmt) + " - " + end.format(fmt);
            BigDecimal rev = revByWeek.getOrDefault(weekMonday, BigDecimal.ZERO);
            long ord = ordersByWeek.getOrDefault(weekMonday, 0L);
            BigDecimal aov = ord > 0 ? rev.divide(BigDecimal.valueOf(ord), 0, RoundingMode.HALF_UP) : BigDecimal.ZERO;
            list.add(new RevenueTrendDto(label, rev, ord, aov));
        }
        return list;
    }

    // ── 3. Sales By Category ─────────────────────────────────────────────────

    public List<CategorySalesDto> getSalesByCategory(LocalDate from, LocalDate to) {
        // [DEMO-4B] Doanh thu thuần (đã phân bổ voucher), không dùng lineTotal gộp
        List<CategorySalesDto> dtos = new ArrayList<>();
        for (Map<String, Object> r : salesMetricsService.groupSales(from, to,
                p -> p.getCategory() != null ? p.getCategory().getName() : "Chưa phân loại")) {
            dtos.add(new CategorySalesDto((String) r.get("name"), (BigDecimal) r.get("netRevenue"),
                    (Long) r.get("unitsSold"), (Long) r.get("orderCount")));
        }
        return dtos;
    }

    // ── 4. Sales By Brand ────────────────────────────────────────────────────

    public List<BrandSalesDto> getSalesByBrand(LocalDate from, LocalDate to) {
        List<BrandSalesDto> dtos = new ArrayList<>();
        for (Map<String, Object> r : salesMetricsService.groupSales(from, to,
                p -> p.getBrand() != null ? p.getBrand().getName() : "Khác")) {
            dtos.add(new BrandSalesDto((String) r.get("name"), (BigDecimal) r.get("netRevenue"),
                    (Long) r.get("unitsSold"), (Long) r.get("orderCount")));
        }
        return dtos;
    }

    // ── 5. Conversion Funnel ─────────────────────────────────────────────────

    public ConversionFunnelDto getConversionFunnel(LocalDate from, LocalDate to) {
        LocalDateTime start = from.atStartOfDay();
        LocalDateTime end = to.atTime(LocalTime.MAX);

        long views = analyticsEventRepository.countDistinctSessionsByEventType(EventType.PRODUCT_VIEW, start, end);
        long carts = analyticsEventRepository.countDistinctSessionsByEventType(EventType.ADD_TO_CART, start, end);
        long checkouts = analyticsEventRepository.countDistinctSessionsByEventType(EventType.BEGIN_CHECKOUT, start, end);
        long orders = analyticsEventRepository.countDistinctSessionsByEventType(EventType.ORDER_CREATED, start, end);
        long payments = analyticsEventRepository.countDistinctSessionsByEventType(EventType.PAYMENT_SUCCESS, start, end);

        // [DEMO-4B] Không trộn nguồn: phễu chỉ dùng dữ liệu sự kiện. Thiếu sự kiện -> giá trị 0 và tỷ lệ null
        // (giao diện hiển thị "Chưa đủ dữ liệu"), không lấy số đơn từ bảng orders đắp vào.

        return new ConversionFunnelDto(views, carts, checkouts, orders, payments);
    }

    // ── 6. Order Status Distribution ─────────────────────────────────────────

    public List<OrderStatusDistDto> getOrderStatusDistribution(LocalDate from, LocalDate to) {
        LocalDateTime start = from.atStartOfDay();
        LocalDateTime end = to.atTime(LocalTime.MAX);

        List<Object[]> raw = orderRepository.countOrdersGroupedByStatus(start, end);
        List<OrderStatusDistDto> dtos = new ArrayList<>();

        for (Object[] row : raw) {
            OrderStatus status = (OrderStatus) row[0];
            Long count = ((Number) row[1]).longValue();
            dtos.add(new OrderStatusDistDto(status.name(), status.getDisplayName(), count));
        }

        return dtos;
    }

    // ── 7. Top Products Performance ──────────────────────────────────────────

    public List<ProductPerformanceDto> getTopProducts(LocalDate from, LocalDate to, String sortBy, int limit) {
        LocalDateTime start = from.atStartOfDay();
        LocalDateTime end = to.atTime(LocalTime.MAX);

        // [DEMO-4B] Số lượng & doanh thu THỰC trong kỳ của từng sản phẩm (trước đây: tổng mọi thời điểm × giá hiện tại)
        Map<Long, SalesSummaryDto.ProductSales> salesByProduct = new HashMap<>();
        for (SalesSummaryDto.ProductSales ps : salesMetricsService.summarize(from, to).getProducts()) {
            if (ps.getProductId() != null) salesByProduct.put(ps.getProductId(), ps);
        }
        var products = productRepository.findAll();
        List<ProductPerformanceDto> list = new ArrayList<>();

        for (var p : products) {
            long uniqueViews = analyticsEventRepository.countUniqueViewsByProduct(p.getId(), start, end);
            long cartAdds = analyticsEventRepository.countCartAddsByProduct(p.getId(), start, end);
            SalesSummaryDto.ProductSales ps = salesByProduct.get(p.getId());
            long unitsSold = ps != null ? ps.getUnitsSold() : 0L;
            long orderCount = ps != null ? ps.getOrderCount() : 0L;
            BigDecimal revenue = ps != null ? ps.getNetRevenue() : BigDecimal.ZERO;
            // Tỷ lệ chuyển đổi chỉ có nghĩa khi có lượt xem; không có -> null
            Double convRate = uniqueViews > 0 ? Math.round((double) orderCount / uniqueViews * 100.0 * 100.0) / 100.0 : null;
            Double avgRating = reviewService.getAverageRating(p.getId());

            list.add(new ProductPerformanceDto(
                    p.getId(),
                    p.getName(),
                    p.getBrand() != null ? p.getBrand().getName() : "N/A",
                    p.getCategory() != null ? p.getCategory().getName() : "N/A",
                    uniqueViews,
                    uniqueViews,
                    cartAdds,
                    orderCount,
                    unitsSold,
                    revenue,
                    convRate,
                    p.getStock() != null ? p.getStock() : 0,
                    avgRating
            ));
        }

        // Sorting
        Comparator<ProductPerformanceDto> comp;
        switch (sortBy != null ? sortBy.toLowerCase() : "revenue") {
            case "quantity":
            case "unitssold":
                comp = Comparator.comparing(ProductPerformanceDto::getUnitsSold).reversed();
                break;
            case "views":
                comp = Comparator.comparing(ProductPerformanceDto::getViews).reversed();
                break;
            case "conversion":
                comp = Comparator.comparing(ProductPerformanceDto::getConversionRate,
                        Comparator.nullsFirst(Comparator.<Double>naturalOrder())).reversed();
                break;
            case "revenue":
            default:
                comp = Comparator.comparing(ProductPerformanceDto::getRevenue).reversed();
                break;
        }

        list.sort(comp);
        if (list.size() > limit) {
            return list.subList(0, limit);
        }
        return list;
    }
}
