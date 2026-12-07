package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.Service.ProductService;
import com.laptopstore.laptopstore.Service.VoucherService;
import com.laptopstore.laptopstore.entity.Cart;
import com.laptopstore.laptopstore.entity.CartItem;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.User;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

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
    @Autowired private com.laptopstore.laptopstore.Service.PricingService pricingService;

    /**
     * Xem trước kết quả áp dụng Voucher — dùng chung 100% logic với OrderService.
     * Backend tự tính subtotal từ giỏ hàng hoặc sản phẩm Mua ngay, KHÔNG tin số tiền do client gửi.
     */
    @GetMapping("/check")
    public ResponseEntity<Map<String, Object>> checkVoucher(
            @RequestParam String code,
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false, defaultValue = "1") int quantity,
            Principal principal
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

        List<VoucherService.ProductLine> lines = new ArrayList<>();
        if (productId != null) {
            Product product = productService.getProductById(productId).orElse(null);
            if (product == null || !product.isActive() || product.isDeleted()) {
                result.put("valid", false);
                result.put("message", "Sản phẩm không tồn tại hoặc đã ngừng kinh doanh.");
                return ResponseEntity.ok(result);
            }
            lines.add(new VoucherService.ProductLine(product, Math.max(1, quantity), pricingService.effectivePrice(product)));
        } else {
            Cart cart = cartService.getOrCreateCart(user);
            cartService.syncCartPrices(cart);
            if (cart.getItems() == null || cart.getItems().isEmpty()) {
                result.put("valid", false);
                result.put("message", "Giỏ hàng trống, không thể áp dụng mã giảm giá.");
                return ResponseEntity.ok(result);
            }
            Map<Long, com.laptopstore.laptopstore.dto.PriceQuote> quotes =
                    pricingService.quoteAll(cart.getItems().stream().map(CartItem::getProduct).toList());
            for (CartItem ci : cart.getItems()) {
                if (ci.getProduct() != null) {
                    lines.add(new VoucherService.ProductLine(ci.getProduct(), ci.getQuantity(),
                            quotes.get(ci.getProduct().getId()).effectivePrice()));
                }
            }
        }

        VoucherService.VoucherValidationResult vr = voucherService.validateAndCalculate(code, user, lines);
        result.put("valid", vr.valid());
        result.put("subtotal", vr.subtotal());
        result.put("discount", vr.discount());
        result.put("finalTotal", vr.finalTotal());
        result.put("message", vr.message());
        return ResponseEntity.ok(result);
    }
}
