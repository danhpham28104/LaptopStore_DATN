package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.assistant.*;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import com.sun.net.httpserver.HttpServer;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** [DEMO-5B+] Hội thoại sống theo phiên đăng nhập: chuyển trang không mất, người khác không thấy, đăng xuất là hết. */
class Demo5BPlusHistoryTest extends Demo5ASupport {

    private static final String API = "/admin/api/assistant/", HISTORY = API + "history";
    private static final String GOOD = """
            {"findings":[{"section":"EXECUTIVE_SUMMARY","type":"FACT","priority":"HIGH","text":"Đạt {revenue.current} từ {revenue.orders} đơn.","metrics":["revenue.current"]},
             {"section":"INVENTORY","type":"FACT","priority":"LOW","text":"Có {stock.out} sản phẩm hết hàng.","metrics":["stock.out"]},{"section":"PRODUCTS","type":"FACT","priority":"LOW","text":"{P1} bán được {P1.sold} máy.","metrics":["P1.sold"]}],
             "actions":[{"action":"Kiểm tra tồn kho","reason":"Cần theo dõi","priority":"HIGH","kpi":"{stock.out}","timing":"WEEK_1","metrics":["stock.out"]}],"scenarios":[],"limitations":[]}""";

    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private BusinessAnalysisService analysis;
    @Autowired private EntityManagerFactory emf;

    private final AtomicInteger geminiCalls = new AtomicInteger();
    private volatile int status = 200;
    private volatile CountDownLatch arrived, release;
    private HttpServer server;
    private Object realClient;
    private String admin;
    private MockHttpSession session;

