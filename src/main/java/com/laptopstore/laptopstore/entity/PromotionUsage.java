package com.laptopstore.laptopstore.entity;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * [DEMO-5A] Sổ ghi lượt dùng: mỗi (chương trình, đơn hàng) tối đa một dòng, ghi trong chính giao dịch tạo đơn nên đơn
 * rollback thì lượt dùng cũng rollback.
 *
 * <p>Không khóa ngoại tới {@code orders}: đơn đã hủy có thể bị xóa ({@code deleteOrderSafely}) mà sổ vẫn cần ở lại.
 * Hủy/hoàn trả đơn hiện KHÔNG trả lượt (chính sách chờ duyệt – tài liệu 25).</p>
 */
@Entity
@Table(name = "promotion_usage",
        uniqueConstraints = @UniqueConstraint(name = "uk_promotion_usage_campaign_order", columnNames = {"campaign_id", "order_id"}))
public class PromotionUsage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "campaign_id", nullable = false)
    private Long campaignId;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** Số máy trong đơn được hưởng chương trình này. */
    @Column(nullable = false)
    private int units;

    /** Tổng tiền giảm thêm so với giá thường (sau % giảm sẵn có) nhờ chương trình. */
    @Column(name = "discount_amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal discountAmount;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected PromotionUsage() {
    }

    public PromotionUsage(Long campaignId, Long orderId, Long userId, int units, BigDecimal discountAmount, LocalDateTime createdAt) {
        this.campaignId = campaignId;
        this.orderId = orderId;
        this.userId = userId;
        this.units = units;
        this.discountAmount = discountAmount;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public Long getCampaignId() { return campaignId; }
    public Long getOrderId() { return orderId; }
    public Long getUserId() { return userId; }
    public int getUnits() { return units; }
    public BigDecimal getDiscountAmount() { return discountAmount; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
