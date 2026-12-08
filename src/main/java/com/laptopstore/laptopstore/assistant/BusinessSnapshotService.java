package com.laptopstore.laptopstore.assistant;

import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Service.InventoryMetricsService;
import com.laptopstore.laptopstore.Service.PricingService;
import com.laptopstore.laptopstore.Service.PromotionCampaignService;
import com.laptopstore.laptopstore.Service.ReconciliationQueryService;
import com.laptopstore.laptopstore.Service.SalesMetricsService;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Alias;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Metric;
import com.laptopstore.laptopstore.dto.InventorySummaryDto;
import com.laptopstore.laptopstore.dto.InventorySummaryDto.ProductStock;
import com.laptopstore.laptopstore.dto.InventorySummaryDto.StockStatus;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.dto.SalesSummaryDto;
import com.laptopstore.laptopstore.dto.SalesSummaryDto.CostStatus;
import com.laptopstore.laptopstore.dto.SalesSummaryDto.ProductSales;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PromotionEffectiveStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** [DEMO-5B+] Dựng ảnh chụp số liệu. CHỈ ĐỌC và không có công thức riêng: mọi số lấy từ các service Dashboard đang dùng. */
@Service
@Transactional(readOnly = true)
public class BusinessSnapshotService {

    static final int MIN_HISTORY_DAYS = 60, MIN_ORDERS_TO_COMPARE = 3;
    private static final DateTimeFormatter VN = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final SalesMetricsService sales;
    private final InventoryMetricsService inventory;
    private final ReconciliationQueryService reconciliation;
    private final PromotionCampaignService promotions;
    private final PricingService pricing;
    private final OrderRepository orders;
    private final ProductRepository products;
    private final VoucherSummaryService vouchers;

    public BusinessSnapshotService(SalesMetricsService sales, InventoryMetricsService inventory, ReconciliationQueryService reconciliation,
                                   PromotionCampaignService promotions, PricingService pricing, OrderRepository orders, ProductRepository products, VoucherSummaryService vouchers) {
        this.sales = sales;
        this.inventory = inventory;
        this.reconciliation = reconciliation;
        this.promotions = promotions;
        this.pricing = pricing;
        this.orders = orders;
        this.products = products;
        this.vouchers = vouchers;
    }

