package com.laptopstore.laptopstore.dto;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * [DEMO-4B] Bộ chỉ số bán hàng/doanh thu/lợi nhuận của một kỳ – nguồn số liệu chung cho Dashboard và Analytics.
 *
 * <p>Đơn vị tiền: VND (làm tròn 0 chữ số thập phân). Tỷ lệ: phần trăm, 2 chữ số thập phân.
 * Giá trị {@code null} nghĩa là "không đủ dữ liệu để tính" – giao diện phải hiển thị "Chưa đủ dữ liệu",
 * KHÔNG được hiển thị 0.</p>
 */
public class SalesSummaryDto {

    /** Trạng thái độ tin cậy của giá vốn/lợi nhuận. */
    public enum CostStatus {
        /** Không có đơn ghi nhận doanh thu trong kỳ. */
        NO_SALES,
        /** Mọi đơn vị bán ra đều có giá vốn chốt tại thời điểm xuất kho. */
        EXACT,
        /** Đủ giá vốn nhưng một phần dùng giá nhập HIỆN TẠI thay cho giá chốt (đơn cũ) – là ước tính. */
        ESTIMATED,
        /** Một phần đơn vị bán ra không có giá vốn – lợi nhuận chỉ tính trên phần có giá vốn. */
        INCOMPLETE,
        /** Không đơn vị nào có giá vốn – không tính được lợi nhuận. */
        NO_DATA
    }

    // ── Kỳ báo cáo ──
    private String from;
    private String to;
    private String periodBasis = "Ngày đặt đơn (Order.createdAt)";

    // ── Đếm đơn ──
    private long totalOrders;
    private long revenueOrders;
    private long pendingOrders;
    private long cancelledOrders;
    private long returnRequestedOrders;
    private long returnedOrders;

    // ── Doanh thu (chỉ đơn trong RevenuePolicy.REVENUE_STATUSES) ──
    /** Σ lineTotal (giá bán × số lượng, trước voucher). */
    private BigDecimal grossSales = BigDecimal.ZERO;
    /** Σ Order.discount (voucher). */
    private BigDecimal totalDiscount = BigDecimal.ZERO;
    /** Σ Order.totalAmount = grossSales − totalDiscount. */
    private BigDecimal netRevenue = BigDecimal.ZERO;
    /** Phần netRevenue của đơn đã giao (DA_GIAO_HANG, HOAN_THANH, YEU_CAU_HOAN_TRA). */
    private BigDecimal deliveredRevenue = BigDecimal.ZERO;
    /** Phần netRevenue của đơn đã xác nhận nhưng chưa giao xong. */
    private BigDecimal inProgressRevenue = BigDecimal.ZERO;
    /** Phần netRevenue của đơn đang có yêu cầu hoàn trả (doanh thu có rủi ro). */
    private BigDecimal returnRequestedRevenue = BigDecimal.ZERO;
    /** Phần netRevenue đã thu tiền (Payment PAID). */
    private BigDecimal collectedRevenue = BigDecimal.ZERO;
    /** Phần netRevenue COD chưa thu tiền. */
    private BigDecimal uncollectedCodRevenue = BigDecimal.ZERO;
    /** Phần netRevenue có thanh toán được đánh dấu mô phỏng (SePay Demo) – không phải tiền thật. */
    private BigDecimal simulatedPaymentRevenue = BigDecimal.ZERO;
    private long simulatedPaymentOrders;
    /** netRevenue theo phương thức thanh toán (COD, SEPAY, QR_CODE, UNKNOWN). */
    private Map<String, BigDecimal> revenueByPaymentMethod = new LinkedHashMap<>();

    // ── Ngoài doanh thu (tham khảo) ──
    private BigDecimal pendingAmount = BigDecimal.ZERO;
    private BigDecimal cancelledAmount = BigDecimal.ZERO;
    private BigDecimal returnedAmount = BigDecimal.ZERO;

    // ── Bán hàng ──
    private long itemsSold;
    /** netRevenue / revenueOrders; null nếu không có đơn. */
    private BigDecimal averageOrderValue;

