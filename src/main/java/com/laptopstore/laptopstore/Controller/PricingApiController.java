package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Service.PricingPolicy;
import com.laptopstore.laptopstore.Service.PricingService;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.entity.Product;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * [DEMO-5A] Giá bán công khai cho giao diện khách hàng – chỉ đọc. Chỉ sản phẩm đang bán; chỉ chương trình ĐANG áp dụng
 * (không lộ DRAFT/PAUSED/sắp chạy, id chương trình, số lượt, giá nhập hay giá vốn).
 */
@RestController
@RequestMapping("/api/pricing")
public class PricingApiController {

    static final int MAX_IDS = 60;

    private final ProductRepository productRepository;
    private final PricingService pricingService;

    public PricingApiController(ProductRepository productRepository, PricingService pricingService) {
        this.productRepository = productRepository;
        this.pricingService = pricingService;
    }

    /**
     * @param regularPrice     giá thường khi không có khuyến mãi
     * @param effectivePrice   giá khách trả lúc này
     * @param savings          tiết kiệm so với giá niêm yết
     * @param priceSource      {@code LIST | SALE | PROMOTION}
     * @param promotion        {@code null} nếu không có khuyến mãi nào đang được áp dụng
     */
    public record PublicPrice(Long productId, BigDecimal listPrice, BigDecimal regularPrice, BigDecimal effectivePrice,
                              BigDecimal savings, int savingsPercent, PriceQuote.Source priceSource,
                              PublicPromotion promotion, LocalDateTime asOf, String timezone) {
        public record PublicPromotion(String name, String description, LocalDateTime endsAt, long secondsRemaining) {}

        static PublicPrice of(PriceQuote q, LocalDateTime now) {
            PublicPromotion p = q.promotion() == null ? null : new PublicPromotion(q.promotion().name(), q.promotion().description(),
                    q.promotion().endAt(), Math.max(0, java.time.Duration.between(now, q.promotion().endAt()).getSeconds()));
            return new PublicPrice(q.productId(), q.listPrice(), q.regularPrice(), q.effectivePrice(), q.savings(),
                    q.savingsPercent(), q.source(), p, now, PricingService.ZONE.getId());
        }
    }

    @GetMapping("/products/{id}")
    @Transactional(readOnly = true)
    public PublicPrice one(@PathVariable Long id) {
        Product p = productRepository.findById(id).filter(Product::isStorefrontVisible)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy sản phẩm."));
        return PublicPrice.of(pricingService.quote(p), pricingService.now());
    }

    /** Nhiều sản phẩm trong một lần gọi (trang danh sách). Sản phẩm ẩn/không tồn tại bị bỏ qua. */
    @GetMapping("/products")
    @Transactional(readOnly = true)
    public List<PublicPrice> many(@RequestParam List<Long> ids) {
        LinkedHashSet<Long> distinct = new LinkedHashSet<>(ids);
        distinct.removeIf(Objects::isNull);
        if (distinct.size() > MAX_IDS) {
            throw new IllegalArgumentException("Tối đa " + MAX_IDS + " sản phẩm mỗi lần.");
        }
        List<PricingPolicy.Campaign> running = pricingService.runningCampaigns();
        LocalDateTime now = pricingService.now();
        return productRepository.findAllById(distinct).stream().filter(Product::isStorefrontVisible)
                .map(p -> PublicPrice.of(PricingService.quote(p, running), now)).toList();
    }
}
