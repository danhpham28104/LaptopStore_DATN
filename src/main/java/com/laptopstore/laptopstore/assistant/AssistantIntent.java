package com.laptopstore.laptopstore.assistant;

/**
 * [DEMO-5B] Danh sách ĐÓNG những việc trợ lý làm được. Bộ luật lẫn Gemini chỉ được chọn một trong các giá trị này – không có đường nào để câu hỏi
 * biến thành SQL hay thao tác ghi.
 */
public enum AssistantIntent {
    REVENUE("Doanh thu", true),
    REVENUE_COMPARE("So sánh doanh thu", true),
    TOP_PRODUCTS("Sản phẩm bán chạy", true),
    PROFIT("Lợi nhuận gộp", true),
    STOCK("Tồn kho", true),
    SLOW_MOVERS("Sản phẩm bán chậm", true),
    ORDERS("Đơn hàng", true),
    RECONCILIATION("Đối soát thanh toán", true),
    PROMOTIONS("Chương trình khuyến mãi", true),
    PROMOTION_USAGE("Mức độ sử dụng khuyến mãi", true),
    ON_SALE("Sản phẩm đang giảm giá", true),
    /** Mã giảm giá khách nhập lúc đặt hàng – khác chương trình khuyến mãi. */
    VOUCHERS("Voucher", true),
    VOUCHER_STRATEGY("Có nên tạo voucher", true),
    BUSINESS_SUMMARY("Tóm tắt kinh doanh", true),
    PRIORITIES("Việc cần chú ý", true),
    /** [5B+] Phân tích mở: Java đưa số liệu, Gemini phân tích khi Admin đồng ý. */
    ANALYSIS("Phân tích kinh doanh", true),
    /** [5B+] Đề xuất cho tháng tới. */
    STRATEGY("Chiến lược tháng tới", true),
    HELP("Trợ giúp", true),
    /** Yêu cầu sửa dữ liệu. */
    REFUSE_WRITE("Không thực hiện", false),
    /** Thông tin cá nhân, mật khẩu, khóa. */
    REFUSE_PRIVATE("Không cung cấp", false),
    /** Dự báo tương lai: không có mô hình nào được kiểm chứng. */
    REFUSE_FORECAST("Chưa hỗ trợ", false),
    /** Không hiểu. */
    UNKNOWN("Chưa hiểu câu hỏi", false);

    private final String label;
    private final boolean choosable;

    AssistantIntent(String label, boolean choosable) {
        this.label = label;
        this.choosable = choosable;
    }

    public String label() { return label; }
    /** Gemini được phép chọn giá trị này. */
    public boolean choosable() { return choosable; }
}
