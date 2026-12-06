package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.dto.ChatResponseDto;
import com.laptopstore.laptopstore.dto.ProductSyncRequest;
import com.laptopstore.laptopstore.dto.RecommendedProductDto;
import com.laptopstore.laptopstore.entity.Product;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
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

    public RagGroundingService(ProductRepository productRepository, RagIntegrationService ragIntegrationService) {
        this.productRepository = productRepository;
        this.ragIntegrationService = ragIntegrationService;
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

        List<Long> removed = new ArrayList<>();
        Map<Long, ProductSyncRequest> stale = new LinkedHashMap<>();

        response.setRecommendedProducts(groundList(recs, db, removed, stale));
        response.setComparisonProducts(groundList(cmp, db, removed, stale));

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
                                                   List<Long> removed,
                                                   Map<Long, ProductSyncRequest> stale) {
        List<RecommendedProductDto> out = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        for (RecommendedProductDto item : items) {
            if (item == null || item.getId() == null || !seen.add(item.getId())) continue;
            Product p = db.get(item.getId());
            if (!RagIntegrationService.isEligibleForRag(p)) {
                if (!removed.contains(item.getId())) removed.add(item.getId());
                continue;
            }
            BigDecimal finalPrice = p.getFinalPrice();
            if (item.getPrice() != null && Math.abs(item.getPrice() - finalPrice.doubleValue()) > 1.0) {
                stale.putIfAbsent(p.getId(), ragIntegrationService.mapToSyncRequest(p));
            }
            int available = RagIntegrationService.availableStock(p);
            if (!stale.containsKey(p.getId()) && item.getAvailableStockFromVector() != null
                    && item.getAvailableStockFromVector() != available) {
                stale.putIfAbsent(p.getId(), ragIntegrationService.mapToSyncRequest(p));
            }

            item.setName(p.getName());
            item.setPrice(finalPrice.doubleValue());
            item.setOriginalPrice(p.getPrice() != null ? p.getPrice().doubleValue() : null);
            item.setSalePercent(p.getSalePercent() != null ? p.getSalePercent() : 0);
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
}
