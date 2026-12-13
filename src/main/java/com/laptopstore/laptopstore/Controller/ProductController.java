package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.entity.OrderItem;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import com.laptopstore.laptopstore.entity.Review;
import com.laptopstore.laptopstore.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Controller
public class ProductController {

    private static final int LIST_PAGE_SIZE = 12;

    @Autowired private ProductService productService;
    @Autowired private PricingService pricingService;
    @Autowired private BrandService brandService;
    @Autowired private ProductVariantService productVariantService;
    @Autowired private UserService userService;
    @Autowired private ProductViewHistoryService productViewHistoryService;
    @Autowired private RecommendationService recommendationService;
    @Autowired private ReviewService reviewService;
    @Autowired private WishlistService wishlistService;
    @Autowired private AnalyticsEventService analyticsEventService;

    // Danh sách sản phẩm (hỗ trợ cả /product và /products, tìm kiếm, lọc và phân trang)
    @GetMapping({"/product", "/products"})
    public String listProducts(@RequestParam(required = false) String q,
                               @RequestParam(required = false) String brand,
                               @RequestParam(required = false) String categorySlug,
                               @RequestParam(required = false) String ram,
                               @RequestParam(required = false) String cpu,
                               @RequestParam(required = false) String color,
                               @RequestParam(required = false) String storage,
                               @RequestParam(required = false) Double minPrice,
                               @RequestParam(required = false) Double maxPrice,
                               @RequestParam(required = false) Integer page,
                               Model model,
                               HttpServletRequest request) {

        model.addAttribute("brands", brandService.getAllBrands());

        List<Product> allMatches;
        boolean hasFilter = (q != null && !q.isBlank()) ||
                            (brand != null && !brand.isBlank()) ||
                            (categorySlug != null && !categorySlug.isBlank()) ||
                            (ram != null && !ram.isBlank()) ||
                            (cpu != null && !cpu.isBlank()) ||
                            (color != null && !color.isBlank()) ||
                            (storage != null && !storage.isBlank()) ||
                            minPrice != null || maxPrice != null;

        if (hasFilter) {
            allMatches = productService.advancedSearch(q, brand, categorySlug, ram, cpu, color, storage, minPrice, maxPrice);
            model.addAttribute("searchQuery", (q != null && !q.isBlank()) ? q.trim() : null);
            model.addAttribute("searchBrand", (brand != null && !brand.isBlank()) ? brand.trim() : null);
            model.addAttribute("selectedCategorySlug", (categorySlug != null && !categorySlug.isBlank()) ? categorySlug.trim() : null);
            model.addAttribute("searchRam", (ram != null && !ram.isBlank()) ? ram.trim() : null);
            model.addAttribute("searchCpu", (cpu != null && !cpu.isBlank()) ? cpu.trim() : null);
            model.addAttribute("searchColor", (color != null && !color.isBlank()) ? color.trim() : null);
            model.addAttribute("searchStorage", (storage != null && !storage.isBlank()) ? storage.trim() : null);
            model.addAttribute("minPrice", minPrice);
            model.addAttribute("maxPrice", maxPrice);
            model.addAttribute("isSearch", true);

            // 🔹 Track search event (async, non-blocking)
            if (q != null && !q.isBlank()) {
                analyticsEventService.trackSearch(
                        AnalyticsEventService.extractSessionId(request),
                        getCurrentUserId(),
                        q,
                        allMatches.size()
                );
            }
        } else {
            allMatches = productService.getVisibleProducts();
            model.addAttribute("isSearch", false);
        }

        boolean paginate = page != null || "/products".equals(request.getRequestURI());
        if (paginate) {
            int totalPages = allMatches.isEmpty() ? 0 : (allMatches.size() + LIST_PAGE_SIZE - 1) / LIST_PAGE_SIZE;
            int requestedPage = page != null ? page : 0;
            int safePage = totalPages == 0 ? 0 : Math.max(0, Math.min(requestedPage, totalPages - 1));
            int fromIdx = safePage * LIST_PAGE_SIZE;
            int toIdx = Math.min(fromIdx + LIST_PAGE_SIZE, allMatches.size());
            List<Product> pagedProducts = fromIdx >= allMatches.size() ? List.of() : allMatches.subList(fromIdx, toIdx);
            model.addAttribute("products", pagedProducts);
            model.addAttribute("currentPage", safePage);
            model.addAttribute("totalPages", totalPages);
        } else {
            model.addAttribute("products", allMatches);
            model.addAttribute("currentPage", 0);
            model.addAttribute("totalPages", allMatches.isEmpty() ? 0 : 1);
        }
        model.addAttribute("paginationBasePath", request.getRequestURI());

        return "home";
    }

