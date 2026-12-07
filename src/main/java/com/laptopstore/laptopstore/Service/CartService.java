package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.CartItemRepository;
import com.laptopstore.laptopstore.Repository.CartRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.entity.Cart;
import com.laptopstore.laptopstore.entity.CartItem;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Service
public class CartService {

    private static final Logger log = LoggerFactory.getLogger(CartService.class);

    @Autowired
    private CartRepository cartRepository;

    @Autowired
    private CartItemRepository cartItemRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private PricingService pricingService;

    /** [DEMO-5A] Đơn giá khách phải trả lúc này (đã xét khuyến mãi). */
    public BigDecimal currentUnitPrice(Product product) {
        return pricingService.effectivePrice(product);
    }

    /**
     * Lấy cart theo userId (có thể null)
     */
    @Transactional(readOnly = true)
    public Optional<Cart> getCartByUserId(Long userId) {
        return cartRepository.findByUser_Id(userId);
    }

    @Transactional
    public Cart getOrCreateCart(com.laptopstore.laptopstore.entity.User user) {
        return cartRepository.findByUser_Id(user.getId())
                .orElseGet(() -> createCartForUser(user));
    }

    /**
     * Tạo cart mới cho user (dùng khi user chưa có cart — e.g. user mới hoặc
     * được tạo thủ công mà chưa qua luồng đăng ký có init cart).
     */
    @Transactional
    public Cart createCartForUser(com.laptopstore.laptopstore.entity.User user) {
        Cart cart = new Cart();
        cart.setUser(user);
        Cart saved = cartRepository.save(cart);
        log.info("[CartService] Tạo cart mới cho user={} → cartId={}", user.getUsername(), saved.getId());
        return saved;
    }

    /**
     * ✅ FIX LỖI ADMIN:
     * - Admin không có cart → trả về 0
     * - User chưa có cart → trả về 0
     */
    public int getCartItemCount(String username) {
        if (username == null) {
            return 0;
        }

        Cart cart = cartRepository.findByUser_Username(username).orElse(null);

        if (cart == null || cart.getItems() == null) {
            return 0;
        }

        return cart.getItems().stream()
                .mapToInt(CartItem::getQuantity)
                .sum();
    }

    /**
     * Kiểm tra sản phẩm, biến thể và số lượng trước khi thêm giỏ hàng / mua ngay.
     */
    public void validateProductAndVariantForPurchase(Product product, ProductVariant variant, int quantity) {
        if (product == null || product.isDeleted() || !product.isActive()) {
            throw new IllegalStateException("Sản phẩm hiện không còn kinh doanh hoặc đã bị ẩn.");
        }
        if (quantity < 1) {
            throw new IllegalArgumentException("Số lượng sản phẩm phải lớn hơn hoặc bằng 1.");
        }
        if (variant != null && (variant.getProduct() == null || !variant.getProduct().getId().equals(product.getId()))) {
            throw new IllegalArgumentException("Biến thể đã chọn không thuộc sản phẩm này.");
        }
        if (variant == null && product.getVariants() != null && !product.getVariants().isEmpty()) {
            throw new IllegalArgumentException("Vui lòng chọn biến thể (màu sắc / dung lượng) cho sản phẩm '" + product.getName() + "'.");
        }
    }

    /**
     * Đồng bộ giá hiện tại của sản phẩm vào toàn bộ CartItem trong giỏ hàng.
     * Trả về danh sách thông báo các sản phẩm có thay đổi giá để thông báo và yêu cầu khách xác nhận trước khi đặt đơn.
     */
    @Transactional
    public List<String> syncCartPrices(Cart cart) {
        List<String> priceChanges = new ArrayList<>();
        if (cart == null || cart.getId() == null) {
            return priceChanges;
        }

        Cart managedCart = cartRepository.findById(cart.getId()).orElse(cart);
        if (managedCart.getItems() == null || managedCart.getItems().isEmpty()) {
            return priceChanges;
        }

        NumberFormat nf = NumberFormat.getNumberInstance(new Locale("vi", "VN"));
        boolean modified = false;
        java.util.Map<Long, com.laptopstore.laptopstore.dto.PriceQuote> quotes =
                pricingService.quoteAll(managedCart.getItems().stream().map(CartItem::getProduct).toList());

        for (CartItem item : managedCart.getItems()) {
            Product product = item.getProduct();
            if (product == null) continue;
            BigDecimal currentPrice = quotes.get(product.getId()).effectivePrice();
            BigDecimal oldPrice = item.getUnitPriceAtAdd();
            if (oldPrice == null || oldPrice.compareTo(currentPrice) != 0) {
                if (oldPrice != null && oldPrice.compareTo(BigDecimal.ZERO) > 0) {
                    priceChanges.add(String.format(
                            "Giá sản phẩm '%s' đã thay đổi từ %s ₫ sang %s ₫.",
                            product.getName(), nf.format(oldPrice), nf.format(currentPrice)
                    ));
                }
                item.setUnitPriceAtAdd(currentPrice);
                item.recalc();
                modified = true;
            }
        }

        if (modified) {
            managedCart.recalcTotals();
            cartRepository.save(managedCart);
        }
        return priceChanges;
    }

    /**
     * Thêm / gộp sản phẩm vào giỏ (luôn cập nhật theo giá bán hiện tại từ Backend)
     */
    @Transactional
    public Cart addToCart(Cart cart, Product product, ProductVariant variant, int quantity) {
        if (quantity < 1) {
            throw new IllegalArgumentException("Số lượng phải lớn hơn hoặc bằng 1.");
        }

        Optional<CartItem> existingOpt = cart.getItems().stream()
                .filter(i -> i.getProduct().getId().equals(product.getId())
                        && ((variant == null && i.getVariant() == null)
                        || (variant != null && i.getVariant() != null
                        && i.getVariant().getId().equals(variant.getId()))))
                .findFirst();

        BigDecimal unitPrice = currentUnitPrice(product);
        CartItem item;
        if (existingOpt.isPresent()) {
            // Đã có → cộng dồn & cập nhật đơn giá mới nhất
            item = existingOpt.get();
            item.setQuantity(item.getQuantity() + quantity);
            item.setUnitPriceAtAdd(unitPrice);
            item.recalc();
        } else {
            // Chưa có → tạo mới
            item = new CartItem();
            item.setCart(cart);
            item.setProduct(product);
            item.setVariant(variant);
            item.setQuantity(quantity);
            item.setUnitPriceAtAdd(unitPrice);
            item.recalc();
            cart.getItems().add(item);
        }

        cart.recalcTotals();
        return cartRepository.save(cart);
    }

    /**
     * Xóa toàn bộ cart
     */
    @Transactional
    public void clearCart(Long cartId) {
        cartItemRepository.deleteAll(cartItemRepository.findByCart_Id(cartId));
        cartRepository.findById(cartId).ifPresent(c -> {
            c.getItems().clear();
            c.recalcTotals();
            cartRepository.save(c);
        });
    }
}
