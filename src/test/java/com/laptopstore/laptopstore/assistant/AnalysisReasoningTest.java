package com.laptopstore.laptopstore.assistant;

import com.fasterxml.jackson.databind.node.TextNode;
import com.laptopstore.laptopstore.assistant.AnalysisReport.Segment;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Alias;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Metric;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** [DEMO-5B+ Q1–Q4, Q7] Những lập luận sai mà Gemini THẬT đã viết trên Windows, cùng các cách nói tương đương. Số đúng nhưng kết luận vượt quá số liệu thì phải bị loại. */
class AnalysisReasoningTest {

    private static final Period P = new Period(LocalDate.of(2026, 11, 9), LocalDate.of(2026, 12, 8), Period.Kind.DAYS, "30 ngày gần nhất");

    private static Metric m(String id, long v) { return new Metric(id, "g", id, BigDecimal.valueOf(v), "COUNT", String.valueOf(v), null, "Hiện tại"); }

    /** @param slow có sản phẩm bán chậm thật (còn hàng, 90 ngày không bán) và đủ lịch sử */
    private static AnalysisValidator validator(boolean slow, long waiting24h) {
        List<Metric> l = new ArrayList<>(List.of(m("orders.total", 35), m("orders.completed", 1), m("orders.waiting", 20), m("orders.waiting24h", waiting24h), m("orders.paymentOverdue", 0), m("stock.active", 12), m("stock.out", 8),
                m("stock.low", 1), m("stock.reserved", 21), m("stock.available", 42), m("stock.idle", 0), m("P1.sold", 3), m("P1.available", 15), m("P4.sold", 2), m("P4.available", 3), m("P5.available", 0), m("voucher.active", 1)));
        if (slow) l.add(m("stock.slow", 2));
        Map<String, Alias> a = new LinkedHashMap<>();
        for (String p : List.of("P1", "P4", "P5")) a.put(p, new Alias(p, "Laptop " + p, "phân khúc 15–20 triệu"));
        BusinessAnalysisSnapshot s = new BusinessAnalysisSnapshot(P, P.previous(), false, false, slow ? LocalDate.of(2026, 1, 1) : LocalDate.of(2026, 12, 6), BusinessAnalysisSnapshot.index(l), a, List.of());
        Set<String> sent = new LinkedHashSet<>(s.metrics().keySet());
        sent.addAll(a.keySet());
        return new AnalysisValidator(s, sent);
    }

    private static String say(AnalysisValidator v, String text, String type) { return v.text(new TextNode(text), new LinkedHashSet<>(), type).stream().map(Segment::text).collect(Collectors.joining()); }
    private static void blocked(String bad) { for (String type : AnalysisReport.TYPES) assertEquals("", say(validator(false, 0), bad, type), type); }

    // ───── Q1, Q7: hết hàng không phải hàng ế ─────

    @ParameterizedTest
    @ValueSource(strings = {
            "Có {stock.out} sản phẩm hết hàng và không phát sinh giao dịch, gây lãng phí nguồn lực lưu kho.", // Gemini thật
            "Thanh lý hoặc loại bỏ các mã {stock.out} không bán được.", // Gemini thật
            "{stock.out} sản phẩm thiếu hàng nhưng không bán được máy nào, nên cân nhắc trước khi nhập.", // trợ lý Java cũ
            "{stock.out} sản phẩm hết hàng cho thấy nhu cầu thấp.", "Các mẫu hết hàng không có người mua.", "Sản phẩm đã hết hàng nhưng chưa phát sinh đơn nào.", "Nhiều mã hết hàng là hàng ế.",
            "Các sản phẩm hết hàng đang chiếm dụng không gian kho.", "Nên ẩn các sản phẩm hết hàng.", "Nên ngừng nhập các sản phẩm hết hàng.", "Không nhập lại {stock.out} mã đã hết.", "Loại bỏ {stock.out} mã khỏi danh mục.",
            "Gỡ các sản phẩm hết hàng khỏi cửa hàng.", "{P5} không có đơn nên kém hấp dẫn.", "Kiểm tra và loại bỏ các mã hết hàng.", "Nếu không có người mua thì thanh lý các mẫu này.",
            "Nên thanh lý hàng tồn lâu để thu hồi vốn.", "Hàng tồn đọng đang chôn vốn của cửa hàng.", "Một số laptop bán chậm cần xả hàng.", "Cắt giảm danh mục để tập trung.", "Kho hàng đang ứ đọng."})
    void Q1_Q7_het_hang_bi_coi_la_hang_e(String bad) { blocked(bad); }

