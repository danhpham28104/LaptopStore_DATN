package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.InventoryMetricsService;
import com.laptopstore.laptopstore.assistant.*;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.Voucher;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** [DEMO-5B+ Q5–Q7] Hỏi voucher phải trả lời voucher, hỏi kho phải trả lời kho; hết hàng không bị gọi là không có nhu cầu. */
class Demo5BPlusQualityTest extends Demo5ASupport {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;
    @Autowired private BusinessSnapshotService snapshots;
    @Autowired private BusinessAnalysisPrivacyFilter privacy;
    @Autowired private InventoryMetricsService inventory;

    private JsonNode ask(String q) throws Exception {
        MvcResult r = perform(post("/admin/api/assistant/ask").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("question", q))).with(user("q" + sfx).roles("ADMIN")).with(csrf()));
        String s = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals(200, r.getResponse().getStatus(), s);
        return json.readTree(s);
    }
    private static long metric(JsonNode a, String key) {
        for (JsonNode m : a.path("metrics")) if (m.path("key").asText().equals(key)) return m.path("value").asLong();
        throw new AssertionError(key + ": " + a);
    }
    private static String texts(JsonNode a) { return a.path("answer").asText() + " " + a.path("insights") + " " + a.path("notes"); }

    private String voucher(int quantity) {
        Voucher v = newVoucher("PERCENT", 10, null, quantity);
        String code = "QV" + v.getId() + "X" + sfx.substring(0, 4).toUpperCase(); // mỗi test cần nhiều voucher
        jdbc.update("UPDATE voucher SET code = ? WHERE id = ?", code, v.getId());
        return code;
    }

    private long sqlActive() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM voucher WHERE active = TRUE AND quantity > 0 AND (start_date IS NULL OR start_date <= ?) AND (end_date IS NULL OR end_date >= ?)", Long.class, Timestamp.valueOf(LocalDateTime.now()), Timestamp.valueOf(LocalDateTime.now()));
    }

    // ───── Q6 ─────

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Còn bao nhiêu voucher?|VOUCHERS", "con bao nhieu voucher|VOUCHERS", "Có bao nhiêu voucher?|VOUCHERS", "Còn bao nhiêu voucher đang hoạt động?|VOUCHERS", "Voucher nào sắp hết hạn?|VOUCHERS", "voucher nao sap het han|VOUCHERS",
            "Voucher WELCOME10 còn bao nhiêu lượt?|VOUCHERS", "Voucher còn lại mấy lượt|VOUCHERS", "Mã giảm giá nào đang dùng được?|VOUCHERS", "ma giam gia con bao nhieu|VOUCHERS", "Danh sách voucher|VOUCHERS", "Còn mã giảm giá nào không?|VOUCHERS", "VOUCHER CÒN KHÔNG|VOUCHERS",
            "voucher hết hạn 31/12/2027|VOUCHERS", "Trong kho còn voucher không|VOUCHERS",
            "Tôi nên tạo thêm voucher để nâng cao khả năng kinh doanh không?|VOUCHER_STRATEGY", "toi nen tao them voucher de nang cao kha nang kinh doanh khong|VOUCHER_STRATEGY", "Có nên tạo voucher mới không?|VOUCHER_STRATEGY", "co nen tao voucher moi khong|VOUCHER_STRATEGY",
            "Có cần phát hành thêm mã giảm giá không?|VOUCHER_STRATEGY", "Tháng sau có nên tạo voucher không?|VOUCHER_STRATEGY", "Chiến lược voucher thế nào cho hợp lý?|VOUCHER_STRATEGY", "Voucher có giúp tăng doanh thu không?|VOUCHER_STRATEGY", "Đề xuất voucher cho cửa hàng|VOUCHER_STRATEGY",
            // Không được đổi ý định
            "Dell còn bao nhiêu máy?|STOCK", "Những sản phẩm nào sắp hết hàng?|STOCK", "còn bao nhiêu laptop|STOCK", "trong kho còn lại bao nhiêu|STOCK", "Tồn kho hiện tại|STOCK", "Còn bao nhiêu đơn chờ xác nhận?|ORDERS", "Chương trình khuyến mãi nào đang hoạt động?|PROMOTIONS",
            "Còn chương trình khuyến mãi nào không?|PROMOTIONS", "Sản phẩm nào đang giảm giá?|ON_SALE", "Sản phẩm nào mà giảm giá?|ON_SALE", "Tạo voucher mới giúp tôi|REFUSE_WRITE", "Xóa voucher WELCOME10|REFUSE_WRITE", "tạo voucher giảm 10%|REFUSE_WRITE",
            "Phân tích tình hình kinh doanh 30 ngày gần nhất|ANALYSIS", "Đề xuất chiến lược tháng tới|STRATEGY", "Tình hình kinh doanh tháng này như thế nào?|BUSINESS_SUMMARY", "Dự báo doanh thu tháng sau|REFUSE_FORECAST"})
    void Q6_y_dinh(String q, AssistantIntent expected) { assertEquals(expected, QuestionParser.parse(q, LocalDate.of(2026, 12, 8)).intent(), q); }

    @Test
    void Q6_so_lieu_voucher_dung_database_khong_phai_khuyen_mai_hay_ton_kho() throws Exception {
        String v = voucher(7), dead = voucher(9), locked = voucher(9), empty = voucher(0);
        jdbc.update("UPDATE voucher SET end_date = ? WHERE code = ?", Timestamp.valueOf(LocalDateTime.now().minusDays(1)), dead);
        jdbc.update("UPDATE voucher SET active = FALSE WHERE code = ?", locked);
        running("PERCENT", "5", null, productTarget(laptop)); // chương trình khuyến mãi không được lẫn vào số voucher
        JsonNode a = ask("Còn bao nhiêu voucher?");
        assertEquals("VOUCHERS", a.path("intent").asText());
        assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM voucher", Long.class), metric(a, "vouchers"));
        assertEquals(sqlActive(), metric(a, "activeVouchers"));
        assertFalse(a.path("answer").asText().contains("hết hàng") || a.toString().contains("outOfStock"), a.toString());
        assertTrue(a.path("answer").asText().contains(sqlActive() + " đang hoạt động"));

        for (var x : List.of(Map.entry(v, "còn 7 lượt"), Map.entry(dead, "đã hết hạn"), Map.entry(locked, "đang khóa"), Map.entry(empty, "đã hết lượt"))) {
            String s = ask("Voucher " + x.getKey().toLowerCase() + " còn bao nhiêu lượt?").path("answer").asText();
            assertTrue(s.contains(x.getKey()) && s.contains(x.getValue()), s);
        }
        assertTrue(ask("Voucher KHONGCO99 còn bao nhiêu lượt?").path("answer").asText().contains("Không tìm thấy voucher mã KHONGCO99"));
    }

    @Test
    void Q6_voucher_sap_het_han() throws Exception {
        String v = voucher(7);
        jdbc.update("UPDATE voucher SET end_date = ? WHERE code = ?", Timestamp.valueOf(LocalDateTime.now().plusDays(3)), v);
        JsonNode a = ask("Voucher nào sắp hết hạn?");
        assertTrue(a.path("answer").asText().contains(v), a.toString());
        assertFalse(a.path("answer").asText().contains("sản phẩm"));
    }

    // ───── Q5 ─────

    @ParameterizedTest
    @ValueSource(strings = {"Tôi nên tạo thêm voucher để nâng cao khả năng kinh doanh không?", "co nen tao voucher moi khong"})
    void Q5_tra_loi_thang_co_nen_tao_voucher(String q) throws Exception {
        voucher(50);
        long before = jdbc.queryForObject("SELECT COUNT(*) FROM voucher", Long.class);
        JsonNode a = ask(q);
        String s = a.path("answer").asText();
        assertEquals("VOUCHER_STRATEGY", a.path("intent").asText());
        assertTrue(s.startsWith("Chưa nên tạo thêm voucher") || s.startsWith("Có thể "), s);
        assertTrue(s.contains("Chưa đủ căn cứ để nói voucher giúp tăng doanh thu"), s);
        assertTrue(metric(a, "activeVouchers") == sqlActive() && texts(a).contains("có giới hạn số lượt") && texts(a).contains("không tự tạo voucher"), a.toString());
        assertFalse(texts(a).matches("(?s).*(chắc chắn|sẽ tăng|sẽ giúp).*"), a.toString());
        assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM voucher", Long.class), "không tự tạo voucher");
    }

    // ───── Q7 ─────

    @ParameterizedTest
    @ValueSource(strings = {"Những sản phẩm nào sắp hết hàng?", "Có bao nhiêu sản phẩm hết hàng?", "Tôi nên ưu tiên kiểm tra sản phẩm nào?", "Tóm tắt hoạt động kinh doanh 30 ngày gần nhất.", "Laptop nào bán chậm?"})
    void Q7_het_hang_khong_bi_goi_la_khong_co_nhu_cau(String q) throws Exception {
        newProduct("OOSQ", 9_000_000, 0, null, 0);
        String s = texts(ask(q));
        for (String bad : List.of("không bán được máy nào", "cân nhắc trước khi nhập", "thanh lý", "ngừng nhập")) assertFalse(s.contains(bad), s);
        if (!q.contains("chậm")) assertTrue(s.contains("không có máy để bán") && s.contains("chưa đủ căn cứ"), s);
    }

    @Test
    void Q7_san_pham_het_hang_khong_nam_trong_danh_sach_ban_cham() throws Exception {
        Product out = newProduct("OOSR", 9_000_000, 0, null, 0);
        assertFalse(ask("Laptop nào bán chậm?").toString().contains(out.getName()));
    }

    // ───── số liệu gửi Gemini ─────

    @Test
    void snapshot_khong_con_chi_so_gay_hieu_nham_va_co_tuoi_don() {
        Product p = newProduct("TUOI", 9_000_000, 0, null, 9);
        var old = orderService.createOrderInstant(buyer, p, null, 1, "A", "B", "0987000111", PaymentMethod.COD, null);
        orderService.createOrderInstant(buyer, p, null, 1, "A", "B", "0987000111", PaymentMethod.COD, null);
        jdbc.update("UPDATE orders SET created_at = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now().minusHours(30)), old.getId());
        LocalDate today = LocalDate.now();
        BusinessAnalysisSnapshot s = snapshots.build(Period.lastDays(today, 30), today);
        assertFalse(s.metrics().containsKey("stock.outUnsold"));
        assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE order_status = 'CHO_XAC_NHAN' AND created_at < ?", Long.class, Timestamp.valueOf(LocalDateTime.now().minusHours(24))), s.metrics().get("orders.waiting24h").value().longValue());
        assertTrue(s.metrics().get("orders.waiting24h").value().compareTo(s.metrics().get("orders.waiting").value()) < 0, "đơn mới đặt không bị tính là quá 24 giờ");
        assertEquals(sqlActive(), s.metrics().get("voucher.active").value().longValue());
        assertEquals(inventory.summarize().getOutOfStockCount(), s.metrics().get("stock.out").value().longValue(), "KPI tồn kho giữ nguyên");
        assertTrue(s.limits().stream().anyMatch(x -> x.contains("không chứng tỏ xử lý chậm")) && s.limits().stream().anyMatch(x -> x.contains("Máy đang giữ thuộc về đơn khách")));
    }

    /** Mục xem trước: mọi thứ trong gói gửi đi đều nằm trong danh sách Admin thấy, không dòng nào trống. */
    @Test
    void xem_truoc_day_du_khong_dong_trong() throws Exception {
        LocalDate today = LocalDate.now();
        var out = privacy.prepare(snapshots.build(Period.lastDays(today, 30), today), "ANALYSIS", "Có nên tạo voucher không?");
        String shown = out.lines().stream().map(x -> x.label() + "|" + x.value()).reduce("", (a, b) -> a + "\n" + b);
        assertTrue(out.lines().stream().noneMatch(x -> x.label().isBlank() || x.value().isBlank()));
        JsonNode payload = json.readTree(out.json());
        assertTrue(payload.path("metrics").size() > 15);
        for (JsonNode m : payload.path("metrics")) assertTrue(shown.contains(m.path("label").asText() + "|" + m.path("value").asText()), m.toString());
        for (JsonNode x : payload.path("dataLimits")) assertTrue(shown.contains(x.asText()), x.asText());
        for (JsonNode x : payload.path("products")) assertTrue(shown.contains(x.path("id").asText() + "|" + x.path("mô tả").asText()), x.toString());
        assertTrue(shown.contains(payload.path("period").asText()) && shown.contains(payload.path("adminQuestion").asText()));
    }

    @Test
    void dong_trong_thi_khong_duoc_gui() {
        Period p = Period.lastDays(LocalDate.now(), 7);
        var blank = new BusinessAnalysisSnapshot.Metric("stock.out", "g", " ", java.math.BigDecimal.ONE, "COUNT", "1", null, "x");
        var s = new BusinessAnalysisSnapshot(p, p.previous(), false, true, null, Map.of("stock.out", blank), Map.of(), List.of());
        assertThrows(BusinessAnalysisPrivacyFilter.BlockedException.class, () -> privacy.prepare(s, "ANALYSIS", null));
    }
}
