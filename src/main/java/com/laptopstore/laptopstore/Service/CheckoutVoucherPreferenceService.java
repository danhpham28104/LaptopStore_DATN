package com.laptopstore.laptopstore.Service;

import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * [DEMO-5C-1A] Lưu lựa chọn voucher thủ công của khách theo từng phiên đăng nhập và từng ngữ cảnh đơn hàng
 * (giỏ hàng riêng / phiên Mua ngay riêng), tuyệt đối không dùng trạng thái toàn cục dùng chung giữa các tài khoản hay đơn khác.
 */
@Service
public class CheckoutVoucherPreferenceService {

    static final String SESSION_ATTR = "DEMO5C1A_CHECKOUT_VOUCHER_PREFS";

    public enum Mode {
        MANUAL_CODE,
        NONE
    }

    public record Preference(
            Mode mode,
            String code,
            BigDecimal lastSubtotal,
            BigDecimal lastDiscount,
            String cartFingerprint
    ) implements java.io.Serializable {
    }

    public static String cartContextKey(Long cartId) {
        return "CART:" + (cartId != null ? cartId : "0");
    }

    public static String buyNowContextKey(Long productId, Long variantId, int quantity) {
        return "BUYNOW:" + (productId != null ? productId : 0L)
                + ":" + (variantId != null ? variantId : "NONE")
                + ":" + Math.max(1, quantity);
    }

    public static String fingerprint(List<VoucherService.ProductLine> lines) {
        if (lines == null || lines.isEmpty()) {
            return "";
        }
        return lines.stream()
                .filter(l -> l != null && l.product() != null && l.quantity() > 0)
                .sorted(Comparator.comparing(l -> l.product().getId(), Comparator.nullsLast(Comparator.naturalOrder())))
                .map(l -> {
                    BigDecimal p = l.unitPrice() != null ? l.unitPrice().setScale(0, RoundingMode.HALF_UP) : BigDecimal.ZERO;
                    return l.product().getId() + "x" + l.quantity() + "@" + p.toPlainString();
                })
                .collect(Collectors.joining("|"));
    }

    public Preference get(HttpSession session, Long userId, String contextKey) {
        if (session == null || userId == null || contextKey == null) {
            return null;
        }
        Map<String, Preference> prefs = readMap(session, false);
        if (prefs == null) {
            return null;
        }
        return prefs.get(scopedKey(userId, contextKey));
    }

    public void setManual(HttpSession session, Long userId, String contextKey,
                          String code, BigDecimal subtotal, BigDecimal discount, String cartFingerprint) {
        if (session == null || userId == null || contextKey == null || code == null || code.isBlank()) {
            return;
        }
        Map<String, Preference> prefs = readMap(session, true);
        prefs.put(scopedKey(userId, contextKey),
                new Preference(Mode.MANUAL_CODE, code.trim(), subtotal, discount, cartFingerprint));
    }

    public void setNone(HttpSession session, Long userId, String contextKey,
                        BigDecimal subtotal, String cartFingerprint) {
        if (session == null || userId == null || contextKey == null) {
            return;
        }
        Map<String, Preference> prefs = readMap(session, true);
        prefs.put(scopedKey(userId, contextKey),
                new Preference(Mode.NONE, null, subtotal, BigDecimal.ZERO, cartFingerprint));
    }

    public void clear(HttpSession session, Long userId, String contextKey) {
        if (session == null || userId == null || contextKey == null) {
            return;
        }
        Map<String, Preference> prefs = readMap(session, false);
        if (prefs != null) {
            prefs.remove(scopedKey(userId, contextKey));
        }
    }

    private static String scopedKey(Long userId, String contextKey) {
        return userId + "::" + contextKey;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Preference> readMap(HttpSession session, boolean create) {
        Object attr = session.getAttribute(SESSION_ATTR);
        if (attr instanceof Map<?, ?> map) {
            return (Map<String, Preference>) map;
        }
        if (!create) {
            return null;
        }
        Map<String, Preference> fresh = new ConcurrentHashMap<>();
        session.setAttribute(SESSION_ATTR, fresh);
        return fresh;
    }
}
