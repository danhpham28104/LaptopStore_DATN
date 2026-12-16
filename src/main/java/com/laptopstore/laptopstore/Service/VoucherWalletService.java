package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.BrandRepository;
import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.Repository.UserVoucherRepository;
import com.laptopstore.laptopstore.Repository.VoucherRepository;
import com.laptopstore.laptopstore.dto.CustomerRfmDto;
import com.laptopstore.laptopstore.dto.RfmSegmentSummaryDto;
import com.laptopstore.laptopstore.entity.Brand;
import com.laptopstore.laptopstore.entity.User;
import com.laptopstore.laptopstore.entity.UserVoucher;
import com.laptopstore.laptopstore.entity.Voucher;
import com.laptopstore.laptopstore.enums.VoucherVisibility;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Nghiệp vụ phát voucher vào ví tài khoản (Admin) và nhận voucher {@code CLAIM_REQUIRED} (Khách hàng).
 *
 * <p>Bất biến an toàn:
 * <ul>
 *   <li>Phát/nhận vào {@code user_voucher} KHÔNG làm giảm {@code voucher.quantity} và KHÔNG ghi {@code voucher_usage}.</li>
 *   <li>Mỗi cặp {@code (user_id, voucher_id)} chỉ tồn tại tối đa 1 bản ghi nhờ {@code UNIQUE(user_id, voucher_id)} và giao dịch chèn độc lập {@code REQUIRES_NEW}.</li>
 *   <li>Voucher {@code PRIVATE} không bao giờ lộ ra danh mục chung, tìm kiếm công khai hoặc thông báo lỗi tồn tại.</li>
 * </ul>
 * </p>
 */
