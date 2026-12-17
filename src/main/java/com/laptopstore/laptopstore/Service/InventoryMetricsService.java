package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.OrderItemRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.dto.InventorySummaryDto;
import com.laptopstore.laptopstore.dto.InventorySummaryDto.ProductStock;
import com.laptopstore.laptopstore.dto.InventorySummaryDto.StockStatus;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;

/**
 * [DEMO-4C] Nguồn tính DUY NHẤT cho KPI tồn kho (Dashboard + Phân tích tồn kho).
 * Doanh số theo sản phẩm lấy đúng của từng sản phẩm (trước đây gán tổng toàn cửa hàng cho mọi sản phẩm).
 */
@Service
@Transactional(readOnly = true)
public class InventoryMetricsService {

    public static final int DEFAULT_LOW_STOCK_THRESHOLD = 5;
    /** Số ngày còn bán được dưới ngưỡng này -> nguy cơ hết hàng. */
    public static final double AT_RISK_DAYS = 7.0;

    private final ProductRepository productRepository;
    private final OrderItemRepository orderItemRepository;

    public InventoryMetricsService(ProductRepository productRepository, OrderItemRepository orderItemRepository) {
        this.productRepository = productRepository;
        this.orderItemRepository = orderItemRepository;
    }

    public InventorySummaryDto summarize() {
        return summarize(LocalDateTime.now(), DEFAULT_LOW_STOCK_THRESHOLD);
    }

