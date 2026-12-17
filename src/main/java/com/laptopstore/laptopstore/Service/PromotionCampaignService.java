package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.BrandRepository;
import com.laptopstore.laptopstore.Repository.CategoryRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Repository.PromotionCampaignRepository;
import com.laptopstore.laptopstore.Repository.PromotionUsageRepository;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.dto.ProductSyncRequest;
import com.laptopstore.laptopstore.dto.PromotionRequest;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * [DEMO-5A] Vòng đời chương trình khuyến mãi (quản trị).
 *
 * <pre> tạo → DRAFT ──kích hoạt──▶ ACTIVE ◀──kích hoạt── PAUSED
 *                                  └──tạm dừng──────────▶ </pre>
 *
 * <p>Chương trình ACTIVE không sửa được: phải tạm dừng trước, để điều kiện không đổi giữa lúc khách đang mua. Sửa chương
 * trình không ảnh hưởng đơn cũ vì đơn giá đã chốt ở OrderItem. Không có thao tác xóa (giữ lịch sử).</p>
 */
@Service
@Transactional(rollbackFor = Exception.class)
public class PromotionCampaignService {

    private static final Logger log = LoggerFactory.getLogger(PromotionCampaignService.class);

    static final int MAX_NAME = 150, MAX_DESCRIPTION = 500, MAX_TARGETS = 500, MAX_PRIORITY = 1000, MAX_USAGE_LIMIT = 1_000_000;
    static final BigDecimal MAX_FIXED_AMOUNT = new BigDecimal("1000000000");
    static final int PREVIEW_LIMIT = 200, CONFLICT_SAMPLES = 5;

    private final PromotionCampaignRepository campaigns;
    private final PromotionUsageRepository usages;
    private final ProductRepository products;
    private final CategoryRepository categories;
    private final BrandRepository brands;
    private final PricingService pricing;
    private final ObjectProvider<RagIntegrationService> ragIntegrationProvider;
    private final ObjectProvider<InventoryMetricsService> inventoryMetricsProvider;

    public PromotionCampaignService(PromotionCampaignRepository campaigns, PromotionUsageRepository usages,
                                    ProductRepository products, CategoryRepository categories,
                                    BrandRepository brands, PricingService pricing,
                                    ObjectProvider<RagIntegrationService> ragIntegrationProvider,
                                    ObjectProvider<InventoryMetricsService> inventoryMetricsProvider) {
        this.campaigns = campaigns;
        this.usages = usages;
        this.products = products;
        this.categories = categories;
        this.brands = brands;
        this.pricing = pricing;
        this.ragIntegrationProvider = ragIntegrationProvider;
        this.inventoryMetricsProvider = inventoryMetricsProvider;
    }

    // ───────────────────────── lỗi có mã ổn định ─────────────────────────

    public enum ErrorCode { VALIDATION_FAILED, NOT_FOUND, STALE_VERSION, CAMPAIGN_ACTIVE, INVALID_STATE }

    public static class PromotionException extends RuntimeException {
        private final ErrorCode code;
        private final Map<String, String> fieldErrors;

        public PromotionException(ErrorCode code, String message) {
            this(code, message, Map.of());
        }

        public PromotionException(ErrorCode code, String message, Map<String, String> fieldErrors) {
            super(message);
            this.code = code;
            this.fieldErrors = Collections.unmodifiableMap(new LinkedHashMap<>(fieldErrors));
        }

        public ErrorCode getCode() { return code; }
        public Map<String, String> getFieldErrors() { return fieldErrors; }
    }

    // ───────────────────────── ghi ─────────────────────────

    public PromotionView create(PromotionRequest req, String actor) {
        Validated v = validate(req);
        PromotionCampaign c = new PromotionCampaign();
        v.applyTo(c);
        c.markCreated(actor, pricing.now());
        campaigns.saveAndFlush(c);
        log.info("[Promotion][CREATE] #{} '{}' bởi {}", c.getId(), c.getName(), actor);
        return view(c);
    }

