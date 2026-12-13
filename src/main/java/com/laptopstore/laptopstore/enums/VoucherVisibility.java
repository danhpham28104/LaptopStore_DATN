package com.laptopstore.laptopstore.enums;

/**
 * [DEMO-5C-1A] Phạm vi hiển thị và quyền sử dụng Voucher.
 *
 * <ul>
 *   <li>{@code PUBLIC}: voucher công khai dùng ngay tại Checkout mà không cần nhận trước.</li>
 *   <li>{@code CLAIM_REQUIRED}: voucher công khai cần người dùng chủ động nhận/lưu vào ví ({@code user_voucher}) trước khi sử dụng.</li>
 *   <li>{@code PRIVATE}: voucher riêng tư, chỉ tài khoản được gán trong {@code user_voucher} mới nhìn thấy và sử dụng được.</li>
 * </ul>
 */
public enum VoucherVisibility {
    PUBLIC("Công khai (dùng ngay)"),
    CLAIM_REQUIRED("Cần nhận trước"),
    PRIVATE("Riêng tư (theo tài khoản)");

    private final String displayName;

    VoucherVisibility(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    /**
     * Giá trị {@code NULL}/rỗng ở dữ liệu cũ được map sang {@link #PUBLIC} (đã kiểm chứng DB demo chỉ có voucher công khai).
     * Giá trị lạ khác rỗng fail-closed về {@link #PRIVATE} để không vô tình mở công khai mã sai cấu hình.
     */
    public static VoucherVisibility fromStringOrPublic(String raw) {
        if (raw == null || raw.isBlank()) {
            return PUBLIC;
        }
        String normalized = raw.trim().toUpperCase(java.util.Locale.ROOT);
        for (VoucherVisibility v : values()) {
            if (v.name().equals(normalized)) {
                return v;
            }
        }
        return PRIVATE;
    }

    public static VoucherVisibility parseStrict(String raw) {
        if (raw == null || raw.isBlank()) {
            return PUBLIC;
        }
        return valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
    }
}