    public BusinessAnalysisSnapshot build(Period p, LocalDate today) {
        Period prev = p.previous();
        SalesSummaryDto s = sales.summarize(p.from(), p.to()), before = sales.summarize(prev.from(), prev.to());
        InventorySummaryDto inv = inventory.summarize();
        LocalDate first = inv.getEarliestSaleDate() == null ? null : LocalDate.parse(inv.getEarliestSaleDate());
        boolean comparable = first != null && !first.isAfter(prev.from()) && before.getRevenueOrders() >= MIN_ORDERS_TO_COMPARE;
        String in = p.text(), now = "Hiện tại";
        List<Metric> m = new ArrayList<>();
        long k = s.getRevenueOrders();

        String g = "Doanh thu";
        m.add(money("revenue.current", g, "Doanh thu thuần", s.getNetRevenue(), k, in));
        m.add(count("revenue.orders", g, "Số đơn tính doanh thu", k, in));
        m.add(count("revenue.items", g, "Số máy bán ra", s.getItemsSold(), in));
        if (s.getAverageOrderValue() != null) m.add(money("revenue.average", g, "Giá trị trung bình mỗi đơn", s.getAverageOrderValue(), k, in));
        if (s.getPendingOrders() > 0) m.add(money("revenue.pending", g, "Giá trị đơn chờ xử lý, chưa tính doanh thu", s.getPendingAmount(), s.getPendingOrders(), in));
        if (comparable) {
            m.add(money("revenue.previous", g, "Doanh thu thuần " + prev.label().toLowerCase(Locale.ROOT), before.getNetRevenue(), before.getRevenueOrders(), prev.text()));
            m.add(percent("revenue.change", g, "Thay đổi so với " + prev.label().toLowerCase(Locale.ROOT), AssistantDataService.percentChange(s.getNetRevenue(), before.getNetRevenue()), k, in));
        }

        g = "Lợi nhuận";
        if (s.getGrossProfit() != null) {
            m.add(money("profit.gross", g, "Lợi nhuận gộp (phần hàng có giá nhập)", s.getGrossProfit(), k, in));
            if (s.getGrossMarginPercent() != null) m.add(percent("profit.margin", g, "Biên lợi nhuận gộp (phần hàng có giá nhập)", s.getGrossMarginPercent(), k, in));
        }
        if (s.getCostCoveragePercent() != null) m.add(percent("profit.coverage", g, "Tỷ lệ máy bán ra đã có giá nhập", s.getCostCoveragePercent(), null, in));

        g = "Đơn hàng";
        Map<OrderStatus, Long> all = statuses(LocalDateTime.of(2000, 1, 1, 0, 0), today.atTime(LocalTime.MAX)), inPeriod = statuses(p.from().atStartOfDay(), p.to().atTime(LocalTime.MAX));
        long total = inPeriod.values().stream().mapToLong(Long::longValue).sum(), cancelled = inPeriod.getOrDefault(OrderStatus.DA_HUY, 0L);
        m.add(count("orders.total", g, "Số đơn đặt trong kỳ", total, in));
        m.add(count("orders.completed", g, "Đơn đã giao hoặc hoàn thành", inPeriod.getOrDefault(OrderStatus.DA_GIAO_HANG, 0L) + inPeriod.getOrDefault(OrderStatus.HOAN_THANH, 0L), in));
        m.add(count("orders.cancelled", g, "Đơn bị hủy", cancelled, in));
        if (total > 0) m.add(percent("orders.cancelRate", g, "Tỷ lệ hủy đơn", BigDecimal.valueOf(cancelled * 100).divide(BigDecimal.valueOf(total), 1, java.math.RoundingMode.HALF_UP), null, in));
        m.add(count("orders.waiting", g, "Đơn đang chờ xác nhận", all.getOrDefault(OrderStatus.CHO_XAC_NHAN, 0L), now));
        m.add(count("orders.waiting24h", g, "Đơn chờ xác nhận đã đặt quá 24 giờ", orders.countByOrderStatusAndCreatedAtBefore(OrderStatus.CHO_XAC_NHAN, LocalDateTime.now().minusHours(24)), now));
        m.add(count("orders.paymentOverdue", g, "Đơn chờ thanh toán đã quá hạn thanh toán", orders.countByOrderStatusAndPaymentDeadlineBefore(OrderStatus.CHO_THANH_TOAN, LocalDateTime.now()), now));
        m.add(count("orders.reconciliation", g, "Đơn cần đối soát hoặc hoàn tiền", reconciliation.list(null, 0, 1).totalItems(), now));

        g = "Tồn kho";
        m.add(count("stock.active", g, "Số sản phẩm đang bán", inv.getActiveProductCount(), now));
        m.add(count("stock.physical", g, "Tồn kho thực tế (máy)", inv.getPhysicalStock(), now));
        m.add(count("stock.reserved", g, "Máy đang giữ cho đơn khách đã đặt", inv.getReservedStock(), now));
        m.add(count("stock.available", g, "Tồn kho có thể bán (máy)", inv.getAvailableStock(), now));
        m.add(count("stock.out", g, "Sản phẩm hết hàng (không còn máy để bán)", inv.getOutOfStockCount(), now));
        m.add(count("stock.low", g, "Sản phẩm sắp hết hàng", inv.getLowStockCount(), now));
        // Không có chỉ số "hết hàng mà không bán được": hết hàng thì không có gì để bán, ghép hai điều đó lại là gợi ý sai
        m.add(count("stock.idle", g, "Sản phẩm còn hàng, 30 ngày qua chưa bán (chưa đủ căn cứ là bán chậm)", inv.getProducts().stream()
                .filter(r -> r.isActive() && r.getAvailable() > 0 && r.getSold30d() == 0).count(), now));
        if (inv.isHasSalesHistory90d()) m.add(count("stock.slow", g, "Sản phẩm bán chậm (còn hàng, 90 ngày không bán)", inv.getSlowMovingCount(), now));

        g = "Khuyến mãi";
        List<PromotionView> cs = promotions.list(null, null, 0, 100).items();
        List<PromotionView> running = cs.stream().filter(c -> c.effectiveStatus() == PromotionEffectiveStatus.ACTIVE).toList();
        m.add(count("promo.active", g, "Chương trình đang chạy", running.size(), now));
        m.add(count("promo.endingSoon", g, "Chương trình hết hạn trong 7 ngày", running.stream().filter(c -> c.endAt().isBefore(pricing.now().plusDays(7))).count(), now));
        m.add(count("promo.uses", g, "Tổng lượt dùng khuyến mãi (gồm đơn hủy)", cs.stream().mapToLong(PromotionView::usedCount).sum(), now));

        g = "Voucher";
        VoucherSummaryService.Summary v = vouchers.summarize();
        m.add(count("voucher.active", g, "Voucher đang hoạt động (khác chương trình khuyến mãi)", v.active().size(), now));
        m.add(count("voucher.remaining", g, "Lượt dùng voucher còn lại", v.remaining(), now));
        m.add(count("voucher.used", g, "Lượt voucher đã dùng", v.used(), now));

        Map<String, Alias> aliases = products(m, s, inv, in);
        return new BusinessAnalysisSnapshot(p, prev, comparable, s.getCostStatus() == CostStatus.EXACT, first, BusinessAnalysisSnapshot.index(m), aliases,
                limits(s, inv, first, comparable, prev, today, total));
    }