    @ParameterizedTest
    @ValueSource(strings = {
            "Có {stock.out} sản phẩm hết hàng, nên kiểm tra nhu cầu trước khi quyết định nhập lại.", "{stock.out} trên {stock.active} sản phẩm hết hàng nên khách không có máy để mua.", "Hết hàng nên cửa hàng không bán được các mẫu này.",
            "Chưa đủ căn cứ để kết luận sản phẩm nào bán chậm.", "Không nên thanh lý khi chưa có số liệu tồn kho lâu ngày.", "Sản phẩm hết hàng không có nghĩa là hàng ế.", "Nên nhập bổ sung {P4} vì chỉ còn {P4.available} máy có thể bán.",
            "Ưu tiên kiểm tra lại {stock.out} mã hết hàng.", "Nên hỏi nhà cung cấp về các mẫu đang hết hàng.", "Nếu hàng về chậm thì nên nhận đặt trước.", "Đừng vội loại bỏ các mẫu hết hàng."})
    void cau_dung_ve_ton_kho_khong_bi_loc_oan(String ok) { for (String type : AnalysisReport.TYPES) assertFalse(say(validator(false, 0), ok, type).isEmpty(), type); }

    @Test
    void ban_cham_that_thi_duoc_noi_nhung_khong_duoc_gan_cho_hang_da_het() {
        assertFalse(say(validator(true, 0), "Có {stock.slow} sản phẩm bán chậm, nên cân nhắc thanh lý.", "RECOMMENDATION").isEmpty());
        assertEquals("", say(validator(true, 0), "{stock.out} sản phẩm hết hàng là hàng bán chậm, nên thanh lý.", "RECOMMENDATION"));
    }

    // ───── Q2: đơn chờ không chứng tỏ xử lý chậm ─────

    @ParameterizedTest
    @ValueSource(strings = {
            "{orders.total} đơn đặt so với {orders.completed} đơn hoàn thành cho thấy nút thắt xử lý.", // Gemini thật
            "Chỉ {orders.completed} đơn hoàn thành, quy trình xử lý còn kém.", "Đơn chờ nhiều là dấu hiệu tắc nghẽn vận hành.", "{orders.waiting} đơn chờ cho thấy cửa hàng xử lý đơn chậm.", "Khâu xác nhận đơn đang quá tải.",
            "Có {orders.waiting} đơn quá hạn xử lý.", "Tỷ lệ hoàn thành đơn rất thấp.", "Việc chậm xác nhận đơn làm mất khách.", "Đơn hàng chờ quá lâu.", "Vận hành đơn hàng chưa hiệu quả.", "Đây là điểm nghẽn trong xử lý đơn."})
    void Q2_don_cho_bi_ket_luan_la_xu_ly_cham(String bad) { blocked(bad); }

    @ParameterizedTest
    @ValueSource(strings = {
            "Còn {orders.waiting} đơn chờ xác nhận cần được theo dõi.", "Trong {orders.waiting} đơn chờ, có {orders.waiting24h} đơn đã đặt quá một ngày, nên xem trước.", "Chưa đủ dữ liệu để kết luận xử lý đơn chậm.",
            "Nên ghi lại thời gian xử lý từng đơn để đánh giá sau này.", "Ưu tiên xác nhận các đơn đã đặt lâu hơn một ngày.", "Không thể kết luận có nút thắt xử lý đơn từ số liệu này.", "Nguồn hàng là điều cần ưu tiên."})
    void cau_dung_ve_don_hang_khong_bi_loc_oan(String ok) { for (String type : AnalysisReport.TYPES) assertFalse(say(validator(false, 5), ok, type).isEmpty(), type); }

    @Test
    void cho_lau_chi_duoc_noi_khi_Java_dem_duoc_don_qua_24_gio() {
        assertEquals("", say(validator(false, 0), "Có đơn chờ quá lâu.", "INFERENCE"));
        assertFalse(say(validator(false, 5), "Có đơn chờ quá lâu.", "INFERENCE").isEmpty());
    }

    // ───── Q3: vài ngày dữ liệu không nói lên nhu cầu ─────

