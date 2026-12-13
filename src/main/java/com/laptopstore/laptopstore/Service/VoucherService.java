package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.BrandRepository;
import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.UserVoucherRepository;
import com.laptopstore.laptopstore.Repository.VoucherRepository;
import com.laptopstore.laptopstore.entity.Brand;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.User;
import com.laptopstore.laptopstore.entity.UserVoucher;
import com.laptopstore.laptopstore.entity.Voucher;
import com.laptopstore.laptopstore.enums.VoucherVisibility;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDateTime;
import java.util.*;

@Service
public class VoucherService {

    @Autowired
    private VoucherRepository voucherRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private BrandRepository brandRepository;

    @Autowired(required = false)
    private UserVoucherRepository userVoucherRepository;

    /**
     * @param unitPrice [DEMO-5A] giá bán hiệu lực mà khách trả cho một sản phẩm ({@link PricingService}). Điều kiện và mức
     *                  giảm của voucher tính trên giá này – ý nghĩa của voucher không đổi.
     */
    public record ProductLine(Product product, int quantity, BigDecimal unitPrice) {
        /** Không có khuyến mãi: giá thường. */
        public ProductLine(Product product, int quantity) {
            this(product, quantity, product != null ? product.getFinalPrice() : null);
        }
    }

    public record VoucherValidationResult(
            boolean valid,
            Voucher voucher,
            BigDecimal subtotal,
            BigDecimal discount,
            BigDecimal finalTotal,
            String message
    ) {
        public static VoucherValidationResult invalid(BigDecimal subtotal, String message) {
            BigDecimal safeSub = subtotal != null ? subtotal : BigDecimal.ZERO;
            return new VoucherValidationResult(false, null, safeSub, BigDecimal.ZERO, safeSub, message);
        }
    }

    /** [DEMO-5C-1A] Nguồn gốc ứng viên voucher tại Checkout. */
    public enum VoucherSource {
        OWNED("Đã sở hữu"),
        PUBLIC("Voucher công khai");

        private final String label;

