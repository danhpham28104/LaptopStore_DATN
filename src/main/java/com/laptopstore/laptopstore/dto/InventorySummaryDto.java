package com.laptopstore.laptopstore.dto;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * [DEMO-4C] Chỉ số tồn kho chuẩn hóa – nguồn chung cho Dashboard và trang Phân tích tồn kho.
 *
 * <p>Định nghĩa:</p>
 * <ul>
 *   <li>physical (tồn vật lý) = Σ stock của biến thể nếu sản phẩm có biến thể, ngược lại Product.stock.</li>
 *   <li>reserved (đang giữ cho đơn chờ xác nhận) = Σ reservedStock tương ứng.</li>
 *   <li>available (có thể bán) = max(0, physical − reserved).</li>
 *   <li>Doanh số theo sản phẩm = Σ quantity của CHÍNH sản phẩm đó trong cửa sổ, chỉ đơn tính doanh thu (RevenuePolicy).</li>
 *   <li>daysOfCover = available / (sold30 / 30); null khi 30 ngày qua không bán được đơn vị nào ("Chưa đủ dữ liệu").</li>
 *   <li>Nhãn hàng chậm bán chỉ gán khi cửa hàng đã có ≥ 90 ngày lịch sử bán hàng.</li>
 * </ul>
 */
public class InventorySummaryDto {

    public enum StockStatus {
        OUT_OF_STOCK, LOW_STOCK, AT_RISK, SLOW_MOVING, NORMAL,
        /** Chưa đủ lịch sử bán hàng để đánh giá tốc độ bán. */
        INSUFFICIENT_DATA
    }

    private String asOf;
    private int lowStockThreshold;
    private boolean hasSalesHistory90d;
    private String earliestSaleDate;

    private long productCount;
    private long activeProductCount;
    private long hiddenProductCount;

    private long physicalStock;
    private long reservedStock;
    private long availableStock;

    /** Chỉ tính sản phẩm đang bán (active). */
    private long outOfStockCount;
    private long lowStockCount;
    private long atRiskCount;
    private long slowMovingCount;

    /** Giá trị tồn theo giá vốn: Σ physical × giá nhập (chỉ phần có giá nhập). null nếu không có giá nhập nào. */
    private BigDecimal stockValueAtCost;
    /** Tỷ lệ đơn vị tồn có giá nhập (%). null nếu không có tồn. */
    private BigDecimal stockCostCoveragePercent;
    /** Giá trị tồn theo giá bán hiện tại (tham khảo, KHÔNG phải vốn). */
    private BigDecimal stockValueAtRetail = BigDecimal.ZERO;

    private long unitsSold30d;

    private List<ProductStock> products = new ArrayList<>();

    public static class ProductStock {
        private Long productId;
        private String productName;
        private String brandName;
        private boolean active;
        private long physical;
        private long reserved;
        private long available;
        private long sold7d;
        private long sold30d;
        private long sold90d;
        private double avgDailySales30d;
        private Double daysOfCover;
        private Double sellThrough30dPercent;
        private BigDecimal unitImportPrice;
        private BigDecimal stockValueAtCost;
        private StockStatus status;
        private String statusLabel;

        public Long getProductId() { return productId; }
        public void setProductId(Long productId) { this.productId = productId; }
        public String getProductName() { return productName; }
        public void setProductName(String productName) { this.productName = productName; }
        public String getBrandName() { return brandName; }
        public void setBrandName(String brandName) { this.brandName = brandName; }
        public boolean isActive() { return active; }
        public void setActive(boolean active) { this.active = active; }
        public long getPhysical() { return physical; }
        public void setPhysical(long physical) { this.physical = physical; }
        public long getReserved() { return reserved; }
        public void setReserved(long reserved) { this.reserved = reserved; }
        public long getAvailable() { return available; }
        public void setAvailable(long available) { this.available = available; }
        public long getSold7d() { return sold7d; }
        public void setSold7d(long sold7d) { this.sold7d = sold7d; }
        public long getSold30d() { return sold30d; }
        public void setSold30d(long sold30d) { this.sold30d = sold30d; }
        public long getSold90d() { return sold90d; }
        public void setSold90d(long sold90d) { this.sold90d = sold90d; }
        public double getAvgDailySales30d() { return avgDailySales30d; }
        public void setAvgDailySales30d(double avgDailySales30d) { this.avgDailySales30d = avgDailySales30d; }
        public Double getDaysOfCover() { return daysOfCover; }
        public void setDaysOfCover(Double daysOfCover) { this.daysOfCover = daysOfCover; }
        public Double getSellThrough30dPercent() { return sellThrough30dPercent; }
        public void setSellThrough30dPercent(Double sellThrough30dPercent) { this.sellThrough30dPercent = sellThrough30dPercent; }
        public BigDecimal getUnitImportPrice() { return unitImportPrice; }
        public void setUnitImportPrice(BigDecimal unitImportPrice) { this.unitImportPrice = unitImportPrice; }
        public BigDecimal getStockValueAtCost() { return stockValueAtCost; }
        public void setStockValueAtCost(BigDecimal stockValueAtCost) { this.stockValueAtCost = stockValueAtCost; }
        public StockStatus getStatus() { return status; }
        public void setStatus(StockStatus status) { this.status = status; }
        public String getStatusLabel() { return statusLabel; }
        public void setStatusLabel(String statusLabel) { this.statusLabel = statusLabel; }
    }

