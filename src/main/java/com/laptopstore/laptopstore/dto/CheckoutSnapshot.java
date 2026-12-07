package com.laptopstore.laptopstore.dto;

import com.laptopstore.laptopstore.entity.CartItem;
import com.laptopstore.laptopstore.entity.Product;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * [DEMO-4F-A] Ảnh chụp nội dung Checkout mà khách ĐÃ NHÌN THẤY và xác nhận.
 *
 * <p>Được tạo ở {@code GET /checkout} từ dữ liệu của server (giá bán hiệu lực – {@link PriceQuote}), lưu trong
 * HttpSession; client chỉ nhận một {@link #getToken() token} ngẫu nhiên (UUID). Client không gửi giá hay danh sách món,
 * nên không thể sửa giá rồi tự tạo hash mới để vượt kiểm tra.</p>
 *
 * <p>Mỗi dòng gồm productId, variantId, quantity, đơn giá bán sau giảm. Hai giỏ khác nhau nhưng cùng subtotal vẫn
 * khác snapshot.</p>
 */
public final class CheckoutSnapshot implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Một dòng hàng đã xác nhận. {@code variantId} có thể null (sản phẩm không có biến thể).
     *
     * @param quote [DEMO-5A] căn cứ của {@code unitPrice} để hiển thị (giá thường, tên khuyến mãi); có thể null. KHÔNG tham
     *              gia so sánh: đổi sang chương trình khác mà giá không đổi thì khách không phải xác nhận lại.
     */
    public record Line(Long productId, Long variantId, int quantity, BigDecimal unitPrice, String productName, PriceQuote quote)
            implements Serializable {

        public Line(Long productId, Long variantId, int quantity, BigDecimal unitPrice, String productName) {
            this(productId, variantId, quantity, unitPrice, productName, null);
        }

        String key() {
            return productId + ":" + (variantId == null ? "-" : variantId);
        }

        BigDecimal lineTotal() {
            return unitPrice.multiply(BigDecimal.valueOf(quantity));
        }

        String canonical() {
            return key() + ":" + quantity + ":" + normalize(unitPrice);
        }
    }

    private final String token;
    private final Long userId;
    private final Long cartId;
    private final List<Line> lines;
    private final BigDecimal subtotal;
    private final Instant createdAt;

    public CheckoutSnapshot(String token, Long userId, Long cartId, List<Line> lines, Instant createdAt) {
        this.token = Objects.requireNonNull(token);
        this.userId = Objects.requireNonNull(userId);
        this.cartId = cartId;
        this.lines = sorted(lines);
        this.subtotal = this.lines.stream().map(Line::lineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
        this.createdAt = Objects.requireNonNull(createdAt);
    }

    /** Dòng hàng hiện tại của giỏ, đơn giá = giá bán hiệu lực trong {@code quotes} (chính là giá sẽ ghi vào OrderItem). */
    public static List<Line> linesOf(Collection<CartItem> items, Map<Long, PriceQuote> quotes) {
        List<Line> out = new ArrayList<>();
        if (items == null) return out;
        for (CartItem ci : items) {
            Product p = ci.getProduct();
            PriceQuote q = p != null ? quotes.get(p.getId()) : null;
            out.add(new Line(
                    p != null ? p.getId() : null,
                    ci.getVariant() != null ? ci.getVariant().getId() : null,
                    ci.getQuantity(),
                    q != null && q.effectivePrice() != null ? q.effectivePrice() : BigDecimal.ZERO,
                    p != null ? p.getName() : "?", q));
        }
        return out;
    }

    /** Chuỗi chuẩn hóa (thứ tự ổn định) – dùng để so sánh và ghi log, không dùng làm bằng chứng phía client. */
    public String canonical() {
        return lines.stream().map(Line::canonical).collect(Collectors.joining("|"));
    }

    /**
     * Liệt kê khác biệt giữa nội dung đã xác nhận và giỏ hiện tại (rỗng = khớp hoàn toàn).
     * Thông điệp tiếng Việt, chỉ chứa tên sản phẩm, số lượng và giá – không lộ dữ liệu nội bộ.
     */
    public List<String> differencesFrom(List<Line> current) {
        Map<String, Line> before = byKey(lines);
        Map<String, Line> now = byKey(sorted(current));

        List<String> diffs = new ArrayList<>();
        for (Map.Entry<String, Line> e : before.entrySet()) {
            Line b = e.getValue();
            Line n = now.get(e.getKey());
            if (n == null) {
                diffs.add("Đã bị xóa khỏi giỏ: " + b.productName());
            } else {
                if (b.quantity() != n.quantity()) {
                    diffs.add("Số lượng " + b.productName() + " thay đổi: " + b.quantity() + " → " + n.quantity());
                }
                if (b.unitPrice().compareTo(n.unitPrice()) != 0) {
                    diffs.add("Giá " + b.productName() + " thay đổi: " + money(b.unitPrice()) + " → " + money(n.unitPrice()));
                }
            }
        }
        for (Map.Entry<String, Line> e : now.entrySet()) {
            if (!before.containsKey(e.getKey())) {
                diffs.add("Được thêm vào giỏ: " + e.getValue().productName() + " × " + e.getValue().quantity());
            }
        }
        return diffs;
    }

    /** Gộp các dòng trùng sản phẩm/biến thể (cộng số lượng) để so sánh theo nội dung, không theo số bản ghi. */
    private static Map<String, Line> byKey(List<Line> in) {
        Map<String, Line> m = new LinkedHashMap<>();
        for (Line l : in) {
            // Đơn giá thuộc về sản phẩm nên các dòng trùng khóa luôn cùng giá
            m.merge(l.key(), l, (a, b) -> new Line(a.productId(), a.variantId(), a.quantity() + b.quantity(),
                    a.unitPrice(), a.productName(), a.quote()));
        }
        return m;
    }

    private static List<Line> sorted(List<Line> in) {
        List<Line> copy = new ArrayList<>(in == null ? List.of() : in);
        copy.sort(Comparator.comparing((Line l) -> l.productId() == null ? 0L : l.productId())
                .thenComparing(l -> l.variantId() == null ? 0L : l.variantId())
                .thenComparingInt(Line::quantity));
        return Collections.unmodifiableList(copy);
    }

    static String normalize(BigDecimal v) {
        return v == null ? "0" : v.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String money(BigDecimal v) {
        return String.format(Locale.ROOT, "%,.0f ₫", v).replace(',', '.');
    }

    public String getToken() { return token; }
    public Long getUserId() { return userId; }
    public Long getCartId() { return cartId; }
    public List<Line> getLines() { return lines; }
    public BigDecimal getSubtotal() { return subtotal; }
    public Instant getCreatedAt() { return createdAt; }
}