    @BeforeEach
    void start() throws Exception {
        admin = "hs" + sfx;
        session = new MockHttpSession();
        realClient = ReflectionTestUtils.getField(analysis, "gemini");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            geminiCalls.incrementAndGet();
            x.getRequestBody().readAllBytes();
            if (arrived != null) {
                arrived.countDown();
                try { release.await(10, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            }
            byte[] b = ("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":" + json.writeValueAsString(GOOD) + "}]}}]}").getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta";
        ReflectionTestUtils.setField(analysis, "gemini", new AnalysisGeminiClient(new GeminiIntentClient(true, "khoa-gia", "gemini-test", url, 600, 0), "khoa-gia", url, 15000));
    }

    @AfterEach
    void stop() {
        ReflectionTestUtils.setField(analysis, "gemini", realClient);
        server.stop(0);
    }

    private JsonNode send(MockHttpServletRequestBuilder r, Object body, MockHttpSession s, String who, int expected) throws Exception {
        if (body != null) r.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        MvcResult x = perform(r.session(s).with(user(who).roles("ADMIN")).with(csrf()));
        String t = x.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals(expected, x.getResponse().getStatus(), t);
        return t.isEmpty() ? null : json.readTree(t);
    }
    private JsonNode ask(String q) throws Exception { return send(post(API + "ask"), Map.of("question", q), session, admin, 200); }
    private JsonNode history(MockHttpSession s, String who) throws Exception { return send(get(HISTORY), null, s, who, 200); }
    private JsonNode entries() throws Exception { return history(session, admin).path("entries"); }
    private static List<String> kinds(JsonNode entries) { List<String> l = new ArrayList<>(); entries.forEach(e -> l.add(e.path("kind").asText())); return l; }

    private void threeOrders() {
        Product p = newProduct("HSQ", 10_000_000, 0, null, 20);
        for (int i = 0; i < 3; i++) jdbc.update("UPDATE orders SET order_status = 'HOAN_THANH' WHERE id = ?", orderService.createOrderInstant(buyer, p, null, 1, "A", "B", "0987000111", PaymentMethod.COD, null).getId());
    }
    private JsonNode preview(Map<String, Object> extra) throws Exception {
        Map<String, Object> m = new TreeMap<>(Map.of("mode", "ANALYSIS", "period", "LAST_7"));
        m.putAll(extra);
        return send(post(API + "analysis/preview"), m, session, admin, 200);
    }
    private JsonNode run(JsonNode p) throws Exception { return send(post(API + "analysis/run"), Map.of("token", p.path("token").asText(), "consent", true), session, admin, 200); }

    // ───── giữ lịch sử ─────

    @Test
    void a01_ba_cau_hoi_roi_chuyen_trang_van_con_du() throws Exception {
        JsonNode a = ask("Doanh thu tháng này là bao nhiêu?");
        ask("Có bao nhiêu đơn chờ xác nhận?");
        JsonNode last = ask("Những sản phẩm nào sắp hết hàng?");
        for (String page : List.of("/admin", "/admin/products", "/admin/orders", "/admin/assistant")) perform(get(page).session(session).with(user(admin).roles("ADMIN")));
        JsonNode h = entries();
        assertEquals(List.of("USER", "ANSWER", "USER", "ANSWER", "USER", "ANSWER"), kinds(h));
        assertEquals("Doanh thu tháng này là bao nhiêu?", h.get(0).path("data").asText());
        assertEquals(a, h.get(1).path("data"), "câu trả lời giữ nguyên vẹn: bảng, số liệu, ghi chú, thời điểm");
        assertEquals(last, h.get(5).path("data"));
        h.forEach(e -> assertDoesNotThrow(() -> java.time.Instant.parse(e.path("at").asText())));
        assertEquals(h, entries(), "đọc lại không làm lịch sử thay đổi");
    }

    @Test
    void a02_bao_cao_Gemini_con_nguyen_va_khong_goi_lai() throws Exception {
        threeOrders();
        JsonNode p = preview(Map.of()), r = run(p);
        assertEquals("DONE", r.path("status").asText());
        int calls = geminiCalls.get();
        JsonNode h = entries();
        assertEquals(List.of("USER", "PREVIEW", "REPORT"), kinds(h));
        assertEquals("Phân tích kinh doanh bằng Gemini", h.get(0).path("data").asText());
        assertEquals("SENT", h.get(1).path("data").path("state").asText());
        assertEquals(p.path("kpi"), h.get(1).path("data").path("kpi"));
        assertEquals(r, h.get(2).path("data"));
        for (int i = 0; i < 5; i++) entries();
        assertEquals(calls, geminiCalls.get(), "mở lại lịch sử không gọi Gemini");
        String all = history(session, admin).toString();
        for (String secret : List.of(p.path("token").asText(), "khoa-gia", "payload", "sending", "consent", "comparableWithPreviousPeriod")) assertFalse(all.contains(secret), "lịch sử không được chứa " + secret);
    }

    @Test
    void a03_so_lieu_cu_dong_bang_cau_hoi_moi_lay_so_moi() throws Exception {
        JsonNode before = ask("Có bao nhiêu đơn chờ xác nhận?");
        orderService.createOrderInstant(buyer, newProduct("HSF", 5_000_000, 0, null, 5), null, 1, "A", "B", "0987000111", PaymentMethod.COD, null);
        assertEquals(before, entries().get(1).path("data"));
        JsonNode after = ask("Có bao nhiêu đơn chờ xác nhận?");
        assertNotEquals(before.path("answer").asText(), after.path("answer").asText());
        assertEquals(before, entries().get(1).path("data"));
    }

    @Test
    void a04_roi_trang_khi_Gemini_dang_chay_thi_ket_qua_van_duoc_giu() throws Exception {
        threeOrders();
        JsonNode p = preview(Map.of());
        arrived = new CountDownLatch(1);
        release = new CountDownLatch(1);
        CompletableFuture<JsonNode> running = CompletableFuture.supplyAsync(() -> { try { return run(p); } catch (Exception e) { throw new RuntimeException(e); } });
        assertTrue(arrived.await(10, TimeUnit.SECONDS));
        JsonNode mid = history(session, admin);
        assertEquals("Gemini đang phân tích…", mid.path("pending").path(0).path("label").asText());
        assertEquals(List.of("USER", "PREVIEW"), kinds(mid.path("entries")));
        release.countDown();
        running.get(15, TimeUnit.SECONDS);
        JsonNode done = history(session, admin);
        assertTrue(done.path("pending").isEmpty());
        assertEquals(List.of("USER", "PREVIEW", "REPORT"), kinds(done.path("entries")));
    }

    @Test
    void a05_doi_ky_khong_gui_va_Gemini_loi() throws Exception {
        threeOrders();
        preview(Map.of());
        preview(Map.of("period", "LAST_30", "replace", true));
        JsonNode h = entries();
        assertEquals(List.of("USER", "PREVIEW"), kinds(h), "đổi kỳ thì thay bản xem trước, không thêm tin nhắn");
        assertEquals("30 ngày gần nhất", h.get(1).path("data").path("period").path("label").asText());
        JsonNode a = send(post(API + "analysis/system-report"), Map.of("reason", "DECLINED"), session, admin, 200);
        assertTrue(a.path("answer").asText().startsWith("Đã chọn không gửi cho Gemini."));
        h = entries();
        assertEquals(List.of("USER", "PREVIEW", "ANSWER"), kinds(h));
        assertEquals("DECLINED", h.get(1).path("data").path("state").asText());
        assertEquals(0, geminiCalls.get());

        status = 500;
        run(preview(Map.of("mode", "STRATEGY")));
        h = entries();
        assertEquals(List.of("USER", "PREVIEW", "ANSWER", "USER", "PREVIEW", "NOTICE"), kinds(h));
        assertEquals("Đề xuất chiến lược tháng tới", h.get(3).path("data").asText());
        send(post(API + "analysis/system-report"), Map.of("reason", "<b>x</b>"), session, admin, 400);
    }

    @Test
    void a06_cau_phan_tich_go_tay_khong_bi_ghi_hai_lan() throws Exception {
        threeOrders();
        ask("Phân tích tình hình kinh doanh 30 ngày gần nhất");
        preview(Map.of("question", "Phân tích tình hình kinh doanh 30 ngày gần nhất"));
        assertEquals(List.of("USER", "ANSWER", "PREVIEW"), kinds(entries()));
    }

    @Test
    void a07_cau_hoi_khong_hop_le_khong_vao_lich_su() throws Exception {
        send(post(API + "ask"), Map.of("question", "  "), session, admin, 400);
        send(post(API + "ask"), Map.of("question", "a".repeat(501)), session, admin, 400);
        JsonNode h = history(session, admin);
        assertTrue(h.path("entries").isEmpty() && h.path("pending").isEmpty());
    }

    // ───── phân tách ─────

    @Test
    void b01_ADMIN_A_va_B_khong_thay_cua_nhau() throws Exception {
        ask("Doanh thu hôm nay?");
        MockHttpSession other = new MockHttpSession();
        assertTrue(history(other, admin + "B").path("entries").isEmpty(), "tài khoản khác, phiên khác");
        assertTrue(history(other, admin).path("entries").isEmpty(), "cùng tài khoản nhưng phiên khác");
        assertEquals(2, entries().size());
        send(delete(HISTORY), null, other, admin + "B", 200);
        assertEquals(2, entries().size(), "B xóa không ảnh hưởng A");
    }

    /** Spring Security giữ thuộc tính của phiên khi đăng nhập đè: B đăng nhập trên trình duyệt của A mà A chưa đăng xuất. */
    @Test
    void b02_dang_nhap_de_len_phien_cu_khong_thay_lich_su_nguoi_truoc() throws Exception {
        ask("Doanh thu hôm nay?");
        assertTrue(history(session, admin + "B").path("entries").isEmpty());
        assertTrue(history(session, admin).path("entries").isEmpty(), "và người trước cũng không lấy lại được qua phiên đã đổi chủ");
    }

    @Test
    void b03_chi_ADMIN_co_dang_nhap_co_CSRF() throws Exception {
        for (String role : List.of("SALE", "WAREHOUSE", "USER")) {
            assertEquals(403, perform(get(HISTORY).with(user("x").roles(role))).getResponse().getStatus(), role);
            assertEquals(403, perform(delete(HISTORY).with(user("x").roles(role)).with(csrf())).getResponse().getStatus(), role);
        }
        MvcResult anon = perform(get(HISTORY));
        assertTrue(anon.getResponse().getStatus() == 302 && anon.getResponse().getRedirectedUrl().endsWith("/login"));
        ask("Doanh thu hôm nay?");
        assertEquals(403, perform(delete(HISTORY).session(session).with(user(admin).roles("ADMIN"))).getResponse().getStatus(), "thiếu CSRF");
        assertEquals(2, entries().size());
        assertTrue(perform(get(HISTORY).session(session).with(user(admin).roles("ADMIN"))).getResponse().getHeader("Cache-Control").contains("no-store"));
    }

    @Test
    void b04_dang_xuat_la_mat() throws Exception {
        ask("Doanh thu hôm nay?");
        perform(post("/logout").session(session).with(user(admin).roles("ADMIN")).with(csrf()));
        assertTrue(session.isInvalid());
        assertTrue(history(new MockHttpSession(), admin).path("entries").isEmpty());
    }

    // ───── xóa ─────

    @Test
    void c01_xoa_hoi_thoai_khong_dung_database() throws Exception {
        threeOrders();
        ask("Doanh thu hôm nay?");
        preview(Map.of());
        String before = jdbc.queryForList("SELECT * FROM orders ORDER BY id").toString() + jdbc.queryForList("SELECT id, stock, reserved_stock FROM product ORDER BY id");
        Statistics st = emf.unwrap(SessionFactory.class).getStatistics();
        boolean was = st.isStatisticsEnabled();
        st.setStatisticsEnabled(true);
        st.clear();
        send(delete(HISTORY), null, session, admin, 200);
        entries();
        long writes = st.getEntityInsertCount() + st.getEntityUpdateCount() + st.getEntityDeleteCount();
        st.setStatisticsEnabled(was);
        assertEquals(0, writes);
        assertEquals(before, jdbc.queryForList("SELECT * FROM orders ORDER BY id").toString() + jdbc.queryForList("SELECT id, stock, reserved_stock FROM product ORDER BY id"));
        assertTrue(entries().isEmpty());
        send(post(API + "analysis/system-report"), Map.of("reason", "DECLINED"), session, admin, 409);
        ask("Doanh thu hôm nay?");
        assertEquals(2, entries().size());
    }

    @Test
    void c02_xoa_khi_Gemini_dang_chay_thi_ket_qua_khong_song_lai() throws Exception {
        threeOrders();
        JsonNode p = preview(Map.of());
        arrived = new CountDownLatch(1);
        release = new CountDownLatch(1);
        CompletableFuture<JsonNode> running = CompletableFuture.supplyAsync(() -> { try { return run(p); } catch (Exception e) { throw new RuntimeException(e); } });
        assertTrue(arrived.await(10, TimeUnit.SECONDS));
        send(delete(HISTORY), null, session, admin, 200);
        assertTrue(history(session, admin).path("pending").isEmpty());
        release.countDown();
        running.get(15, TimeUnit.SECONDS);
        JsonNode h = history(session, admin);
        assertTrue(h.path("entries").isEmpty() && h.path("pending").isEmpty());
    }

    // ───── an toàn ─────

    @Test
    void d01_noi_dung_HTML_chi_la_chu() throws Exception {
        String bad = "<img src=x onerror=alert(1)></script><script>alert(2)</script> doanh thu hôm nay";
        ask(bad);
        MvcResult r = perform(get(HISTORY).session(session).with(user(admin).roles("ADMIN")));
        assertTrue(r.getResponse().getContentType().startsWith("application/json"));
        assertEquals(bad, entries().get(0).path("data").asText(), "trả về nguyên chữ trong JSON; giao diện hiển thị bằng textContent");
        String page = perform(get("/admin/assistant").session(session).with(user(admin).roles("ADMIN"))).getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(page.contains("onerror=alert"), "lịch sử không được nhúng vào HTML");
        for (String f : List.of("admin-assistant.js", "admin-analysis.js")) {
            String js = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/resources/static/js/" + f));
            for (String x : List.of("innerHTML", "outerHTML", "insertAdjacentHTML", "document.write", "localStorage", "sessionStorage", "eval(")) assertFalse(js.contains(x), f + " dùng " + x);
        }
    }

    @Test
    void d02_gioi_han_dung_luong() {
        ChatHistory h = ReflectionTestUtils.invokeMethod(ChatHistory.class, "of", new org.springframework.mock.web.MockHttpServletRequest(), "u");
        ChatHistory.Turn t = h.begin("q", "x");
        for (int i = 0; i < 200; i++) h.add(t, new ChatHistory.Entry(ChatHistory.Kind.USER, "t", "\"" + i + "\""), new ChatHistory.Entry(ChatHistory.Kind.ANSWER, "t", "{}"));
        assertTrue(h.view().entries().size() <= ChatHistory.MAX_ENTRIES && h.view().trimmed());
        assertEquals("\"199\"", h.view().entries().get(h.view().entries().size() - 2).data(), "giữ tin mới nhất");
        for (int i = 0; i < 30; i++) h.add(t, new ChatHistory.Entry(ChatHistory.Kind.USER, "t", "\"q\""), new ChatHistory.Entry(ChatHistory.Kind.REPORT, "t", "\"" + "x".repeat(60_000) + "\""));
        assertTrue(h.view().entries().stream().mapToLong(e -> e.data().length()).sum() <= ChatHistory.MAX_CHARS);
        assertEquals(ChatHistory.Kind.USER, h.view().entries().get(0).kind());
        assertThrows(UnsupportedOperationException.class, () -> h.view().entries().clear());
    }

    /** DevTools lưu phiên ra đĩa khi khởi động lại: báo cáo tài chính không được đi theo. */
    @Test
    void d03_khong_ghi_noi_dung_ra_dia() throws Exception {
        ChatHistory h = ReflectionTestUtils.invokeMethod(ChatHistory.class, "of", new org.springframework.mock.web.MockHttpServletRequest(), "u");
        h.add(h.begin("q", "x"), new ChatHistory.Entry(ChatHistory.Kind.USER, "t", "\"BIMATKINHDOANH\""));
        var out = new java.io.ByteArrayOutputStream();
        new java.io.ObjectOutputStream(out).writeObject(h);
        assertFalse(out.toString(StandardCharsets.ISO_8859_1).contains("BIMAT"));
        ChatHistory back = (ChatHistory) new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(out.toByteArray())).readObject();
        assertTrue(back.view().entries().isEmpty() && back.add(back.begin("q", "x"), new ChatHistory.Entry(ChatHistory.Kind.USER, "t", "\"a\"")));
    }
}