    /** Bán chạy nhất + đang bán mà thiếu hàng + còn hàng mà không bán được. */
    private Map<String, Alias> products(List<Metric> m, SalesSummaryDto s, InventorySummaryDto inv, String in) {
        Map<Long, ProductStock> stock = inv.getProducts().stream().collect(Collectors.toMap(ProductStock::getProductId, x -> x));
        Map<Long, ProductSales> sold = s.getProducts().stream().filter(x -> x.getProductId() != null).collect(Collectors.toMap(ProductSales::getProductId, x -> x));
        Set<Long> ids = new LinkedHashSet<>();
        s.getProducts().stream().map(ProductSales::getProductId).filter(Objects::nonNull).limit(5).forEach(ids::add);
        Stream.of(inv.getProducts().stream().filter(r -> r.isActive() && r.getSold30d() > 0 && r.getStatus() != StockStatus.NORMAL),
                        inv.getProducts().stream().filter(r -> r.isActive() && r.getAvailable() > 0 && r.getSold30d() == 0).sorted(Comparator.comparingLong(ProductStock::getAvailable).reversed()))
                .forEach(x -> x.limit(3).map(ProductStock::getProductId).forEach(ids::add));
        Map<Long, Product> byId = products.findAllById(ids).stream().collect(Collectors.toMap(Product::getId, x -> x));
        Map<String, Alias> out = new LinkedHashMap<>();
        for (Long id : ids) {
            Product p = byId.get(id);
            if (p == null) continue;
            String a = "P" + (out.size() + 1);
            ProductSales x = sold.get(id);
            ProductStock r = stock.get(id);
            out.put(a, new Alias(a, p.getName(), segment(p.getFinalPrice()) + (r == null ? "" : ", " + r.getStatusLabel().toLowerCase(Locale.ROOT))));
            m.add(count(a + ".sold", "Sản phẩm", p.getName() + ": số máy bán trong kỳ", x == null ? 0 : x.getUnitsSold(), in));
            if (x != null) m.add(money(a + ".revenue", "Sản phẩm", p.getName() + ": doanh thu trong kỳ", x.getNetRevenue(), x.getOrderCount(), in));
            if (r != null) m.add(count(a + ".available", "Sản phẩm", p.getName() + ": số máy có thể bán", r.getAvailable(), "Hiện tại"));
        }
        return out;
    }

