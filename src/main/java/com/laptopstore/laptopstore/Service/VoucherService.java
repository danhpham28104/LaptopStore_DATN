package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.BrandRepository;
import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.VoucherRepository;
import com.laptopstore.laptopstore.entity.Brand;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.User;
import com.laptopstore.laptopstore.entity.Voucher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Service
public class VoucherService {

    @Autowired
    private VoucherRepository voucherRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private BrandRepository brandRepository;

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
        voucherRepository.deleteById(id);
    }

    public boolean existsByCode(String code) {
        return voucherRepository.existsByCode(code);
    }

    public Voucher findByCode(String code) {
        return voucherRepository.findByCode(code).orElse(null);
    }

    public List<Voucher> getAvailableVouchers(Long userId) {
        return voucherRepository.findAllAvailableNow(LocalDateTime.now());
    }

    /**
     * Logic xác minh và tính giảm giá Voucher dùng chung cho cả Preview (/api/voucher/check) và Đặt hàng (OrderService).
     * Backend tự tính subtotal từ danh sách sản phẩm thật, tuyệt đối không tin số tiền từ frontend.
     */
    @Transactional(readOnly = true)
    public VoucherValidationResult validateAndCalculate(String rawCode, User user, List<ProductLine> lines) {
        BigDecimal totalSubtotal = BigDecimal.ZERO;
        if (lines != null) {
            for (ProductLine line : lines) {
                if (line != null && line.product() != null && line.quantity() > 0) {
                    totalSubtotal = totalSubtotal.add(
                            line.unitPrice().multiply(BigDecimal.valueOf(line.quantity()))
                    );
                }
            }
        }

        if (rawCode == null || rawCode.isBlank()) {
            return VoucherValidationResult.invalid(totalSubtotal, "Vui lòng nhập mã giảm giá.");
        }

        String code = rawCode.trim();
        Voucher v = voucherRepository.findByCode(code).orElse(null);
        if (v == null) {
            return VoucherValidationResult.invalid(totalSubtotal, "Mã giảm giá '" + code + "' không tồn tại.");
        }

        if (!Boolean.TRUE.equals(v.getActive())) {
            return VoucherValidationResult.invalid(totalSubtotal, "Mã giảm giá '" + v.getCode() + "' hiện đã bị khóa hoặc ngừng áp dụng.");
        }

        LocalDateTime now = LocalDateTime.now();
        if (v.getStartDate() != null && now.isBefore(v.getStartDate())) {
            return VoucherValidationResult.invalid(totalSubtotal, "Mã giảm giá '" + v.getCode() + "' chưa đến thời gian áp dụng.");
        }
        if (v.getEndDate() != null && now.isAfter(v.getEndDate())) {
            return VoucherValidationResult.invalid(totalSubtotal, "Mã giảm giá '" + v.getCode() + "' đã hết hạn sử dụng.");
        }

        if (v.getQuantity() == null || v.getQuantity() <= 0) {
            return VoucherValidationResult.invalid(totalSubtotal, "Mã giảm giá '" + v.getCode() + "' đã hết lượt sử dụng.");
        }

        if (user != null && v.getUsageLimitPerUser() != null && v.getUsageLimitPerUser() > 0) {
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
            NumberFormat nf = NumberFormat.getNumberInstance(new Locale("vi", "VN"));
            return VoucherValidationResult.invalid(totalSubtotal,
                    "Đơn hàng cần đạt tối thiểu " + nf.format(v.getMinOrderValue()) + " ₫ để áp dụng mã '" + v.getCode() + "'.");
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