    public PromotionView update(Long id, PromotionRequest req, String actor) {
        Validated v = validate(req);
        PromotionCampaign c = lock(id);
        if (req.version() == null) {
            throw new PromotionException(ErrorCode.VALIDATION_FAILED, "Thiếu version của chương trình.",
                    Map.of("version", "Bắt buộc khi cập nhật"));
        }
        if (req.version() != c.getVersion()) {
            throw new PromotionException(ErrorCode.STALE_VERSION,
                    "Chương trình vừa được người khác thay đổi. Vui lòng tải lại trước khi lưu.");
        }
        if (c.getStatus() == PromotionStatus.ACTIVE) {
            throw new PromotionException(ErrorCode.CAMPAIGN_ACTIVE, "Hãy tạm dừng chương trình trước khi chỉnh sửa.");
        }
        if (v.usageLimit != null && v.usageLimit < c.getUsedCount()) {
            throw new PromotionException(ErrorCode.VALIDATION_FAILED, "Dữ liệu chương trình không hợp lệ.",
                    Map.of("usageLimit", "Không được nhỏ hơn số lượt đã dùng (" + c.getUsedCount() + ")"));
        }
        v.applyTo(c);
        c.markUpdated(actor, pricing.now());
        campaigns.saveAndFlush(c);
        log.info("[Promotion][UPDATE] #{} v{} bởi {}", id, c.getVersion(), actor);
        return view(c);
    }

    /** Kích hoạt. Gọi lại khi đã ACTIVE là no-op (bấm đúp). Trùng với chương trình khác không bị cấm. */
    public PromotionView activate(Long id, String actor) {
        PromotionCampaign c = lock(id);
        if (c.getStatus() == PromotionStatus.ACTIVE) return view(c);
        LocalDateTime now = pricing.now();
        if (!now.isBefore(c.getEndAt())) {
            throw new PromotionException(ErrorCode.INVALID_STATE, "Chương trình đã hết hạn. Hãy sửa ngày kết thúc trước khi kích hoạt.");
        }
        if (c.isExhausted()) {
            throw new PromotionException(ErrorCode.INVALID_STATE, "Chương trình đã hết lượt. Hãy tăng giới hạn lượt trước khi kích hoạt.");
        }
        requireTargetsExist(c.getTargets());
        return changeStatus(c, PromotionStatus.ACTIVE, actor, now);
    }

    /** Tạm dừng – có hiệu lực ngay với mọi đơn chưa commit. */
    public PromotionView pause(Long id, String actor) {
        PromotionCampaign c = lock(id);
        if (c.getStatus() == PromotionStatus.PAUSED) return view(c);
        if (c.getStatus() == PromotionStatus.DRAFT) {
            throw new PromotionException(ErrorCode.INVALID_STATE, "Chương trình nháp chưa chạy nên không thể tạm dừng.");
        }
        return changeStatus(c, PromotionStatus.PAUSED, actor, pricing.now());
    }

    private PromotionView changeStatus(PromotionCampaign c, PromotionStatus to, String actor, LocalDateTime now) {
        PromotionStatus from = c.getStatus();
        c.setStatus(to);
        c.markUpdated(actor, now);
        campaigns.saveAndFlush(c);
        log.info("[Promotion][STATUS] #{} {} -> {} bởi {}", c.getId(), from, to, actor);
        scheduleRagSyncAfterCommit(c);
        return view(c);
    }

