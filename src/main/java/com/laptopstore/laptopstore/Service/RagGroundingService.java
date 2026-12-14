package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.dto.ChatResponseDto;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.dto.ProductSyncRequest;
import com.laptopstore.laptopstore.dto.RecommendedProductDto;
import com.laptopstore.laptopstore.entity.Product;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * [DEMO-3A] Xác minh sản phẩm do AI gợi ý với database hiện hành trước khi trả cho khách.
 * <ul>
 *   <li>Loại sản phẩm đã xóa / bị ẩn / ID không tồn tại (kể cả khi vector cũ vẫn còn).</li>
 *   <li>Ghi đè tên, giá sau giảm, URL, ảnh, thông số và tồn kho khả dụng bằng dữ liệu DB.</li>
 *   <li>Phát hiện giá trong vector bị cũ -> ghi chú cho khách và tự đồng bộ lại sản phẩm đó (bất đồng bộ).</li>
 * </ul>
 */
@Service
public class RagGroundingService {

    private static final Logger log = LoggerFactory.getLogger(RagGroundingService.class);

    static final String NOTE_REMOVED = "Một số sản phẩm không còn kinh doanh đã được loại khỏi danh sách gợi ý.";
    static final String NOTE_PRICE_UPDATED = "Giá hiển thị đã được cập nhật theo dữ liệu mới nhất của cửa hàng.";

    private final ProductRepository productRepository;
    private final RagIntegrationService ragIntegrationService;
    private final PricingService pricingService;

    public RagGroundingService(ProductRepository productRepository,
                               RagIntegrationService ragIntegrationService,
                               PricingService pricingService) {
        this.productRepository = productRepository;
        this.ragIntegrationService = ragIntegrationService;
        this.pricingService = pricingService;
    }

    /**
     * [DEMO-5D / D-4] Đồng bộ kịp thời giá hiệu lực của các sản phẩm chịu ảnh hưởng khi tập chiến dịch khuyến mãi
     * đang chạy thay đổi (kích hoạt, tạm dừng, bắt đầu/hết hạn theo đồng hồ, hoặc hết lượt) trước khi gửi câu hỏi
     * sang FastAPI để bộ lọc ngân sách và nội dung trả lời dùng đúng giá bán hiệu lực.
     */
    @Transactional(readOnly = true)
    public void syncChangedCampaignPricesIfNeeded() {
        List<PricingPolicy.Campaign> running = pricingService.runningCampaigns();
        String currentSig = RagIntegrationService.campaignSignature(running);
        String lastSig = ragIntegrationService.getLastSyncedCampaignSignature();

        if (lastSig == null && running.isEmpty()) {
            ragIntegrationService.recordSyncedCampaigns("", List.of());
            return;
        }
        if (currentSig.equals(lastSig)) {
            return;
        }

        List<PricingPolicy.Campaign> union = new ArrayList<>(running);
        union.addAll(ragIntegrationService.getLastObservedCampaigns());

        List<ProductSyncRequest> toPush = new ArrayList<>();
        for (Product p : productRepository.findAll()) {
            if (!RagIntegrationService.isEligibleForRag(p)) continue;
            Long catId = p.getCategory() != null ? p.getCategory().getId() : null;
            Long brandId = p.getBrand() != null ? p.getBrand().getId() : null;
            boolean covered = union.stream().anyMatch(c -> c.covers(p.getId(), catId, brandId));
            if (!covered) continue;
            PriceQuote quote = PricingService.quote(p, running);
            toPush.add(ragIntegrationService.mapToSyncRequest(p, quote));
        }

        if (toPush.isEmpty()) {
            ragIntegrationService.recordSyncedCampaigns(currentSig, running);
            return;
        }

        log.info("[RAG-D4] Phát hiện thay đổi chiến dịch khuyến mãi -> đồng bộ giá hiệu lực cho {} sản phẩm trước khi chat.",
                toPush.size());
        boolean allOk = true;
        for (ProductSyncRequest req : toPush) {
            if (!ragIntegrationService.pushSyncRequest(req)) {
                allOk = false;
                break; // FastAPI không sẵn sàng -> thoát sớm để không làm chậm luồng fallback
            }
        }
        if (allOk) {
            ragIntegrationService.recordSyncedCampaigns(currentSig, running);
        }
    }

