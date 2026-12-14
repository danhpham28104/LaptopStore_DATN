package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.Service.CheckoutVoucherPreferenceService;
import com.laptopstore.laptopstore.Service.PricingService;
import com.laptopstore.laptopstore.Service.ProductService;
import com.laptopstore.laptopstore.Service.VoucherService;
import com.laptopstore.laptopstore.entity.Cart;
import com.laptopstore.laptopstore.entity.CartItem;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/voucher")
public class VoucherController {

    @Autowired private VoucherService voucherService;
    @Autowired private UserRepository userRepository;
    @Autowired private CartService cartService;
    @Autowired private ProductService productService;
    @Autowired private PricingService pricingService;
    @Autowired private CheckoutVoucherPreferenceService preferenceService;

    private record CheckoutTarget(boolean ok, String errorMessage, String contextKey, List<VoucherService.ProductLine> lines) {
    }

    private CheckoutTarget resolveTarget(User user, Long productId, Long variantId, int quantity) {
        List<VoucherService.ProductLine> lines = new ArrayList<>();
        if (productId != null) {
            Product product = productService.getProductById(productId).orElse(null);
            if (product == null || !product.isActive() || product.isDeleted()) {
                return new CheckoutTarget(false, "Sản phẩm không tồn tại hoặc đã ngừng kinh doanh.", null, List.of());
            }
            int safeQty = Math.max(1, quantity);
            Long effectiveVariantId = variantId;
            if (effectiveVariantId == null && product.getVariants() != null && !product.getVariants().isEmpty()) {
                effectiveVariantId = product.getVariants().stream()
                        .filter(v -> v.getAvailableStock() > 0)
                        .findFirst()
                        .orElse(product.getVariants().get(0))
                        .getId();
            }
            lines.add(new VoucherService.ProductLine(product, safeQty, pricingService.effectivePrice(product)));
            String ctxKey = CheckoutVoucherPreferenceService.buyNowContextKey(productId, effectiveVariantId, safeQty);
            return new CheckoutTarget(true, null, ctxKey, lines);
        }

        Cart cart = cartService.getOrCreateCart(user);
        cartService.syncCartPrices(cart);
        if (cart.getItems() == null || cart.getItems().isEmpty()) {
            return new CheckoutTarget(false, "Giỏ hàng trống, không thể áp dụng mã giảm giá.", null, List.of());
        }
        Map<Long, com.laptopstore.laptopstore.dto.PriceQuote> quotes =
                pricingService.quoteAll(cart.getItems().stream().map(CartItem::getProduct).toList());
        for (CartItem ci : cart.getItems()) {
            if (ci.getProduct() != null) {
                lines.add(new VoucherService.ProductLine(ci.getProduct(), ci.getQuantity(),
                        quotes.get(ci.getProduct().getId()).effectivePrice()));
            }
        }
        return new CheckoutTarget(true, null, CheckoutVoucherPreferenceService.cartContextKey(cart.getId()), lines);
    }