    /**
     * [DEMO-5D / D-4] Sau khi kích hoạt/tạm dừng chiến dịch và transaction commit, đẩy lại giá hiệu lực cho các sản phẩm
     * chịu ảnh hưởng sang ChromaDB bất đồng bộ (không chặn giao diện Admin và không làm hỏng transaction nếu RAG tắt).
     */
    private void scheduleRagSyncAfterCommit(PromotionCampaign c) {
        RagIntegrationService rag = ragIntegrationProvider != null ? ragIntegrationProvider.getIfAvailable() : null;
        if (rag == null) return;
        try {
            List<PricingPolicy.Campaign> running = pricing.runningCampaigns();
            String sig = RagIntegrationService.campaignSignature(running);
            Collection<Product> affected = productsInScope(PricingPolicy.Campaign.of(c)).values();
            List<ProductSyncRequest> requests = affected.stream()
                    .filter(RagIntegrationService::isEligibleForRag)
                    .map(p -> rag.mapToSyncRequest(p, PricingService.quote(p, running)))
                    .toList();
            Runnable pushTask = () -> CompletableFuture.runAsync(() -> {
                boolean allOk = true;
                for (ProductSyncRequest req : requests) {
                    if (!rag.pushSyncRequest(req)) {
                        allOk = false;
                        break;
                    }
                }
                if (allOk) {
                    rag.recordSyncedCampaigns(sig, running);
                }
            });
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        pushTask.run();
                    }
                });
            }
        } catch (Exception ex) {
            log.warn("[Promotion][RAG-SYNC] Không lập lịch đồng bộ RAG sau đổi trạng thái #{}: {}", c.getId(), ex.getMessage());
        }
    }

    private PromotionCampaign lock(Long id) {
        return campaigns.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
    }

    private static PromotionException notFound(Long id) {
        return new PromotionException(ErrorCode.NOT_FOUND, "Không tìm thấy chương trình khuyến mãi #" + id + ".");
    }

    // ───────────────────────── đọc ─────────────────────────

    public record PageResult(List<PromotionView> items, int page, int size, long totalItems, int totalPages) {}

    @Transactional(readOnly = true)
    public PageResult list(PromotionEffectiveStatus status, String keyword, int page, int size) {
        LocalDateTime now = pricing.now();
        String q = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        List<PromotionCampaign> all = campaigns.findAllWithTargets().stream()
                .filter(c -> status == null || c.effectiveStatus(now) == status)
                .filter(c -> q.isEmpty() || c.getName().toLowerCase(Locale.ROOT).contains(q))
                .sorted(Comparator.comparing(PromotionCampaign::getId).reversed()).toList();
        int s = Math.max(1, Math.min(size, 100));
        int p = Math.max(0, page);
        List<PromotionCampaign> slice = all.stream().skip((long) p * s).limit(s).toList();
        return new PageResult(views(slice, now), p, s, all.size(), (all.size() + s - 1) / s);
    }

    @Transactional(readOnly = true)
    public PromotionView get(Long id) {
        return view(load(id));
    }

    public record NamedOption(Long id, String name, boolean active, long productCount) {}

    public record CatalogOptions(List<NamedOption> categories, List<NamedOption> brands) {}

    public record ProductOption(Long id, String productCode, String name, String brandName, String categoryName,
                                BigDecimal listPrice, BigDecimal regularPrice, int salePercent, boolean active,
                                long availableStock, long sold30d, long sold60d, long sold90d, boolean deadStock90) {
        public ProductOption(Long id, String productCode, String name, String brandName, String categoryName,
                             BigDecimal listPrice, BigDecimal regularPrice, int salePercent, boolean active) {
            this(id, productCode, name, brandName, categoryName, listPrice, regularPrice, salePercent, active, 0L, 0L, 0L, 0L, false);
        }
    }

    @Transactional(readOnly = true)
    public CatalogOptions catalogOptions() {
        List<NamedOption> catOpts = categories.findAll().stream()
                .sorted(Comparator.comparing(Category::getName, String.CASE_INSENSITIVE_ORDER))
                .map(c -> new NamedOption(c.getId(), c.getName(), Boolean.TRUE.equals(c.getActive()), products.countByCategory_Id(c.getId())))
                .toList();
        List<NamedOption> brandOpts = brands.findAll().stream()
                .sorted(Comparator.comparing(Brand::getName, String.CASE_INSENSITIVE_ORDER))
                .map(b -> new NamedOption(b.getId(), b.getName(), b.isActive(), products.countByBrand_Id(b.getId())))
                .toList();
        return new CatalogOptions(catOpts, brandOpts);
    }

    @Transactional(readOnly = true)
    public List<ProductOption> searchCatalogProducts(String keyword, Long categoryId, Long brandId, int limit) {
        return searchCatalogProducts(keyword, categoryId, brandId, null, limit);
    }

    @Transactional(readOnly = true)
    public List<ProductOption> searchCatalogProducts(String keyword, Long categoryId, Long brandId, String stockFilter, int limit) {
        int maxRows = Math.max(1, Math.min(limit, 120));
        String q = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        String sf = stockFilter == null ? "" : stockFilter.trim().toUpperCase(Locale.ROOT);
        Map<Long, String> catNames = categories.findAll().stream().collect(Collectors.toMap(Category::getId, Category::getName));
        Map<Long, String> brandNames = brands.findAll().stream().collect(Collectors.toMap(Brand::getId, Brand::getName));

        InventoryMetricsService inv = inventoryMetricsProvider != null ? inventoryMetricsProvider.getIfAvailable() : null;
        Map<Long, Long> sold30Map = inv != null ? inv.soldUnitsLastDays(30) : Map.of();
        Map<Long, Long> sold60Map = inv != null ? inv.soldUnitsLastDays(60) : Map.of();
        Map<Long, Long> sold90Map = inv != null ? inv.soldUnitsLastDays(90) : Map.of();

        Comparator<Product> order = sf.isEmpty()
                ? Comparator.comparing(Product::getId).reversed()
                : Comparator.comparingLong((Product p) -> availableUnits(p)).reversed()
                        .thenComparing(Comparator.comparing(Product::getId).reversed());

        return products.findAll().stream()
                .filter(p -> categoryId == null || Objects.equals(categoryId(p), categoryId))
                .filter(p -> brandId == null || Objects.equals(brandId(p), brandId))
                .filter(p -> {
                    if (q.isEmpty()) return true;
                    String bName = brandNames.getOrDefault(brandId(p), "").toLowerCase(Locale.ROOT);
                    String cName = catNames.getOrDefault(categoryId(p), "").toLowerCase(Locale.ROOT);
                    return (p.getName() != null && p.getName().toLowerCase(Locale.ROOT).contains(q))
                            || (p.getProductCode() != null && p.getProductCode().toLowerCase(Locale.ROOT).contains(q))
                            || (p.getModel() != null && p.getModel().toLowerCase(Locale.ROOT).contains(q))
                            || bName.contains(q) || cName.contains(q)
                            || String.valueOf(p.getId()).contains(q);
                })
                .filter(p -> {
                    if (sf.isEmpty()) return true;
                    long avail = availableUnits(p);
                    long s30 = sold30Map.getOrDefault(p.getId(), 0L);
                    long s60 = sold60Map.getOrDefault(p.getId(), 0L);
                    long s90 = sold90Map.getOrDefault(p.getId(), 0L);
                    return switch (sf) {
                        case "DEAD_90" -> p.isActive() && avail > 0 && s90 == 0;
                        case "NO_SALE_60" -> p.isActive() && avail > 0 && s60 == 0;
                        case "NO_SALE_30" -> p.isActive() && avail > 0 && s30 == 0;
                        case "SLOW_HIGH_STOCK" -> p.isActive() && avail >= 10 && s30 <= 1;
                        default -> true;
                    };
                })
                .sorted(order)
                .limit(maxRows)
                .map(p -> {
                    long avail = availableUnits(p);
                    long s30 = sold30Map.getOrDefault(p.getId(), 0L);
                    long s60 = sold60Map.getOrDefault(p.getId(), 0L);
                    long s90 = sold90Map.getOrDefault(p.getId(), 0L);
                    return new ProductOption(
                            p.getId(), p.getProductCode(), p.getName(),
                            brandNames.get(brandId(p)), catNames.get(categoryId(p)),
                            p.getPrice(), p.getFinalPrice(),
                            p.getSalePercent() != null ? p.getSalePercent() : 0, p.isActive(),
                            avail, s30, s60, s90, p.isActive() && avail > 0 && s90 == 0);
                })
                .toList();
    }

    private static long availableUnits(Product p) {
        if (p == null) return 0L;
        List<ProductVariant> vars = p.getVariants();
        if (vars != null && !vars.isEmpty()) {
            long sum = 0L;
            for (ProductVariant v : vars) {
                long s = v.getStock() != null ? Math.max(0, v.getStock()) : 0;
                long r = v.getReservedStock() != null ? Math.max(0, v.getReservedStock()) : 0;
                sum += Math.max(0, s - r);
            }
            return sum;
        }
        return p.getAvailableStock();
    }

    @Transactional(readOnly = true)
    public PromotionView.DraftPreview draftPreview(PromotionRequest r, Long excludeId) {
        if (r == null) {
            throw new PromotionException(ErrorCode.VALIDATION_FAILED, "Thiếu nội dung xem trước.");
        }
        Map<String, String> errors = new LinkedHashMap<>();
        PromotionDiscountType discountType = validateDiscount(r, errors);
        Set<PromotionTarget> targetSet = validateTargets(r, errors);
        if (r.startAt() != null || r.endAt() != null) {
            if (!saneDate(r.startAt())) errors.put("startAt", "Bắt buộc, năm 2000–2100");
            if (!saneDate(r.endAt())) errors.put("endAt", "Bắt buộc, năm 2000–2100");
            if (saneDate(r.startAt()) && saneDate(r.endAt()) && !r.startAt().isBefore(r.endAt())) {
                errors.put("endAt", "Phải sau thời điểm bắt đầu");
            }
        }
        int prio = r.priority() == null ? 0 : r.priority();
        if (prio < 0 || prio > MAX_PRIORITY) errors.put("priority", "Từ 0 đến " + MAX_PRIORITY);
        if (!errors.isEmpty()) {
            throw new PromotionException(ErrorCode.VALIDATION_FAILED, "Dữ liệu xem trước không hợp lệ.", errors);
        }
        long synthId = excludeId != null ? excludeId : -1L;
        PricingPolicy.Campaign draft = new PricingPolicy.Campaign(
                synthId, 0L, r.name() != null ? r.name().strip() : "", null,
                discountType, r.discountValue(), prio, r.endAt() != null ? r.endAt() : LocalDateTime.MAX,
                ids(targetSet, PromotionTargetType.PRODUCT),
                ids(targetSet, PromotionTargetType.CATEGORY),
                ids(targetSet, PromotionTargetType.BRAND));
        PromotionView.Preview preview = buildPreview(draft);
        List<PromotionView.Conflict> conflicts = (r.startAt() != null && r.endAt() != null)
                ? computeConflicts(draft, excludeId, r.startAt(), r.endAt())
                : List.of();
        return new PromotionView.DraftPreview(preview, conflicts);
    }

    @Transactional(readOnly = true)
    public List<PromotionView.Conflict> conflicts(Long id) {
        PromotionCampaign mine = load(id);
        return computeConflicts(PricingPolicy.Campaign.of(mine), id, mine.getStartAt(), mine.getEndAt());
    }

    private List<PromotionView.Conflict> computeConflicts(PricingPolicy.Campaign a, Long excludeId,
                                                          LocalDateTime startAt, LocalDateTime endAt) {
        LocalDateTime now = pricing.now();
        Map<Long, Product> scope = productsInScope(a);
        List<PromotionView.Conflict> out = new ArrayList<>();
        for (PromotionCampaign other : campaigns.findAllWithTargets()) {
            if ((excludeId != null && other.getId().equals(excludeId))
                    || other.effectiveStatus(now) == PromotionEffectiveStatus.EXPIRED) continue;
            LocalDateTime from = max(startAt, other.getStartAt());
            LocalDateTime to = endAt.isBefore(other.getEndAt()) ? endAt : other.getEndAt();
            if (!from.isBefore(to)) continue;
            PricingPolicy.Campaign b = PricingPolicy.Campaign.of(other);
            List<Product> shared = scope.values().stream()
                    .filter(p -> b.covers(p.getId(), categoryId(p), brandId(p))).toList();
            if (shared.isEmpty()) continue;
            List<PromotionView.Sample> samples = shared.stream().limit(CONFLICT_SAMPLES).map(p -> {
                PriceQuote winner = PricingService.quote(p, List.of(a, b));
                return new PromotionView.Sample(p.getId(), p.getName(), evaluate(a, p).price(), evaluate(b, p).price(),
                        winner.promoted() ? winner.promotion().campaignId() : null);
            }).toList();
            out.add(new PromotionView.Conflict(other.getId(), other.getName(), other.effectiveStatus(now), from, to, shared.size(), samples));
        }
        out.sort(Comparator.comparing(PromotionView.Conflict::campaignId));
        return out;
    }

    @Transactional(readOnly = true)
    public PromotionView.Preview preview(Long id) {
        return buildPreview(PricingPolicy.Campaign.of(load(id)));
    }

    private PromotionView.Preview buildPreview(PricingPolicy.Campaign c) {
        Collection<Product> scope = productsInScope(c).values();
        List<PromotionView.Preview.Row> rows = new ArrayList<>();
        int applicable = 0;
        for (Product p : scope) {
            PricingPolicy.Evaluation e = evaluate(c, p);
            if (e.outcome() == PricingPolicy.Outcome.APPLICABLE) applicable++;
            if (rows.size() < PREVIEW_LIMIT) {
                rows.add(new PromotionView.Preview.Row(p.getId(), p.getName(), p.isStorefrontVisible(), p.getPrice(),
                        p.getFinalPrice(), e.price(), e.outcome().name()));
            }
        }
        return new PromotionView.Preview(scope.size(), applicable, scope.size() > rows.size(), rows);
    }

    @Transactional(readOnly = true)
    public PromotionView.Usage usage(Long id, int page) {
        PromotionCampaign c = load(id);
        Page<PromotionUsage> rows = usages.findByCampaignIdOrderByIdDesc(id, PageRequest.of(Math.max(0, Math.min(page, 1_000_000)), 50));
        return new PromotionView.Usage(c.getUsedCount(), c.getUsageLimit(),
                c.getUsageLimit() == null ? null : Math.max(0, c.getUsageLimit() - c.getUsedCount()),
                usages.countByCampaignId(id), usages.sumUnits(id), usages.sumDiscount(id), rows.getNumber(), rows.getTotalPages(),
                rows.map(u -> new PromotionView.Usage.Row(u.getOrderId(), u.getUserId(), u.getUnits(), u.getDiscountAmount(),
                        u.getCreatedAt())).getContent());
    }

    private PromotionCampaign load(Long id) {
        return campaigns.findWithTargets(id).orElseThrow(() -> notFound(id));
    }

    private static PricingPolicy.Evaluation evaluate(PricingPolicy.Campaign c, Product p) {
        return PricingPolicy.evaluate(c.type(), c.value(), p.getPrice(), p.getFinalPrice());
    }

    private static Long categoryId(Product p) {
        return p.getCategory() != null ? p.getCategory().getId() : null;
    }

    private static Long brandId(Product p) {
        return p.getBrand() != null ? p.getBrand().getId() : null;
    }

    private static LocalDateTime max(LocalDateTime a, LocalDateTime b) {
        return a.isAfter(b) ? a : b;
    }

    private Map<Long, Product> productsInScope(PricingPolicy.Campaign c) {
        Map<Long, Product> out = new TreeMap<>();
        if (!c.productIds().isEmpty()) products.findAllById(c.productIds()).forEach(p -> out.put(p.getId(), p));
        if (!c.categoryIds().isEmpty()) products.findByCategory_IdIn(c.categoryIds()).forEach(p -> out.put(p.getId(), p));
        if (!c.brandIds().isEmpty()) products.findByBrand_IdIn(c.brandIds()).forEach(p -> out.put(p.getId(), p));
        return out;
    }

    private PromotionView view(PromotionCampaign c) {
        return views(List.of(c), pricing.now()).get(0);
    }

    private List<PromotionView> views(List<PromotionCampaign> cs, LocalDateTime now) {
        Map<Long, String> productNames = products.findAllById(targetIds(cs, PromotionTargetType.PRODUCT)).stream()
                .collect(Collectors.toMap(Product::getId, Product::getName));
        Map<Long, String> categoryNames = categories.findAllById(targetIds(cs, PromotionTargetType.CATEGORY)).stream()
                .collect(Collectors.toMap(Category::getId, Category::getName));
        Map<Long, String> brandNames = brands.findAllById(targetIds(cs, PromotionTargetType.BRAND)).stream()
                .collect(Collectors.toMap(Brand::getId, Brand::getName));
        return cs.stream().map(c -> PromotionView.of(c, now, productNames, categoryNames, brandNames)).toList();
    }

    private static Set<Long> targetIds(Collection<PromotionCampaign> cs, PromotionTargetType type) {
        return cs.stream().flatMap(c -> c.getTargets().stream()).filter(t -> t.getType() == type)
                .map(PromotionTarget::getTargetId).collect(Collectors.toSet());
    }

    // ───────────────────────── kiểm tra dữ liệu ─────────────────────────

    private static final class Validated {
        String name, description;
        PromotionDiscountType type;
        BigDecimal value;
        LocalDateTime startAt, endAt;
        int priority;
        Integer usageLimit;
        Set<PromotionTarget> targets = new LinkedHashSet<>();

        void applyTo(PromotionCampaign c) {
            c.setName(name);
            c.setDescription(description);
            c.setDiscountType(type);
            c.setDiscountValue(value);
            c.setStartAt(startAt);
            c.setEndAt(endAt);
            c.setPriority(priority);
            c.setUsageLimit(usageLimit);
            c.replaceTargets(targets);
        }
    }

    private Validated validate(PromotionRequest r) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (r == null) {
            throw new PromotionException(ErrorCode.VALIDATION_FAILED, "Thiếu nội dung chương trình.");
        }
        Validated v = new Validated();

        v.name = r.name() == null ? "" : r.name().strip();
        if (v.name.isEmpty()) errors.put("name", "Bắt buộc");
        else if (v.name.length() > MAX_NAME) errors.put("name", "Tối đa " + MAX_NAME + " ký tự");

        v.description = r.description() == null || r.description().isBlank() ? null : r.description().strip();
        if (v.description != null && v.description.length() > MAX_DESCRIPTION) {
            errors.put("description", "Tối đa " + MAX_DESCRIPTION + " ký tự");
        }

        v.type = validateDiscount(r, errors);
        v.value = r.discountValue();

        v.startAt = r.startAt();
        v.endAt = r.endAt();
        if (!saneDate(v.startAt)) errors.put("startAt", "Bắt buộc, năm 2000–2100");
        if (!saneDate(v.endAt)) errors.put("endAt", "Bắt buộc, năm 2000–2100");
        if (saneDate(v.startAt) && saneDate(v.endAt) && !v.startAt.isBefore(v.endAt)) {
            errors.put("endAt", "Phải sau thời điểm bắt đầu");
        }

        v.priority = r.priority() == null ? 0 : r.priority();
        if (v.priority < 0 || v.priority > MAX_PRIORITY) errors.put("priority", "Từ 0 đến " + MAX_PRIORITY);

        v.usageLimit = r.usageLimit();
        if (v.usageLimit != null && (v.usageLimit < 1 || v.usageLimit > MAX_USAGE_LIMIT)) {
            errors.put("usageLimit", "Từ 1 đến " + MAX_USAGE_LIMIT + ", hoặc để trống nếu không giới hạn");
        }

        v.targets.addAll(validateTargets(r, errors));
        if (!errors.isEmpty()) {
            throw new PromotionException(ErrorCode.VALIDATION_FAILED, "Dữ liệu chương trình không hợp lệ.", errors);
        }
        return v;
    }

    private PromotionDiscountType validateDiscount(PromotionRequest r, Map<String, String> errors) {
        PromotionDiscountType type = parse(PromotionDiscountType.class, r.discountType());
        if (type == null) errors.put("discountType", "Phải là PERCENT hoặc FIXED_AMOUNT");

        BigDecimal value = r.discountValue();
        if (value == null) {
            errors.put("discountValue", "Bắt buộc");
        } else if (value.signum() <= 0) {
            errors.put("discountValue", "Phải lớn hơn 0");
        } else if (type == PromotionDiscountType.PERCENT) {
            if (value.compareTo(BigDecimal.valueOf(PricingPolicy.MAX_DISCOUNT_PERCENT)) > 0 || value.scale() > 2) {
                errors.put("discountValue", "Phần trăm phải từ trên 0 đến " + PricingPolicy.MAX_DISCOUNT_PERCENT + ", tối đa 2 chữ số thập phân");
            }
        } else if (value.compareTo(MAX_FIXED_AMOUNT) > 0 || value.scale() > 2
                || value.remainder(BigDecimal.ONE).signum() != 0) {
            errors.put("discountValue", "Số tiền giảm phải là số nguyên đồng, tối đa " + MAX_FIXED_AMOUNT.toPlainString());
        }
        return type;
    }

    private Set<PromotionTarget> validateTargets(PromotionRequest r, Map<String, String> errors) {
        Set<PromotionTarget> parsed = new LinkedHashSet<>();
        List<PromotionRequest.Target> ts = r.targets() == null ? List.of() : r.targets();
        if (ts.isEmpty()) {
            errors.put("targets", "Chọn ít nhất một sản phẩm, danh mục hoặc thương hiệu");
        } else if (ts.size() > MAX_TARGETS) {
            errors.put("targets", "Tối đa " + MAX_TARGETS + " mục");
        } else {
            PromotionTargetType expectedType = null;
            for (PromotionRequest.Target t : ts) {
                PromotionTargetType type = t == null ? null : parse(PromotionTargetType.class, t.type());
                if (type == null || t.id() == null) {
                    errors.put("targets", "Mỗi mục cần type là PRODUCT, CATEGORY hoặc BRAND và id");
                    break;
                }
                if (expectedType == null) expectedType = type;
                else if (expectedType != type) {
                    errors.put("targets", "Mỗi chiến dịch chỉ chọn một kiểu phạm vi áp dụng (Sản phẩm, Danh mục hoặc Thương hiệu)");
                    break;
                }
                parsed.add(new PromotionTarget(type, t.id()));
            }
        }
        if (!errors.containsKey("targets")) {
            missingTargets(parsed).ifPresent(m -> errors.put("targets", m));
        }
        return parsed;
    }

    private void requireTargetsExist(Set<PromotionTarget> targets) {
        missingTargets(targets).ifPresent(m -> {
            throw new PromotionException(ErrorCode.INVALID_STATE, "Không thể kích hoạt: " + m + ".");
        });
    }

    private Optional<String> missingTargets(Set<PromotionTarget> targets) {
        Set<Long> p = ids(targets, PromotionTargetType.PRODUCT);
        Set<Long> c = ids(targets, PromotionTargetType.CATEGORY);
        Set<Long> b = ids(targets, PromotionTargetType.BRAND);
        if (!p.isEmpty()) products.findAllById(p).forEach(x -> p.remove(x.getId()));
        if (!c.isEmpty()) categories.findAllById(c).forEach(x -> c.remove(x.getId()));
        if (!b.isEmpty()) brands.findAllById(b).forEach(x -> b.remove(x.getId()));
        if (p.isEmpty() && c.isEmpty() && b.isEmpty()) return Optional.empty();
        return Optional.of("Không tồn tại"
                + (p.isEmpty() ? "" : " sản phẩm " + p)
                + (c.isEmpty() ? "" : " danh mục " + c)
                + (b.isEmpty() ? "" : " thương hiệu " + b));
    }

    private static Set<Long> ids(Set<PromotionTarget> targets, PromotionTargetType type) {
        return targets.stream().filter(t -> t.getType() == type).map(PromotionTarget::getTargetId)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static boolean saneDate(LocalDateTime d) {
        return d != null && d.getYear() >= 2000 && d.getYear() <= 2100;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String raw) {
        if (raw == null) return null;
        return Arrays.stream(type.getEnumConstants()).filter(e -> e.name().equals(raw.trim())).findFirst().orElse(null);
    }
}