    public String getAsOf() { return asOf; }
    public void setAsOf(String asOf) { this.asOf = asOf; }
    public int getLowStockThreshold() { return lowStockThreshold; }
    public void setLowStockThreshold(int lowStockThreshold) { this.lowStockThreshold = lowStockThreshold; }
    public boolean isHasSalesHistory90d() { return hasSalesHistory90d; }
    public void setHasSalesHistory90d(boolean hasSalesHistory90d) { this.hasSalesHistory90d = hasSalesHistory90d; }
    public String getEarliestSaleDate() { return earliestSaleDate; }
    public void setEarliestSaleDate(String earliestSaleDate) { this.earliestSaleDate = earliestSaleDate; }
    public long getProductCount() { return productCount; }
    public void setProductCount(long productCount) { this.productCount = productCount; }
    public long getActiveProductCount() { return activeProductCount; }
    public void setActiveProductCount(long activeProductCount) { this.activeProductCount = activeProductCount; }
    public long getHiddenProductCount() { return hiddenProductCount; }
    public void setHiddenProductCount(long hiddenProductCount) { this.hiddenProductCount = hiddenProductCount; }
    public long getPhysicalStock() { return physicalStock; }
    public void setPhysicalStock(long physicalStock) { this.physicalStock = physicalStock; }
    public long getReservedStock() { return reservedStock; }
    public void setReservedStock(long reservedStock) { this.reservedStock = reservedStock; }
    public long getAvailableStock() { return availableStock; }
    public void setAvailableStock(long availableStock) { this.availableStock = availableStock; }
    public long getOutOfStockCount() { return outOfStockCount; }
    public void setOutOfStockCount(long outOfStockCount) { this.outOfStockCount = outOfStockCount; }
    public long getLowStockCount() { return lowStockCount; }
    public void setLowStockCount(long lowStockCount) { this.lowStockCount = lowStockCount; }
    public long getAtRiskCount() { return atRiskCount; }
    public void setAtRiskCount(long atRiskCount) { this.atRiskCount = atRiskCount; }
    public long getSlowMovingCount() { return slowMovingCount; }
    public void setSlowMovingCount(long slowMovingCount) { this.slowMovingCount = slowMovingCount; }
    public BigDecimal getStockValueAtCost() { return stockValueAtCost; }
    public void setStockValueAtCost(BigDecimal stockValueAtCost) { this.stockValueAtCost = stockValueAtCost; }
    public BigDecimal getStockCostCoveragePercent() { return stockCostCoveragePercent; }
    public void setStockCostCoveragePercent(BigDecimal stockCostCoveragePercent) { this.stockCostCoveragePercent = stockCostCoveragePercent; }
    public BigDecimal getStockValueAtRetail() { return stockValueAtRetail; }
    public void setStockValueAtRetail(BigDecimal stockValueAtRetail) { this.stockValueAtRetail = stockValueAtRetail; }
    public long getUnitsSold30d() { return unitsSold30d; }
    public void setUnitsSold30d(long unitsSold30d) { this.unitsSold30d = unitsSold30d; }
    public List<ProductStock> getProducts() { return products; }
    public void setProducts(List<ProductStock> products) { this.products = products; }
}