@Service
public class VoucherWalletService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DATETIME_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final VoucherRepository voucherRepository;
    private final UserVoucherRepository userVoucherRepository;
    private final UserRepository userRepository;
    private final BrandRepository brandRepository;
    private final OrderRepository orderRepository;
    private final RfmSegmentationService rfmSegmentationService;
    private final TransactionTemplate requiresNewTx;

    public VoucherWalletService(
            VoucherRepository voucherRepository,
            UserVoucherRepository userVoucherRepository,
            UserRepository userRepository,
            BrandRepository brandRepository,
            OrderRepository orderRepository,
            RfmSegmentationService rfmSegmentationService,
            PlatformTransactionManager transactionManager
    ) {
        this.voucherRepository = voucherRepository;
        this.userVoucherRepository = userVoucherRepository;
        this.userRepository = userRepository;
        this.brandRepository = brandRepository;
        this.orderRepository = orderRepository;
        this.rfmSegmentationService = rfmSegmentationService;
        TransactionTemplate tt = new TransactionTemplate(transactionManager);
        tt.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNewTx = tt;
    }

    // ───────────────────────── DTOs ─────────────────────────

    public record RecipientSummary(
            Long userId,
            String username,
            String fullName,
            String email,
            String phone,
            String assignedAt,
            String rfmSegment
    ) {
        public RecipientSummary(Long userId, String username, String fullName, String email, String phone, String assignedAt) {
            this(userId, username, fullName, email, phone, assignedAt, null);
        }
    }

    public record VoucherMeta(
            Long id,
            String code,
            String description,
            String visibility,
            String visibilityLabel,
            String discountLabel,
            String maxDiscountText,
            String minOrderText,
            String brandName,
            String usageLimitText,
            String validityText,
            Integer quantity,
            boolean active,
            String statusCode,
            String statusLabel,
            boolean distributable,
            String distributableNote
    ) {}

    public record VoucherRecipientsResponse(
            VoucherMeta voucher,
            int recipientCount,
            List<RecipientSummary> recipients
    ) {}

    public record FailedRecipient(Long userId, String reason) {}

    public record DistributeResult(
            boolean ok,
            String message,
            Long voucherId,
            String voucherCode,
            int totalRequested,
            int newlyAssignedCount,
            int alreadyOwnedCount,
            int failedCount,
            List<RecipientSummary> newlyAssigned,
            List<RecipientSummary> alreadyOwned,
            List<FailedRecipient> failed,
            List<RecipientSummary> recipients
    ) {}

    public record ClaimResult(
            boolean ok,
            int httpStatus,
            String status, // CLAIMED | ALREADY_CLAIMED | REJECTED | NOT_FOUND | UNAUTHORIZED
            boolean claimed,
            boolean newlyClaimed,
            Long voucherId,
            String voucherCode,
            String message,
            String assignedAt
    ) {}

    public record CustomerVoucherCard(
            Long id,
            String code,
            String description,
            String visibility,
            String visibilityLabel,
            String discountLabel,
            String maxDiscountText,
            String minOrderText,
            String brandName,
            String usageLimitText,
            String validityText,
            Integer quantity,
            String statusCode,     // USABLE | EXPIRED | INACTIVE | OUT_OF_STOCK | UPCOMING | LIMIT_REACHED
            String statusLabel,
            boolean usable,
            boolean owned,
            boolean claimable,
            boolean requiresLogin,
            String sourceLabel,
            String assignedAtText
    ) {}

    public record CustomerVoucherCenter(
            boolean authenticated,
            String searchQuery,
            List<CustomerVoucherCard> myVouchers,
            List<CustomerVoucherCard> claimableVouchers,
            List<CustomerVoucherCard> publicVouchers
    ) {}

    private enum InsertOutcome { CREATED, ALREADY_OWNED }

    // ───────────────────────── Admin APIs ─────────────────────────

    @Transactional(readOnly = true)
    public Map<Long, Long> getRecipientCountsByVoucherId() {
        Map<Long, Long> map = new HashMap<>();
        for (Object[] row : userVoucherRepository.countGroupedByVoucherId()) {
            if (row[0] != null && row[1] != null) {
                map.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
            }
        }
        return map;
    }

    @Transactional(readOnly = true)
    public List<RfmSegmentSummaryDto> getRfmSegments() {
        return rfmSegmentationService.getRfmSegmentSummaries();
    }

    @Transactional(readOnly = true)
    public List<RecipientSummary> searchRecipients(String keyword, int limit) {
        return searchRecipients(keyword, null, limit);
    }

    @Transactional(readOnly = true)
    public List<RecipientSummary> searchRecipients(String keyword, String segment, int limit) {
        String q = keyword == null ? "" : keyword.trim();
        String seg = segment == null ? "" : segment.trim();

        Map<Long, String> rfmByUserId = new HashMap<>();
        for (CustomerRfmDto dto : rfmSegmentationService.getAllCustomerRfmAnalysis()) {
            if (dto.getUserId() != null && dto.getRfmSegment() != null) {
                rfmByUserId.put(dto.getUserId(), dto.getRfmSegment());
            }
        }

        if (!seg.isEmpty()) {
            int safeLimit = Math.max(1, Math.min(limit, 200));
            return userRepository.searchActiveRecipients(q, PageRequest.of(0, 500)).stream()
                    .filter(u -> seg.equalsIgnoreCase(rfmByUserId.getOrDefault(u.getId(), "")))
                    .limit(safeLimit)
                    .map(u -> new RecipientSummary(
                            u.getId(), u.getUsername(), u.getFullName(), u.getEmail(), u.getPhone(), null, rfmByUserId.get(u.getId())))
                    .toList();
        }

        int safeLimit = Math.max(1, Math.min(limit, 50));
        return userRepository.searchActiveRecipients(q, PageRequest.of(0, safeLimit)).stream()
                .map(u -> new RecipientSummary(
                        u.getId(), u.getUsername(), u.getFullName(), u.getEmail(), u.getPhone(), null, rfmByUserId.get(u.getId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public Optional<VoucherRecipientsResponse> getVoucherRecipients(Long voucherId) {
        if (voucherId == null) return Optional.empty();
        Voucher v = voucherRepository.findById(voucherId).orElse(null);
        if (v == null) return Optional.empty();
        Map<Long, String> brands = loadBrandNames();
        LocalDateTime now = LocalDateTime.now();
        List<RecipientSummary> recipients = listRecipients(voucherId);
        return Optional.of(new VoucherRecipientsResponse(toMeta(v, brands, now), recipients.size(), recipients));
    }

    /**
     * Phát voucher vào ví cho một hoặc nhiều tài khoản (chỉ gọi từ tầng Admin đã kiểm tra ROLE_ADMIN).
     * Không làm giảm {@code voucher.quantity} và không ghi {@code voucher_usage}.
     */
    public DistributeResult distributeVoucher(Long voucherId, List<Long> rawUserIds) {
        Voucher v = voucherId == null ? null : voucherRepository.findById(voucherId).orElse(null);
        if (v == null) {
            return new DistributeResult(false, "Không tìm thấy voucher cần phát.",
                    voucherId, null, 0, 0, 0, 0, List.of(), List.of(), List.of(), List.of());
        }

        LinkedHashSet<Long> uniqueIds = new LinkedHashSet<>();
        if (rawUserIds != null) {
            for (Long uid : rawUserIds) {
                if (uid != null && uid > 0) uniqueIds.add(uid);
            }
        }
        if (uniqueIds.isEmpty()) {
            return new DistributeResult(false, "Vui lòng chọn ít nhất một tài khoản người nhận.",
                    v.getId(), v.getCode(), 0, 0, 0, 0, List.of(), List.of(), List.of(), listRecipients(v.getId()));
        }

        LocalDateTime now = LocalDateTime.now();
        String voucherErr = checkDistributable(v, now);
        if (voucherErr != null) {
            return new DistributeResult(false, voucherErr,
                    v.getId(), v.getCode(), uniqueIds.size(), 0, 0, uniqueIds.size(),
                    List.of(), List.of(),
                    uniqueIds.stream().map(id -> new FailedRecipient(id, voucherErr)).toList(),
                    listRecipients(v.getId()));
        }

        List<RecipientSummary> newlyAssigned = new ArrayList<>();
        List<RecipientSummary> alreadyOwned = new ArrayList<>();
        List<FailedRecipient> failed = new ArrayList<>();

        for (Long uid : uniqueIds) {
            User u = userRepository.findById(uid).orElse(null);
            if (u == null || u.isDeleted() || !u.isEnabled()) {
                failed.add(new FailedRecipient(uid, "Tài khoản không tồn tại hoặc đang bị khóa."));
                continue;
            }
            InsertOutcome outcome = insertUserVoucherSafely(u.getId(), v.getId());
            RecipientSummary summary = new RecipientSummary(
                    u.getId(), u.getUsername(), u.getFullName(), u.getEmail(), u.getPhone(),
                    LocalDateTime.now().format(DATETIME_FMT));
            if (outcome == InsertOutcome.CREATED) {
                newlyAssigned.add(summary);
            } else {
                alreadyOwned.add(summary);
            }
        }

        StringBuilder msg = new StringBuilder();
        msg.append("Hoàn tất phát mã ").append(v.getCode()).append(": ")
                .append(newlyAssigned.size()).append(" phát mới, ")
                .append(alreadyOwned.size()).append(" đã sở hữu");
        if (!failed.isEmpty()) {
            msg.append(", ").append(failed.size()).append(" thất bại");
        }
        msg.append(".");

        return new DistributeResult(
                true,
                msg.toString(),
                v.getId(),
                v.getCode(),
                uniqueIds.size(),
                newlyAssigned.size(),
                alreadyOwned.size(),
                failed.size(),
                newlyAssigned,
                alreadyOwned,
                failed,
                listRecipients(v.getId())
        );
    }

    // ───────────────────────── Customer Claim & Center ─────────────────────────

    /**
     * Khách hàng tự nhận voucher {@code CLAIM_REQUIRED} vào ví của chính tài khoản đăng nhập.
     * Tuyệt đối lấy người nhận từ {@code user} phiên đăng nhập, không tin {@code userId} từ client.
     * Chống lộ sự tồn tại của voucher {@code PRIVATE}.
     */
    public ClaimResult claimVoucher(User user, Long voucherId) {
        if (user == null || user.getId() == null) {
            return new ClaimResult(false, 401, "UNAUTHORIZED", false, false,
                    voucherId, null, "Vui lòng đăng nhập để nhận voucher.", null);
        }
        if (voucherId == null) {
            return new ClaimResult(false, 404, "NOT_FOUND", false, false,
                    null, null, "Voucher không tồn tại hoặc không thuộc chương trình nhận mã.", null);
        }

        Voucher v = voucherRepository.findById(voucherId).orElse(null);
        if (v == null || v.effectiveVisibility() == VoucherVisibility.PRIVATE) {
            // Thông báo chung giống hệt nhau để không lộ sự tồn tại của mã PRIVATE
            return new ClaimResult(false, 404, "NOT_FOUND", false, false,
                    voucherId, null, "Voucher không tồn tại hoặc không thuộc chương trình nhận mã.", null);
        }

        if (v.effectiveVisibility() == VoucherVisibility.PUBLIC) {
            return new ClaimResult(false, 400, "REJECTED", false, false,
                    v.getId(), v.getCode(),
                    "Mã " + v.getCode() + " là voucher công khai dùng ngay, bạn có thể áp dụng trực tiếp tại trang thanh toán.",
                    null);
        }

        // CLAIM_REQUIRED: nếu đã nhận trước đó -> idempotent (trả ALREADY_CLAIMED nhất quán)
        if (userVoucherRepository.existsByUser_IdAndVoucher_Id(user.getId(), v.getId())) {
            String assignedAt = findAssignedAtText(user.getId(), v.getId());
            return new ClaimResult(true, 200, "ALREADY_CLAIMED", true, false,
                    v.getId(), v.getCode(),
                    "Bạn đã nhận mã " + v.getCode() + " vào ví trước đó.", assignedAt);
        }

        LocalDateTime now = LocalDateTime.now();
        String err = checkClaimable(v, user, now);
        if (err != null) {
            return new ClaimResult(false, 400, "REJECTED", false, false,
                    v.getId(), v.getCode(), err, null);
        }

        InsertOutcome outcome = insertUserVoucherSafely(user.getId(), v.getId());
        String assignedAt = findAssignedAtText(user.getId(), v.getId());
        if (outcome == InsertOutcome.CREATED) {
            return new ClaimResult(true, 200, "CLAIMED", true, true,
                    v.getId(), v.getCode(),
                    "Đã lưu mã " + v.getCode() + " vào ví Voucher của tôi.", assignedAt);
        }
        return new ClaimResult(true, 200, "ALREADY_CLAIMED", true, false,
                v.getId(), v.getCode(),
                "Bạn đã nhận mã " + v.getCode() + " vào ví trước đó.", assignedAt);
    }

    /**
     * Xây dựng dữ liệu trang Voucher cho khách hàng (chỉ đọc).
     * Tuyệt đối KHÔNG trả về voucher {@code PRIVATE} không thuộc tài khoản đang đăng nhập.
     */
    @Transactional(readOnly = true)
    public CustomerVoucherCenter buildCustomerVoucherCenter(User user, String searchQuery) {
        LocalDateTime now = LocalDateTime.now();
        Map<Long, String> brands = loadBrandNames();
        String q = searchQuery == null ? "" : searchQuery.trim();
        String qLower = q.toLowerCase(Locale.ROOT);
        boolean auth = user != null && user.getId() != null;

        Map<Long, LocalDateTime> ownedAssignedAt = new LinkedHashMap<>();
        List<CustomerVoucherCard> myVouchers = new ArrayList<>();

        if (auth) {
            for (UserVoucher uv : userVoucherRepository.findAllByUserIdWithVoucher(user.getId())) {
                Voucher v = uv != null ? uv.getVoucher() : null;
                if (v == null || v.getId() == null) continue;
                ownedAssignedAt.putIfAbsent(v.getId(), uv.getAssignedAt());
                if (matchesSearch(v, brands, qLower)) {
                    myVouchers.add(toCustomerCard(v, brands, user, true, uv.getAssignedAt(), now));
                }
            }
        }

        // Chỉ truy vấn PUBLIC/NULL và CLAIM_REQUIRED; PRIVATE của người khác không bao giờ rời DB
        List<Voucher> nonPrivate = voucherRepository.findAllNonPrivateCatalog();
        List<CustomerVoucherCard> claimableVouchers = new ArrayList<>();
        List<CustomerVoucherCard> publicVouchers = new ArrayList<>();

        for (Voucher v : nonPrivate) {
            if (v == null || !matchesSearch(v, brands, qLower)) continue;
            VoucherVisibility vis = v.effectiveVisibility();
            boolean owned = ownedAssignedAt.containsKey(v.getId());
            LocalDateTime assignedAt = ownedAssignedAt.get(v.getId());
            if (vis == VoucherVisibility.CLAIM_REQUIRED) {
                claimableVouchers.add(toCustomerCard(v, brands, user, owned, assignedAt, now));
            } else if (vis == VoucherVisibility.PUBLIC) {
                CustomerVoucherCard card = toCustomerCard(v, brands, user, owned, assignedAt, now);
                // Ưu tiên hiển thị voucher công khai đang khả dụng hoặc sắp mở để danh sách gọn gàng
                if ("USABLE".equals(card.statusCode()) || "UPCOMING".equals(card.statusCode()) || "LIMIT_REACHED".equals(card.statusCode())) {
                    publicVouchers.add(card);
                }
            }
        }

        // Sắp xếp "Voucher của tôi": dùng được lên trước, sau đó hết hạn sớm nhất
        myVouchers.sort(Comparator
                .comparing((CustomerVoucherCard c) -> c.usable() ? 0 : 1)
                .thenComparing(CustomerVoucherCard::code, String.CASE_INSENSITIVE_ORDER));

        // Sắp xếp "Cần nhận": nhận được lên trước, rồi đã nhận, rồi không khả dụng
        claimableVouchers.sort(Comparator
                .comparingInt((CustomerVoucherCard c) -> {
                    if (c.claimable() && !c.owned()) return 0;
                    if (c.owned()) return 1;
                    return 2;
                })
                .thenComparing(CustomerVoucherCard::code, String.CASE_INSENSITIVE_ORDER));

        return new CustomerVoucherCenter(auth, q, myVouchers, claimableVouchers, publicVouchers);
    }

    // ───────────────────────── Helpers ─────────────────────────

    /**
     * Chèn {@code user_voucher} trong giao dịch {@code REQUIRES_NEW} độc lập.
     * Khi 2 luồng đồng thời cùng chèn một cặp {@code (user_id, voucher_id)}, ràng buộc {@code UNIQUE} chặn bản ghi thứ hai
     * và ngoại lệ {@link DataIntegrityViolationException} được quy về {@link InsertOutcome#ALREADY_OWNED} mà không làm hỏng giao dịch ngoài.
     */
    private InsertOutcome insertUserVoucherSafely(Long userId, Long voucherId) {
        if (userVoucherRepository.existsByUser_IdAndVoucher_Id(userId, voucherId)) {
            return InsertOutcome.ALREADY_OWNED;
        }
        try {
            Boolean created = requiresNewTx.execute(status -> {
                if (userVoucherRepository.existsByUser_IdAndVoucher_Id(userId, voucherId)) {
                    return Boolean.FALSE;
                }
                User userRef = userRepository.getReferenceById(userId);
                Voucher voucherRef = voucherRepository.getReferenceById(voucherId);
                userVoucherRepository.saveAndFlush(new UserVoucher(userRef, voucherRef));
                return Boolean.TRUE;
            });
            return Boolean.TRUE.equals(created) ? InsertOutcome.CREATED : InsertOutcome.ALREADY_OWNED;
        } catch (DataIntegrityViolationException ex) {
            return InsertOutcome.ALREADY_OWNED;
        }
    }

    private List<RecipientSummary> listRecipients(Long voucherId) {
        return userVoucherRepository.findAllByVoucherIdWithUser(voucherId).stream()
                .filter(uv -> uv != null && uv.getUser() != null)
                .map(uv -> {
                    User u = uv.getUser();
                    String at = uv.getAssignedAt() != null ? uv.getAssignedAt().format(DATETIME_FMT) : "—";
                    return new RecipientSummary(u.getId(), u.getUsername(), u.getFullName(), u.getEmail(), u.getPhone(), at);
                })
                .toList();
    }

    private String findAssignedAtText(Long userId, Long voucherId) {
        return userVoucherRepository.findAllByUserIdWithVoucher(userId).stream()
                .filter(uv -> uv.getVoucher() != null && Objects.equals(uv.getVoucher().getId(), voucherId))
                .findFirst()
                .map(uv -> uv.getAssignedAt() != null ? uv.getAssignedAt().format(DATETIME_FMT) : null)
                .orElse(null);
    }

    private String checkDistributable(Voucher v, LocalDateTime now) {
        if (!Boolean.TRUE.equals(v.getActive())) {
            return "Voucher '" + v.getCode() + "' đang ngừng hoạt động, không thể phát vào ví khách hàng.";
        }
        if (v.getEndDate() != null && now.isAfter(v.getEndDate())) {
            return "Voucher '" + v.getCode() + "' đã hết hạn sử dụng, không thể phát.";
        }
        if (v.getQuantity() == null || v.getQuantity() <= 0) {
            return "Voucher '" + v.getCode() + "' đã hết lượt sử dụng, không thể phát.";
        }
        return null;
    }

    private String checkClaimable(Voucher v, User user, LocalDateTime now) {
        if (!Boolean.TRUE.equals(v.getActive())) {
            return "Voucher '" + v.getCode() + "' hiện đang ngừng áp dụng.";
        }
        if (v.getStartDate() != null && now.isBefore(v.getStartDate())) {
            return "Voucher '" + v.getCode() + "' chưa đến thời gian nhận.";
        }
        if (v.getEndDate() != null && now.isAfter(v.getEndDate())) {
            return "Voucher '" + v.getCode() + "' đã hết hạn sử dụng.";
        }
        if (v.getQuantity() == null || v.getQuantity() <= 0) {
            return "Voucher '" + v.getCode() + "' đã hết lượt sử dụng.";
        }
        if (user != null && user.getId() != null && v.getUsageLimitPerUser() != null && v.getUsageLimitPerUser() > 0) {
            long used = orderRepository.countVoucherUsageByUser(v.getId(), user.getId());
            if (used >= v.getUsageLimitPerUser()) {
                return "Bạn đã dùng hết số lượt cho phép (" + v.getUsageLimitPerUser() + " lần) của mã '" + v.getCode() + "'.";
            }
        }
        return null;
    }

    private VoucherMeta toMeta(Voucher v, Map<Long, String> brands, LocalDateTime now) {
        VoucherVisibility vis = v.effectiveVisibility();
        String[] st = resolveStatus(v, null, now);
        String distErr = checkDistributable(v, now);
        String note;
        if (distErr != null) {
            note = distErr;
        } else if (vis == VoucherVisibility.PUBLIC) {
            note = "Voucher công khai đã có thể dùng ngay tại thanh toán; phát vào ví sẽ đánh dấu \"Đã sở hữu\" cho các tài khoản được chọn.";
        } else if (vis == VoucherVisibility.CLAIM_REQUIRED) {
            note = "Phát trực tiếp vào ví khách hàng mà không cần khách bấm nhận mã.";
        } else {
            note = "Chỉ các tài khoản được phát vào ví mới nhìn thấy và sử dụng được mã riêng tư này.";
        }
        return new VoucherMeta(
                v.getId(),
                v.getCode(),
                v.getDescription(),
                vis.name(),
                vis.getDisplayName(),
                formatDiscountLabel(v),
                formatMaxDiscount(v),
                formatMinOrder(v),
                resolveBrandName(v, brands),
                formatUsageLimit(v),
                formatValidity(v),
                v.getQuantity() != null ? v.getQuantity() : 0,
                Boolean.TRUE.equals(v.getActive()),
                st[0],
                st[1],
                distErr == null,
                note
        );
    }

    private CustomerVoucherCard toCustomerCard(
            Voucher v,
            Map<Long, String> brands,
            User user,
            boolean owned,
            LocalDateTime assignedAt,
            LocalDateTime now
    ) {
        VoucherVisibility vis = v.effectiveVisibility();
        String[] st = resolveStatus(v, user, now);
        boolean usable = "USABLE".equals(st[0]);
        boolean auth = user != null && user.getId() != null;
        boolean claimable = vis == VoucherVisibility.CLAIM_REQUIRED && !owned && usable;
        String sourceLabel = owned
                ? "Đã sở hữu"
                : (vis == VoucherVisibility.CLAIM_REQUIRED ? "Cần nhận vào ví" : "Voucher công khai");
        return new CustomerVoucherCard(
                v.getId(),
                v.getCode(),
                v.getDescription(),
                vis.name(),
                vis.getDisplayName(),
                formatDiscountLabel(v),
                formatMaxDiscount(v),
                formatMinOrder(v),
                resolveBrandName(v, brands),
                formatUsageLimit(v),
                formatValidity(v),
                v.getQuantity() != null ? v.getQuantity() : 0,
                st[0],
                st[1],
                usable,
                owned,
                claimable,
                !auth && claimable,
                sourceLabel,
                assignedAt != null ? assignedAt.format(DATETIME_FMT) : null
        );
    }

    private String[] resolveStatus(Voucher v, User user, LocalDateTime now) {
        if (!Boolean.TRUE.equals(v.getActive())) {
            return new String[]{"INACTIVE", "Ngừng áp dụng"};
        }
        if (v.getEndDate() != null && now.isAfter(v.getEndDate())) {
            return new String[]{"EXPIRED", "Đã hết hạn"};
        }
        if (v.getStartDate() != null && now.isBefore(v.getStartDate())) {
            return new String[]{"UPCOMING", "Chưa đến thời gian"};
        }
        if (v.getQuantity() == null || v.getQuantity() <= 0) {
            return new String[]{"OUT_OF_STOCK", "Đã hết lượt"};
        }
        if (user != null && user.getId() != null && v.getUsageLimitPerUser() != null && v.getUsageLimitPerUser() > 0) {
            long used = orderRepository.countVoucherUsageByUser(v.getId(), user.getId());
            if (used >= v.getUsageLimitPerUser()) {
                return new String[]{"LIMIT_REACHED", "Đã dùng hết lượt cá nhân"};
            }
        }
        return new String[]{"USABLE", "Đang áp dụng"};
    }

    private boolean matchesSearch(Voucher v, Map<Long, String> brands, String qLower) {
        if (qLower.isEmpty()) return true;
        if (v.getCode() != null && v.getCode().toLowerCase(Locale.ROOT).contains(qLower)) return true;
        if (v.getDescription() != null && v.getDescription().toLowerCase(Locale.ROOT).contains(qLower)) return true;
        String brand = resolveBrandName(v, brands);
        return brand != null && brand.toLowerCase(Locale.ROOT).contains(qLower);
    }

    private Map<Long, String> loadBrandNames() {
        Map<Long, String> map = new HashMap<>();
        for (Brand b : brandRepository.findAll()) {
            if (b != null && b.getId() != null) {
                map.put(b.getId(), b.getName());
            }
        }
        return map;
    }

    private static String resolveBrandName(Voucher v, Map<Long, String> brands) {
        if (v.getApplicableBrandId() == null) return "Tất cả thương hiệu";
        return brands.getOrDefault(v.getApplicableBrandId(), "Thương hiệu #" + v.getApplicableBrandId());
    }

    private static String formatDiscountLabel(Voucher v) {
        BigDecimal val = v.getDiscountValue() != null ? v.getDiscountValue() : BigDecimal.ZERO;
        if ("PERCENT".equalsIgnoreCase(v.getDiscountType())) {
            BigDecimal stripped = val.stripTrailingZeros();
            return "Giảm " + (stripped.scale() <= 0 ? stripped.toPlainString() : stripped.toPlainString()) + "%";
        }
        return "Giảm " + formatVnd(val);
    }

    private static String formatMaxDiscount(Voucher v) {
        if (!"PERCENT".equalsIgnoreCase(v.getDiscountType())) return "Không áp dụng";
        if (v.getMaxDiscountAmount() == null || v.getMaxDiscountAmount().signum() <= 0) {
            return "Không giới hạn";
        }
        return formatVnd(v.getMaxDiscountAmount());
    }

    private static String formatMinOrder(Voucher v) {
        if (v.getMinOrderValue() == null || v.getMinOrderValue().signum() <= 0) {
            return "Không yêu cầu";
        }
        return formatVnd(v.getMinOrderValue());
    }

    private static String formatUsageLimit(Voucher v) {
        if (v.getUsageLimitPerUser() == null || v.getUsageLimitPerUser() <= 0) {
            return "Không giới hạn";
        }
        return v.getUsageLimitPerUser() + " lần / tài khoản";
    }

    private static String formatValidity(Voucher v) {
        String s = v.getStartDate() != null ? v.getStartDate().format(DATE_FMT) : "Ngay lập tức";
        String e = v.getEndDate() != null ? v.getEndDate().format(DATE_FMT) : "Không giới hạn";
        return s + " – " + e;
    }

    public static String formatVnd(BigDecimal amount) {
        BigDecimal safe = amount != null ? amount.setScale(0, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        DecimalFormatSymbols sym = new DecimalFormatSymbols(Locale.forLanguageTag("vi-VN"));
        sym.setGroupingSeparator('.');
        return new DecimalFormat("#,##0", sym).format(safe) + " ₫";
    }
}
