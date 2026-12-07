package com.laptopstore.laptopstore.dto;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

/**
 * [DEMO-5A] Kết quả tính giá một sản phẩm tại một thời điểm. Chỉ chứa dữ liệu được phép cho khách xem
 * (không có giá nhập, giá vốn, biên lợi nhuận).
 *
 * @param listPrice      giá niêm yết ({@code Product.price})
 * @param regularPrice   giá thường = giá niêm yết sau {@code salePercent} ({@code Product.getFinalPrice()})
 * @param effectivePrice giá bán hiệu lực = min(giá thường, giá khuyến mãi tốt nhất) – đơn giá sẽ ghi vào OrderItem
 * @param promotion      chương trình đang được áp dụng; {@code null} nếu giá thường đã là giá tốt nhất
 */
public record PriceQuote(Long productId, BigDecimal listPrice, BigDecimal regularPrice, BigDecimal effectivePrice,
                         Applied promotion) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** @param version phiên bản điều kiện đã dùng để tính giá – đối chiếu lại khi ghi lượt dùng. */
    public record Applied(Long campaignId, long version, String name, String description, LocalDateTime endAt)
            implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    public enum Source { LIST, SALE, PROMOTION }

    public static PriceQuote regular(Long productId, BigDecimal listPrice, BigDecimal regularPrice) {
        return new PriceQuote(productId, listPrice, regularPrice, regularPrice, null);
    }

    public Source source() {
        if (promotion != null) return Source.PROMOTION;
        return regularPrice != null && listPrice != null && regularPrice.compareTo(listPrice) < 0 ? Source.SALE : Source.LIST;
    }

    public boolean promoted() {
        return promotion != null;
    }

    /** Tổng số tiền tiết kiệm so với giá niêm yết. */
    public BigDecimal savings() {
        return listPrice == null || effectivePrice == null ? BigDecimal.ZERO : listPrice.subtract(effectivePrice).max(BigDecimal.ZERO);
    }

    /** Phần giảm thêm của chương trình so với giá thường (0 nếu không có khuyến mãi). */
    public BigDecimal promotionDiscount() {
        return promotion == null ? BigDecimal.ZERO : regularPrice.subtract(effectivePrice);
    }

    /** % giảm để hiển thị, làm tròn xuống để không quảng cáo quá mức thật. */
    public int savingsPercent() {
        if (listPrice == null || listPrice.signum() <= 0) return 0;
        return savings().multiply(BigDecimal.valueOf(100)).divide(listPrice, 0, RoundingMode.DOWN).intValue();
    }
}
