package com.laptopstore.laptopstore.entity;

import com.laptopstore.laptopstore.enums.PromotionDiscountType;
import com.laptopstore.laptopstore.enums.PromotionEffectiveStatus;
import com.laptopstore.laptopstore.enums.PromotionStatus;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;

/**
 * [DEMO-5A] Chương trình khuyến mãi tác động vào <b>giá bán của sản phẩm</b>. KHÔNG phải {@link Voucher}: voucher do khách
 * nhập mã và trừ vào tổng đơn sau khi giá bán đã xác định.
 *
 * <ul>
 *   <li>Thời gian là giờ Việt Nam ({@code Asia/Ho_Chi_Minh}), hiệu lực trong khoảng {@code [startAt, endAt)}.</li>
 *   <li>{@link #version}: khóa lạc quan giữa các Admin <b>và</b> "dấu vân tay" của điều kiện khuyến mãi. Lúc đặt hàng,
 *       lượt dùng chỉ được ghi nếu version vẫn đúng version đã dùng để tính giá.</li>
 *   <li>{@link #usedCount}: {@code updatable = false} – chỉ tăng bằng câu UPDATE nguyên tử trong giao dịch đặt hàng
 *       ({@code PromotionCampaignRepository.claimUse}); Admin lưu chương trình không bao giờ ghi đè số lượt.</li>
 * </ul>
 */
@Entity
@Table(name = "promotion_campaign",
        indexes = @Index(name = "idx_promotion_campaign_running", columnList = "status, start_at, end_at"))
public class PromotionCampaign {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Tên công khai, khách hàng nhìn thấy. */
    @Column(nullable = false, length = 150)
    private String name;

    /** Mô tả công khai. */
    @Column(length = 500)
    private String description;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "discount_type", nullable = false, length = 20)
    private PromotionDiscountType discountType;

    @Column(name = "discount_value", nullable = false, precision = 19, scale = 2)
    private BigDecimal discountValue;

    @Column(name = "start_at", nullable = false)
    private LocalDateTime startAt;

    @Column(name = "end_at", nullable = false)
    private LocalDateTime endAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private PromotionStatus status = PromotionStatus.DRAFT;

    /** Chỉ dùng khi hai chương trình cho CÙNG giá: số lớn hơn được chọn. */
    @Column(nullable = false)
    private int priority = 0;

    /** Tổng số ĐƠN HÀNG được hưởng; {@code null} = không giới hạn. */
    @Column(name = "usage_limit")
    private Integer usageLimit;

    @Column(name = "used_count", nullable = false, updatable = false)
    private int usedCount = 0;

    @Version
    @Column(nullable = false)
    private long version;

    @ElementCollection(fetch = FetchType.LAZY)
    @CollectionTable(name = "promotion_target",
            joinColumns = @JoinColumn(name = "campaign_id", nullable = false),
            foreignKey = @ForeignKey(name = "fk_promotion_target_campaign"),
            indexes = @Index(name = "idx_promotion_target_lookup", columnList = "target_type, target_id"))
    private Set<PromotionTarget> targets = new HashSet<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "created_by", length = 100, updatable = false)
    private String createdBy;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "updated_by", length = 100)
    private String updatedBy;

    /** Trạng thái thực tế tại {@code now} (giờ Việt Nam). */
    public PromotionEffectiveStatus effectiveStatus(LocalDateTime now) {
        if (status == PromotionStatus.DRAFT) return PromotionEffectiveStatus.DRAFT;
        if (!now.isBefore(endAt)) return PromotionEffectiveStatus.EXPIRED;
        if (status == PromotionStatus.PAUSED) return PromotionEffectiveStatus.PAUSED;
        if (isExhausted()) return PromotionEffectiveStatus.EXHAUSTED;
        if (now.isBefore(startAt)) return PromotionEffectiveStatus.SCHEDULED;
        return PromotionEffectiveStatus.ACTIVE;
    }

    public boolean isExhausted() {
        return usageLimit != null && usedCount >= usageLimit;
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public PromotionDiscountType getDiscountType() { return discountType; }
    public void setDiscountType(PromotionDiscountType discountType) { this.discountType = discountType; }
    public BigDecimal getDiscountValue() { return discountValue; }
    public void setDiscountValue(BigDecimal discountValue) { this.discountValue = discountValue; }
    public LocalDateTime getStartAt() { return startAt; }
    public void setStartAt(LocalDateTime startAt) { this.startAt = startAt; }
    public LocalDateTime getEndAt() { return endAt; }
    public void setEndAt(LocalDateTime endAt) { this.endAt = endAt; }
    public PromotionStatus getStatus() { return status; }
    public void setStatus(PromotionStatus status) { this.status = status; }
    public int getPriority() { return priority; }
    public void setPriority(int priority) { this.priority = priority; }
    public Integer getUsageLimit() { return usageLimit; }
    public void setUsageLimit(Integer usageLimit) { this.usageLimit = usageLimit; }
    public int getUsedCount() { return usedCount; }
    public long getVersion() { return version; }
    public Set<PromotionTarget> getTargets() { return targets; }

    /** Thay toàn bộ phạm vi; không đụng collection nếu nội dung không đổi. */
    public void replaceTargets(Set<PromotionTarget> wanted) {
        targets.retainAll(wanted);
        targets.addAll(wanted);
    }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public String getCreatedBy() { return createdBy; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public String getUpdatedBy() { return updatedBy; }

    public void markCreated(String actor, LocalDateTime now) {
        this.createdAt = now;
        this.createdBy = actor;
        markUpdated(actor, now);
    }

    public void markUpdated(String actor, LocalDateTime now) {
        this.updatedAt = now;
        this.updatedBy = actor;
    }
}
