package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.dto.ChatRequestDto;
import com.laptopstore.laptopstore.dto.ChatResponseDto;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.dto.ProductSyncRequest;
import com.laptopstore.laptopstore.dto.RagSyncReport;
import com.laptopstore.laptopstore.dto.RecommendedProductDto;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Service tích hợp với FastAPI Product-Comparison-RAG.
 * <p>
 * [DEMO-3A]
 * - Mapping đồng bộ không bịa dữ liệu: RAM lấy đúng số GB đầu tiên ("16GB DDR5 5600MHz" -> 16, trước đây ra 1655600),
 *   ổ cứng lấy từ các biến thể, trọng lượng không còn mặc định 1.8kg, tồn kho là tồn KHẢ DỤNG (stock - reserved).
 * - Sản phẩm bị ẩn (active=false) hoặc đã xóa không được đẩy sang RAG; nếu đang có vector thì bị xóa.
 * - Đồng bộ toàn phần qua /api/sync-product/reconcile trả về báo cáo kiểm chứng (không báo thành công giả).
 */
@Service
public class RagIntegrationService {

    private static final Logger log = LoggerFactory.getLogger(RagIntegrationService.class);

    /** Thông báo fallback khi FastAPI không sẵn sàng */
    static final String FALLBACK_ANSWER =
            "Hiện tại hệ thống tư vấn AI chưa sẵn sàng. Vui lòng thử lại sau hoặc dùng bộ lọc tìm kiếm sản phẩm.";
    static final String FALLBACK_ERROR_NOTE =
            "Không thể kết nối tới dịch vụ tư vấn AI. Dịch vụ có thể đang khởi động hoặc tạm thời gián đoạn.";

    private static final Pattern RAM_GB = Pattern.compile("(\\d{1,3})\\s*GB", Pattern.CASE_INSENSITIVE);
    private static final Pattern FIRST_INT = Pattern.compile("(\\d{1,3})");
    private static final Pattern SCREEN_INCH = Pattern.compile("(\\d{1,2}(?:[.,]\\d)?)\\s*(?:\"|”|inch|in\\b|')", Pattern.CASE_INSENSITIVE);
    private static final Pattern FIRST_DECIMAL = Pattern.compile("^\\s*(\\d{1,2}(?:[.,]\\d)?)(?![\\d])");

    private final RestClient chatClient;
    private final RestClient syncClient;
    private final String baseUrl;
    private final PricingService pricingService;
    private volatile String lastSyncedCampaignSignature;
    private volatile List<PricingPolicy.Campaign> lastObservedCampaigns = List.of();

    public RagIntegrationService(@Value("${rag.service.url}") String ragServiceUrl,
                                 @Value("${rag.service.connect-timeout-ms:3000}") int connectTimeoutMs,
                                 @Value("${rag.service.chat-timeout-ms:45000}") int chatTimeoutMs,
                                 @Value("${rag.service.sync-timeout-ms:120000}") int syncTimeoutMs,
                                 PricingService pricingService) {
        this.baseUrl = ragServiceUrl;
        this.pricingService = pricingService;
        this.chatClient = buildClient(ragServiceUrl, connectTimeoutMs, chatTimeoutMs);
        this.syncClient = buildClient(ragServiceUrl, connectTimeoutMs, syncTimeoutMs);
        log.info("[RAG] RagIntegrationService baseUrl={} connectTimeout={}ms chatTimeout={}ms syncTimeout={}ms",
                ragServiceUrl, connectTimeoutMs, chatTimeoutMs, syncTimeoutMs);
    }

    public String getLastSyncedCampaignSignature() {
        return lastSyncedCampaignSignature;
    }

    public List<PricingPolicy.Campaign> getLastObservedCampaigns() {
        return lastObservedCampaigns;
    }

    public void recordSyncedCampaigns(String signature, List<PricingPolicy.Campaign> campaigns) {
        this.lastSyncedCampaignSignature = signature;
        this.lastObservedCampaigns = campaigns != null ? List.copyOf(campaigns) : List.of();
    }

