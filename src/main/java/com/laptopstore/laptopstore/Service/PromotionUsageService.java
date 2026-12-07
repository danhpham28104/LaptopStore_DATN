package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.PromotionCampaignRepository;
import com.laptopstore.laptopstore.Repository.PromotionUsageRepository;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.OrderItem;
import com.laptopstore.laptopstore.entity.PromotionUsage;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * [DEMO-5A] Lượt dùng khuyến mãi, luôn nằm trong giao dịch tạo đơn ({@code MANDATORY}).
 *
 * <ul>
 *   <li><b>Giữ lượt và xác nhận lượt là một bước</b> ({@link #claim}): UPDATE nguyên tử, giữ khóa dòng tới khi commit.
 *       Giao dịch rollback (hết hàng, voucher lỗi, trùng mã đơn, trùng khóa Mua ngay) → lượt tự hoàn.</li>
 *   <li>Một đơn tốn tối đa một lượt của mỗi chương trình, dù có nhiều dòng hàng.</li>
 *   <li>Thứ tự khóa cố định: sản phẩm → chương trình (id tăng dần) → voucher, nên các đơn không khóa chéo nhau.</li>
 * </ul>
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class PromotionUsageService {

    private final PromotionCampaignRepository campaignRepository;
    private final PromotionUsageRepository usageRepository;
    private final PricingService pricingService;

    public PromotionUsageService(PromotionCampaignRepository campaignRepository, PromotionUsageRepository usageRepository,
                                 PricingService pricingService) {
        this.campaignRepository = campaignRepository;
        this.usageRepository = usageRepository;
        this.pricingService = pricingService;
    }

    /**
     * Ghi nhận lượt cho mọi chương trình xuất hiện trong báo giá.
     *
     * @throws CheckoutSnapshotService.CheckoutSnapshotMismatchException chương trình vừa hết hiệu lực / hết lượt / bị sửa:
     *         không tạo đơn với giá khác, khách phải xác nhận lại
     */
    public void claim(Collection<PriceQuote> quotes) {
        Map<Long, PriceQuote.Applied> distinct = new TreeMap<>();
        for (PriceQuote q : quotes) {
            if (q.promoted()) distinct.putIfAbsent(q.promotion().campaignId(), q.promotion());
        }
        for (PriceQuote.Applied a : distinct.values()) {
            if (campaignRepository.claimUse(a.campaignId(), a.version(), pricingService.now()) == 0) {
                throw new CheckoutSnapshotService.CheckoutSnapshotMismatchException(
                        List.of("Khuyến mãi '" + a.name() + "' vừa thay đổi, kết thúc hoặc hết lượt"));
            }
        }
    }

    /** Ghi sổ sau khi đơn đã có id. */
    public void record(Order order) {
        Map<Long, List<OrderItem>> byCampaign = new TreeMap<>();
        for (OrderItem oi : order.getOrderItems()) {
            if (oi.getPromotionId() != null) {
                byCampaign.computeIfAbsent(oi.getPromotionId(), k -> new java.util.ArrayList<>()).add(oi);
            }
        }
        byCampaign.forEach((campaignId, items) -> usageRepository.save(new PromotionUsage(
                campaignId, order.getId(), order.getUser().getId(),
                items.stream().mapToInt(OrderItem::getQuantity).sum(),
                items.stream().map(i -> i.getRegularUnitPrice().subtract(i.getPrice()).multiply(BigDecimal.valueOf(i.getQuantity())))
                        .reduce(BigDecimal.ZERO, BigDecimal::add),
                pricingService.now())));
    }
}
