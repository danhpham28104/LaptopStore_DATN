package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.CategoryRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Repository.PromotionCampaignRepository;
import com.laptopstore.laptopstore.Repository.PromotionUsageRepository;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.dto.PromotionRequest;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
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
    private final PricingService pricing;

    public PromotionCampaignService(PromotionCampaignRepository campaigns, PromotionUsageRepository usages,
                                    ProductRepository products, CategoryRepository categories, PricingService pricing) {
        this.campaigns = campaigns;
        this.usages = usages;
        this.products = products;
        this.categories = categories;
        this.pricing = pricing;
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
        return view(c);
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

    @Transactional(readOnly = true)
    public List<PromotionView.Conflict> conflicts(Long id) {
        PromotionCampaign mine = load(id);
        LocalDateTime now = pricing.now();
        PricingPolicy.Campaign a = PricingPolicy.Campaign.of(mine);
        Map<Long, Product> scope = productsInScope(a);
        List<PromotionView.Conflict> out = new ArrayList<>();
        for (PromotionCampaign other : campaigns.findAllWithTargets()) {
            if (other.getId().equals(id) || other.effectiveStatus(now) == PromotionEffectiveStatus.EXPIRED) continue;
            LocalDateTime from = max(mine.getStartAt(), other.getStartAt());
            LocalDateTime to = mine.getEndAt().isBefore(other.getEndAt()) ? mine.getEndAt() : other.getEndAt();
            if (!from.isBefore(to)) continue;
            PricingPolicy.Campaign b = PricingPolicy.Campaign.of(other);
            List<Product> shared = scope.values().stream().filter(p -> b.covers(p.getId(), categoryId(p))).toList();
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
        PricingPolicy.Campaign c = PricingPolicy.Campaign.of(load(id));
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

    private static LocalDateTime max(LocalDateTime a, LocalDateTime b) {
        return a.isAfter(b) ? a : b;
    }

    private Map<Long, Product> productsInScope(PricingPolicy.Campaign c) {
        Map<Long, Product> out = new TreeMap<>();
        products.findAllById(c.productIds()).forEach(p -> out.put(p.getId(), p));
        if (!c.categoryIds().isEmpty()) products.findByCategory_IdIn(c.categoryIds()).forEach(p -> out.put(p.getId(), p));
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
        return cs.stream().map(c -> PromotionView.of(c, now, productNames, categoryNames)).toList();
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

        v.type = parse(PromotionDiscountType.class, r.discountType());
        if (v.type == null) errors.put("discountType", "Phải là PERCENT hoặc FIXED_AMOUNT");

        v.value = r.discountValue();
        if (v.value == null) {
            errors.put("discountValue", "Bắt buộc");
        } else if (v.value.signum() <= 0) {
            errors.put("discountValue", "Phải lớn hơn 0");
        } else if (v.type == PromotionDiscountType.PERCENT) {
            if (v.value.compareTo(BigDecimal.valueOf(PricingPolicy.MAX_DISCOUNT_PERCENT)) > 0 || v.value.scale() > 2) {
                errors.put("discountValue", "Phần trăm phải từ trên 0 đến " + PricingPolicy.MAX_DISCOUNT_PERCENT + ", tối đa 2 chữ số thập phân");
            }
        } else if (v.value.compareTo(MAX_FIXED_AMOUNT) > 0 || v.value.scale() > 2
                || v.value.remainder(BigDecimal.ONE).signum() != 0) {
            errors.put("discountValue", "Số tiền giảm phải là số nguyên đồng, tối đa " + MAX_FIXED_AMOUNT.toPlainString());
        }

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

        List<PromotionRequest.Target> ts = r.targets() == null ? List.of() : r.targets();
        if (ts.isEmpty()) errors.put("targets", "Chọn ít nhất một sản phẩm hoặc danh mục");
        else if (ts.size() > MAX_TARGETS) errors.put("targets", "Tối đa " + MAX_TARGETS + " mục");
        else {
            for (PromotionRequest.Target t : ts) {
                PromotionTargetType type = t == null ? null : parse(PromotionTargetType.class, t.type());
                if (type == null || t.id() == null) {
                    errors.put("targets", "Mỗi mục cần type là PRODUCT hoặc CATEGORY và id");
                    break;
                }
                v.targets.add(new PromotionTarget(type, t.id()));
            }
        }
        if (!errors.containsKey("targets")) {
            missingTargets(v.targets).ifPresent(m -> errors.put("targets", m));
        }
        if (!errors.isEmpty()) {
            throw new PromotionException(ErrorCode.VALIDATION_FAILED, "Dữ liệu chương trình không hợp lệ.", errors);
        }
        return v;
    }

    private void requireTargetsExist(Set<PromotionTarget> targets) {
        missingTargets(targets).ifPresent(m -> {
            throw new PromotionException(ErrorCode.INVALID_STATE, "Không thể kích hoạt: " + m + ".");
        });
    }

    private Optional<String> missingTargets(Set<PromotionTarget> targets) {
        Set<Long> p = ids(targets, PromotionTargetType.PRODUCT), c = ids(targets, PromotionTargetType.CATEGORY);
        products.findAllById(p).forEach(x -> p.remove(x.getId()));
        categories.findAllById(c).forEach(x -> c.remove(x.getId()));
        if (p.isEmpty() && c.isEmpty()) return Optional.empty();
        return Optional.of("Không tồn tại" + (p.isEmpty() ? "" : " sản phẩm " + p) + (c.isEmpty() ? "" : " danh mục " + c));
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