    public InventorySummaryDto summarize(LocalDateTime asOf, int lowStockThreshold) {
        InventorySummaryDto dto = new InventorySummaryDto();
        dto.setAsOf(asOf.toString());
        dto.setLowStockThreshold(lowStockThreshold);

        LocalDateTime earliest = orderItemRepository.findEarliestSaleAt(RevenuePolicy.REVENUE_STATUSES);
        boolean history90 = earliest != null && !earliest.isAfter(asOf.minusDays(90));
        dto.setHasSalesHistory90d(history90);
        dto.setEarliestSaleDate(earliest != null ? earliest.toLocalDate().toString() : null);

        Map<Long, Long> sold7 = unitsByProduct(asOf.minusDays(7), asOf);
        Map<Long, Long> sold30 = unitsByProduct(asOf.minusDays(30), asOf);
        Map<Long, Long> sold90 = unitsByProduct(asOf.minusDays(90), asOf);

        long costedUnits = 0;
        BigDecimal valueAtCost = BigDecimal.ZERO;
        List<ProductStock> rows = new ArrayList<>();

        for (Product p : productRepository.findAll()) { // @SQLRestriction: đã loại sản phẩm xóa mềm
            ProductStock r = new ProductStock();
            r.setProductId(p.getId());
            r.setProductName(p.getName());
            r.setBrandName(p.getBrand() != null ? p.getBrand().getName() : null);
            r.setActive(p.isStorefrontVisible());

            long physical = 0, reserved = 0, costedHere = 0;
            BigDecimal costHere = BigDecimal.ZERO;
            List<ProductVariant> variants = p.getVariants();
            if (variants != null && !variants.isEmpty()) {
                for (ProductVariant v : variants) {
                    long s = v.getStock() != null ? Math.max(0, v.getStock()) : 0;
                    physical += s;
                    reserved += v.getReservedStock() != null ? Math.max(0, v.getReservedStock()) : 0;
                    BigDecimal unit = OrderService.resolveCurrentImportPrice(p, v);
                    if (unit != null) {
                        costedHere += s;
                        costHere = costHere.add(unit.multiply(BigDecimal.valueOf(s)));
                    }
                }
            } else {
                physical = p.getStock() != null ? Math.max(0, p.getStock()) : 0;
                reserved = p.getReservedStock() != null ? Math.max(0, p.getReservedStock()) : 0;
                BigDecimal unit = OrderService.resolveCurrentImportPrice(p, null);
                if (unit != null) {
                    costedHere = physical;
                    costHere = unit.multiply(BigDecimal.valueOf(physical));
                }
            }
            long available = Math.max(0, physical - reserved);
            r.setPhysical(physical);
            r.setReserved(reserved);
            r.setAvailable(available);
            r.setUnitImportPrice(OrderService.resolveCurrentImportPrice(p, null));
            r.setStockValueAtCost(costedHere > 0 ? costHere : null);
            costedUnits += costedHere;
            valueAtCost = valueAtCost.add(costHere);

            long s7 = sold7.getOrDefault(p.getId(), 0L);
            long s30 = sold30.getOrDefault(p.getId(), 0L);
            long s90 = sold90.getOrDefault(p.getId(), 0L);
            r.setSold7d(s7);
            r.setSold30d(s30);
            r.setSold90d(s90);
            double avgDaily = s30 / 30.0;
            r.setAvgDailySales30d(round(avgDaily, 2));
            r.setDaysOfCover(s30 > 0 ? round(available / avgDaily, 1) : null);
            r.setSellThrough30dPercent((s30 + available) > 0 ? round(s30 * 100.0 / (s30 + available), 2) : null);

            classify(r, history90, lowStockThreshold);
            rows.add(r);

            // ── Tổng hợp ──
            dto.setProductCount(dto.getProductCount() + 1);
            dto.setPhysicalStock(dto.getPhysicalStock() + physical);
            dto.setReservedStock(dto.getReservedStock() + reserved);
            dto.setAvailableStock(dto.getAvailableStock() + available);
            dto.setUnitsSold30d(dto.getUnitsSold30d() + s30);
            dto.setStockValueAtRetail(dto.getStockValueAtRetail()
                    .add(nz(p.getFinalPrice()).multiply(BigDecimal.valueOf(physical))));
            if (r.isActive()) {
                dto.setActiveProductCount(dto.getActiveProductCount() + 1);
                switch (r.getStatus()) {
                    case OUT_OF_STOCK -> dto.setOutOfStockCount(dto.getOutOfStockCount() + 1);
                    case LOW_STOCK -> dto.setLowStockCount(dto.getLowStockCount() + 1);
                    case AT_RISK -> dto.setAtRiskCount(dto.getAtRiskCount() + 1);
                    case SLOW_MOVING -> dto.setSlowMovingCount(dto.getSlowMovingCount() + 1);
                    default -> { }
                }
            } else {
                dto.setHiddenProductCount(dto.getHiddenProductCount() + 1);
            }
        }

        if (costedUnits > 0) {
            dto.setStockValueAtCost(valueAtCost);
        }
        if (dto.getPhysicalStock() > 0) {
            dto.setStockCostCoveragePercent(BigDecimal.valueOf(costedUnits).multiply(BigDecimal.valueOf(100))
                    .divide(BigDecimal.valueOf(dto.getPhysicalStock()), 2, RoundingMode.HALF_UP));
        }
        rows.sort(Comparator.comparing(ProductStock::getDaysOfCover, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(ProductStock::getAvailable));
        dto.setProducts(rows);
        return dto;
    }

    /** Bán chạy nhất trong cửa sổ N ngày (chỉ sản phẩm có bán). */
    public List<ProductStock> bestSellers(InventorySummaryDto s, int windowDays, int limit) {
        Comparator<ProductStock> byWindow = Comparator.comparingLong(r -> sold(r, windowDays));
        return s.getProducts().stream().filter(r -> sold(r, windowDays) > 0)
                .sorted(byWindow.reversed()).limit(limit).toList();
    }

    /**
     * Bán chậm: sản phẩm đang bán, còn tồn, bán ít nhất trong cửa sổ. Rỗng khi chưa đủ lịch sử 90 ngày
     * (tránh gắn nhãn "bán chậm" cho sản phẩm mới hoặc cửa hàng mới mở).
     */
    public List<ProductStock> slowMovers(InventorySummaryDto s, int windowDays, int limit) {
        if (!s.isHasSalesHistory90d()) return List.of();
        Comparator<ProductStock> byWindow = Comparator.comparingLong(r -> sold(r, windowDays));
        return s.getProducts().stream().filter(r -> r.isActive() && r.getPhysical() > 0)
                .sorted(byWindow.thenComparing(ProductStock::getPhysical, Comparator.reverseOrder()))
                .limit(limit).toList();
    }

    // ───────────────────────── helpers ─────────────────────────

    private static long sold(ProductStock r, int windowDays) {
        if (windowDays <= 7) return r.getSold7d();
        if (windowDays <= 30) return r.getSold30d();
        return r.getSold90d();
    }

    public static void classify(ProductStock r, boolean history90, int threshold) {
        StockStatus st;
        if (r.getAvailable() <= 0) {
            st = StockStatus.OUT_OF_STOCK;
        } else if (r.getAvailable() <= threshold) {
            st = StockStatus.LOW_STOCK;
        } else if (r.getDaysOfCover() != null && r.getDaysOfCover() < AT_RISK_DAYS) {
            st = StockStatus.AT_RISK;
        } else if (history90 && r.getSold90d() == 0) {
            st = StockStatus.SLOW_MOVING;
        } else if (!history90 && r.getSold30d() == 0) {
            st = StockStatus.INSUFFICIENT_DATA;
        } else {
            st = StockStatus.NORMAL;
        }
        r.setStatus(st);
        r.setStatusLabel(switch (st) {
            case OUT_OF_STOCK -> "Hết hàng";
            case LOW_STOCK -> "Sắp hết hàng";
            case AT_RISK -> "Nguy cơ hết hàng (< 7 ngày)";
            case SLOW_MOVING -> "Bán chậm (90 ngày không bán)";
            case INSUFFICIENT_DATA -> "Chưa đủ dữ liệu bán hàng";
            case NORMAL -> "Bình thường";
        });
    }

    public Map<Long, Long> soldUnitsLastDays(int days) {
        LocalDateTime now = LocalDateTime.now();
        return unitsByProduct(now.minusDays(Math.max(1, days)), now);
    }

    private Map<Long, Long> unitsByProduct(LocalDateTime start, LocalDateTime end) {
        Map<Long, Long> map = new HashMap<>();
        for (Object[] row : orderItemRepository.sumUnitsSoldByProduct(start, end, RevenuePolicy.REVENUE_STATUSES)) {
            if (row[0] != null) map.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
        }
        return map;
    }

    private static double round(double v, int scale) {
        double f = Math.pow(10, scale);
        return Math.round(v * f) / f;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v != null ? v : BigDecimal.ZERO;
    }
}
