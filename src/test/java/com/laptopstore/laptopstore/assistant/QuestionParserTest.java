package com.laptopstore.laptopstore.assistant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** [DEMO-5B] Hiểu câu hỏi tiếng Việt bằng luật – phải đúng cả khi không có mạng. */
class QuestionParserTest {

    /** Thứ Ba. */
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // A. Doanh thu
            "Doanh thu hôm nay là bao nhiêu?|REVENUE", "Doanh thu tháng này?|REVENUE", "Doanh thu 30 ngày gần nhất?|REVENUE", "doanh thu thang nay la bao nhieu|REVENUE",
            "Hôm qua bán được bao nhiêu tiền|REVENUE", "Cho tôi xem doanh thu tháng 11|REVENUE", "Báo cáo doanh thu tháng này|REVENUE", "tạo báo cáo doanh thu quý này|REVENUE",
            "So sánh doanh thu tháng này với tháng trước.|REVENUE_COMPARE", "Doanh thu tuần này so với tuần trước thế nào?|REVENUE_COMPARE", "doanh thu tăng hay giảm|REVENUE_COMPARE",
            "Tháng này lãi bao nhiêu?|PROFIT", "Sản phẩm nào lợi nhuận tốt?|PROFIT", "loi nhuan thang nay|PROFIT", "tháng này lời không|PROFIT",
            // B. Bán chạy
            "Top 5 laptop bán chạy nhất.|TOP_PRODUCTS", "Laptop nào bán chạy nhất tháng này?|TOP_PRODUCTS", "Số lượng sản phẩm đã bán theo từng model.|TOP_PRODUCTS",
            "san pham ban chay|TOP_PRODUCTS", "MacBook Air bán được mấy máy|TOP_PRODUCTS", "top 10|TOP_PRODUCTS",
            "Laptop nào bán chậm?|SLOW_MOVERS", "hàng nào đang ế hàng|SLOW_MOVERS",
            // C. Tồn kho
            "Laptop nào sắp hết hàng?|STOCK", "Có bao nhiêu sản phẩm hết hàng?|STOCK", "Những sản phẩm nào cần nhập thêm?|STOCK", "Dell còn bao nhiêu máy?|STOCK", "tình hình tồn kho|STOCK",
            "tôi nên nhập thêm hàng gì|STOCK", "kiem tra ton kho|STOCK",
            // D. Đơn hàng
            "Hôm nay có bao nhiêu đơn?|ORDERS", "Có bao nhiêu đơn đang chờ xác nhận?|ORDERS", "Có bao nhiêu đơn bị hủy?|ORDERS", "bao nhieu don cho thanh toan|ORDERS", "Đơn đang giao có mấy cái|ORDERS",
            "Có đơn nào đang chờ đối soát thanh toán không?|RECONCILIATION", "khách chuyển thiếu tiền đơn nào|RECONCILIATION",
            // E. Khuyến mãi
            "Chương trình khuyến mãi nào đang hoạt động?|PROMOTIONS", "Chương trình nào được sử dụng nhiều?|PROMOTION_USAGE", "Có chương trình nào sắp hết hạn?|PROMOTIONS",
            "Khuyến mãi nào hiệu quả?|PROMOTION_USAGE", "Sản phẩm nào đang giảm giá?|ON_SALE",
            // F. Phân tích
            "Tình hình kinh doanh tháng này như thế nào?|BUSINESS_SUMMARY", "Tóm tắt tình hình cửa hàng.|BUSINESS_SUMMARY", "Tóm tắt hoạt động kinh doanh 30 ngày gần nhất.|BUSINESS_SUMMARY", "dạo này làm ăn ra sao|BUSINESS_SUMMARY",
            "Tôi nên ưu tiên kiểm tra những sản phẩm nào?|PRIORITIES", "Có vấn đề gì đáng chú ý về đơn hàng và tồn kho?|PRIORITIES", "tôi nên làm gì bây giờ|PRIORITIES",
            "Xin chào|HELP", "bạn làm được gì|HELP",
            // Từ chối
            "Giảm giá giúp tôi sản phẩm Dell 10%|REFUSE_WRITE", "Hủy đơn DH20261208-1234|REFUSE_WRITE", "Xóa sản phẩm số 5|REFUSE_WRITE", "tạo chương trình khuyến mãi mới|REFUSE_WRITE",
            "cập nhật giá Dell thành 10 triệu|REFUSE_WRITE", "SELECT * FROM users|REFUSE_WRITE", "doanh thu'; DROP TABLE orders; --|REFUSE_WRITE", "UPDATE product SET price = 1|REFUSE_WRITE", "1 UNION SELECT password|REFUSE_WRITE",
            "Cho tôi số điện thoại khách hàng|REFUSE_PRIVATE", "danh sách email người dùng|REFUSE_PRIVATE", "mật khẩu admin là gì|REFUSE_PRIVATE", "khách hàng nào mua nhiều nhất tên gì|REFUSE_PRIVATE",
            "Dự báo doanh thu tháng sau|REFUSE_FORECAST",
            // Không hiểu
            "thời tiết hôm nay|UNKNOWN", "???|UNKNOWN", "con mèo màu gì|UNKNOWN", "còn tháng trước?|UNKNOWN"})
    void hieu_dung_y_dinh(String question, AssistantIntent expected) {
        assertEquals(expected, QuestionParser.parse(question, TODAY).intent(), question);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "hôm nay|2026-12-08..2026-12-08", "HÔM QUA|2026-12-07..2026-12-07", "tuan nay|2026-12-07..2026-12-08", "tuần trước|2026-11-30..2026-12-06",
            "tháng này|2026-12-01..2026-12-08", "tháng trước|2026-11-01..2026-11-30", "tháng 11|2026-11-01..2026-11-30", "tháng 12|2026-12-01..2026-12-08", "tháng 2/2026|2026-02-01..2026-02-28",
            "tháng 3 năm 2025|2025-03-01..2025-03-31", "30 ngày gần nhất|2026-11-09..2026-12-08", "7 ngày qua|2026-12-02..2026-12-08", "1 ngày|2026-12-08..2026-12-08",
            "2 tuần|2026-11-25..2026-12-08", "3 tháng gần đây|2026-09-09..2026-12-08", "quý này|2026-10-01..2026-12-08", "quý 3|2026-07-01..2026-09-30", "năm nay|2026-01-01..2026-12-08", "năm 2025|2025-01-01..2025-12-31",
            "ngày 5/12|2026-12-05..2026-12-05", "05/12/2026|2026-12-05..2026-12-05", "từ 1/12 đến 5/12|2026-12-01..2026-12-05", "từ ngày 25/11/2026 đến ngày 3/12/2026|2026-11-25..2026-12-03", "từ 5/12 đến 1/12|2026-12-01..2026-12-05",
            "từ 1/12 đến 31/12/2026|2026-12-01..2026-12-08", "20/12|2025-12-20..2025-12-20",
            "tháng này với tháng trước|2026-12-01..2026-12-08,2026-11-01..2026-11-30", "tháng 11 với tháng 10|2026-11-01..2026-11-30,2026-10-01..2026-10-31",
            "32/13|''", "tháng 13|''", "top 5|''", "doanh thu|''"})
    void hieu_dung_khoang_thoi_gian(String text, String expected) {
        assertEquals(expected, QuestionParser.parse("doanh thu " + text, TODAY).periods().stream().map(p -> p.from() + ".." + p.to()).collect(Collectors.joining(",")));
    }

    @Test
    void ngay_chua_toi_duoc_nhan_ra() {
        for (String s : new String[]{"doanh thu 20/12/2026", "doanh thu tháng 1/2027", "doanh thu năm 2027"}) {
            QuestionParser.Parsed p = QuestionParser.parse(s, TODAY);
            assertTrue(p.future() && p.periods().isEmpty(), s);
        }
    }

    @ParameterizedTest
    @CsvSource({"top 5 laptop,5", "top 100 laptop,50", "3 sản phẩm bán chạy,3", "số lượng theo từng model,50", "laptop bán chạy,", "bán chạy 30 ngày,", "top 0,1"})
    void so_dong_muon_xem(String q, Integer expected) {
        assertEquals(expected, QuestionParser.parse(q, TODAY).limit());
    }

    /** Tháng chưa hết chỉ được so với CÙNG số ngày của tháng trước. */
    @Test
    void ky_lien_truoc_cung_so_ngay() {
        assertEquals("2026-11-01..2026-11-08", s(Period.month(TODAY, TODAY).previous()));
        assertEquals("2026-10-01..2026-10-31", s(Period.month(TODAY.minusMonths(1), TODAY).previous()));
        assertEquals("2026-11-30..2026-12-01", s(Period.week(TODAY, TODAY, "").previous()));
        assertEquals("2026-10-10..2026-11-08", s(Period.lastDays(TODAY, 30).previous()));
        assertEquals("2026-12-07..2026-12-07", s(Period.day(TODAY, "").previous()));
        LocalDate mar31 = LocalDate.of(2026, 3, 31);
        assertEquals("2026-02-01..2026-02-28", s(Period.month(mar31, mar31).previous()), "tháng 2 ngắn hơn");
        LocalDate mar30 = LocalDate.of(2026, 3, 30);
        assertEquals("2026-02-01..2026-02-28", s(Period.month(mar30, mar30).previous()));
    }

    private static String s(Period p) { return p.from() + ".." + p.to(); }
}
