package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Repository.CartItemRepository;
import com.laptopstore.laptopstore.Repository.CartRepository;
import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.Service.ProductService;
import com.laptopstore.laptopstore.Service.ProductVariantService;
import com.laptopstore.laptopstore.entity.Cart;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import com.laptopstore.laptopstore.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import com.laptopstore.laptopstore.entity.CartItem;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.security.Principal;

@Controller
@RequestMapping("/cart")
public class CartController {

    @Autowired private CartRepository cartRepository;
    @Autowired private CartItemRepository cartItemRepository;
    @Autowired private CartService cartService;
    @Autowired private ProductService productService;
    @Autowired private UserRepository userRepository;
    @Autowired private ProductVariantService productVariantService;
    @Autowired private com.laptopstore.laptopstore.Service.AnalyticsEventService analyticsEventService;

    /**  Hiển thị giỏ hàng của user (phải đăng nhập) */
    @GetMapping
    public String showCart(Model model, HttpServletRequest request, Principal principal) {
        if (principal == null) return "redirect:/login"; //  Chưa đăng nhập → login

        //  Lấy token CSRF cho form Thymeleaf
        CsrfToken csrfToken = (CsrfToken) request.getAttribute("_csrf");
        model.addAttribute("_csrf", csrfToken);

        //  Lấy user và giỏ hàng
        String username = principal.getName();
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy user"));
        Cart cart = cartService.getOrCreateCart(user);

        // Đồng bộ giá mới nhất từ Backend (không thay thế PersistentBag của Hibernate!)
        java.util.List<String> priceChanges = cartService.syncCartPrices(cart);
        if (!priceChanges.isEmpty()) {
            model.addAttribute("warning", String.join(" ", priceChanges));
            model.addAttribute("priceChanges", priceChanges);
        }

        // Reload bản mới nhất đã đồng bộ để hiển thị
        cart = cartService.getOrCreateCart(user);
        cart.recalcTotals();

        //  Truyền dữ liệu sang view
        model.addAttribute("cart", cart);
        model.addAttribute("siteName", "LaptopStore");
        model.addAttribute("pageTitle", "Giỏ hàng – LaptopStore");

        return "cart";
    }

