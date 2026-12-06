package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.OrderItemRepository;
import com.laptopstore.laptopstore.dto.SalesSummaryDto;
import com.laptopstore.laptopstore.dto.SalesSummaryDto.CostStatus;
import com.laptopstore.laptopstore.dto.SalesSummaryDto.ProductSales;
import com.laptopstore.laptopstore.dto.SalesSummaryDto.TrendPoint;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.OrderItem;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.*;
import java.util.function.Function;

/**
 * [DEMO-4B] Nguồn tính DUY NHẤT cho doanh thu, giảm giá, giá vốn, lợi nhuận gộp, số lượng bán theo sản phẩm.
 *
 * <p>Công thức (xem RevenuePolicy và báo cáo 11_DEMO4):</p>
 * <ul>
 *   <li>grossSales = Σ lineTotal; totalDiscount = Σ discount; netRevenue = Σ totalAmount = grossSales − totalDiscount
 *       (chỉ đơn thuộc RevenuePolicy.REVENUE_STATUSES, theo ngày đặt đơn).</li>
 *   <li>Phân bổ voucher cho dòng hàng: itemNet = lineTotal − discount × lineTotal / Σ lineTotal(đơn);
 *       dòng cuối nhận phần dư làm tròn để Σ itemNet = totalAmount.</li>
 *   <li>Giá vốn/đơn vị: unitCost chốt khi xuất kho; nếu thiếu (đơn cũ) dùng giá nhập hiện hành và gắn cờ ESTIMATED;
 *       nếu cũng không có thì đơn vị đó THIẾU giá vốn (không coi là 0).</li>
 *   <li>grossProfit = Σ itemNet(có giá vốn) − Σ qty × unitCost; margin = grossProfit / Σ itemNet(có giá vốn).</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class SalesMetricsService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final OrderItemRepository orderItemRepository;

    public SalesMetricsService(OrderItemRepository orderItemRepository) {
        this.orderItemRepository = orderItemRepository;
    }

    /** Dòng hàng đã phân bổ voucher và xác định nguồn giá vốn. */
    static final class Line {
        final OrderItem item;
        final Order order;
        final long qty;
        final BigDecimal net;
        /** null = thiếu giá vốn */
        final BigDecimal unitCost;
        final boolean snapshot;

        Line(OrderItem item, Order order, long qty, BigDecimal net, BigDecimal unitCost, boolean snapshot) {
            this.item = item; this.order = order; this.qty = qty; this.net = net;
            this.unitCost = unitCost; this.snapshot = snapshot;
        }

        BigDecimal cost() { return unitCost == null ? null : unitCost.multiply(BigDecimal.valueOf(qty)); }
    }

    public SalesSummaryDto summarize(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw new IllegalArgumentException("Thiếu khoảng ngày báo cáo.");
        }
        if (from.isAfter(to)) {
            LocalDate t = from; from = to; to = t;
        }
        List<OrderItem> items = orderItemRepository.findItemsForAnalytics(from.atStartOfDay(), to.atTime(LocalTime.MAX));

        SalesSummaryDto dto = new SalesSummaryDto();
        dto.setFrom(from.toString());
        dto.setTo(to.toString());

        // ── Gom theo đơn (giữ thứ tự) ──
        Map<Long, Order> orders = new LinkedHashMap<>();
        Map<Long, List<OrderItem>> itemsByOrder = new LinkedHashMap<>();
        for (OrderItem oi : items) {
            Order o = oi.getOrder();
            orders.putIfAbsent(o.getId(), o);
            itemsByOrder.computeIfAbsent(o.getId(), k -> new ArrayList<>()).add(oi);
        }

        List<Line> revenueLines = new ArrayList<>();
        Map<String, BigDecimal> byMethod = new LinkedHashMap<>();
        for (Order o : orders.values()) {
            OrderStatus st = o.getOrderStatus();
            BigDecimal total = nz(o.getTotalAmount());
            dto.setTotalOrders(dto.getTotalOrders() + 1);

            if (RevenuePolicy.PENDING_STATUSES.contains(st)) {
                dto.setPendingOrders(dto.getPendingOrders() + 1);
                dto.setPendingAmount(dto.getPendingAmount().add(total));
                continue;
            }
            if (RevenuePolicy.CANCELLED_STATUSES.contains(st)) {
                dto.setCancelledOrders(dto.getCancelledOrders() + 1);
                dto.setCancelledAmount(dto.getCancelledAmount().add(total));
                continue;
            }
            if (RevenuePolicy.RETURNED_STATUSES.contains(st)) {
                dto.setReturnedOrders(dto.getReturnedOrders() + 1);
                dto.setReturnedAmount(dto.getReturnedAmount().add(total));
                continue;
            }
            if (!RevenuePolicy.countsAsRevenue(st)) {
                continue;
            }

            // ── Đơn ghi nhận doanh thu ──
            List<OrderItem> its = itemsByOrder.get(o.getId());
            BigDecimal gross = its.stream().map(i -> nz(i.getLineTotal())).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal discount = nz(o.getDiscount());

            dto.setRevenueOrders(dto.getRevenueOrders() + 1);
            dto.setGrossSales(dto.getGrossSales().add(gross));
            dto.setTotalDiscount(dto.getTotalDiscount().add(discount));
            dto.setNetRevenue(dto.getNetRevenue().add(total));

            if (RevenuePolicy.DELIVERED_STATUSES.contains(st)) {
                dto.setDeliveredRevenue(dto.getDeliveredRevenue().add(total));
            } else {
                dto.setInProgressRevenue(dto.getInProgressRevenue().add(total));
            }
            if (st == OrderStatus.YEU_CAU_HOAN_TRA) {
                dto.setReturnRequestedOrders(dto.getReturnRequestedOrders() + 1);
                dto.setReturnRequestedRevenue(dto.getReturnRequestedRevenue().add(total));
            }

            Payment pay = o.getPayment();
            PaymentMethod method = pay != null ? pay.getMethod() : null;
            byMethod.merge(method != null ? method.name() : "UNKNOWN", total, BigDecimal::add);
            boolean paid = pay != null && pay.getStatus() != null && pay.getStatus().isPaid();
            if (paid) {
                dto.setCollectedRevenue(dto.getCollectedRevenue().add(total));
            } else if (method == PaymentMethod.COD) {
                dto.setUncollectedCodRevenue(dto.getUncollectedCodRevenue().add(total));
            }
            if (pay != null && pay.isSimulatedDemo()) {
                dto.setSimulatedPaymentOrders(dto.getSimulatedPaymentOrders() + 1);
                dto.setSimulatedPaymentRevenue(dto.getSimulatedPaymentRevenue().add(total));
            }

            revenueLines.addAll(allocate(o, its, gross, total));
        }
        dto.setRevenueByPaymentMethod(byMethod);

        // ── Bán hàng & giá vốn tổng ──
        long units = 0, snapUnits = 0, estUnits = 0, missingUnits = 0;
        BigDecimal cogs = BigDecimal.ZERO, costedNet = BigDecimal.ZERO;
        Set<String> missingNames = new LinkedHashSet<>();
        for (Line l : revenueLines) {
            units += l.qty;
            if (l.unitCost == null) {
                missingUnits += l.qty;
                missingNames.add(productName(l.item));
            } else {
                if (l.snapshot) snapUnits += l.qty; else estUnits += l.qty;
                cogs = cogs.add(l.cost());
                costedNet = costedNet.add(l.net);
            }
        }
        dto.setItemsSold(units);
        dto.setUnitsWithSnapshotCost(snapUnits);
        dto.setUnitsWithEstimatedCost(estUnits);
        dto.setUnitsMissingCost(missingUnits);
        dto.setProductsMissingCost(new ArrayList<>(missingNames));
        dto.setCostStatus(costStatus(units, snapUnits, estUnits, missingUnits));
        if (units > 0) {
            dto.setCostCoveragePercent(pct(BigDecimal.valueOf(snapUnits + estUnits), BigDecimal.valueOf(units)));
        }
        if (snapUnits + estUnits > 0) {
            dto.setCogs(cogs);
            dto.setCostedNetRevenue(costedNet);
            BigDecimal profit = costedNet.subtract(cogs);
            dto.setGrossProfit(profit);
            dto.setGrossMarginPercent(costedNet.signum() > 0 ? pct(profit, costedNet) : null);
        }
        if (dto.getRevenueOrders() > 0) {
            dto.setAverageOrderValue(dto.getNetRevenue().divide(BigDecimal.valueOf(dto.getRevenueOrders()), 0, RoundingMode.HALF_UP));
        }
        if (dto.getTotalOrders() > 0) {
            dto.setCancellationRatePercent(pct(BigDecimal.valueOf(dto.getCancelledOrders()), BigDecimal.valueOf(dto.getTotalOrders())));
        }

        // ── Chuỗi thời gian ──
        dto.setDaily(trend(revenueLines, from, to, false));
        dto.setMonthly(trend(revenueLines, from, to, true));

        // ── Theo sản phẩm ──
        dto.setProducts(productSales(revenueLines));
        return dto;
    }

    /** Doanh số theo nhóm tùy ý (danh mục, thương hiệu…) trên cùng định nghĩa doanh thu thuần. */
    public List<Map<String, Object>> groupSales(LocalDate from, LocalDate to, Function<Product, String> keyFn) {
        if (from.isAfter(to)) {
            LocalDate t = from; from = to; to = t;
        }
        Map<String, Map<String, Object>> map = new LinkedHashMap<>();
        List<OrderItem> items = orderItemRepository.findItemsForAnalytics(from.atStartOfDay(), to.atTime(LocalTime.MAX));
        Map<Long, List<OrderItem>> byOrder = new LinkedHashMap<>();
        for (OrderItem oi : items) {
            if (RevenuePolicy.countsAsRevenue(oi.getOrder().getOrderStatus())) {
                byOrder.computeIfAbsent(oi.getOrder().getId(), k -> new ArrayList<>()).add(oi);
            }
        }
        Map<String, Set<Long>> orderIds = new HashMap<>();
        for (List<OrderItem> its : byOrder.values()) {
            Order o = its.get(0).getOrder();
            BigDecimal gross = its.stream().map(i -> nz(i.getLineTotal())).reduce(BigDecimal.ZERO, BigDecimal::add);
            for (Line l : allocate(o, its, gross, nz(o.getTotalAmount()))) {
                Product p = l.item.getProduct();
                String key = p != null ? Optional.ofNullable(keyFn.apply(p)).orElse("Khác") : "Sản phẩm đã xóa";
                Map<String, Object> row = map.computeIfAbsent(key, k -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("name", k);
                    r.put("netRevenue", BigDecimal.ZERO);
                    r.put("unitsSold", 0L);
                    r.put("orderCount", 0L);
                    return r;
                });
                row.put("netRevenue", ((BigDecimal) row.get("netRevenue")).add(l.net));
                row.put("unitsSold", (Long) row.get("unitsSold") + l.qty);
                orderIds.computeIfAbsent(key, k -> new HashSet<>()).add(o.getId());
            }
        }
        map.forEach((k, r) -> r.put("orderCount", (long) orderIds.getOrDefault(k, Set.of()).size()));
        List<Map<String, Object>> list = new ArrayList<>(map.values());
        list.sort((a, b) -> ((BigDecimal) b.get("netRevenue")).compareTo((BigDecimal) a.get("netRevenue")));
        return list;
    }

    // ───────────────────────── helpers ─────────────────────────

    private List<Line> allocate(Order o, List<OrderItem> its, BigDecimal gross, BigDecimal total) {
        List<Line> lines = new ArrayList<>();
        BigDecimal discount = gross.subtract(total); // = Order.discount khi dữ liệu nhất quán
        BigDecimal allocated = BigDecimal.ZERO;
        for (int i = 0; i < its.size(); i++) {
            OrderItem oi = its.get(i);
            BigDecimal lt = nz(oi.getLineTotal());
            BigDecimal net;
            if (i == its.size() - 1) {
                net = total.subtract(allocated);
            } else {
                BigDecimal share = gross.signum() > 0
                        ? discount.multiply(lt).divide(gross, 0, RoundingMode.HALF_UP)
                        : BigDecimal.ZERO;
                net = lt.subtract(share);
                allocated = allocated.add(net);
            }
            BigDecimal unitCost = oi.getUnitCost();
            boolean snapshot = unitCost != null;
            if (unitCost == null) {
                unitCost = OrderService.resolveCurrentImportPrice(oi.getProduct(), oi.getVariant());
            }
            lines.add(new Line(oi, o, oi.getQuantity(), net, unitCost, snapshot));
        }
        return lines;
    }

    private List<TrendPoint> trend(List<Line> lines, LocalDate from, LocalDate to, boolean monthly) {
        Map<String, TrendPoint> points = new LinkedHashMap<>();
        if (monthly) {
            for (YearMonth m = YearMonth.from(from); !m.isAfter(YearMonth.from(to)); m = m.plusMonths(1)) {
                points.put(m.toString(), new TrendPoint(m.toString()));
            }
        } else {
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                points.put(d.toString(), new TrendPoint(d.toString()));
            }
        }
        Map<String, Set<Long>> ordersPerPoint = new HashMap<>();
        for (Line l : lines) {
            LocalDate d = l.order.getCreatedAt().toLocalDate();
            String key = monthly ? YearMonth.from(d).toString() : d.toString();
            TrendPoint p = points.get(key);
            if (p == null) continue;
            p.setNetRevenue(p.getNetRevenue().add(l.net));
            p.setItemsSold(p.getItemsSold() + l.qty);
            ordersPerPoint.computeIfAbsent(key, k -> new HashSet<>()).add(l.order.getId());
            if (l.unitCost == null) {
                p.setUnitsMissingCost(p.getUnitsMissingCost() + l.qty);
            } else {
                p.setGrossProfit(nz(p.getGrossProfit()).add(l.net.subtract(l.cost())));
            }
        }
        points.forEach((k, p) -> p.setRevenueOrders(ordersPerPoint.getOrDefault(k, Set.of()).size()));
        return new ArrayList<>(points.values());
    }

    private List<ProductSales> productSales(List<Line> lines) {
        Map<Long, ProductSales> map = new LinkedHashMap<>();
        Map<Long, Set<Long>> orderIds = new HashMap<>();
        Map<Long, long[]> costUnits = new HashMap<>(); // [snapshot, estimated, missing]
        for (Line l : lines) {
            Product p = l.item.getProduct();
            Long key = p != null ? p.getId() : -1L;
            ProductSales row = map.computeIfAbsent(key, k -> {
                ProductSales r = new ProductSales();
                r.setProductId(p != null ? p.getId() : null);
                r.setProductName(productName(l.item));
                r.setBrandName(p != null && p.getBrand() != null ? p.getBrand().getName() : null);
                r.setCategoryName(p != null && p.getCategory() != null ? p.getCategory().getName() : null);
                r.setActive(p != null && p.isStorefrontVisible());
                return r;
            });
            row.setUnitsSold(row.getUnitsSold() + l.qty);
            row.setNetRevenue(row.getNetRevenue().add(l.net));
            orderIds.computeIfAbsent(key, k -> new HashSet<>()).add(l.order.getId());
            long[] cu = costUnits.computeIfAbsent(key, k -> new long[3]);
            if (l.unitCost == null) {
                cu[2] += l.qty;
            } else {
                cu[l.snapshot ? 0 : 1] += l.qty;
                row.setCogs(nz(row.getCogs()).add(l.cost()));
                row.setGrossProfit(nz(row.getGrossProfit()).add(l.net.subtract(l.cost())));
            }
        }
        map.forEach((k, r) -> {
            r.setOrderCount(orderIds.getOrDefault(k, Set.of()).size());
            long[] cu = costUnits.get(k);
            r.setCostStatus(costStatus(r.getUnitsSold(), cu[0], cu[1], cu[2]));
        });
        List<ProductSales> list = new ArrayList<>(map.values());
        list.sort(Comparator.comparingLong(ProductSales::getUnitsSold).reversed()
                .thenComparing(ProductSales::getNetRevenue, Comparator.reverseOrder()));
        return list;
    }

    static CostStatus costStatus(long units, long snap, long est, long missing) {
        if (units == 0) return CostStatus.NO_SALES;
        if (snap + est == 0) return CostStatus.NO_DATA;
        if (missing > 0) return CostStatus.INCOMPLETE;
        if (est > 0) return CostStatus.ESTIMATED;
        return CostStatus.EXACT;
    }

    private static String productName(OrderItem oi) {
        return oi.getProduct() != null && oi.getProduct().getName() != null ? oi.getProduct().getName() : "Sản phẩm đã xóa";
    }

    private static BigDecimal pct(BigDecimal part, BigDecimal whole) {
        return part.multiply(HUNDRED).divide(whole, 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v != null ? v : BigDecimal.ZERO;
    }
}