    /**
     * Xem trước kết quả áp dụng Voucher — dùng chung 100% logic với OrderService.
     * Backend tự tính subtotal từ giỏ hàng hoặc sản phẩm Mua ngay, KHÔNG tin số tiền do client gửi.
     */
    @GetMapping("/check")
    public ResponseEntity<Map<String, Object>> checkVoucher(
            @RequestParam String code,
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) Long variantId,
            @RequestParam(required = false, defaultValue = "1") int quantity,
            @RequestParam(required = false, defaultValue = "false") boolean savePreference,
            Principal principal,
            HttpServletRequest request
    ) {
        Map<String, Object> result = new HashMap<>();

        if (principal == null) {
            result.put("valid", false);
            result.put("message", "Vui lòng đăng nhập để kiểm tra mã giảm giá.");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(result);
        }

        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        if (user == null) {
            result.put("valid", false);
            result.put("message", "Không tìm thấy tài khoản người dùng.");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(result);
        }

        CheckoutTarget target = resolveTarget(user, productId, variantId, quantity);
        if (!target.ok()) {
            result.put("valid", false);
            result.put("message", target.errorMessage());
            return ResponseEntity.ok(result);
        }

        VoucherService.VoucherValidationResult vr = voucherService.validateAndCalculate(code, user, target.lines());
        result.put("valid", vr.valid());
        result.put("subtotal", vr.subtotal());
        result.put("discount", vr.discount());
        result.put("finalTotal", vr.finalTotal());
        result.put("message", vr.message());
        if (vr.valid() && vr.voucher() != null) {
            VoucherService.VoucherSource src = voucherService.resolveSourceForUser(vr.voucher(), user);
            result.put("code", vr.voucher().getCode());
            result.put("source", src.name());
            result.put("sourceLabel", src.label());
            if (savePreference) {
                preferenceService.setManual(
                        request.getSession(true), user.getId(), target.contextKey(),
                        vr.voucher().getCode(), vr.subtotal(), vr.discount(),
                        CheckoutVoucherPreferenceService.fingerprint(target.lines())
                );
                result.put("summary", voucherService.evaluateForCheckout(
                        user, target.lines(),
                        preferenceService.get(request.getSession(false), user.getId(), target.contextKey())));
            }
        }
        return ResponseEntity.ok(result);
    }

    /**
     * [DEMO-5C-1A] Trả danh sách voucher 2 nguồn (Đã sở hữu + Công khai) kèm đánh giá tối ưu (chỉ đọc).
     */
    @GetMapping("/options")
    public ResponseEntity<?> getOptions(
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) Long variantId,
            @RequestParam(required = false, defaultValue = "1") int quantity,
            Principal principal,
            HttpServletRequest request
    ) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Vui lòng đăng nhập để xem danh sách voucher."));
        }
        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("message", "Không tìm thấy tài khoản người dùng."));
        }

        CheckoutTarget target = resolveTarget(user, productId, variantId, quantity);
        if (!target.ok()) {
            return ResponseEntity.ok(new VoucherService.CheckoutVoucherSummary(
                    BigDecimal.ZERO, null, null, "EMPTY", null, target.errorMessage(), List.of()));
        }

        CheckoutVoucherPreferenceService.Preference pref =
                preferenceService.get(request.getSession(false), user.getId(), target.contextKey());
        return ResponseEntity.ok(voucherService.evaluateForCheckout(user, target.lines(), pref));
    }

    /**
     * [DEMO-5C-1A] Lưu lựa chọn voucher của khách hàng cho giỏ hàng hoặc phiên Mua ngay hiện tại:
     * {@code MANUAL} (chọn mã), {@code NONE} (không dùng voucher), {@code AUTO} (để hệ thống tự chọn lại).
     */
    @PostMapping("/preference")
    public ResponseEntity<?> updatePreference(
            @RequestParam(required = false) String mode,
            @RequestParam(required = false) String code,
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false) Long variantId,
            @RequestParam(required = false, defaultValue = "1") int quantity,
            @RequestBody(required = false) Map<String, Object> body,
            Principal principal,
            HttpServletRequest request
    ) {
        if (principal == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("valid", false, "message", "Vui lòng đăng nhập để thao tác."));
        }
        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("valid", false, "message", "Không tìm thấy tài khoản người dùng."));
        }

        String effMode = mode;
        String effCode = code;
        Long effProductId = productId;
        Long effVariantId = variantId;
        int effQty = quantity;
        if (body != null) {
            if (effMode == null && body.get("mode") != null) effMode = String.valueOf(body.get("mode"));
            if (effCode == null && body.get("code") != null) effCode = String.valueOf(body.get("code"));
            if (effProductId == null && body.get("productId") != null) {
                effProductId = Long.valueOf(String.valueOf(body.get("productId")));
            }
            if (effVariantId == null && body.get("variantId") != null && !String.valueOf(body.get("variantId")).isBlank()) {
                effVariantId = Long.valueOf(String.valueOf(body.get("variantId")));
            }
            if (body.get("quantity") != null) {
                effQty = Math.max(1, Integer.parseInt(String.valueOf(body.get("quantity"))));
            }
        }

        CheckoutTarget target = resolveTarget(user, effProductId, effVariantId, effQty);
        if (!target.ok()) {
            return ResponseEntity.ok(Map.of("valid", false, "message", target.errorMessage()));
        }

        String normalizedMode = effMode == null ? "AUTO" : effMode.trim().toUpperCase(java.util.Locale.ROOT);
        if ("NONE".equals(normalizedMode)) {
            BigDecimal sub = voucherService.evaluateForCheckout(user, target.lines(), null).subtotal();
            preferenceService.setNone(request.getSession(true), user.getId(), target.contextKey(),
                    sub, CheckoutVoucherPreferenceService.fingerprint(target.lines()));
            VoucherService.CheckoutVoucherSummary summary = voucherService.evaluateForCheckout(
                    user, target.lines(), preferenceService.get(request.getSession(false), user.getId(), target.contextKey()));
            return ResponseEntity.ok(Map.of("valid", true, "message", "Đã bỏ chọn voucher.", "summary", summary));
        }

        if ("MANUAL".equals(normalizedMode)) {
            VoucherService.VoucherValidationResult vr = voucherService.validateAndCalculate(effCode, user, target.lines());
            if (!vr.valid() || vr.voucher() == null) {
                return ResponseEntity.ok(Map.of("valid", false, "message", vr.message()));
            }
            preferenceService.setManual(
                    request.getSession(true), user.getId(), target.contextKey(),
                    vr.voucher().getCode(), vr.subtotal(), vr.discount(),
                    CheckoutVoucherPreferenceService.fingerprint(target.lines())
            );
            VoucherService.CheckoutVoucherSummary summary = voucherService.evaluateForCheckout(
                    user, target.lines(), preferenceService.get(request.getSession(false), user.getId(), target.contextKey()));
            return ResponseEntity.ok(Map.of("valid", true, "message", vr.message(), "summary", summary));
        }

        // AUTO: xóa lựa chọn thủ công để hệ thống tự chọn mã tối ưu
        preferenceService.clear(request.getSession(false), user.getId(), target.contextKey());
        VoucherService.CheckoutVoucherSummary summary = voucherService.evaluateForCheckout(user, target.lines(), null);
        return ResponseEntity.ok(Map.of("valid", true, "message", "Hệ thống đã chọn lại voucher tối ưu.", "summary", summary));
    }
}
