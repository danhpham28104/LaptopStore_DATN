package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Repository.CartRepository;
import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.Service.ProductService;
import com.laptopstore.laptopstore.Service.ProductVariantService;
import com.laptopstore.laptopstore.entity.Cart;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import com.laptopstore.laptopstore.entity.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.Map;

/**
 * REST API endpoint cho giỏ hàng — được gọi từ chatbot AI via fetch().
 * CSRF đã bỏ qua cho /api/** theo SecurityConfig.
 * <p>
 * POST /api/cart/add  — thêm sản phẩm vào giỏ, trả về JSON.
 */
@RestController
@RequestMapping("/api/cart")
public class CartApiController {

    private static final Logger log = LoggerFactory.getLogger(CartApiController.class);

    private final CartService cartService;
    private final ProductService productService;
    private final ProductVariantService productVariantService;
    private final UserRepository userRepository;
    private final CartRepository cartRepository;
    private final com.laptopstore.laptopstore.Service.AnalyticsEventService analyticsEventService;

    public CartApiController(CartService cartService,
                              ProductService productService,
                              ProductVariantService productVariantService,
                              UserRepository userRepository,
                              CartRepository cartRepository,
                              com.laptopstore.laptopstore.Service.AnalyticsEventService analyticsEventService) {
        this.cartService = cartService;
        this.productService = productService;
        this.productVariantService = productVariantService;
        this.userRepository = userRepository;
        this.cartRepository = cartRepository;
        this.analyticsEventService = analyticsEventService;
    }

    /**
     * Thêm sản phẩm vào giỏ hàng qua API JSON (dùng từ chatbot).
     *
     * @param body      Map chứa productId, variantId (optional), quantity (optional, default = 1)
     * @param principal Principal của Spring Security (null nếu chưa đăng nhập)
     * @return JSON {success, message, cartCount} hoặc {success, redirect, message} khi chưa login
     */
    @PostMapping("/add")
    public ResponseEntity<Map<String, Object>> addToCart(@RequestBody Map<String, Object> body,
                                                          Principal principal,
                                                          jakarta.servlet.http.HttpServletRequest request) {

        // Kiểm tra đăng nhập
        if (principal == null) {
            log.debug("[CartApi] Người dùng chưa đăng nhập, yêu cầu login.");
            return ResponseEntity.status(401).body(Map.of(
                    "success", false,
                    "redirect", "/login",
                    "message", "Vui lòng đăng nhập để thêm vào giỏ hàng"
            ));
        }

        // Parse productId
        Long productId;
        try {
            productId = Long.parseLong(body.get("productId").toString());
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", "Thiếu hoặc sai định dạng productId"
            ));
        }

        // Parse variantId (optional)
        Long variantId = null;
        if (body.get("variantId") != null && !body.get("variantId").toString().isBlank()) {
            try {
                variantId = Long.parseLong(body.get("variantId").toString());
            } catch (Exception ignored) {
                // bỏ qua nếu sai định dạng
            }
        }

        // Parse quantity (default = 1, reject <= 0)
        int quantity = 1;
        if (body.get("quantity") != null) {
            try {
                quantity = Integer.parseInt(body.get("quantity").toString());
            } catch (Exception e) {
                return ResponseEntity.badRequest().body(Map.of(
                        "success", false,
                        "message", "Số lượng không hợp lệ"
                ));
            }
            if (quantity < 1) {
                return ResponseEntity.badRequest().body(Map.of(
                        "success", false,
                        "message", "Số lượng sản phẩm phải lớn hơn hoặc bằng 1"
                ));
            }
        }

        try {
            String username = principal.getName();
            User user = userRepository.findByUsername(username)
                    .orElseThrow(() -> new RuntimeException("Không tìm thấy user: " + username));

            Product product = productService.getProductById(productId)
                    .orElseThrow(() -> new RuntimeException("Không tìm thấy sản phẩm ID=" + productId));

            if (!product.isActive() || product.isDeleted()) {
                return ResponseEntity.badRequest().body(Map.of(
                        "success", false,
                        "message", "Sản phẩm '" + product.getName() + "' hiện đang ngừng kinh doanh"
                ));
            }

            Cart cart = cartService.getCartByUserId(user.getId())
                    .orElseGet(() -> cartService.createCartForUser(user));

            // Xác định variant & kiểm tra thuộc đúng sản phẩm
            ProductVariant variant = null;
            if (variantId != null) {
                variant = productVariantService.getVariantById(variantId).orElse(null);
                if (variant == null || variant.getProduct() == null || !variant.getProduct().getId().equals(productId)) {
                    return ResponseEntity.badRequest().body(Map.of(
                            "success", false,
                            "message", "Biến thể đã chọn không thuộc sản phẩm này"
                    ));
                }
            }

            // Nếu không có variantId, tự chọn variant còn tồn khả dụng > 0
            if (variant == null && product.getVariants() != null && !product.getVariants().isEmpty()) {
                variant = product.getVariants().stream()
                        .filter(v -> v.getAvailableStock() > 0)
                        .findFirst()
                        .orElse(product.getVariants().get(0));
            }

            // Kiểm tra hàng tồn kho khả dụng (stock - reservedStock)
            int realAvailable = (variant != null) ? variant.getAvailableStock() : product.getAvailableStock();

            int currentInCart = 0;
            if (cart.getItems() != null) {
                final ProductVariant targetVariant = variant;
                for (var item : cart.getItems()) {
                    boolean sameProd = item.getProduct().getId().equals(productId);
                    boolean sameVar = (targetVariant == null && item.getVariant() == null) ||
                            (targetVariant != null && item.getVariant() != null && item.getVariant().getId().equals(targetVariant.getId()));
                    if (sameProd && sameVar) {
                        currentInCart += item.getQuantity();
                    }
                }
            }

            if (quantity + currentInCart > realAvailable) {
                return ResponseEntity.ok(Map.of(
                        "success", false,
                        "message", "Sản phẩm '" + product.getName() + "' không đủ tồn kho. Còn lại: " + realAvailable
                ));
            }

            cartService.addToCart(cart, product, variant, quantity);

            // 🔹 Track ADD_TO_CART event
            Long selectedVariantId = variant != null ? variant.getId() : null;
            analyticsEventService.trackAddToCart(
                    com.laptopstore.laptopstore.Service.AnalyticsEventService.extractSessionId(request),
                    user.getId(),
                    productId,
                    selectedVariantId,
                    com.laptopstore.laptopstore.Service.AnalyticsEventService.extractClientIp(request)
            );

            // Đếm tổng số item trong giỏ
            int cartCount = cartService.getCartItemCount(username);

            log.info("[CartApi] Đã thêm productId={} vào giỏ của user={} | cartCount={}",
                    productId, username, cartCount);

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Đã thêm sản phẩm vào giỏ hàng",
                    "cartCount", cartCount
            ));

        } catch (Exception e) {
            log.error("[CartApi] Lỗi khi thêm vào giỏ: {}", e.getMessage());
            return ResponseEntity.ok(Map.of(
                    "success", false,
                    "message", "Có lỗi xảy ra: " + e.getMessage()
            ));
        }
    }
}
