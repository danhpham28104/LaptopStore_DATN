package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.entity.PromotionCampaign;
import com.laptopstore.laptopstore.entity.PromotionTarget;
import com.laptopstore.laptopstore.enums.PromotionDiscountType;
import com.laptopstore.laptopstore.enums.PromotionTargetType;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * [DEMO-5A] CHÍNH SÁCH GIÁ – thuần hàm, không truy cập database.
 *
 * <ol>
 *   <li><b>Không cộng dồn ở tầng sản phẩm.</b> Giá thường ({@code salePercent}) và giá khuyến mãi đều tính từ giá niêm yết;
 *       giá bán hiệu lực là giá <b>thấp nhất</b>.</li>
 *   <li>Nhiều chương trình: giá thấp nhất → {@code priority} cao hơn → {@code id} nhỏ hơn. Không phụ thuộc thứ tự DB.</li>
 *   <li>Khuyến mãi không rẻ hơn giá thường thì không được áp dụng (và không tốn lượt).</li>
 *   <li>Tổng giảm tối đa {@value #MAX_DISCOUNT_PERCENT}% giá niêm yết – bằng trần {@code salePercent} hiện có. Chương trình
 *       vượt trần với một sản phẩm thì KHÔNG áp dụng cho sản phẩm đó (không tự cắt bớt).</li>
 *   <li>Giá khuyến mãi làm tròn tới 1 ₫ (HALF_UP).</li>
 *   <li>Voucher áp dụng sau, trên giá bán hiệu lực ({@link VoucherService}).</li>
 * </ol>
 */
public final class PricingPolicy {

    public static final int MAX_DISCOUNT_PERCENT = 90;

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal FLOOR_RATIO = BigDecimal.valueOf(100 - MAX_DISCOUNT_PERCENT).divide(HUNDRED);

    private PricingPolicy() {
    }

    /** Bản sao bất biến của một chương trình, tách khỏi persistence context. */
    public record Campaign(Long id, long version, String name, String description, PromotionDiscountType type,
                           BigDecimal value, int priority, LocalDateTime endAt,
                           Set<Long> productIds, Set<Long> categoryIds, Set<Long> brandIds) {

        /** Khởi tạo tương thích ngược không truyền brandIds. */
        public Campaign(Long id, long version, String name, String description, PromotionDiscountType type,
                        BigDecimal value, int priority, LocalDateTime endAt,
                        Set<Long> productIds, Set<Long> categoryIds) {
            this(id, version, name, description, type, value, priority, endAt, productIds, categoryIds, Set.of());
        }

        public static Campaign of(PromotionCampaign c) {
            return new Campaign(c.getId(), c.getVersion(), c.getName(), c.getDescription(), c.getDiscountType(),
                    c.getDiscountValue(), c.getPriority(), c.getEndAt(),
                    ids(c, PromotionTargetType.PRODUCT), ids(c, PromotionTargetType.CATEGORY), ids(c, PromotionTargetType.BRAND));
        }

        private static Set<Long> ids(PromotionCampaign c, PromotionTargetType t) {
            return c.getTargets().stream().filter(x -> x.getType() == t).map(PromotionTarget::getTargetId)
                    .collect(Collectors.toUnmodifiableSet());
        }

        public boolean covers(Long productId, Long categoryId) {
            return covers(productId, categoryId, null);
        }

        public boolean covers(Long productId, Long categoryId, Long brandId) {
            return productIds.contains(productId)
                    || (categoryId != null && categoryIds.contains(categoryId))
                    || (brandId != null && brandIds.contains(brandId));
        }
    }

    public enum Outcome { APPLICABLE, EXCEEDS_MAX_DISCOUNT, NOT_BETTER_THAN_REGULAR }

    /** @param price giá sau khuyến mãi, {@code null} khi vượt trần giảm giá */
    public record Evaluation(Outcome outcome, BigDecimal price) {}

    /** Giá của một chương trình trên một sản phẩm (chưa xét phạm vi, thời gian, lượt dùng). */
    public static Evaluation evaluate(PromotionDiscountType type, BigDecimal value, BigDecimal listPrice, BigDecimal regularPrice) {
        BigDecimal discount = type == PromotionDiscountType.PERCENT
                ? listPrice.multiply(value).divide(HUNDRED)   // chia 100 luôn hữu hạn
                : value;
        BigDecimal raw = listPrice.subtract(discount);
        BigDecimal price = raw.setScale(0, RoundingMode.HALF_UP);
        if (price.signum() <= 0 || raw.compareTo(listPrice.multiply(FLOOR_RATIO)) < 0) {
            return new Evaluation(Outcome.EXCEEDS_MAX_DISCOUNT, null);
        }
        return new Evaluation(price.compareTo(regularPrice) < 0 ? Outcome.APPLICABLE : Outcome.NOT_BETTER_THAN_REGULAR, price);
    }

    /** Giá bán hiệu lực của một sản phẩm (tương thích ngược không truyền brandId). */
    public static PriceQuote quote(Long productId, Long categoryId, BigDecimal listPrice, BigDecimal regularPrice,
                                   Collection<Campaign> running) {
        return quote(productId, categoryId, null, listPrice, regularPrice, running);
    }

    /** Giá bán hiệu lực của một sản phẩm khi các chương trình {@code running} đang chạy. */
    public static PriceQuote quote(Long productId, Long categoryId, Long brandId, BigDecimal listPrice, BigDecimal regularPrice,
                                   Collection<Campaign> running) {
        if (productId == null || listPrice == null || regularPrice == null) {
            return PriceQuote.regular(productId, listPrice, regularPrice);
        }
        record Candidate(Campaign campaign, BigDecimal price) {}
        return running.stream()
                .filter(c -> c.covers(productId, categoryId, brandId))
                .map(c -> {
                    Evaluation e = evaluate(c.type(), c.value(), listPrice, regularPrice);
                    return new Candidate(c, e.outcome() == Outcome.APPLICABLE ? e.price() : null);
                })
                .filter(c -> c.price() != null)
                .min(Comparator.comparing(Candidate::price)
                        .thenComparing(c -> -c.campaign().priority())
                        .thenComparing(c -> c.campaign().id()))
                .map(c -> new PriceQuote(productId, listPrice, regularPrice, c.price(),
                        new PriceQuote.Applied(c.campaign().id(), c.campaign().version(), c.campaign().name(),
                                c.campaign().description(), c.campaign().endAt())))
                .orElseGet(() -> PriceQuote.regular(productId, listPrice, regularPrice));
    }
}