    @PostMapping("/add")
    public String addToCart(@RequestParam Long productId,
                            @RequestParam(required = false) Long variantId,
                            @RequestParam(defaultValue = "1") int quantity,
                            Principal principal,
                            HttpServletRequest request,
                            RedirectAttributes redirectAttributes) {

        if (principal == null) return "redirect:/login";

        String username = principal.getName();
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy user"));

        Cart cart = cartService.getCartByUserId(user.getId())
                .orElseGet(() -> cartService.createCartForUser(user));

        if (quantity < 1) {
            redirectAttributes.addFlashAttribute("error", "Số lượng sản phẩm phải lớn hơn hoặc bằng 1!");
            return "redirect:/product/" + productId;
        }

        Product product = productService.getProductById(productId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy sản phẩm"));

        if (!product.isActive() || product.isDeleted()) {
            redirectAttributes.addFlashAttribute("error", "Sản phẩm '" + product.getName() + "' hiện đang ngừng kinh doanh!");
            return "redirect:/home";
        }

        ProductVariant variant = null;
        if (variantId != null) {
            variant = productVariantService.getVariantById(variantId).orElse(null);
            if (variant == null || variant.getProduct() == null || !variant.getProduct().getId().equals(productId)) {
                redirectAttributes.addFlashAttribute("error", "Biến thể đã chọn không hợp lệ hoặc không thuộc sản phẩm này!");
                return "redirect:/product/" + productId;
            }
        } else if (product.getVariants() != null && !product.getVariants().isEmpty()) {
            variant = product.getVariants().stream()
                    .filter(v -> v.getAvailableStock() > 0)
                    .findFirst()
                    .orElse(product.getVariants().get(0));
            variantId = variant.getId();
        }

        // Kiểm tra tồn khả dụng thống nhất: stock - reservedStock
        int realAvailable = (variant != null) ? variant.getAvailableStock() : product.getAvailableStock();

        int currentInCart = 0;
        if (cart.getItems() != null) {
            final Long targetVariantId = variantId;
            for (CartItem item : cart.getItems()) {
                boolean sameProduct = item.getProduct().getId().equals(productId);
                boolean sameVariant = (targetVariantId == null && item.getVariant() == null) ||
                        (targetVariantId != null && item.getVariant() != null && item.getVariant().getId().equals(targetVariantId));
                if (sameProduct && sameVariant) {
                    currentInCart += item.getQuantity();
                }
            }
        }

        if (quantity + currentInCart > realAvailable) {
            redirectAttributes.addFlashAttribute("error",
                    "Sản phẩm '" + product.getName() + "' không đủ tồn kho. Còn lại: " + realAvailable);
            return "redirect:/product/" + productId;
        }

        cartService.addToCart(cart, product, variant, quantity);

        // 🔹 Track ADD_TO_CART event
        analyticsEventService.trackAddToCart(
                com.laptopstore.laptopstore.Service.AnalyticsEventService.extractSessionId(request),
                user.getId(),
                productId,
                variantId,
                com.laptopstore.laptopstore.Service.AnalyticsEventService.extractClientIp(request)
        );

        return "redirect:/cart";
    }


    /**  Cập nhật số lượng sản phẩm trong giỏ */
    @PostMapping("/update")
    public String updateItem(@RequestParam Long itemId,
                             @RequestParam String action,
                             @RequestParam(required = false) Integer quantity,
                             Principal principal,
                             RedirectAttributes redirectAttributes) {

        if (principal == null) {
            return "redirect:/login";
        }

        CartItem item = cartItemRepository.findById(itemId).orElse(null);
        if (item != null) {
            // 🛡️ Chống IDOR: chỉ cho phép chủ sở hữu giỏ hàng cập nhật
            if (item.getCart() == null || item.getCart().getUser() == null
                    || !principal.getName().equals(item.getCart().getUser().getUsername())) {
                redirectAttributes.addFlashAttribute("error", "Bạn không có quyền thao tác trên giỏ hàng này!");
                return "redirect:/cart";
            }

            int current = item.getQuantity();
            int newQty = current;

            if ("increase".equals(action)) newQty = current + 1;
            else if ("decrease".equals(action) && current > 1) newQty = current - 1;
            else if (quantity != null && quantity > 0) newQty = quantity;

            Product product = item.getProduct();
            ProductVariant variant = item.getVariant();

            if (product == null || product.isDeleted() || !product.isActive()) {
                redirectAttributes.addFlashAttribute("error", "Sản phẩm này hiện đã ngừng kinh doanh!");
                return "redirect:/cart";
            }

            int realAvailable = (variant != null) ? variant.getAvailableStock() : product.getAvailableStock();

            if (newQty > realAvailable) {
                redirectAttributes.addFlashAttribute("error",
                        "Sản phẩm '" + product.getName() + "' không đủ tồn kho khả dụng. Còn lại: " + realAvailable);
                return "redirect:/cart";
            }

            item.setQuantity(newQty);
            item.setUnitPriceAtAdd(cartService.currentUnitPrice(product));
            item.recalc();

            Cart cart = item.getCart();
            cart.recalcTotals();
            cartRepository.save(cart);
        }

        return "redirect:/cart";
    }

    /**  Xóa 1 sản phẩm khỏi giỏ */
    @PostMapping("/remove")
    public String removeItem(@RequestParam Long itemId,
                             Principal principal,
                             HttpServletRequest request,
                             RedirectAttributes redirectAttributes) {
        if (principal == null) {
            return "redirect:/login";
        }

        cartItemRepository.findById(itemId).ifPresent(item -> {
            Cart cart = item.getCart();
            // 🛡️ Chống IDOR: chỉ cho phép chủ sở hữu giỏ hàng xóa
            if (cart == null || cart.getUser() == null
                    || !principal.getName().equals(cart.getUser().getUsername())) {
                redirectAttributes.addFlashAttribute("error", "Bạn không có quyền xóa sản phẩm khỏi giỏ hàng này!");
                return;
            }

            cart.getItems().remove(item);
            cartItemRepository.delete(item);
            cart.recalcTotals();
            cartRepository.save(cart);

            // 🔹 Track REMOVE_FROM_CART event
            Long userId = cart.getUser().getId();
            Long productId = item.getProduct() != null ? item.getProduct().getId() : null;
            Long variantId = item.getVariant() != null ? item.getVariant().getId() : null;
            analyticsEventService.trackRemoveFromCart(
                    com.laptopstore.laptopstore.Service.AnalyticsEventService.extractSessionId(request),
                    userId, productId, variantId
            );
        });
        return "redirect:/cart";
    }


    /**  Xóa toàn bộ giỏ hàng */
    @PostMapping("/clear")
    public String clearCart(@RequestParam(required = false) Long cartId, Principal principal) {
        if (principal != null) {
            String username = principal.getName();
            userRepository.findByUsername(username).ifPresent(user -> {
                cartService.getCartByUserId(user.getId()).ifPresent(cart -> {
                    cartService.clearCart(cart.getId());
                });
            });
        } else if (cartId != null) {
            cartService.clearCart(cartId);
        }
        return "redirect:/cart";
    }
}
