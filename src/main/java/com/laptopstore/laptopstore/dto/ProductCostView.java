package com.laptopstore.laptopstore.dto;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * [DEMO-4E-C] Giá nhập của một sản phẩm và các biến thể, kèm giá vốn HIỆU LỰC mà hệ thống sẽ dùng.
 *
 * <ul>
 *   <li>{@code importPriceStatus}: {@code SET} (&gt; 0), {@code ZERO} (= 0, đã xác nhận), {@code MISSING} (chưa có dữ liệu).</li>
 *   <li>{@code costSource}: {@code VARIANT} (giá riêng biến thể), {@code PRODUCT} (dùng giá cấp sản phẩm),
 *       {@code NONE} (thiếu giá vốn – lợi nhuận sẽ INCOMPLETE/NO_DATA, không coi là 0).</li>
 * </ul>
 */
public class ProductCostView {

    public enum ImportPriceStatus { SET, ZERO, MISSING }
    public enum CostSource { VARIANT, PRODUCT, NONE }

    private Long productId;
    private String productCode;
    private String productName;
    /** Giá bán hiện hành (sau % giảm) – chỉ để tham chiếu, API giá nhập không bao giờ sửa. */
    private BigDecimal salePrice;
    private boolean hasVariants;
    private BigDecimal importPrice;
    private ImportPriceStatus importPriceStatus;
    /** Với sản phẩm không có biến thể: giá vốn hiệu lực. Có biến thể: xem từng biến thể. */
    private BigDecimal effectiveImportPrice;
    private CostSource costSource;
    private List<VariantCost> variants = new ArrayList<>();
    private int variantsUsingProductPrice;
    private int variantsMissingCost;
    /** Dòng hàng thuộc đơn tính doanh thu đã CHỐT giá vốn – không bị ảnh hưởng khi đổi giá nhập. */
    private long revenueItemsWithLockedCost;
    /** Dòng hàng thuộc đơn tính doanh thu CHƯA chốt giá vốn – sẽ tính theo giá nhập hiện hành (ESTIMATED) hoặc thiếu giá vốn. */
    private long revenueItemsWithoutLockedCost;
    private List<String> warnings = new ArrayList<>();

    public static class VariantCost {
        private Long variantId;
        private String label;
        private BigDecimal importPrice;
        private ImportPriceStatus importPriceStatus;
        private BigDecimal effectiveImportPrice;
        private CostSource costSource;

        public Long getVariantId() { return variantId; }
        public void setVariantId(Long variantId) { this.variantId = variantId; }
        public String getLabel() { return label; }
        public void setLabel(String label) { this.label = label; }
        public BigDecimal getImportPrice() { return importPrice; }
        public void setImportPrice(BigDecimal importPrice) { this.importPrice = importPrice; }
        public ImportPriceStatus getImportPriceStatus() { return importPriceStatus; }
        public void setImportPriceStatus(ImportPriceStatus importPriceStatus) { this.importPriceStatus = importPriceStatus; }
        public BigDecimal getEffectiveImportPrice() { return effectiveImportPrice; }
        public void setEffectiveImportPrice(BigDecimal effectiveImportPrice) { this.effectiveImportPrice = effectiveImportPrice; }
        public CostSource getCostSource() { return costSource; }
        public void setCostSource(CostSource costSource) { this.costSource = costSource; }
    }

    public Long getProductId() { return productId; }
    public void setProductId(Long productId) { this.productId = productId; }
    public String getProductCode() { return productCode; }
    public void setProductCode(String productCode) { this.productCode = productCode; }
    public String getProductName() { return productName; }
    public void setProductName(String productName) { this.productName = productName; }
    public BigDecimal getSalePrice() { return salePrice; }
    public void setSalePrice(BigDecimal salePrice) { this.salePrice = salePrice; }
    public boolean isHasVariants() { return hasVariants; }
    public void setHasVariants(boolean hasVariants) { this.hasVariants = hasVariants; }
    public BigDecimal getImportPrice() { return importPrice; }
    public void setImportPrice(BigDecimal importPrice) { this.importPrice = importPrice; }
    public ImportPriceStatus getImportPriceStatus() { return importPriceStatus; }
    public void setImportPriceStatus(ImportPriceStatus importPriceStatus) { this.importPriceStatus = importPriceStatus; }
    public BigDecimal getEffectiveImportPrice() { return effectiveImportPrice; }
    public void setEffectiveImportPrice(BigDecimal effectiveImportPrice) { this.effectiveImportPrice = effectiveImportPrice; }
    public CostSource getCostSource() { return costSource; }
    public void setCostSource(CostSource costSource) { this.costSource = costSource; }
    public List<VariantCost> getVariants() { return variants; }
    public void setVariants(List<VariantCost> variants) { this.variants = variants; }
    public int getVariantsUsingProductPrice() { return variantsUsingProductPrice; }
    public void setVariantsUsingProductPrice(int v) { this.variantsUsingProductPrice = v; }
    public int getVariantsMissingCost() { return variantsMissingCost; }
    public void setVariantsMissingCost(int v) { this.variantsMissingCost = v; }
    public long getRevenueItemsWithLockedCost() { return revenueItemsWithLockedCost; }
    public void setRevenueItemsWithLockedCost(long v) { this.revenueItemsWithLockedCost = v; }
    public long getRevenueItemsWithoutLockedCost() { return revenueItemsWithoutLockedCost; }
    public void setRevenueItemsWithoutLockedCost(long v) { this.revenueItemsWithoutLockedCost = v; }
    public List<String> getWarnings() { return warnings; }
    public void setWarnings(List<String> warnings) { this.warnings = warnings; }
}
