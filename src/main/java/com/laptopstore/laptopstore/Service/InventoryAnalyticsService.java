package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.dto.DeadStockDto;
import com.laptopstore.laptopstore.dto.InventoryAnalyticsDto;
import com.laptopstore.laptopstore.dto.InventorySummaryDto;
import com.laptopstore.laptopstore.dto.InventorySummaryDto.ProductStock;
import com.laptopstore.laptopstore.dto.InventorySummaryDto.StockStatus;
import com.laptopstore.laptopstore.dto.LowStockIntelligenceDto;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Phân tích tồn kho cho trang /admin/analytics/inventory.
 * [DEMO-4C] Toàn bộ số liệu lấy từ InventoryMetricsService (doanh số THỰC theo từng sản phẩm, tồn khả dụng,
 * không còn giá trị giả 999 ngày; "Chưa đủ dữ liệu" được trả về dưới dạng null).
 */
@Service
@Transactional(readOnly = true)
public class InventoryAnalyticsService {

    private final InventoryMetricsService inventoryMetricsService;

    public InventoryAnalyticsService(InventoryMetricsService inventoryMetricsService) {
        this.inventoryMetricsService = inventoryMetricsService;
    }

    /** Danh sách phân tích kho của tất cả sản phẩm (sắp theo số ngày còn bán được tăng dần, chưa đủ dữ liệu ở cuối). */
    public List<InventoryAnalyticsDto> getAllInventoryMetrics() {
        InventorySummaryDto s = inventoryMetricsService.summarize();
        List<InventoryAnalyticsDto> list = new ArrayList<>();
        for (ProductStock r : s.getProducts()) {
            InventoryAnalyticsDto d = new InventoryAnalyticsDto(
                    r.getProductId(),
                    r.getProductName(),
                    r.getBrandName() != null ? r.getBrandName() : "N/A",
                    (int) r.getPhysical(),
                    (int) r.getReserved(),
                    r.getSold7d(),
                    r.getSold30d(),
                    r.getSold90d(),
                    r.getAvgDailySales30d(),
                    r.getDaysOfCover(),
                    r.getSellThrough30dPercent(),
                    r.getStatusLabel()
            );
            d.setAvailableStock((int) r.getAvailable());
            d.setStatus(r.getStatus().name());
            list.add(d);
        }
        list.sort(Comparator.comparing(InventoryAnalyticsDto::getDaysOfInventory, Comparator.nullsLast(Comparator.naturalOrder())));
        return list;
    }

    /** Cảnh báo rủi ro hết hàng: sản phẩm ĐANG BÁN hết hàng/sắp hết/còn bán được dưới 7 ngày. */
    public List<LowStockIntelligenceDto> getLowStockIntelligence() {
        InventorySummaryDto s = inventoryMetricsService.summarize();
        List<LowStockIntelligenceDto> list = new ArrayList<>();
        for (ProductStock r : s.getProducts()) {
            if (!r.isActive()) continue;
            if (r.getStatus() != StockStatus.OUT_OF_STOCK && r.getStatus() != StockStatus.LOW_STOCK
                    && r.getStatus() != StockStatus.AT_RISK) continue;
            String rec;
            if (r.getSold30d() > 0) {
                // Đủ hàng bán 30 ngày theo tốc độ 30 ngày qua
                long need = Math.max(0, (long) Math.ceil(r.getAvgDailySales30d() * 30) - r.getAvailable());
                rec = need > 0
                        ? String.format("Nên nhập thêm khoảng %d máy để đủ bán 30 ngày theo tốc độ 30 ngày qua.", need)
                        : "Tồn khả dụng đủ bán 30 ngày theo tốc độ hiện tại.";
            } else {
                rec = "Chưa có bán hàng trong 30 ngày qua – chưa đủ dữ liệu để đề xuất số lượng nhập.";
            }
            list.add(new LowStockIntelligenceDto(r.getProductId(), r.getProductName(), (int) r.getAvailable(),
                    r.getAvgDailySales30d(), r.getDaysOfCover(), rec));
        }
        list.sort(Comparator.comparing(LowStockIntelligenceDto::getEstimatedDaysRemaining, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(LowStockIntelligenceDto::getCurrentStock));
        return list;
    }

    /**
     * Hàng tồn đọng: sản phẩm đang bán, bán ≤ 1 máy/90 ngày, tồn vật lý ≥ 10.
     * Chỉ trả về khi cửa hàng đã có ≥ 90 ngày lịch sử bán hàng. Vốn đọng tính theo GIÁ NHẬP (null nếu chưa có giá nhập).
     */
    public List<DeadStockDto> getDeadStock() {
        InventorySummaryDto s = inventoryMetricsService.summarize();
        List<DeadStockDto> list = new ArrayList<>();
        if (!s.isHasSalesHistory90d()) {
            return list;
        }
        for (ProductStock r : s.getProducts()) {
            if (r.isActive() && r.getSold90d() <= 1 && r.getPhysical() >= 10) {
                list.add(new DeadStockDto(r.getProductId(), r.getProductName(), (int) r.getPhysical(),
                        r.getSold90d(), r.getStockValueAtCost()));
            }
        }
        list.sort(Comparator.comparing(DeadStockDto::getTiedUpCapital, Comparator.nullsLast(Comparator.reverseOrder())));
        return list;
    }
}