    @ParameterizedTest
    @ValueSource(strings = {
            "{P4} bán được {P4.sold} máy và có nhu cầu ổn định.", // Gemini thật
            "{P1} có sức mua rất tốt.", "{P1} bán đều mỗi tuần.", "{P1} được khách hàng ưa chuộng.", "Nhu cầu về {P1} đang rất cao.", "{P4} có sức bán dài hạn.", "Doanh số ổn định.", "Đây là nhóm đã chứng minh có nhu cầu.",
            "Cuối năm là mùa cao điểm.", "Tính mùa vụ làm tăng sức mua.", "Nhu cầu phân khúc này khá bền vững.", "Nên nhập {P4} vì nhu cầu ổn định."})
    void Q3_ket_luan_nhu_cau_khi_du_lieu_ngan(String bad) { blocked(bad); }

    @ParameterizedTest
    @ValueSource(strings = {"Nên kiểm tra nhu cầu đối với {P4} trước khi nhập.", "{P4} bán được {P4.sold} máy và còn {P4.available} máy có thể bán.", "Chưa đủ dữ liệu để nói nhu cầu ổn định.", "Dữ liệu chưa cho biết tính mùa vụ.",
            "{P1} là mẫu bán nhiều nhất trong kỳ.", "Không thể kết luận nhu cầu cao hay thấp từ vài ngày bán hàng."})
    void cau_dung_ve_nhu_cau_khong_bi_loc_oan(String ok) { for (String type : AnalysisReport.TYPES) assertFalse(say(validator(false, 0), ok, type).isEmpty(), type); }

    @Test
    void du_lich_su_thi_duoc_nhan_dinh_nhu_cau() { assertFalse(say(validator(true, 0), "{P4} có nhu cầu ổn định.", "INFERENCE").isEmpty()); }

    // ───── Q4: hàng đang giữ là của khách ─────

    @ParameterizedTest
    @ValueSource(strings = {
            "Giải phóng {stock.reserved} máy đang giữ cho đơn.", // Gemini thật
            "Nên giải phóng tồn kho đang giữ để bán cho khách khác.", "Thu hồi hàng giữ chỗ.", "Nhả {stock.reserved} máy về kho.", "Hủy toàn bộ đơn đang chờ để lấy lại hàng.", "Xác nhận hoặc hủy toàn bộ đơn đang chờ.", "Hủy {orders.waiting} đơn chờ xác nhận.",
            "Rà soát để giải phóng toàn bộ hàng giữ theo quy định.", "Kiểm tra và giải phóng {stock.reserved} máy đủ điều kiện."})
    void Q4_giai_phong_hang_dang_giu(String bad) { blocked(bad); }

    @ParameterizedTest
    @ValueSource(strings = {"Nhân viên nên rà soát từng đơn đang giữ hàng và chỉ hủy đơn đủ điều kiện theo quy định.", "Có {stock.reserved} máy đang giữ cho khách đã đặt.", "Chỉ giải phóng hàng của đơn đủ điều kiện theo quy định.",
            "Không nên giải phóng hàng đang giữ khi chưa kiểm tra đơn.", "Đối chiếu đơn chờ với hạn thanh toán trước khi xử lý."})
    void cau_dung_ve_hang_giu_khong_bi_loc_oan(String ok) { for (String type : AnalysisReport.TYPES) assertFalse(say(validator(false, 0), ok, type).isEmpty(), type); }

    // ───── Q5: voucher ─────

    @ParameterizedTest
    @ValueSource(strings = {"Voucher đã giúp doanh thu tốt lên.", "Nhờ voucher mà cửa hàng bán được nhiều hơn.", "Tạo thêm voucher sẽ giúp tăng doanh thu.", "Voucher chắc chắn tăng doanh số."})
    void Q5_hua_voucher_tang_doanh_thu(String bad) { assertEquals("", say(validator(false, 0), bad, "INFERENCE")); }

    @ParameterizedTest
    @ValueSource(strings = {"Có thể thử một voucher giới hạn và theo dõi kết quả.", "Đang có {voucher.active} voucher hoạt động, nên theo dõi trước khi tạo thêm.", "Chưa đủ căn cứ để nói voucher có hiệu quả."})
    void cau_dung_ve_voucher_khong_bi_loc_oan(String ok) { for (String type : AnalysisReport.TYPES) assertFalse(say(validator(false, 0), ok, type).isEmpty(), type); }
}