    // ── Giá vốn & lợi nhuận ──
    private CostStatus costStatus = CostStatus.NO_SALES;
    /** Giá vốn của các đơn vị CÓ giá vốn. */
    private BigDecimal cogs;
    /** Doanh thu thuần (đã phân bổ voucher) của các đơn vị có giá vốn – mẫu số của biên lợi nhuận. */
    private BigDecimal costedNetRevenue;
    /** costedNetRevenue − cogs; null khi không có đơn vị nào có giá vốn. */
    private BigDecimal grossProfit;
    /** grossProfit / costedNetRevenue × 100; null khi không tính được. */
    private BigDecimal grossMarginPercent;
    /** Tỷ lệ đơn vị bán ra có giá vốn (%); null khi không có bán hàng. */
    private BigDecimal costCoveragePercent;
    private long unitsWithSnapshotCost;
    private long unitsWithEstimatedCost;
    private long unitsMissingCost;
    private List<String> productsMissingCost = new ArrayList<>();

    // ── Tỷ lệ ──
    /** cancelledOrders / totalOrders × 100; null khi không có đơn. */
    private BigDecimal cancellationRatePercent;

    // ── Chuỗi thời gian & theo sản phẩm ──
    private List<TrendPoint> daily = new ArrayList<>();
    private List<TrendPoint> monthly = new ArrayList<>();
    private List<ProductSales> products = new ArrayList<>();

    /** Một điểm của chuỗi doanh thu theo ngày/tháng. */
    public static class TrendPoint {
        private String period;
        private BigDecimal netRevenue = BigDecimal.ZERO;
        private long revenueOrders;
        private long itemsSold;
        /** Lợi nhuận gộp trên phần có giá vốn; null nếu không có. */
        private BigDecimal grossProfit;
        private long unitsMissingCost;

        public TrendPoint() {}
        public TrendPoint(String period) { this.period = period; }

        public String getPeriod() { return period; }
        public void setPeriod(String period) { this.period = period; }
        public BigDecimal getNetRevenue() { return netRevenue; }
        public void setNetRevenue(BigDecimal netRevenue) { this.netRevenue = netRevenue; }
        public long getRevenueOrders() { return revenueOrders; }
        public void setRevenueOrders(long revenueOrders) { this.revenueOrders = revenueOrders; }
        public long getItemsSold() { return itemsSold; }
        public void setItemsSold(long itemsSold) { this.itemsSold = itemsSold; }
        public BigDecimal getGrossProfit() { return grossProfit; }
        public void setGrossProfit(BigDecimal grossProfit) { this.grossProfit = grossProfit; }
        public long getUnitsMissingCost() { return unitsMissingCost; }
        public void setUnitsMissingCost(long unitsMissingCost) { this.unitsMissingCost = unitsMissingCost; }
    }

    /** Doanh số THỰC của từng sản phẩm trong kỳ (không gán tổng toàn cửa hàng cho từng sản phẩm). */
    public static class ProductSales {
        private Long productId;
        private String productName;
        private String brandName;
        private String categoryName;
        private boolean active;
        private long unitsSold;
        private long orderCount;
        /** Doanh thu thuần đã phân bổ voucher theo tỷ trọng lineTotal trong đơn. */
        private BigDecimal netRevenue = BigDecimal.ZERO;
        private BigDecimal cogs;
        private BigDecimal grossProfit;
        private CostStatus costStatus = CostStatus.NO_SALES;