    @Transactional(readOnly = true)
    public ChatResponseDto ground(ChatResponseDto response) {
        if (response == null || response.isFallback()) return response;

        List<RecommendedProductDto> recs = Optional.ofNullable(response.getRecommendedProducts()).orElse(List.of());
        List<RecommendedProductDto> cmp = Optional.ofNullable(response.getComparisonProducts()).orElse(List.of());

        Set<Long> ids = new LinkedHashSet<>();
        recs.forEach(r -> { if (r != null && r.getId() != null) ids.add(r.getId()); });
        cmp.forEach(r -> { if (r != null && r.getId() != null) ids.add(r.getId()); });

        Map<Long, Product> db = ids.isEmpty() ? Map.of()
                : productRepository.findAllById(ids).stream()
                        .collect(Collectors.toMap(Product::getId, Function.identity()));
        Map<Long, PriceQuote> quotes = db.isEmpty() ? Map.of() : pricingService.quoteAll(db.values());

        List<Long> removed = new ArrayList<>();
        Map<Long, ProductSyncRequest> stale = new LinkedHashMap<>();
        Map<Long, Long> stalePricePairs = new LinkedHashMap<>();

        response.setRecommendedProducts(groundList(recs, db, quotes, removed, stale, stalePricePairs));
        response.setComparisonProducts(groundList(cmp, db, quotes, removed, stale, stalePricePairs));

        if (!stalePricePairs.isEmpty() && response.getAnswer() != null && !response.getAnswer().isBlank()) {
            response.setAnswer(replaceStalePrices(response.getAnswer(), stalePricePairs));
        }

        List<String> notes = response.getMissingInformation() != null
                ? new ArrayList<>(response.getMissingInformation()) : new ArrayList<>();
        if (!removed.isEmpty()) {
            notes.add(NOTE_REMOVED);
            log.warn("[RAG-GROUND] Loại sản phẩm không còn hợp lệ khỏi gợi ý: {}", removed);
        }
        if (!stale.isEmpty()) {
            notes.add(NOTE_PRICE_UPDATED);
            log.warn("[RAG-GROUND] Giá trong vector đã cũ cho sản phẩm {} -> tự đồng bộ lại.", stale.keySet());
            List<ProductSyncRequest> toPush = new ArrayList<>(stale.values());
            CompletableFuture.runAsync(() -> toPush.forEach(ragIntegrationService::pushSyncRequest));
        }
        response.setMissingInformation(notes);
        return response;
    }

    private List<RecommendedProductDto> groundList(List<RecommendedProductDto> items,
                                                   Map<Long, Product> db,
                                                   Map<Long, PriceQuote> quotes,
                                                   List<Long> removed,
                                                   Map<Long, ProductSyncRequest> stale,
                                                   Map<Long, Long> stalePricePairs) {
        List<RecommendedProductDto> out = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (RecommendedProductDto item : items) {
            if (item == null || item.getId() == null || !seen.add(item.getId())) continue;
            Product p = db.get(item.getId());
            if (!RagIntegrationService.isEligibleForRag(p)) {
                if (!removed.contains(item.getId())) removed.add(item.getId());
                continue;
            }
            PriceQuote quote = quotes.getOrDefault(p.getId(), pricingService.quote(p));
            BigDecimal effectivePrice = quote.effectivePrice() != null ? quote.effectivePrice() : p.getFinalPrice();
            BigDecimal listPrice = quote.listPrice() != null ? quote.listPrice() : p.getPrice();
            if (item.getPrice() != null && Math.abs(item.getPrice() - effectivePrice.doubleValue()) > 1.0) {
                stale.putIfAbsent(p.getId(), ragIntegrationService.mapToSyncRequest(p, quote));
                long oldRounded = Math.round(item.getPrice());
                long newRounded = effectivePrice.longValue();
                if (oldRounded > 0 && oldRounded != newRounded) {
                    stalePricePairs.putIfAbsent(oldRounded, newRounded);
                }
            }
            int available = RagIntegrationService.availableStock(p);
            if (!stale.containsKey(p.getId()) && item.getAvailableStockFromVector() != null
                    && item.getAvailableStockFromVector() != available) {
                stale.putIfAbsent(p.getId(), ragIntegrationService.mapToSyncRequest(p, quote));
            }

            item.setName(p.getName());
            item.setPrice(effectivePrice.doubleValue());
            item.setOriginalPrice(listPrice != null ? listPrice.doubleValue() : null);
            item.setSalePercent(quote.savingsPercent());
            if (!stalePricePairs.isEmpty() && item.getReason() != null && !item.getReason().isBlank()) {
                item.setReason(replaceStalePrices(item.getReason(), stalePricePairs));
            }
            item.setUrl("/product/" + p.getId());
            String images = p.getImages();
            item.setImageUrl(images != null && !images.isBlank() ? images.split(",")[0].trim() : "");
            item.setBrand(p.getBrand() != null ? p.getBrand().getName() : null);
            item.setCpu(p.getCpu());
            item.setRam(p.getRam());
            item.setGpu(p.getGpu());
            item.setStorage(RagIntegrationService.summarizeStorage(p));
            item.setDisplay(p.getDisplay());
            item.setAvailableStock(available);
            item.setInStock(available > 0);
            out.add(item);
        }
        return out;
    }

    private static String replaceStalePrices(String text, Map<Long, Long> stalePricePairs) {
        String updated = text;
        for (Map.Entry<Long, Long> e : stalePricePairs.entrySet()) {
            String oldDot = formatViNumber(e.getKey());
            String newDot = formatViNumber(e.getValue());
            String oldComma = oldDot.replace('.', ',');
            updated = updated.replace(oldDot, newDot);
            updated = updated.replace(oldComma, newDot);
            updated = Pattern.compile("(?<!\\d)" + e.getKey() + "(?!\\d)")
                    .matcher(updated)
                    .replaceAll(Matcher.quoteReplacement(newDot));
        }
        return updated;
    }

    private static String formatViNumber(long value) {
        DecimalFormatSymbols sym = new DecimalFormatSymbols(Locale.forLanguageTag("vi-VN"));
        sym.setGroupingSeparator('.');
        DecimalFormat df = new DecimalFormat("#,###", sym);
        return df.format(value);
    }
}
