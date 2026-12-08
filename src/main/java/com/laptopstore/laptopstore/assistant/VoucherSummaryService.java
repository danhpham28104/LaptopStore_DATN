package com.laptopstore.laptopstore.assistant;

import com.laptopstore.laptopstore.Repository.VoucherUsageRepository;
import com.laptopstore.laptopstore.Service.VoucherService;
import com.laptopstore.laptopstore.entity.Voucher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** [DEMO-5B+] Số liệu voucher cho trợ lý, CHỈ ĐỌC. Voucher (mã khách nhập lúc đặt hàng) khác chương trình khuyến mãi (tự động giảm giá). */
@Service
@Transactional(readOnly = true)
public class VoucherSummaryService {

    static final int SOON_DAYS = 7;

    public enum Status {
        ACTIVE("Đang hoạt động"), UPCOMING("Chưa tới ngày"), EXPIRED("Đã hết hạn"), USED_UP("Đã hết lượt"), LOCKED("Đang khóa");
        private final String label;
        Status(String label) { this.label = label; }
        public String label() { return label; }
    }

    /**
     * @param remaining lượt còn lại
     * @param used      số đơn chưa hủy đã dùng
     * @param discount  tổng tiền đã giảm cho các đơn đó
     * @param soon      đang hoạt động và hết hạn trong {@value #SOON_DAYS} ngày tới
     */
    public record Row(String code, boolean percent, BigDecimal value, BigDecimal minOrder, BigDecimal maxDiscount, LocalDateTime end, long remaining, long used, BigDecimal discount, Status status, boolean soon) {
        boolean active() { return status == Status.ACTIVE; }
    }

    public record Summary(List<Row> rows) {
        List<Row> active() { return rows.stream().filter(Row::active).toList(); }
        long remaining() { return active().stream().mapToLong(Row::remaining).sum(); }
        long soon() { return rows.stream().filter(Row::soon).count(); }
        long used() { return rows.stream().mapToLong(Row::used).sum(); }
        BigDecimal discount() { return rows.stream().map(Row::discount).reduce(BigDecimal.ZERO, BigDecimal::add); }
    }

    private final VoucherService vouchers;
    private final VoucherUsageRepository usages;

    public VoucherSummaryService(VoucherService vouchers, VoucherUsageRepository usages) {
        this.vouchers = vouchers;
        this.usages = usages;
    }

    public Summary summarize() {
        LocalDateTime now = LocalDateTime.now();
        return new Summary(vouchers.getAll().stream().map(v -> {
            Status st = status(v, now);
            BigDecimal given = usages.sumDiscountByVoucherAndDateRange(v.getId(), LocalDateTime.of(2000, 1, 1, 0, 0), now);
            return new Row(v.getCode(), "PERCENT".equalsIgnoreCase(v.getDiscountType()), v.getDiscountValue(), v.getMinOrderValue(), v.getMaxDiscountAmount(), v.getEndDate(),
                    v.getQuantity() == null ? 0 : Math.max(0, v.getQuantity()), usages.countByVoucher_Id(v.getId()), given == null ? BigDecimal.ZERO : given, st,
                    st == Status.ACTIVE && v.getEndDate() != null && v.getEndDate().isBefore(now.plusDays(SOON_DAYS)));
        }).toList());
    }

    /** Cùng điều kiện với {@link VoucherService#validateAndCalculate}: "đang hoạt động" nghĩa là khách nhập mã lúc này thì dùng được. */
    private static Status status(Voucher v, LocalDateTime now) {
        if (!Boolean.TRUE.equals(v.getActive())) return Status.LOCKED;
        if (v.getStartDate() != null && now.isBefore(v.getStartDate())) return Status.UPCOMING;
        if (v.getEndDate() != null && now.isAfter(v.getEndDate())) return Status.EXPIRED;
        return v.getQuantity() == null || v.getQuantity() <= 0 ? Status.USED_UP : Status.ACTIVE;
    }
}
