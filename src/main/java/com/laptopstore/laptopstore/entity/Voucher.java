package com.laptopstore.laptopstore.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "voucher")
public class Voucher {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // Mã voucher (duy nhất)
    @Column(nullable = false, unique = true, length = 50)
    private String code;

    // Giảm theo phần trăm (ví dụ 10%) hoặc theo tiền (ví dụ 100000)
    @Column(precision = 10, scale = 2)
    private BigDecimal discountValue;

    // Kiểu giảm: "PERCENT" hoặc "AMOUNT"
    @Column(length = 20, nullable = false)
    private String discountType;

    // Giá trị đơn hàng tối thiểu để áp dụng
    @Column(precision = 10, scale = 2)
    private BigDecimal minOrderValue;

    // Ngày bắt đầu - kết thúc
    private LocalDateTime startDate;
    private LocalDateTime endDate;

    // Số lượng còn lại
    @Column(nullable = false)
    private Integer quantity = 0;

    // Trạng thái hoạt động
    @Column(nullable = false)
    private Boolean active = true;

    // Mô tả ngắn
    @Column(length = 255)
    private String description;

    // 🔹 [NÂNG CAO] Giới hạn số tiền giảm tối đa (chỉ áp dụng khi discountType = PERCENT)
    // Ví dụ: giảm 10% nhưng tối đa 200.000đ
    @Column(precision = 10, scale = 2)
    private java.math.BigDecimal maxDiscountAmount;

    // 🔹 [NÂNG CAO] Chỉ áp dụng cho sản phẩm thuộc thương hiệu cụ thể (null = áp dụng tất cả)
    @Column(name = "applicable_brand_id")
    private Long applicableBrandId;

    // 🔹 [NÂNG CAO] Giới hạn số lần dùng trên cùng 1 user (null = không giới hạn)
    @Column(name = "usage_limit_per_user")
    private Integer usageLimitPerUser;

    // 🔹 [DEMO-5C-1A] Phạm vi hiển thị/sở hữu: PUBLIC | CLAIM_REQUIRED | PRIVATE (NULL dữ liệu cũ = PUBLIC)
    @Column(name = "visibility", length = 20)
    private String visibility = "PUBLIC";

    @CreationTimestamp
    @Column( nullable = true, updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;


    public Voucher() {
    }

    public Voucher(Long id, String code, BigDecimal discountValue, String discountType, BigDecimal minOrderValue, LocalDateTime startDate, LocalDateTime endDate, Integer quantity, Boolean active, String description, LocalDateTime createdAt, LocalDateTime updatedAt) {
        this.id = id;
        this.code = code;
        this.discountValue = discountValue;
        this.discountType = discountType;
        this.minOrderValue = minOrderValue;
        this.startDate = startDate;
        this.endDate = endDate;
        this.quantity = quantity;
        this.active = active;
        this.description = description;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;

    }

    // ===== Getter & Setter =====
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public BigDecimal getDiscountValue() { return discountValue; }
    public void setDiscountValue(BigDecimal discountValue) { this.discountValue = discountValue; }

    public String getDiscountType() { return discountType; }
    public void setDiscountType(String discountType) { this.discountType = discountType; }

    public BigDecimal getMinOrderValue() { return minOrderValue; }
    public void setMinOrderValue(BigDecimal minOrderValue) { this.minOrderValue = minOrderValue; }

    public LocalDateTime getStartDate() { return startDate; }
    public void setStartDate(LocalDateTime startDate) { this.startDate = startDate; }

    public LocalDateTime getEndDate() { return endDate; }
    public void setEndDate(LocalDateTime endDate) { this.endDate = endDate; }

    public Integer getQuantity() { return quantity; }
    public void setQuantity(Integer quantity) { this.quantity = quantity; }

    public Boolean getActive() { return active; }
    public void setActive(Boolean active) { this.active = active; }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public java.math.BigDecimal getMaxDiscountAmount() { return maxDiscountAmount; }
    public void setMaxDiscountAmount(java.math.BigDecimal maxDiscountAmount) { this.maxDiscountAmount = maxDiscountAmount; }

    public Long getApplicableBrandId() { return applicableBrandId; }
    public void setApplicableBrandId(Long applicableBrandId) { this.applicableBrandId = applicableBrandId; }

    public Integer getUsageLimitPerUser() { return usageLimitPerUser; }
    public void setUsageLimitPerUser(Integer usageLimitPerUser) { this.usageLimitPerUser = usageLimitPerUser; }

    public String getVisibility() { return visibility; }
    public void setVisibility(String visibility) { this.visibility = visibility; }

    @Transient
    public com.laptopstore.laptopstore.enums.VoucherVisibility effectiveVisibility() {
        return com.laptopstore.laptopstore.enums.VoucherVisibility.fromStringOrPublic(this.visibility);
    }

    @Override
    public String toString() {
        return "Voucher{" +
                "id=" + id +
                ", code='" + code + '\'' +
                ", discountValue=" + discountValue +
                ", discountType='" + discountType + '\'' +
                ", minOrderValue=" + minOrderValue +
                ", startDate=" + startDate +
                ", endDate=" + endDate +
                ", quantity=" + quantity +
                ", active=" + active +
                ", description='" + description + '\'' +
                ", createdAt=" + createdAt +
                ", updatedAt=" + updatedAt +
                '}';
    }
}
