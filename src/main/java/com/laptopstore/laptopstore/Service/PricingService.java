package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.PromotionCampaignRepository;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.entity.Product;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * [DEMO-5A] Nguồn DUY NHẤT trả lời "khách phải trả bao nhiêu cho sản phẩm này lúc này". Quy tắc nằm ở {@link PricingPolicy};
 * lớp này chỉ nạp các chương trình đang chạy và đồng hồ.
 *
 * <p>{@code Product.getFinalPrice()} giữ nguyên ý nghĩa "giá thường"; mọi nơi tính tiền cho khách (giỏ, Checkout, Mua ngay,
 * voucher, OrderItem) phải dùng lớp này.</p>
 */
@Service
public class PricingService {

    /** Múi giờ của mọi mốc thời gian khuyến mãi – không phụ thuộc múi giờ máy chủ. */
    public static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final PromotionCampaignRepository campaignRepository;
    private volatile Clock clock = Clock.system(ZONE);

    public PricingService(PromotionCampaignRepository campaignRepository) {
        this.campaignRepository = campaignRepository;
    }

    public LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    public List<PricingPolicy.Campaign> runningCampaigns() {
        return campaignRepository.findRunning(now()).stream().map(PricingPolicy.Campaign::of).toList();
    }

    public PriceQuote quote(Product product) {
        return quote(product, runningCampaigns());
    }

    public static PriceQuote quote(Product product, Collection<PricingPolicy.Campaign> running) {
        return PricingPolicy.quote(product.getId(),
                product.getCategory() != null ? product.getCategory().getId() : null,
                product.getBrand() != null ? product.getBrand().getId() : null,
                product.getPrice(), product.getPrice() != null ? product.getFinalPrice() : null, running);
    }

    /** Báo giá nhiều sản phẩm với một truy vấn chương trình. Bỏ qua phần tử null / chưa có id. */
    public Map<Long, PriceQuote> quoteAll(Collection<Product> products) {
        List<PricingPolicy.Campaign> running = runningCampaigns();
        Map<Long, PriceQuote> out = new LinkedHashMap<>();
        for (Product p : products) {
            if (p != null && p.getId() != null) out.computeIfAbsent(p.getId(), id -> quote(p, running));
        }
        return out;
    }

    public BigDecimal effectivePrice(Product product) {
        return quote(product).effectivePrice();
    }

    /** Chỉ dùng trong test. */
    public void setClockForTest(Clock c) {
        this.clock = c != null ? c.withZone(ZONE) : Clock.system(ZONE);
    }
}
