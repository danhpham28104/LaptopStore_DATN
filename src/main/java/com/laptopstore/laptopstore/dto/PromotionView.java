package com.laptopstore.laptopstore.dto;

import com.laptopstore.laptopstore.entity.PromotionCampaign;
import com.laptopstore.laptopstore.enums.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** [DEMO-5A] Dữ liệu chương trình cho trang quản trị (chỉ ADMIN). Thời gian là giờ Việt Nam. */
public record PromotionView(Long id, String name, String description, PromotionDiscountType discountType,
                            BigDecimal discountValue, LocalDateTime startAt, LocalDateTime endAt, String timezone,
                            int priority, Integer usageLimit, int usedCount, Integer remainingUses,
                            PromotionStatus status, PromotionEffectiveStatus effectiveStatus, List<Target> targets,
                            long version, LocalDateTime createdAt, String createdBy, LocalDateTime updatedAt, String updatedBy) {

    /** @param name tên sản phẩm/danh mục/thương hiệu; {@code null} nếu đã bị xóa */
    public record Target(PromotionTargetType type, Long id, String name) {}

    /** Kết quả xem trước trước khi lưu: danh sách sản phẩm ảnh hưởng và các xung đột (nếu có thời gian). */
    public record DraftPreview(Preview preview, List<Conflict> conflicts) {}

    /** Một chương trình khác trùng thời gian và trùng sản phẩm. Trùng KHÔNG bị cấm – khách luôn nhận giá thấp nhất. */
    public record Conflict(Long campaignId, String name, PromotionEffectiveStatus effectiveStatus,
                           LocalDateTime overlapFrom, LocalDateTime overlapTo, int sharedProducts, List<Sample> samples) {}

    /** @param winnerCampaignId chương trình được áp dụng nếu cả hai cùng chạy; {@code null} = giá thường tốt hơn cả hai */
    public record Sample(Long productId, String productName, BigDecimal thisPrice, BigDecimal otherPrice, Long winnerCampaignId) {}

    /**
     * Xem trước giá trên từng sản phẩm thuộc phạm vi.
     * @param campaignPrice giá theo riêng chương trình này; {@code null} khi vượt trần giảm giá
     * @param outcome       {@code APPLICABLE | EXCEEDS_MAX_DISCOUNT | NOT_BETTER_THAN_REGULAR}
     */
    public record Preview(int totalProducts, int applicableProducts, boolean truncated, List<Row> rows) {
        public record Row(Long productId, String productName, boolean visible, BigDecimal listPrice, BigDecimal regularPrice,
                          BigDecimal campaignPrice, String outcome) {}
    }

    /** @param discountGiven tổng tiền giảm thêm so với giá thường, tính trên mọi đơn đã tạo (kể cả đơn sau đó bị hủy) */
    public record Usage(int usedCount, Integer usageLimit, Integer remainingUses, long recordedOrders, long units,
                        BigDecimal discountGiven, int page, int totalPages, List<Row> rows) {
        public record Row(Long orderId, Long userId, int units, BigDecimal discountAmount, LocalDateTime createdAt) {}
    }

    public static PromotionView of(PromotionCampaign c, LocalDateTime now, Map<Long, String> productNames, Map<Long, String> categoryNames) {
        return of(c, now, productNames, categoryNames, Map.of());
    }

    public static PromotionView of(PromotionCampaign c, LocalDateTime now, Map<Long, String> productNames,
                                   Map<Long, String> categoryNames, Map<Long, String> brandNames) {
        List<Target> ts = c.getTargets().stream()
                .map(t -> new Target(t.getType(), t.getTargetId(), switch (t.getType()) {
                    case PRODUCT -> productNames.get(t.getTargetId());
                    case CATEGORY -> categoryNames.get(t.getTargetId());
                    case BRAND -> brandNames.get(t.getTargetId());
                }))
                .sorted(Comparator.comparing(Target::type).thenComparing(Target::id)).toList();
        Integer remaining = c.getUsageLimit() == null ? null : Math.max(0, c.getUsageLimit() - c.getUsedCount());
        return new PromotionView(c.getId(), c.getName(), c.getDescription(), c.getDiscountType(), c.getDiscountValue(),
                c.getStartAt(), c.getEndAt(), "Asia/Ho_Chi_Minh", c.getPriority(), c.getUsageLimit(), c.getUsedCount(), remaining,
                c.getStatus(), c.effectiveStatus(now), ts, c.getVersion(), c.getCreatedAt(), c.getCreatedBy(),
                c.getUpdatedAt(), c.getUpdatedBy());
    }
}