        public Long getProductId() { return productId; }
        public void setProductId(Long productId) { this.productId = productId; }
        public String getProductName() { return productName; }
        public void setProductName(String productName) { this.productName = productName; }
        public String getBrandName() { return brandName; }
        public void setBrandName(String brandName) { this.brandName = brandName; }
        public String getCategoryName() { return categoryName; }
        public void setCategoryName(String categoryName) { this.categoryName = categoryName; }
        public boolean isActive() { return active; }
        public void setActive(boolean active) { this.active = active; }
        public long getUnitsSold() { return unitsSold; }
        public void setUnitsSold(long unitsSold) { this.unitsSold = unitsSold; }
        public long getOrderCount() { return orderCount; }
        public void setOrderCount(long orderCount) { this.orderCount = orderCount; }
        public BigDecimal getNetRevenue() { return netRevenue; }
        public void setNetRevenue(BigDecimal netRevenue) { this.netRevenue = netRevenue; }
        public BigDecimal getCogs() { return cogs; }
        public void setCogs(BigDecimal cogs) { this.cogs = cogs; }
        public BigDecimal getGrossProfit() { return grossProfit; }
        public void setGrossProfit(BigDecimal grossProfit) { this.grossProfit = grossProfit; }
        public CostStatus getCostStatus() { return costStatus; }
        public void setCostStatus(CostStatus costStatus) { this.costStatus = costStatus; }
    }