    // Chi tiết sản phẩm
    @GetMapping({"/product/detail/{id}", "/product/{id}"})
    public String productDetail(@PathVariable Long id,
                                @RequestParam(required = false) Long orderItemId,
                                Model model,
                                HttpServletRequest request) {
        // [DEMO-4A] Sản phẩm ẩn/đã xóa: trả 404 cho khách (Admin vẫn xem/sửa ở /admin/products)
        Product product = productService.getVisibleProductById(id)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Sản phẩm không tồn tại hoặc đã ngừng kinh doanh."));

        model.addAttribute("priceQuote", pricingService.quote(product));

        // [GALLERY-FIX] Chỉ đưa URL ảnh dùng được ra view: cắt khoảng trắng, bỏ mục rỗng và chuỗi "null"/"undefined"
        // (tránh render src/data-image/data-zoom thành "null" → trình duyệt gọi /product/null). Không đổi dữ liệu.
        List<String> imageList = product.getImages() == null ? List.of()
                : java.util.Arrays.stream(product.getImages().split(","))
                        .map(ProductController::cleanImageUrl)
                        .filter(Objects::nonNull)
                        .toList();
        List<String> variantImages = product.getVariants()
                .stream()
                .map(ProductVariant::getImage)
                .map(ProductController::cleanImageUrl)
                .filter(Objects::nonNull)
                .toList();

        // [GALLERY] Bỏ ảnh trùng (giữ thứ tự: ảnh sản phẩm trước, ảnh biến thể sau) và chỉ lấy tối đa
        // MAX_GALLERY_IMAGES ảnh = đúng một hàng thumbnail (lưới 6 cột trong main.css).
        List<String> allImages = new ArrayList<>(new java.util.LinkedHashSet<>(
                java.util.stream.Stream.concat(imageList.stream(), variantImages.stream()).toList()));
        if (allImages.size() > MAX_GALLERY_IMAGES) {
            allImages = new ArrayList<>(allImages.subList(0, MAX_GALLERY_IMAGES));
        }
        if (allImages.isEmpty()) {
            allImages.add("/images/default-avatar.png");
        }

        model.addAttribute("allImages", allImages);
        model.addAttribute("product", product);
        model.addAttribute("variants", productVariantService.getVariantsByProduct(id));
        model.addAttribute("brands", brandService.getAllBrands());

        // Thông tin Đánh giá & Wishlist
        List<Review> approvedReviews = reviewService.getApprovedReviewsByProduct(id);
        Double averageRating = reviewService.getAverageRating(id);
        Long reviewCount = reviewService.getReviewCount(id);

        model.addAttribute("reviews", approvedReviews);
        model.addAttribute("averageRating", averageRating);
        model.addAttribute("reviewCount", reviewCount);

        boolean isWishlisted = false;
        boolean canReview = false;
        Review existingReview = null;
        Long selectedOrderItemId = null;
        List<OrderItem> deliveredOrderItems = List.of();

        // Lịch sử xem và gợi ý đề cử sản phẩm
        org.springframework.security.core.Authentication auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        Long userId = null;
        if (auth != null && auth.isAuthenticated() && !auth.getPrincipal().equals("anonymousUser")) {
            String username = auth.getName();
            User user = userService.findByUsername(username).orElse(null);
            if (user != null) {
                userId = user.getId();
                // Tự động ghi nhận lượt xem (cho logged-in user)
                productViewHistoryService.trackView(user, product);

                // Đề cử sản phẩm tương tự
                List<Product> recommendations = recommendationService.getRecommendationsForUser(user, 4);
                model.addAttribute("recommendations", recommendations);

                // Wishlist & Review status
                isWishlisted = wishlistService.isWishlisted(user, id);
                deliveredOrderItems = reviewService.getDeliveredOrderItemsForProduct(user, id);
                selectedOrderItemId = reviewService.resolveDefaultOrderItemId(user, id, orderItemId);
                canReview = reviewService.canUserReviewProduct(user, id, selectedOrderItemId);
                existingReview = reviewService.getUserReviewForProduct(user, id, selectedOrderItemId).orElse(null);
            }
        }

        // 🔹 Track PRODUCT_VIEW (async, cả guest lẫn logged-in)
        analyticsEventService.trackProductView(
                AnalyticsEventService.extractSessionId(request),
                userId,
                id,
                AnalyticsEventService.extractClientIp(request)
        );

        model.addAttribute("isWishlisted", isWishlisted);
        model.addAttribute("canReview", canReview);
        model.addAttribute("existingReview", existingReview);
        model.addAttribute("selectedOrderItemId", selectedOrderItemId);
        model.addAttribute("deliveredOrderItems", deliveredOrderItems);

        return "product_detail";
    }

    /** Lấy userId của user đang đăng nhập (null nếu guest). */
    private Long getCurrentUserId() {
        org.springframework.security.core.Authentication auth =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth.getPrincipal().equals("anonymousUser")) {
            return null;
        }
        try {
            return userService.findByUsername(auth.getName()).map(u -> u.getId()).orElse(null);
        } catch (Exception e) {
            return null;
        }
    }

    /** Số thumbnail tối đa ở trang chi tiết: một hàng (grid-template-columns: repeat(6, 1fr)). */
    static final int MAX_GALLERY_IMAGES = 6;

    /** URL ảnh hợp lệ để render, hoặc null nếu rỗng / "null" / "undefined". */
    static String cleanImageUrl(String raw) {
        if (raw == null) return null;
        String url = raw.trim();
        if (url.isEmpty() || url.equalsIgnoreCase("null") || url.equalsIgnoreCase("undefined")) return null;
        return url;
    }
}