    private static String segment(BigDecimal price) {
        long t = price == null ? 0 : price.longValue() / 1_000_000;
        return t < 15 ? "phân khúc dưới 15 triệu" : t < 20 ? "phân khúc 15–20 triệu" : t < 30 ? "phân khúc 20–30 triệu" : "phân khúc trên 30 triệu";
    }

    private static List<String> limits(SalesSummaryDto s, InventorySummaryDto inv, LocalDate first, boolean comparable, Period prev, LocalDate today, long total) {
        List<String> l = new ArrayList<>();
        if (first == null) l.add("Cửa hàng chưa có đơn nào được tính doanh thu.");
        else {
            long days = ChronoUnit.DAYS.between(first, today) + 1;
            if (days < MIN_HISTORY_DAYS) l.add("Dữ liệu bán hàng mới có từ " + first.format(VN) + " (" + days + " ngày), chưa đủ để kết luận xu hướng.");
        }
        if (!comparable) l.add("Không so sánh được với kỳ trước (" + prev.text() + ") vì chưa đủ dữ liệu; doanh thu kỳ trước bằng 0 hoặc rất nhỏ không có nghĩa là tăng trưởng.");
        switch (s.getCostStatus()) {
            case ESTIMATED -> l.add("Lợi nhuận là ước tính: một phần dùng giá nhập hiện tại.");
            case INCOMPLETE -> l.add("Lợi nhuận chưa đầy đủ: " + s.getUnitsMissingCost() + " máy bán ra chưa có giá nhập.");
            case NO_DATA -> l.add("Chưa có giá nhập nên không tính được lợi nhuận.");
            default -> { }
        }
        if (s.getSimulatedPaymentOrders() > 0) l.add("Doanh thu có " + s.getSimulatedPaymentOrders() + " đơn thanh toán mô phỏng (demo), không phải tiền thật.");
        if (total > 0 && total < 30) l.add("Mẫu nhỏ (" + total + " đơn trong kỳ): một vài đơn cũng làm tỷ lệ thay đổi nhiều.");
        if (!inv.isHasSalesHistory90d()) l.add("Chưa đủ 90 ngày bán hàng để kết luận sản phẩm nào bán chậm.");
        if (inv.getOutOfStockCount() > 0) l.add("Sản phẩm hết hàng không có máy để bán nên số bán bằng 0 không cho biết nhu cầu. Hệ thống chưa theo dõi tuổi tồn kho nên không xác định được hàng tồn lâu ngày.");
        l.add("Chưa có thời gian xử lý từng đơn và chưa quy định thời hạn xử lý: số đơn chờ là việc cần theo dõi, không chứng tỏ xử lý chậm.");
        if (inv.getReservedStock() > 0) l.add("Máy đang giữ thuộc về đơn khách đã đặt; chỉ nhả theo quy định hủy đơn, hạn thanh toán và đối soát.");
        l.add("Hệ thống chưa có mô hình dự báo đã kiểm chứng: mọi nội dung về tháng sau là đề xuất hoặc kịch bản, không phải dự báo.");
        return l;
    }

    private Map<OrderStatus, Long> statuses(LocalDateTime from, LocalDateTime to) {
        Map<OrderStatus, Long> r = new EnumMap<>(OrderStatus.class);
        for (Object[] x : orders.countOrdersGroupedByStatus(from, to)) if (x[0] != null) r.put((OrderStatus) x[0], ((Number) x[1]).longValue());
        return r;
    }

    private static Metric money(String id, String g, String label, BigDecimal v, Long basis, String when) { return new Metric(id, g, label, v, "VND", AssistantDataService.vnd(v), basis, when); }
    private static Metric count(String id, String g, String label, long v, String when) { return new Metric(id, g, label, BigDecimal.valueOf(v), "COUNT", AssistantDataService.num(v), null, when); }
    private static Metric percent(String id, String g, String label, BigDecimal v, Long basis, String when) {
        return new Metric(id, g, label, v, "PERCENT", AssistantDataService.percent(v), basis, when);
    }
}