    // ── getters / setters ──
    public String getFrom() { return from; }
    public void setFrom(String from) { this.from = from; }
    public String getTo() { return to; }
    public void setTo(String to) { this.to = to; }
    public String getPeriodBasis() { return periodBasis; }
    public void setPeriodBasis(String periodBasis) { this.periodBasis = periodBasis; }
    public long getTotalOrders() { return totalOrders; }
    public void setTotalOrders(long totalOrders) { this.totalOrders = totalOrders; }
    public long getRevenueOrders() { return revenueOrders; }
    public void setRevenueOrders(long revenueOrders) { this.revenueOrders = revenueOrders; }
    public long getPendingOrders() { return pendingOrders; }
    public void setPendingOrders(long pendingOrders) { this.pendingOrders = pendingOrders; }
    public long getCancelledOrders() { return cancelledOrders; }
    public void setCancelledOrders(long cancelledOrders) { this.cancelledOrders = cancelledOrders; }
    public long getReturnRequestedOrders() { return returnRequestedOrders; }
    public void setReturnRequestedOrders(long returnRequestedOrders) { this.returnRequestedOrders = returnRequestedOrders; }
    public long getReturnedOrders() { return returnedOrders; }
    public void setReturnedOrders(long returnedOrders) { this.returnedOrders = returnedOrders; }
    public BigDecimal getGrossSales() { return grossSales; }
    public void setGrossSales(BigDecimal grossSales) { this.grossSales = grossSales; }
    public BigDecimal getTotalDiscount() { return totalDiscount; }
    public void setTotalDiscount(BigDecimal totalDiscount) { this.totalDiscount = totalDiscount; }
    public BigDecimal getNetRevenue() { return netRevenue; }
    public void setNetRevenue(BigDecimal netRevenue) { this.netRevenue = netRevenue; }
    public BigDecimal getDeliveredRevenue() { return deliveredRevenue; }
    public void setDeliveredRevenue(BigDecimal deliveredRevenue) { this.deliveredRevenue = deliveredRevenue; }
    public BigDecimal getInProgressRevenue() { return inProgressRevenue; }
    public void setInProgressRevenue(BigDecimal inProgressRevenue) { this.inProgressRevenue = inProgressRevenue; }
    public BigDecimal getReturnRequestedRevenue() { return returnRequestedRevenue; }
    public void setReturnRequestedRevenue(BigDecimal returnRequestedRevenue) { this.returnRequestedRevenue = returnRequestedRevenue; }
    public BigDecimal getCollectedRevenue() { return collectedRevenue; }
    public void setCollectedRevenue(BigDecimal collectedRevenue) { this.collectedRevenue = collectedRevenue; }
    public BigDecimal getUncollectedCodRevenue() { return uncollectedCodRevenue; }
    public void setUncollectedCodRevenue(BigDecimal uncollectedCodRevenue) { this.uncollectedCodRevenue = uncollectedCodRevenue; }
    public BigDecimal getSimulatedPaymentRevenue() { return simulatedPaymentRevenue; }
    public void setSimulatedPaymentRevenue(BigDecimal simulatedPaymentRevenue) { this.simulatedPaymentRevenue = simulatedPaymentRevenue; }
    public long getSimulatedPaymentOrders() { return simulatedPaymentOrders; }
    public void setSimulatedPaymentOrders(long simulatedPaymentOrders) { this.simulatedPaymentOrders = simulatedPaymentOrders; }
    public Map<String, BigDecimal> getRevenueByPaymentMethod() { return revenueByPaymentMethod; }
    public void setRevenueByPaymentMethod(Map<String, BigDecimal> revenueByPaymentMethod) { this.revenueByPaymentMethod = revenueByPaymentMethod; }
    public BigDecimal getPendingAmount() { return pendingAmount; }
    public void setPendingAmount(BigDecimal pendingAmount) { this.pendingAmount = pendingAmount; }
    public BigDecimal getCancelledAmount() { return cancelledAmount; }
    public void setCancelledAmount(BigDecimal cancelledAmount) { this.cancelledAmount = cancelledAmount; }
    public BigDecimal getReturnedAmount() { return returnedAmount; }
    public void setReturnedAmount(BigDecimal returnedAmount) { this.returnedAmount = returnedAmount; }
    public long getItemsSold() { return itemsSold; }
    public void setItemsSold(long itemsSold) { this.itemsSold = itemsSold; }
    public BigDecimal getAverageOrderValue() { return averageOrderValue; }
    public void setAverageOrderValue(BigDecimal averageOrderValue) { this.averageOrderValue = averageOrderValue; }
    public CostStatus getCostStatus() { return costStatus; }
    public void setCostStatus(CostStatus costStatus) { this.costStatus = costStatus; }
    public BigDecimal getCogs() { return cogs; }
    public void setCogs(BigDecimal cogs) { this.cogs = cogs; }
    public BigDecimal getCostedNetRevenue() { return costedNetRevenue; }
    public void setCostedNetRevenue(BigDecimal costedNetRevenue) { this.costedNetRevenue = costedNetRevenue; }
    public BigDecimal getGrossProfit() { return grossProfit; }
    public void setGrossProfit(BigDecimal grossProfit) { this.grossProfit = grossProfit; }
    public BigDecimal getGrossMarginPercent() { return grossMarginPercent; }
    public void setGrossMarginPercent(BigDecimal grossMarginPercent) { this.grossMarginPercent = grossMarginPercent; }
    public BigDecimal getCostCoveragePercent() { return costCoveragePercent; }
    public void setCostCoveragePercent(BigDecimal costCoveragePercent) { this.costCoveragePercent = costCoveragePercent; }
    public long getUnitsWithSnapshotCost() { return unitsWithSnapshotCost; }
    public void setUnitsWithSnapshotCost(long unitsWithSnapshotCost) { this.unitsWithSnapshotCost = unitsWithSnapshotCost; }
    public long getUnitsWithEstimatedCost() { return unitsWithEstimatedCost; }
    public void setUnitsWithEstimatedCost(long unitsWithEstimatedCost) { this.unitsWithEstimatedCost = unitsWithEstimatedCost; }
    public long getUnitsMissingCost() { return unitsMissingCost; }
    public void setUnitsMissingCost(long unitsMissingCost) { this.unitsMissingCost = unitsMissingCost; }
    public List<String> getProductsMissingCost() { return productsMissingCost; }
    public void setProductsMissingCost(List<String> productsMissingCost) { this.productsMissingCost = productsMissingCost; }
    public BigDecimal getCancellationRatePercent() { return cancellationRatePercent; }
    public void setCancellationRatePercent(BigDecimal cancellationRatePercent) { this.cancellationRatePercent = cancellationRatePercent; }
    public List<TrendPoint> getDaily() { return daily; }
    public void setDaily(List<TrendPoint> daily) { this.daily = daily; }
    public List<TrendPoint> getMonthly() { return monthly; }
    public void setMonthly(List<TrendPoint> monthly) { this.monthly = monthly; }
    public List<ProductSales> getProducts() { return products; }
    public void setProducts(List<ProductSales> products) { this.products = products; }

    /** Lợi nhuận được phép hiển thị như số chính xác hay không (EXACT). */
    public boolean isProfitExact() { return costStatus == CostStatus.EXACT; }
}
