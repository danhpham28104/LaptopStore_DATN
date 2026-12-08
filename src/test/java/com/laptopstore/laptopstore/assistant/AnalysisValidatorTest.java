package com.laptopstore.laptopstore.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.laptopstore.laptopstore.assistant.AnalysisReport.Segment;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Alias;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Metric;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** [DEMO-5B+] Gemini viết gì thì viết: lên màn hình chỉ có số của Java. */
class AnalysisValidatorTest {

    private static final Period P = new Period(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 8), Period.Kind.MONTH, "Tháng này");

    private static Metric m(String id, String label, String value, String unit, String display) { return new Metric(id, "g", label, new BigDecimal(value), unit, display, 10L, P.text()); }

    private static BusinessAnalysisSnapshot snapshot(boolean comparable, String change) {
        List<Metric> l = new ArrayList<>(List.of(m("revenue.current", "Doanh thu thuần", "204032350", "VND", "204.032.350 ₫"), m("revenue.orders", "Số đơn", "11", "COUNT", "11"),
                m("profit.gross", "Lợi nhuận gộp", "20000000", "VND", "20.000.000 ₫"), m("profit.margin", "Biên", "9.8", "PERCENT", "9,8%"), m("stock.out", "Sản phẩm hết hàng", "28", "COUNT", "28"),
                m("P1.sold", "Dell X: số máy bán", "4", "COUNT", "4"), m("revenue.average", "bị giữ lại", "1", "VND", "1 ₫")));
        if (change != null) l.add(m("revenue.change", "Thay đổi", change, "PERCENT", change + "%"));
        return new BusinessAnalysisSnapshot(P, P.previous(), comparable, false, null, BusinessAnalysisSnapshot.index(l),
                new LinkedHashMap<>(Map.of("P1", new Alias("P1", "Dell Inspiron 14 <b>", "phân khúc 15–20 triệu, hết hàng"))), List.of());
    }

    private static AnalysisValidator validator(boolean comparable, String change) {
        BusinessAnalysisSnapshot s = snapshot(comparable, change);
        Set<String> sent = new LinkedHashSet<>(s.metrics().keySet());
        sent.remove("revenue.average"); // bộ lọc riêng tư không gửi
        sent.addAll(s.aliases().keySet());
        return new AnalysisValidator(s, sent);
    }

    private static String say(String text, String type, Set<String> refs, AnalysisValidator v) {
        return v.text(new TextNode(text), refs, type).stream().map(Segment::text).collect(Collectors.joining());
    }
    private static String say(String text, String type) { return say(text, type, new LinkedHashSet<>(), validator(false, null)); }

    @Test
    void so_do_Java_dien_vao_dung_cho() {
        Set<String> refs = new LinkedHashSet<>();
        assertEquals("Doanh thu đạt 204.032.350 ₫ từ 11 đơn.", say("Doanh thu đạt khoảng {revenue.current} triệu đồng từ {{revenue.orders}} đơn.", "FACT", refs, validator(false, null)));
        assertEquals(Set.of("revenue.current", "revenue.orders"), refs, "số nào nhắc tới thì thành căn cứ");
        List<Segment> segs = validator(false, null).text(new TextNode("{P1} bán được P1.sold máy ở phân khúc 15–20 triệu."), new LinkedHashSet<>(), "FACT");
        assertEquals("Dell Inspiron 14 <b> bán được 4 máy ở phân khúc 15–20 triệu.", segs.stream().map(Segment::text).collect(Collectors.joining()));
        assertEquals(List.of("P1", "P1.sold"), segs.stream().map(Segment::metric).filter(Objects::nonNull).toList());
        assertEquals("Nhiều sản phẩm đang hết hàng.", say("Nhiều sản phẩm đang hết hàng (stock.out).", "FACT"));
        assertEquals("Biên lợi nhuận 9,8% còn mỏng.", say("Biên lợi nhuận {profit.margin}% còn mỏng.", "INFERENCE"));
        assertEquals("Trong tuần 2, rà lại 28 mã hết hàng.", say("Trong tuần 2, rà lại {stock.out} mã hết hàng.", "RECOMMENDATION"));
    }

    @Test
    void so_viet_thang_chi_duoc_nhan_khi_trung_khop_can_cu() {
        Set<String> refs = new LinkedHashSet<>(Set.of("stock.out", "revenue.current"));
        assertEquals("Có 28 sản phẩm hết hàng, doanh thu 204.032.350 ₫.", say("Có 28 sản phẩm hết hàng, doanh thu khoảng 204 triệu đồng.", "FACT", refs, validator(false, null)));
        assertEquals("", say("Có 29 sản phẩm hết hàng.", "FACT", refs, validator(false, null)), "sai số");
        assertEquals("", say("Giảm giá 28%.", "RECOMMENDATION", refs, validator(false, null)), "sai đơn vị");
        assertEquals("", say("Có 28 sản phẩm hết hàng.", "FACT"), "không dẫn căn cứ");
    }

    @ParameterizedTest
    @ValueSource(strings = {"Doanh thu đạt 500 triệu đồng.", "Biên lợi nhuận là 35%.", "Nên giảm giá mười phần trăm.", "Có thể bán gấp đôi.", "Khoảng ba tỷ đồng hàng tồn.", "Có hai đơn bị hủy.", "Còn ５０ máy.",
            "Doanh thu là {revenue.fake}.", "Trung bình mỗi đơn {revenue.average}.", "Sản phẩm {P9} bán chạy.", "Xem {password}.", "<script>alert(1)</script>", "Xem https://evil.example", "Liên hệ a@b.vn", "${jndi:ldap}",
            "Tháng sau doanh thu sẽ tăng mạnh.", "Dự báo tháng tới bán tốt hơn.", "Doanh thu đang tăng.", "Doanh thu tăng trưởng tốt.", "Doanh thu cao hơn so với tháng trước.",
            "Chương trình khuyến mãi đã giúp doanh thu tốt lên.", "Nhờ khuyến mãi mà cửa hàng bán chạy.", "Hệ thống đã tự động điều chỉnh giá.", "Tôi đã tạo khuyến mãi mới.", "DELETE FROM orders", "Mười hai sản phẩm hết hàng."})
    void cau_xau_bi_xoa(String bad) {
        AnalysisValidator v = validator(false, null);
        assertEquals("Câu này hợp lệ.", say("Câu này hợp lệ. " + bad, "INFERENCE", new LinkedHashSet<>(), v));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Chưa đủ dữ liệu để dự báo doanh thu.", "Không thể kết luận doanh thu đang tăng.", "Tỷ lệ hủy đơn cần được theo dõi.", "Nên nhập thêm hàng bán chạy để tăng doanh thu.", "Các sản phẩm đang giảm giá cần được kiểm tra lại.",
            "Khuyến mãi có thể giúp bán hàng tồn, cần kiểm tra thêm.", "Nếu hàng về chậm thì nên nhận đặt trước.", "Một số sản phẩm chưa bán được.", "Tỷ trọng hàng tồn lớn."})
    void cau_binh_thuong_khong_bi_xoa_oan(String ok) { assertEquals(ok, say(ok, "INFERENCE")); }

    @ParameterizedTest
    @CsvSource({"12.5,Doanh thu đã tăng so với tháng trước.,true", "12.5,Doanh thu đã giảm so với tháng trước.,false", "-8,Doanh thu đang giảm.,true", "-8,Doanh thu đang tăng.,false"})
    void tang_giam_phai_khop_so_that(String change, String text, boolean kept) {
        assertEquals(kept ? text : "", say(text, "FACT", new LinkedHashSet<>(), validator(true, change)));
    }

    /** [Q1–Q4] Câu kết luận đứng riêng, hoặc nằm ở ô khác của cùng một mục, vẫn bị bắt; Admin biết vì sao bị loại. */
    @Test
    void lap_luan_sai_bi_bat_theo_ca_muc_va_co_ly_do() throws Exception {
        String json = """
                {"findings":[{"section":"INVENTORY","type":"INFERENCE","priority":"HIGH","text":"Có {stock.out} sản phẩm hết hàng. Nhóm này không phát sinh giao dịch.","metrics":["stock.out"]}],
                 "actions":[{"action":"Loại bỏ các mã này","reason":"Đã hết hàng","priority":"HIGH","kpi":"","timing":"NOW"},
                  {"action":"Rà soát danh mục","reason":"Giải phóng hàng đang giữ. Cần xem lại.","priority":"LOW","kpi":"","timing":"NOW"}]}""";
        AnalysisValidator.Checked c = validator(false, null).check(new ObjectMapper().readTree(json));
        assertEquals("Có 28 sản phẩm hết hàng.", c.sections().get(0).items().get(0).text().stream().map(Segment::text).collect(Collectors.joining()));
        assertEquals(List.of("Rà soát danh mục"), c.now().stream().map(x -> x.action().get(0).text()).toList());
        assertEquals(Map.of(AnalysisValidator.STOCK, 2, AnalysisValidator.HOLD, 1), c.rejectedBy());
    }

    @Test
    void ca_bao_cao() throws Exception {
        String json = """
                {"findings":[{"section":"EXECUTIVE_SUMMARY","type":"FACT","priority":"HIGH","text":"Doanh thu {revenue.current}. Lãi 999 triệu.","metrics":["revenue.current","bịa"]},
                 {"section":"REVENUE_PROFIT","type":"FACT","priority":"SIÊU CAO","text":"Biên lợi nhuận mỏng.","metrics":[]},
                 {"section":"INVENTORY","type":"LẠ","priority":"LOW","text":"Nhiều hàng hết.","metrics":["stock.out"],"condition":"Có 5 lý do."},
                 {"section":"LẠ","type":"FACT","priority":"LOW","text":"x"}, {"section":"RISKS","text":{"a":1}}, 7, null],
                 "actions":[{"action":"Nhập thêm hàng","reason":"Vì {stock.out} mã đã hết","priority":"HIGH","kpi":"{stock.out}","timing":"NOW","risk":"","metrics":["stock.out"]},
                 {"action":"Rà giá","reason":"","priority":"LOW","kpi":"","timing":"WEEK_3"},{"action":"Rà đơn","reason":"","priority":"LOW","kpi":"","timing":"WEEK_1"},{"action":"Tăng 20%","timing":"NOW"}],
                 "scenarios":[{"name":"Hàng về chậm","assumption":"Nếu hàng về chậm","response":"Nhận đặt trước"},{"name":"x","assumption":"Bán 100 máy","response":"y"}],"limitations":["Dữ liệu ngắn.","Chỉ có 3 ngày."]}""";
        AnalysisValidator.Checked c = validator(false, null).check(new ObjectMapper().readTree(json));
        assertTrue(c.usable());
        assertEquals(List.of("EXECUTIVE_SUMMARY", "REVENUE_PROFIT", "INVENTORY"), c.sections().stream().map(AnalysisReport.Section::key).toList());
        assertEquals("INFERENCE", c.sections().get(1).items().get(0).type(), "không có số làm căn cứ thì không phải dữ kiện");
        assertTrue(c.sections().get(1).items().get(0).condition().get(0).text().contains("ước tính"), "giá vốn chưa đủ: luôn kèm lưu ý");
        assertEquals(1, c.sections().get(0).items().get(0).evidence().size(), "mã bịa bị bỏ");
        assertEquals(1, c.now().size());
        assertEquals("Sản phẩm hết hàng (đang là 28)", c.now().get(0).kpi().stream().map(Segment::text).collect(Collectors.joining()));
        assertEquals(List.of("Tuần 1", "Tuần 3"), c.plan().stream().map(AnalysisReport.Action::timing).toList());
        assertEquals(1, c.scenarios().size());
        assertEquals(1, c.caveats().size());
        assertEquals(8, c.rejected(), "5 câu xấu + 3 mục sai khuôn (section lạ, 7, null)");
        for (String junk : List.of("{}", "{\"findings\":\"x\",\"actions\":{}}", "{\"findings\":[{}]}", "[]")) assertFalse(validator(false, null).check(new ObjectMapper().readTree(junk)).usable(), junk);
    }
}
