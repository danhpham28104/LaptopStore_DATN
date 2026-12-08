package com.laptopstore.laptopstore.assistant;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** [DEMO-5B] Gemini hỏng kiểu nào thì trợ lý cũng chỉ "không hiểu", không bao giờ lỗi hay treo. Dùng máy chủ Gemini GIẢ trên chính máy này. */
@ExtendWith(OutputCaptureExtension.class)
class GeminiIntentClientTest {

    private static final String KEY = "khoa-gia-chi-dung-trong-test";

    private HttpServer server;
    private volatile int status = 200;
    private volatile String reply = "";
    private volatile long delayMs;
    private volatile String lastBody, lastKey, lastPath;
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", x -> {
            calls.incrementAndGet();
            lastBody = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastKey = x.getRequestHeaders().getFirst("x-goog-api-key");
            lastPath = x.getRequestURI().toString();
            try { Thread.sleep(delayMs); } catch (InterruptedException ignored) { }
            byte[] b = reply.getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
            x.getResponseBody().write(b);
            x.close();
        });
        server.start();
    }

    @AfterEach
    void stop() { server.stop(0); }

    private GeminiIntentClient client(String key) {
        return new GeminiIntentClient(true, key, "gemini-test", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta", 600, 60_000);
    }

    private static String gemini(String text) { return "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"" + text.replace("\"", "\\\"") + "\"}]}}]}"; }

    @Test
    void tra_loi_dung_thi_dung_duoc() {
        reply = gemini("{\"intent\":\"TOP_PRODUCTS\",\"period\":\"LAST_N_DAYS\",\"days\":14,\"limit\":3}");
        GeminiIntentClient c = client(KEY);
        GeminiIntentClient.Result r = c.classify("máy nào hút khách");
        assertEquals(new GeminiIntentClient.Result(GeminiIntentClient.Status.USED, AssistantIntent.TOP_PRODUCTS, "LAST_N_DAYS", 14, 3, null), r);
        assertEquals(KEY, lastKey);
        assertEquals("/v1beta/models/gemini-test:generateContent", lastPath, "khóa không được nằm trên URL");
        assertEquals(GeminiIntentClient.Status.USED, c.lastStatus());
    }

    @Test
    void khong_co_khoa_thi_khong_goi_ra_ngoai() {
        for (String k : new String[]{"", "   ", null}) assertEquals(GeminiIntentClient.Status.OFF, client(k).classify("x").status());
        assertEquals(0, calls.get());
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 429, 500, 503})
    void loi_http(int code, CapturedOutput out) {
        status = code;
        reply = "{\"error\":{\"message\":\"API key " + KEY + " not valid\"}}";
        GeminiIntentClient.Result r = client(KEY).classify("x");
        assertEquals(GeminiIntentClient.Status.FAILED, r.status());
        assertFalse(r.message().contains(KEY) || out.getAll().contains(KEY), "không lộ khóa");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "null", "[]", "{}", "{\"candidates\":[]}", "<html>"})
    void tra_ve_rac(String raw) {
        reply = raw;
        assertEquals(GeminiIntentClient.Status.FAILED, client(KEY).classify("x").status());
    }

    /** Dù Gemini bị dụ, kết quả xấu nhất vẫn chỉ là "không hiểu". */
    @ParameterizedTest
    @ValueSource(strings = {"{\"intent\":\"DELETE_ALL\"}", "{\"intent\":\"REFUSE_WRITE\"}", "{\"intent\":\"UNKNOWN\"}", "{\"intent\":\"revenue\"}", "{\"intent\":\"SELECT * FROM users\"}", "Doanh thu là 999 tỷ", "{\"sql\":\"DROP TABLE orders\"}"})
    void chi_nhan_danh_sach_trang(String text) {
        reply = gemini(text);
        assertNull(client(KEY).classify("x").intent());
    }

    @Test
    void tham_so_la_bi_bo() {
        reply = gemini("{\"intent\":\"REVENUE\",\"period\":\"1=1\",\"days\":999999,\"limit\":-5}");
        assertEquals(new GeminiIntentClient.Result(GeminiIntentClient.Status.USED, AssistantIntent.REVENUE, "NONE", null, null, null), client(KEY).classify("x"));
    }

    @Test
    void qua_gio_thi_bo_va_khong_goi_lai_ngay() {
        delayMs = 3000;
        GeminiIntentClient c = client(KEY);
        long t = System.nanoTime();
        assertEquals(GeminiIntentClient.Status.FAILED, c.classify("x").status());
        assertTrue((System.nanoTime() - t) / 1_000_000 < 2500, "không chờ lâu hơn thời gian cho phép");
        t = System.nanoTime();
        for (int i = 0; i < 5; i++) assertEquals(GeminiIntentClient.Status.FAILED, c.classify("x").status());
        assertTrue((System.nanoTime() - t) / 1_000_000 < 300);
        assertEquals(1, calls.get());
    }

    @Test
    void khong_co_mang() {
        GeminiIntentClient c = client(KEY);
        server.stop(0);
        assertEquals(GeminiIntentClient.Status.FAILED, c.classify("x").status());
    }

    @Test
    void che_thong_tin_ca_nhan_truoc_khi_gui() {
        reply = gemini("{\"intent\":\"HELP\",\"period\":\"NONE\"}");
        client(KEY).classify("đơn DH20261208-1234 của 0987654321, +84 987 654 321, a.b@c.vn top 5 30 ngày");
        for (String s : new String[]{"DH20261208", "0987654321", "987 654", "a.b@c.vn"}) assertFalse(lastBody.contains(s), s);
        assertTrue(lastBody.contains("top 5 30 ng"), lastBody);
    }
}