        VoucherSource(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** [DEMO-5C-1A] Một ứng viên voucher được định giá thực tế trên giỏ hàng/Mua ngay hiện tại. */
    public record VoucherOption(
            Long voucherId,
            String code,
            String description,
            String discountType,
            BigDecimal discountValue,
            BigDecimal maxDiscountAmount,
            BigDecimal minOrderValue,
            LocalDateTime endDate,
            VoucherSource source,
            String sourceLabel,
            boolean applicable,
            BigDecimal actualDiscount,
            BigDecimal finalTotal,
            String reason,
            boolean autoSelected
    ) {
        public VoucherOption withAutoSelected(boolean flag) {
            return new VoucherOption(
                    voucherId, code, description, discountType, discountValue, maxDiscountAmount,
                    minOrderValue, endDate, source, sourceLabel, applicable, actualDiscount, finalTotal, reason, flag
            );
        }
    }

    /** [DEMO-5C-1A] Kết quả đánh giá toàn bộ voucher cho màn hình Checkout (chỉ đọc). */
    public record CheckoutVoucherSummary(
            BigDecimal subtotal,
            VoucherOption bestOption,
            VoucherOption activeOption,
            String selectionMode,
            String statusMessage,
            String warningMessage,
            List<VoucherOption> options
    ) {
    }

    /**
     * [DEMO-5C-1A] Quy tắc chọn voucher tối ưu ổn định (deterministic):
     * <ol>
     *   <li>Tổng thanh toán sau giảm {@code finalTotal} thấp nhất (tương đương tiết kiệm thực tế {@code actualDiscount} cao nhất).</li>
     *   <li>Nếu bằng tiền nhau: ưu tiên voucher hết hạn sớm hơn ({@code endDate} nhỏ hơn; {@code null} xếp sau cùng).</li>
     *   <li>Nếu vẫn bằng nhau: so sánh mã voucher tăng dần (không phân biệt hoa/thường, rồi theo ký tự gốc).</li>
     * </ol>
     */
    static final Comparator<VoucherOption> OPTIMAL_ORDER = Comparator
            .comparing(VoucherOption::finalTotal)
            .thenComparing(VoucherOption::endDate, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(VoucherOption::code, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(VoucherOption::code);

    @Transactional(readOnly = true)
    public List<Voucher> getAll() {
        return voucherRepository.findAll();
    }

    @Transactional(readOnly = true)
    public Optional<Voucher> getById(Long id) {
        return voucherRepository.findById(id);
    }

    @Transactional
    public Voucher save(Voucher v) {
        return voucherRepository.save(v);
    }

    @Transactional
    public void delete(Long id) {
        if (userVoucherRepository != null) {
            userVoucherRepository.deleteByVoucher_Id(id);
        }
        voucherRepository.deleteById(id);
    }

    public boolean existsByCode(String code) {
        return voucherRepository.existsByCode(code);
    }

    public Voucher findByCode(String code) {
        return voucherRepository.findByCode(code).orElse(null);
    }

    /**
     * [DEMO-5C-1A] Danh sách voucher khả dụng cho tài khoản {@code userId} (dùng ở Header & lọc ứng viên).
     * Gồm voucher đã sở hữu trong {@code user_voucher} (đang hoạt động, còn lượt, còn hạn) và voucher {@code PUBLIC} đang chạy,
     * khử trùng lặp theo {@code id} (ưu tiên nguồn sở hữu). Tuyệt đối không lộ voucher {@code PRIVATE} của người khác hay {@code CLAIM_REQUIRED} chưa nhận.
     */
    @Transactional(readOnly = true)
    public List<Voucher> getAvailableVouchers(Long userId) {
        if (userId == null) {
            return List.of();
        }
        LocalDateTime now = LocalDateTime.now();
        Map<Long, Voucher> deduped = new LinkedHashMap<>();

        if (userVoucherRepository != null) {
            for (UserVoucher uv : userVoucherRepository.findAllByUserIdWithVoucher(userId)) {
                Voucher v = uv != null ? uv.getVoucher() : null;
                if (v != null && isCurrentlyActiveAndInStock(v, now)) {
                    deduped.putIfAbsent(v.getId(), v);
                }
            }
        }
        for (Voucher v : voucherRepository.findAllPublicNow(now)) {
            if (v != null) {
                deduped.putIfAbsent(v.getId(), v);
            }
        }
        return new ArrayList<>(deduped.values());
    }

    private static boolean isCurrentlyActiveAndInStock(Voucher v, LocalDateTime now) {
        if (!Boolean.TRUE.equals(v.getActive())) return false;
        if (v.getQuantity() == null || v.getQuantity() <= 0) return false;
        if (v.getStartDate() != null && now.isBefore(v.getStartDate())) return false;
        if (v.getEndDate() != null && now.isAfter(v.getEndDate())) return false;
        return true;
    }

    /**
     * [DEMO-5C-1A] Xác định nguồn của một voucher đối với user hiện tại (chỉ đọc).
     */
    @Transactional(readOnly = true)
    public VoucherSource resolveSourceForUser(Voucher v, User user) {
        if (v != null && user != null && user.getId() != null && userVoucherRepository != null
                && userVoucherRepository.existsByUser_IdAndVoucher_Id(user.getId(), v.getId())) {
            return VoucherSource.OWNED;
        }
        return VoucherSource.PUBLIC;
    }

    /**
     * [DEMO-5C-1A] Đánh giá toàn bộ voucher từ 2 nguồn (Đã sở hữu + Voucher công khai) cho màn hình Checkout.
     * Chỉ đọc: KHÔNG tạo voucher, KHÔNG cấp quyền, KHÔNG tiêu lượt, KHÔNG tự nhận mã {@code CLAIM_REQUIRED}.
     */
    @Transactional(readOnly = true)
    public CheckoutVoucherSummary evaluateForCheckout(
            User user,
            List<ProductLine> lines,
            CheckoutVoucherPreferenceService.Preference pref
    ) {
        BigDecimal subtotal = computeSubtotal(lines);
        if (user == null || user.getId() == null || lines == null || lines.isEmpty()) {
            return new CheckoutVoucherSummary(subtotal, null, null, "EMPTY", null, null, List.of());
        }

        LocalDateTime now = LocalDateTime.now();
        // Khử trùng lặp theo id: ưu tiên nhãn "Đã sở hữu" nếu voucher có ở cả hai nguồn
        Map<Long, Voucher> voucherById = new LinkedHashMap<>();
        Map<Long, VoucherSource> sourceById = new LinkedHashMap<>();

        if (userVoucherRepository != null) {
            for (UserVoucher uv : userVoucherRepository.findAllByUserIdWithVoucher(user.getId())) {
                Voucher v = uv != null ? uv.getVoucher() : null;
                if (v != null && v.getId() != null && !voucherById.containsKey(v.getId())) {
                    voucherById.put(v.getId(), v);
                    sourceById.put(v.getId(), VoucherSource.OWNED);
                }
            }
        }
        for (Voucher v : voucherRepository.findAllPublicNow(now)) {
            if (v != null && v.getId() != null && !voucherById.containsKey(v.getId())) {
                voucherById.put(v.getId(), v);
                sourceById.put(v.getId(), VoucherSource.PUBLIC);
            }
        }

        List<VoucherOption> applicableList = new ArrayList<>();
        List<VoucherOption> inapplicableList = new ArrayList<>();

        for (Map.Entry<Long, Voucher> entry : voucherById.entrySet()) {
            Voucher v = entry.getValue();
            VoucherSource src = sourceById.get(entry.getKey());
            VoucherValidationResult vr = validateVoucherEntity(v, src == VoucherSource.OWNED, user, lines, subtotal, now);
            VoucherOption opt = toOption(v, src, vr, subtotal, false);
            if (opt.applicable()) {
                applicableList.add(opt);
            } else {
                inapplicableList.add(opt);
            }
        }

        applicableList.sort(OPTIMAL_ORDER);
        inapplicableList.sort(Comparator
                .comparing((VoucherOption o) -> o.source() == VoucherSource.OWNED ? 0 : 1)
                .thenComparing(VoucherOption::code, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(VoucherOption::code));

        VoucherOption rawBest = applicableList.stream()
                .filter(o -> o.actualDiscount().signum() > 0)
                .findFirst()
                .orElse(null);

        VoucherOption bestOption = rawBest;
        VoucherOption activeOption = null;
        String selectionMode;
        String statusMessage = null;
        String warningMessage = null;

        if (pref == null) {
            if (rawBest != null) {
                bestOption = rawBest.withAutoSelected(true);
                activeOption = bestOption;
                selectionMode = "AUTO";
                statusMessage = "Hệ thống tự chọn mã " + bestOption.code() + " (" + bestOption.sourceLabel()
                        + ", tiết kiệm " + formatVnd(bestOption.actualDiscount()) + ").";
            } else {
                selectionMode = "EMPTY";
            }
        } else if (pref.mode() == CheckoutVoucherPreferenceService.Mode.NONE) {
            selectionMode = "NONE";
            statusMessage = "Bạn đã chọn không dùng voucher cho đơn hàng này.";
            if (pref.lastSubtotal() != null && pref.lastSubtotal().compareTo(subtotal) != 0) {
                warningMessage = "Giá trị đơn hàng đã thay đổi so với lần xem trước (hiện tại " + formatVnd(subtotal)
                        + "). Hệ thống vẫn giữ lựa chọn không dùng voucher của bạn.";
            }
        } else {
            // MANUAL_CODE: luôn kiểm tra lại quyền và điều kiện thực tế với giỏ hàng hiện tại
            String manualCode = pref.code();
            VoucherValidationResult vr = validateAndCalculate(manualCode, user, lines);
            if (vr.valid() && vr.voucher() != null) {
                Voucher mv = vr.voucher();
                VoucherSource mSrc = sourceById.getOrDefault(mv.getId(), resolveSourceForUser(mv, user));
                activeOption = toOption(mv, mSrc, vr, subtotal, false);
                selectionMode = "MANUAL";
                statusMessage = "Bạn đang dùng mã " + activeOption.code() + " (" + activeOption.sourceLabel()
                        + ", tiết kiệm " + formatVnd(activeOption.actualDiscount()) + ").";

                String currentFp = CheckoutVoucherPreferenceService.fingerprint(lines);
                boolean fpChanged = pref.cartFingerprint() != null && !pref.cartFingerprint().isEmpty()
                        && !pref.cartFingerprint().equals(currentFp);
                boolean discountChanged = pref.lastDiscount() != null
                        && activeOption.actualDiscount().compareTo(pref.lastDiscount()) != 0;
                if (discountChanged || fpChanged) {
                    warningMessage = "Giỏ hàng hoặc giá sản phẩm đã thay đổi sau khi bạn chọn mã '"
                            + activeOption.code() + "'. Mức giảm đã được tính lại là "
                            + formatVnd(activeOption.actualDiscount()) + " (tổng thanh toán "
                            + formatVnd(activeOption.finalTotal()) + "). Vui lòng kiểm tra lại trước khi đặt hàng.";
                }
            } else {
                selectionMode = "NONE";
                activeOption = null;
                warningMessage = "Mã giảm giá '" + (manualCode != null ? manualCode : "")
                        + "' bạn đã chọn không còn áp dụng được: " + vr.message()
                        + " Vui lòng chọn mã khác hoặc đặt hàng không dùng voucher.";
            }
        }

        // Cập nhật cờ autoSelected trong danh sách hiển thị nếu activeOption là AUTO
        List<VoucherOption> merged = new ArrayList<>(applicableList.size() + inapplicableList.size());
        for (VoucherOption opt : applicableList) {
            boolean isAuto = "AUTO".equals(selectionMode) && bestOption != null && Objects.equals(opt.voucherId(), bestOption.voucherId());
            merged.add(opt.withAutoSelected(isAuto));
        }
        merged.addAll(inapplicableList);

        return new CheckoutVoucherSummary(subtotal, bestOption, activeOption, selectionMode, statusMessage, warningMessage, merged);
    }

    /**
     * Logic xác minh và tính giảm giá Voucher dùng chung cho cả Preview (/api/voucher/check),
     * Evaluate Checkout và Đặt hàng (OrderService).
     * Backend tự tính subtotal từ danh sách sản phẩm thật, tuyệt đối không tin số tiền từ frontend.
     */
    @Transactional(readOnly = true)
    public VoucherValidationResult validateAndCalculate(String rawCode, User user, List<ProductLine> lines) {
        BigDecimal totalSubtotal = computeSubtotal(lines);

        if (rawCode == null || rawCode.isBlank()) {
            return VoucherValidationResult.invalid(totalSubtotal, "Vui lòng nhập mã giảm giá.");
        }

        String code = rawCode.trim();
        Voucher v = voucherRepository.findByCode(code).orElse(null);
        if (v == null) {
            return VoucherValidationResult.invalid(totalSubtotal, "Mã giảm giá '" + code + "' không tồn tại.");
        }

        boolean owned = user != null && user.getId() != null && userVoucherRepository != null
                && userVoucherRepository.existsByUser_IdAndVoucher_Id(user.getId(), v.getId());

        return validateVoucherEntity(v, owned, user, lines, totalSubtotal, LocalDateTime.now());
    }

    private VoucherValidationResult validateVoucherEntity(
            Voucher v,
            boolean owned,
            User user,
            List<ProductLine> lines,
            BigDecimal totalSubtotal,
            LocalDateTime now
    ) {
        VoucherVisibility vis = v.effectiveVisibility();
        if (vis == VoucherVisibility.PRIVATE && !owned) {
            return VoucherValidationResult.invalid(totalSubtotal,
                    "Mã giảm giá '" + v.getCode() + "' không tồn tại hoặc không thuộc tài khoản của bạn.");
        }
        if (vis == VoucherVisibility.CLAIM_REQUIRED && !owned) {
            return VoucherValidationResult.invalid(totalSubtotal,
                    "Mã giảm giá '" + v.getCode() + "' cần được nhận/lưu vào tài khoản trước khi sử dụng.");
        }

        if (!Boolean.TRUE.equals(v.getActive())) {
            return VoucherValidationResult.invalid(totalSubtotal,
                    "Mã giảm giá '" + v.getCode() + "' hiện đã bị khóa hoặc ngừng áp dụng.");
        }

        if (v.getStartDate() != null && now.isBefore(v.getStartDate())) {
            return VoucherValidationResult.invalid(totalSubtotal,
                    "Mã giảm giá '" + v.getCode() + "' chưa đến thời gian áp dụng.");
        }
        if (v.getEndDate() != null && now.isAfter(v.getEndDate())) {
            return VoucherValidationResult.invalid(totalSubtotal,
                    "Mã giảm giá '" + v.getCode() + "' đã hết hạn sử dụng.");
        }

        if (v.getQuantity() == null || v.getQuantity() <= 0) {
            return VoucherValidationResult.invalid(totalSubtotal,
                    "Mã giảm giá '" + v.getCode() + "' đã hết lượt sử dụng.");
        }

        if (user != null && user.getId() != null && v.getUsageLimitPerUser() != null && v.getUsageLimitPerUser() > 0) {
            long used = orderRepository.countVoucherUsageByUser(v.getId(), user.getId());
            if (used >= v.getUsageLimitPerUser()) {
                return VoucherValidationResult.invalid(totalSubtotal,
                        "Bạn đã sử dụng hết số lượt cho phép (" + v.getUsageLimitPerUser() + " lần) của mã '" + v.getCode() + "'.");
            }
        }

        // Kiểm tra phạm vi thương hiệu (nếu voucher chỉ áp dụng cho 1 thương hiệu)
        BigDecimal eligibleSubtotal = totalSubtotal;
        if (v.getApplicableBrandId() != null) {
            eligibleSubtotal = BigDecimal.ZERO;
            if (lines != null) {
                for (ProductLine line : lines) {
                    if (line != null && line.product() != null && line.product().getBrand() != null
                            && v.getApplicableBrandId().equals(line.product().getBrand().getId())
                            && line.quantity() > 0) {
                        eligibleSubtotal = eligibleSubtotal.add(
                                line.unitPrice().multiply(BigDecimal.valueOf(line.quantity()))
                        );
                    }
                }
            }
            if (eligibleSubtotal.compareTo(BigDecimal.ZERO) <= 0) {
                String brandName = brandRepository.findById(v.getApplicableBrandId())
                        .map(Brand::getName)
                        .orElse("#" + v.getApplicableBrandId());
                return VoucherValidationResult.invalid(totalSubtotal,
                        "Mã giảm giá '" + v.getCode() + "' chỉ áp dụng cho sản phẩm thuộc thương hiệu " + brandName + ".");
            }
        }

        // Kiểm tra giá trị đơn tối thiểu
        if (v.getMinOrderValue() != null && eligibleSubtotal.compareTo(v.getMinOrderValue()) < 0) {
            return VoucherValidationResult.invalid(totalSubtotal,
                    "Đơn hàng cần đạt tối thiểu " + formatVnd(v.getMinOrderValue()) + " để áp dụng mã '" + v.getCode() + "'.");
        }

        // Tính mức giảm giá chính xác (có áp trần maxDiscountAmount)
        BigDecimal discount = calculateDiscountAmount(eligibleSubtotal, v);
        if (discount.compareTo(totalSubtotal) > 0) {
            discount = totalSubtotal;
        }
        if (discount.compareTo(BigDecimal.ZERO) < 0) {
            discount = BigDecimal.ZERO;
        }

        BigDecimal finalTotal = totalSubtotal.subtract(discount).max(BigDecimal.ZERO);
        return new VoucherValidationResult(
                true, v, totalSubtotal, discount, finalTotal,
                "Áp dụng mã giảm giá '" + v.getCode() + "' thành công!"
        );
    }

    private static BigDecimal computeSubtotal(List<ProductLine> lines) {
        BigDecimal totalSubtotal = BigDecimal.ZERO;
        if (lines != null) {
            for (ProductLine line : lines) {
                if (line != null && line.product() != null && line.quantity() > 0 && line.unitPrice() != null) {
                    totalSubtotal = totalSubtotal.add(
                            line.unitPrice().multiply(BigDecimal.valueOf(line.quantity()))
                    );
                }
            }
        }
        return totalSubtotal;
    }

    private static VoucherOption toOption(
            Voucher v,
            VoucherSource src,
            VoucherValidationResult vr,
            BigDecimal subtotal,
            boolean autoSelected
    ) {
        BigDecimal safeSubtotal = subtotal != null ? subtotal : BigDecimal.ZERO;
        BigDecimal discount = vr.valid() && vr.discount() != null ? vr.discount() : BigDecimal.ZERO;
        BigDecimal finalTotal = vr.valid() && vr.finalTotal() != null ? vr.finalTotal() : safeSubtotal;
        String reason = vr.valid() ? null : vr.message();
        return new VoucherOption(
                v.getId(),
                v.getCode(),
                v.getDescription(),
                v.getDiscountType(),
                v.getDiscountValue(),
                v.getMaxDiscountAmount(),
                v.getMinOrderValue(),
                v.getEndDate(),
                src,
                src.label(),
                vr.valid(),
                discount,
                finalTotal,
                reason,
                autoSelected
        );
    }

    public static String formatVnd(BigDecimal amount) {
        if (amount == null) return "0 ₫";
        DecimalFormat df = new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.forLanguageTag("vi-VN")));
        return df.format(amount.setScale(0, RoundingMode.HALF_UP)) + " ₫";
    }

    public BigDecimal calculateDiscountAmount(BigDecimal baseAmount, Voucher v) {
        if (baseAmount == null || baseAmount.compareTo(BigDecimal.ZERO) <= 0 || v == null || v.getDiscountValue() == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal discount;
        if ("PERCENT".equalsIgnoreCase(v.getDiscountType())) {
            discount = baseAmount.multiply(v.getDiscountValue())
                    .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP);
            if (v.getMaxDiscountAmount() != null && v.getMaxDiscountAmount().compareTo(BigDecimal.ZERO) > 0
                    && discount.compareTo(v.getMaxDiscountAmount()) > 0) {
                discount = v.getMaxDiscountAmount();
            }
        } else {
            discount = v.getDiscountValue();
        }
        if (discount.compareTo(baseAmount) > 0) {
            discount = baseAmount;
        }
        return discount;
    }
}