    /** Chữ ký ổn định của tập chiến dịch đang chạy để phát hiện thay đổi giá khuyến mãi (kích hoạt, tạm dừng, hết hạn, hết lượt). */
    public static String campaignSignature(Collection<PricingPolicy.Campaign> running) {
        if (running == null || running.isEmpty()) return "";
        return running.stream()
                .sorted(Comparator.comparing(PricingPolicy.Campaign::id))
                .map(c -> c.id() + ":" + c.version() + ":" + c.type() + ":" + c.value() + ":" + c.priority()
                        + ":P" + c.productIds().stream().sorted().map(String::valueOf).collect(Collectors.joining(","))
                        + ":C" + c.categoryIds().stream().sorted().map(String::valueOf).collect(Collectors.joining(","))
                        + ":B" + c.brandIds().stream().sorted().map(String::valueOf).collect(Collectors.joining(",")))
                .collect(Collectors.joining("|"));
    }

    private static RestClient buildClient(String url, int connectMs, int readMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectMs);
        factory.setReadTimeout(readMs);
        return RestClient.builder()
                .requestFactory(factory)
                .baseUrl(url)
                .defaultHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .defaultHeader("Accept", MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    // ─────────────────────────────────────────────────────────────────────────
    // CHAT
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Gửi câu hỏi tới FastAPI RAG service. Không bao giờ ném exception ra controller:
     * lỗi kết nối/timeout/HTTP đều trả fallback thân thiện (không lộ stack trace).
     */
    public ChatResponseDto chat(ChatRequestDto request) {
        return chat(request, null);
    }

    /**
     * @param extraBody các trường bổ sung gửi sang FastAPI (ví dụ lịch sử hội thoại ngắn hạn)
     */
    public ChatResponseDto chat(ChatRequestDto request, Map<String, Object> extraBody) {
        Map<String, Object> fastapiBody = new LinkedHashMap<>();
        fastapiBody.put("message", request.getMessage());
        fastapiBody.put("session_id", request.getSessionId() != null ? request.getSessionId() : "");
        fastapiBody.put("top_k", request.getTopK() != null ? request.getTopK() : 5);
        if (extraBody != null) {
            fastapiBody.putAll(extraBody);
        }

        try {
            ChatResponseDto response = chatClient.post()
                    .uri("/api/chat")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(fastapiBody)
                    .retrieve()
                    .body(ChatResponseDto.class);

            if (response == null) {
                log.warn("[RAG] FastAPI trả về null response.");
                return buildFallback("Dịch vụ AI trả về phản hồi rỗng.");
            }
            return response;

        } catch (ResourceAccessException ex) {
            log.warn("[RAG] Không thể kết nối FastAPI (timeout/connection refused): {}", ex.getMessage());
            return buildFallback(FALLBACK_ERROR_NOTE);
        } catch (Exception ex) {
            log.error("[RAG] Lỗi khi gọi FastAPI /api/chat: {}", ex.getMessage());
            return buildFallback("Dịch vụ AI gặp lỗi khi xử lý câu hỏi. Vui lòng thử lại.");
        }
    }

    public static ChatResponseDto buildFallback(String errorNote) {
        ChatResponseDto dto = new ChatResponseDto(
                FALLBACK_ANSWER,
                0.0,
                new ArrayList<>(),
                new ArrayList<>(List.of(errorNote)),
                new ArrayList<RecommendedProductDto>()
        );
        dto.setFallback(true);
        dto.setLlmUsed(false);
        return dto;
    }

    // ─────────────────────────────────────────────────────────────────────────
    // SYNC
    // ─────────────────────────────────────────────────────────────────────────

    /** Sản phẩm có được phép xuất hiện trong tư vấn AI hay không. */
    public static boolean isEligibleForRag(Product product) {
        return product != null
                && product.getId() != null
                && product.isActive()
                && !product.isDeleted()
                && product.getPrice() != null
                && product.getFinalPrice() != null
                && product.getFinalPrice().compareTo(BigDecimal.ZERO) > 0
                && product.getName() != null && !product.getName().isBlank();
    }

    /**
     * Đồng bộ một sản phẩm. Sản phẩm không đủ điều kiện (ẩn/xóa/giá 0) sẽ bị XÓA khỏi RAG.
     *
     * @return true nếu RAG phản hồi thành công
     */
    public boolean syncProduct(Product product) {
        if (product == null) return false;
        if (!isEligibleForRag(product)) {
            log.info("[RAG] Sản phẩm ID={} không đủ điều kiện tư vấn (ẩn/xóa/giá 0) -> xóa khỏi RAG.", product.getId());
            return deleteProductFromRag(product.getId());
        }
        try {
            ProductSyncRequest syncRequest = mapToSyncRequest(product);
            syncClient.post()
                    .uri("/api/sync-product")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(syncRequest)
                    .retrieve()
                    .toBodilessEntity();
            log.info("[RAG] Đồng bộ sản phẩm ID={} thành công.", product.getId());
            return true;
        } catch (Exception e) {
            log.error("[RAG] Lỗi khi đồng bộ sản phẩm ID={}: {}", product.getId(), e.getMessage());
            return false;
        }
    }

    /** Gửi một bản ghi đồng bộ đã map sẵn (dùng cho tự sửa dữ liệu cũ, chạy ngoài transaction). */
    public boolean pushSyncRequest(ProductSyncRequest syncRequest) {
        try {
            syncClient.post()
                    .uri("/api/sync-product")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(syncRequest)
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (Exception e) {
            log.warn("[RAG] Tự đồng bộ lại sản phẩm ID={} thất bại: {}", syncRequest.getId(), e.getMessage());
            return false;
        }
    }

    /**
     * Xóa sản phẩm khỏi RAG. 404 (vector không tồn tại) được xem là thành công vì trạng thái đích đã đạt.
     */
    public boolean deleteProductFromRag(Long id) {
        if (id == null) return false;
        try {
            syncClient.delete()
                    .uri("/api/sync-product/{id}", id)
                    .retrieve()
                    .toBodilessEntity();
            log.info("[RAG] Xóa sản phẩm ID={} khỏi RAG thành công.", id);
            return true;
        } catch (HttpClientErrorException.NotFound nf) {
            log.info("[RAG] Sản phẩm ID={} vốn không có trong RAG.", id);
            return true;
        } catch (Exception e) {
            log.error("[RAG] Lỗi khi xóa sản phẩm ID={} khỏi RAG: {}", id, e.getMessage());
            return false;
        }
    }

    /**
     * Đồng bộ toàn phần: gửi TOÀN BỘ sản phẩm đủ điều kiện, RAG tự xóa vector mồ côi
     * (sản phẩm đã xóa/ẩn, vector rác) và trả về báo cáo kiểm chứng sau đồng bộ.
     */
    @SuppressWarnings("unchecked")
    public RagSyncReport reconcileAll(List<Product> allProducts) {
        long start = System.currentTimeMillis();
        List<Product> eligible = allProducts == null ? List.of()
                : allProducts.stream().filter(RagIntegrationService::isEligibleForRag).toList();
        int excluded = (allProducts == null ? 0 : allProducts.size()) - eligible.size();

        RagSyncReport report = new RagSyncReport();
        report.setDbProductCount(allProducts == null ? 0 : allProducts.size());
        report.setEligibleCount(eligible.size());
        report.setExcludedCount(excluded);

        try {
            List<PricingPolicy.Campaign> running = pricingService.runningCampaigns();
            List<ProductSyncRequest> payload = eligible.stream()
                    .map(p -> mapToSyncRequest(p, PricingService.quote(p, running)))
                    .toList();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("products", payload);
            body.put("deleteMissing", true);

            Map<String, Object> res = syncClient.post()
                    .uri("/api/sync-product/reconcile")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(Map.class);

            if (res == null) {
                report.setSuccess(false);
                report.setMessage("Dịch vụ AI trả về phản hồi rỗng.");
                return report;
            }
            report.setSuccess(Boolean.TRUE.equals(res.get("success")));
            if (report.isSuccess()) {
                recordSyncedCampaigns(campaignSignature(running), running);
            }
            report.setUpserted(toInt(res.get("upserted")));
            report.setUnchanged(toInt(res.get("unchanged")));
            report.setFailedIds(toLongList(res.get("failedIds")));
            report.setDeletedIds(toLongList(res.get("deletedIds")));
            report.setInvalidVectorIds(res.get("invalidVectorIds") instanceof List<?> l
                    ? l.stream().map(String::valueOf).toList() : List.of());
            report.setVectorCountBefore(toInt(res.get("vectorCountBefore")));
            report.setVectorCountAfter(toInt(res.get("vectorCountAfter")));
            report.setMissingAfter(toLongList(res.get("missingAfter")));
            report.setHashMismatchAfter(toLongList(res.get("hashMismatchAfter")));
            report.setMessage(report.isSuccess()
                    ? "Đồng bộ AI RAG thành công"
                    : "Đồng bộ AI RAG có lỗi: thất bại " + report.getFailedIds() + ", thiếu sau đồng bộ " + report.getMissingAfter());
        } catch (ResourceAccessException e) {
            log.warn("[RAG] Không kết nối được dịch vụ AI khi đồng bộ toàn phần: {}", e.getMessage());
            report.setSuccess(false);
            report.setMessage("Không kết nối được dịch vụ AI RAG (" + baseUrl + "). Hãy khởi động dịch vụ rồi đồng bộ lại.");
        } catch (Exception e) {
            log.error("[RAG] Lỗi đồng bộ toàn phần: {}", e.getMessage());
            report.setSuccess(false);
            report.setMessage("Đồng bộ AI RAG thất bại. Xem log máy chủ để biết chi tiết.");
        } finally {
            report.setElapsedMs(System.currentTimeMillis() - start);
        }
        log.info("[RAG] Reconcile report: {}", report);
        return report;
    }

    /**
     * Đối chiếu chỉ mục vector với DB hiện hành (chỉ đọc). Dùng cho trang kiểm tra đồng bộ của Admin.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> verifyIndex(List<Product> allProducts) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<Long, Product> eligible = new TreeMap<>();
        if (allProducts != null) {
            for (Product p : allProducts) {
                if (isEligibleForRag(p)) eligible.put(p.getId(), p);
            }
        }
        out.put("eligibleCount", eligible.size());
        try {
            Map<String, Object> res = syncClient.get().uri("/api/vector-index").retrieve().body(Map.class);
            List<Map<String, Object>> items = res != null && res.get("items") instanceof List<?> l
                    ? (List<Map<String, Object>>) l : List.of();
            Map<Long, Map<String, Object>> vec = new TreeMap<>();
            for (Map<String, Object> it : items) {
                vec.put(((Number) it.get("productId")).longValue(), it);
            }
            List<Long> missing = eligible.keySet().stream().filter(id -> !vec.containsKey(id)).toList();
            List<Long> orphan = vec.keySet().stream().filter(id -> !eligible.containsKey(id)).toList();
            Map<Long, PriceQuote> quotes = pricingService.quoteAll(eligible.values());
            List<String> priceMismatch = new ArrayList<>();
            List<String> stockMismatch = new ArrayList<>();
            for (Map.Entry<Long, Product> e : eligible.entrySet()) {
                Map<String, Object> v = vec.get(e.getKey());
                if (v == null) continue;
                PriceQuote q = quotes.get(e.getKey());
                BigDecimal effective = (q != null && q.effectivePrice() != null) ? q.effectivePrice() : e.getValue().getFinalPrice();
                double dbPrice = effective != null ? effective.doubleValue() : 0.0;
                double vPrice = ((Number) v.getOrDefault("price", 0)).doubleValue();
                if (Math.abs(dbPrice - vPrice) > 1.0) {
                    priceMismatch.add(e.getKey() + ": DB=" + (long) dbPrice + " / vector=" + (long) vPrice);
                }
                int dbStock = availableStock(e.getValue());
                int vStock = ((Number) v.getOrDefault("stock", 0)).intValue();
                if (dbStock != vStock) {
                    stockMismatch.add(e.getKey() + ": DB=" + dbStock + " / vector=" + vStock);
                }
            }
            List<?> invalid = res != null && res.get("invalidVectorIds") instanceof List<?> iv ? iv : List.of();
            out.put("reachable", true);
            out.put("vectorCount", res != null ? res.get("count") : 0);
            out.put("missingInVector", missing);
            out.put("orphanInVector", orphan);
            out.put("priceMismatch", priceMismatch);
            out.put("stockMismatch", stockMismatch);
            out.put("invalidVectorIds", invalid);
            out.put("inSync", missing.isEmpty() && orphan.isEmpty() && priceMismatch.isEmpty()
                    && stockMismatch.isEmpty() && invalid.isEmpty());
        } catch (Exception e) {
            log.warn("[RAG] Không đọc được vector-index: {}", e.getMessage());
            out.put("reachable", false);
            out.put("inSync", false);
            out.put("message", "Không kết nối được dịch vụ AI RAG (" + baseUrl + ").");
        }
        return out;
    }

    // ─────────────────────────────────────────────────────────────────────────
    // MAPPING
    // ─────────────────────────────────────────────────────────────────────────

    /** Map từ entity Product sang ProductSyncRequest — dùng giá bán hiệu lực từ PricingService (DEMO-5A / D-4). */
    public ProductSyncRequest mapToSyncRequest(Product product) {
        return mapToSyncRequest(product, pricingService.quote(product));
    }

    /** Map từ entity Product kèm PriceQuote đã tính sẵn (tránh truy vấn lặp chiến dịch khi đồng bộ hàng loạt). */
    public ProductSyncRequest mapToSyncRequest(Product product, PriceQuote quote) {
        ProductSyncRequest req = new ProductSyncRequest();
        req.setId(product.getId());
        req.setName(product.getName().trim());
        req.setBrand(product.getBrand() != null && product.getBrand().getName() != null
                ? product.getBrand().getName() : "Khác");

        BigDecimal effectivePrice = (quote != null && quote.effectivePrice() != null)
                ? quote.effectivePrice()
                : product.getFinalPrice();
        req.setPrice(effectivePrice != null ? effectivePrice.doubleValue() : 0.0);

        Integer ram = parseRamGb(product.getRam());
        req.setRam(ram != null ? ram : 0);
        req.setCpu(blankToEmpty(product.getCpu()));
        req.setGpu(blankToEmpty(product.getGpu()));
        req.setStorage(summarizeStorage(product));

        req.setScreenSize(parseScreenSize(product.getDisplay()));
        req.setScreenResolution(product.getDisplay() != null && !product.getDisplay().isBlank()
                ? product.getDisplay().trim() : null);
        req.setBatteryLife(product.getBattery() != null && !product.getBattery().isBlank()
                ? product.getBattery().trim() : null);
        req.setWeight(null); // Entity không có trường trọng lượng -> không bịa

        String nameLower = product.getName().toLowerCase(Locale.ROOT);
        req.setOperatingSystem(nameLower.contains("macbook") ? "macOS" : null);

        req.setUrl("/product/" + product.getId());
        req.setImageUrl(firstImage(product.getImages()));
        req.setDescription(product.getDescription() != null ? product.getDescription() : "");
        req.setIsHot(product.getBadge() != null && product.getBadge().equalsIgnoreCase("HOT"));
        req.setStock(availableStock(product));
        req.setCategory(product.getCategory() != null && product.getCategory().getName() != null
                ? product.getCategory().getName() : "laptop");
        req.setUseCaseTags(inferUseCaseTags(product, ram != null ? ram : 0));
        return req;
    }

    /** "16GB DDR5 5600MHz" -> 16 ; "8 GB" -> 8 ; "32" -> 32 ; null/rác -> null. */
    public static Integer parseRamGb(String ramStr) {
        if (ramStr == null || ramStr.isBlank()) return null;
        Matcher m = RAM_GB.matcher(ramStr);
        Integer value = null;
        if (m.find()) {
            value = Integer.parseInt(m.group(1));
        } else {
            Matcher f = FIRST_INT.matcher(ramStr);
            if (f.find()) value = Integer.parseInt(f.group(1));
        }
        if (value == null || value < 2 || value > 256) return null;
        return value;
    }

    /** '15.6" FHD 144Hz' -> 15.6 ; '14 inch' -> 14.0 ; không rõ -> null. */
    public static Double parseScreenSize(String displayStr) {
        if (displayStr == null || displayStr.isBlank()) return null;
        Matcher m = SCREEN_INCH.matcher(displayStr);
        String raw = null;
        if (m.find()) {
            raw = m.group(1);
        } else {
            Matcher f = FIRST_DECIMAL.matcher(displayStr);
            if (f.find()) raw = f.group(1);
        }
        if (raw == null) return null;
        double v = Double.parseDouble(raw.replace(',', '.'));
        return (v >= 10 && v <= 18.5) ? v : null;
    }

    /** Danh sách dung lượng ổ cứng khác nhau của các biến thể, vd "512GB / 1TB". */
    public static String summarizeStorage(Product product) {
        if (product.getVariants() == null || product.getVariants().isEmpty()) return "";
        return product.getVariants().stream()
                .map(ProductVariant::getStorage)
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .distinct()
                .collect(Collectors.joining(" / "));
    }

    /** Tồn kho khả dụng = tổng (stock - reserved) của biến thể, hoặc của sản phẩm nếu không có biến thể. */
    public static int availableStock(Product product) {
        if (product.getVariants() != null && !product.getVariants().isEmpty()) {
            return product.getVariants().stream().mapToInt(ProductVariant::getAvailableStock).sum();
        }
        return product.getAvailableStock();
    }

    private static String firstImage(String images) {
        if (images == null || images.isBlank()) return "";
        // Giữ nguyên đường dẫn như trang chi tiết sản phẩm đang dùng (ProductController)
        return images.split(",")[0].trim();
    }

    private static String blankToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    private static int toInt(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    private static List<Long> toLongList(Object o) {
        if (!(o instanceof List<?> l)) return List.of();
        return l.stream().filter(Number.class::isInstance).map(x -> ((Number) x).longValue()).toList();
    }

    private String inferUseCaseTags(Product product, int ramVal) {
        String gpuLower = product.getGpu() != null ? product.getGpu().toLowerCase(Locale.ROOT) : "";
        String nameLower = product.getName() != null ? product.getName().toLowerCase(Locale.ROOT) : "";
        String cpuLower = product.getCpu() != null ? product.getCpu().toLowerCase(Locale.ROOT) : "";

        List<String> tags = new ArrayList<>();
        boolean dedicatedGpu = gpuLower.contains("rtx") || gpuLower.contains("gtx") || gpuLower.matches(".*\\brx\\s?\\d{4}.*");
        boolean isGaming = dedicatedGpu
                || nameLower.contains("gaming") || nameLower.contains("loq") || nameLower.contains("tuf")
                || nameLower.contains("rog") || nameLower.contains("katana") || nameLower.contains("nitro")
                || nameLower.contains("victus");
        if (isGaming) tags.add("gaming");

        boolean isCpuStrong = cpuLower.contains("i5") || cpuLower.contains("i7") || cpuLower.contains("i9")
                || cpuLower.contains("ryzen 5") || cpuLower.contains("ryzen 7") || cpuLower.contains("ryzen 9")
                || cpuLower.contains("ultra") || cpuLower.matches(".*\\bm[1-4]\\b.*");
        if (ramVal >= 16 && isCpuStrong) tags.add("programming");

        boolean isThinAndLight = nameLower.contains("gram") || nameLower.contains("air") || nameLower.contains("slim")
                || nameLower.contains("zenbook") || nameLower.contains("vivobook") || nameLower.contains("inspiron")
                || nameLower.contains("pavilion") || nameLower.contains("yoga") || nameLower.contains("xps")
                || nameLower.contains("thinkpad");
        if (!isGaming || isThinAndLight) {
            tags.add("office");
            tags.add("student");
        }
        return String.join(", ", tags);
    }
}
