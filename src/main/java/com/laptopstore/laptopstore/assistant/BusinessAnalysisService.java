package com.laptopstore.laptopstore.assistant;

import com.laptopstore.laptopstore.assistant.AssistantAnswer.PeriodView;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Metric;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * [DEMO-5B+] Phân tích kinh doanh bằng Gemini, hai bước: {@link #preview} tính số liệu và cho Admin thấy đúng những gì sẽ gửi; {@link #run} chỉ gửi khi Admin
 * đồng ý cho CHÍNH lần đó. Khối dữ liệu được giữ ở máy chủ theo vé dùng một lần, trình duyệt không sửa được. Không lưu gì vào database.
 */
@Service
public class BusinessAnalysisService {

    static final int MAX_RUNS_PER_HOUR = 10, MAX_PREVIEWS_PER_MINUTE = 15, MAX_ATTEMPTS = 3;
    static final long TICKET_MS = 10 * 60_000L;
    private static final int MAX_DAYS = 366;
    private static final Logger log = LoggerFactory.getLogger(BusinessAnalysisService.class);
    private static final List<String> KPI = List.of("revenue.current", "revenue.orders", "revenue.average", "profit.gross", "profit.margin", "orders.total", "orders.waiting", "orders.reconciliation",
            "stock.available", "stock.out", "stock.low", "promo.active");

    public static class AnalysisException extends RuntimeException {
        public final int status;
        public final String code;
        AnalysisException(int status, String code, String message) { super(message); this.status = status; this.code = code; }
    }

    /**
     * @param period  THIS_MONTH | LAST_7 | LAST_30 | LAST_MONTH | THIS_QUARTER | CUSTOM (kèm from, to)
     * @param replace chỉ dùng cho lịch sử: đây là lần đổi kỳ của bản xem trước vừa hiện
     */
    public record PreviewRequest(String mode, String period, String from, String to, String question, Boolean replace) {}

    /**
     * @param token    vé để gửi; {@code null} = không gửi được (chưa cấu hình Gemini hoặc chưa đủ dữ liệu)
     * @param reason   vì sao không gửi được
     * @param sending  từng dòng sẽ gửi
     * @param payload  nguyên văn khối dữ liệu sẽ gửi
     * @param report   báo cáo do Java lập, luôn có
     */
    public record Preview(String token, String reason, String mode, String modeLabel, PeriodView period, boolean geminiConfigured, String model, int expiresInSeconds,
                          List<AssistantAnswer.Metric> kpi, List<BusinessAnalysisPrivacyFilter.Line> sending, String payload, List<String> withheld, List<String> limits, AssistantAnswer report) {}

    private static final class Ticket {
        final String user, mode;
        final BusinessAnalysisSnapshot snapshot;
        final BusinessAnalysisPrivacyFilter.Outbound out;
        final long expires = System.currentTimeMillis() + TICKET_MS;
        int attempts;
        boolean running;

        Ticket(String user, String mode, BusinessAnalysisSnapshot snapshot, BusinessAnalysisPrivacyFilter.Outbound out) {
            this.user = user;
            this.mode = mode;
            this.snapshot = snapshot;
            this.out = out;
        }
    }

    private final BusinessSnapshotService snapshots;
    private final BusinessAnalysisPrivacyFilter privacy;
    private final AnalysisGeminiClient gemini;
    private final AssistantDataService data;
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> runs = new ConcurrentHashMap<>(), previews = new ConcurrentHashMap<>();

    public BusinessAnalysisService(BusinessSnapshotService snapshots, BusinessAnalysisPrivacyFilter privacy, AnalysisGeminiClient gemini, AssistantDataService data) {
        this.snapshots = snapshots;
        this.privacy = privacy;
        this.gemini = gemini;
        this.data = data;
    }

    /** Bước 1. KHÔNG gửi gì ra ngoài. */
    public Preview preview(PreviewRequest q, String user) {
        LocalDate today = LocalDate.now();
        AssistantIntent mode = "ANALYSIS".equals(q.mode()) ? AssistantIntent.ANALYSIS : "STRATEGY".equals(q.mode()) ? AssistantIntent.STRATEGY : null;
        if (mode == null) throw new AnalysisException(400, "BAD_REQUEST", "Loại phân tích không hợp lệ.");
        String question = q.question() == null ? "" : q.question().strip();
        if (question.length() > AssistantService.MAX_QUESTION) throw new AnalysisException(400, "BAD_REQUEST", "Câu hỏi tối đa " + AssistantService.MAX_QUESTION + " ký tự.");
        Period p = period(q, today);
        limit(previews, user, MAX_PREVIEWS_PER_MINUTE, 60_000, "Bạn thao tác hơi nhanh. Vui lòng đợi một lát.");

        BusinessAnalysisSnapshot s = snapshots.build(p, today);
        List<AssistantAnswer.Metric> kpi = KPI.stream().map(s.metrics()::get).filter(Objects::nonNull).map(m -> new AssistantAnswer.Metric(m.id(), m.label(), m.value(), m.unit(), m.display())).toList();
        AssistantAnswer report = data.answer(new AssistantDataService.Query(AssistantIntent.BUSINESS_SUMMARY, p, null, null, ""), today).with("RULES", new AssistantAnswer.Ai("NOT_NEEDED", null));

        String reason = !gemini.configured() ? "Chưa cấu hình khóa Gemini nên chỉ xem được báo cáo do hệ thống lập." : enough(s) ? null
                : "Khoảng thời gian này chưa có đủ đơn để phân tích (cần ít nhất " + BusinessAnalysisPrivacyFilter.MIN_GROUP + " đơn tính doanh thu). Hãy chọn khoảng dài hơn.";
        String token = null;
        BusinessAnalysisPrivacyFilter.Outbound out = null;
        if (reason == null) {
            try {
                out = privacy.prepare(s, mode.name(), question);
                token = UUID.randomUUID().toString();
                long now = System.currentTimeMillis();
                tickets.values().removeIf(t -> t.expires < now || (t.user.equals(user) && !t.running)); // mỗi Admin chỉ có một vé
                tickets.put(token, new Ticket(user, mode.name(), s, out));
            } catch (BusinessAnalysisPrivacyFilter.BlockedException e) {
                token = null;
                reason = e.getMessage();
            }
        }
        return new Preview(token, reason, mode.name(), mode.label(), view(p), gemini.configured(), gemini.configured() ? gemini.model() : null, (int) (TICKET_MS / 1000), kpi,
                out == null ? List.of() : out.lines(), out == null ? null : out.json(), out == null ? List.of() : out.withheld(), s.limits(), report);
    }

    /** Bước 2. Không đồng ý, vé sai, vé của người khác hoặc hết hạn: không có gì rời khỏi hệ thống. */
    public AnalysisReport run(String token, boolean consent, String user) {
        if (!consent) throw new AnalysisException(403, "CONSENT_REQUIRED", "Bạn chưa đồng ý gửi số liệu cho Gemini nên hệ thống không gửi.");
        Ticket t = token == null ? null : tickets.get(token);
        if (t == null || !t.user.equals(user) || t.expires < System.currentTimeMillis()) throw new AnalysisException(409, "TICKET_INVALID", "Bản xem trước đã hết hạn. Vui lòng xem lại số liệu rồi đồng ý lại.");
        synchronized (t) {
            if (t.running) throw new AnalysisException(409, "RUNNING", "Yêu cầu này đang được Gemini xử lý.");
            if (tickets.get(token) != t || t.attempts >= MAX_ATTEMPTS) throw new AnalysisException(409, "TICKET_INVALID", "Vui lòng xem lại số liệu rồi đồng ý lại.");
            if (!gemini.configured()) return report(t, "GEMINI_OFF", "Chưa cấu hình khóa Gemini. Không có phân tích nào được thực hiện.", false, null);
            limit(runs, user, MAX_RUNS_PER_HOUR, 3_600_000, "Đã đạt giới hạn " + MAX_RUNS_PER_HOUR + " lần phân tích mỗi giờ.");
            t.running = true;
            t.attempts++;
        }
        long start = System.nanoTime();
        AnalysisReport r = null;
        try {
            r = analyze(t);
            return r;
        } finally {
            synchronized (t) {
                t.running = false;
                if (r != null && r.status().equals("DONE")) tickets.remove(token, t);
            }
            log.info("[Analysis] user={} mode={} status={} rejected={} {}ms", user, t.mode, r == null ? "ERROR" : r.status(), r == null ? "" : r.rejectedBy(), (System.nanoTime() - start) / 1_000_000); // không ghi nội dung gửi/nhận
        }
    }

    private AnalysisReport analyze(Ticket t) {
        String focus = t.mode.equals("STRATEGY") ? "Hãy đề xuất chiến lược và kế hoạch hành động cho THÁNG TỚI: đánh giá hiện tại ngắn gọn, điểm cần cải thiện, hướng đi (section STRATEGY), kế hoạch theo tuần, kịch bản."
                : "Hãy phân tích tình hình kinh doanh: điều gì đang tốt, điểm yếu, rủi ro, cơ hội và việc cần làm. Nếu có adminQuestion, tập trung trả lời câu đó.";
        String error = null;
        Map<String, Integer> rejected = Map.of();
        for (int i = 0; i < 2; i++) { // sai khuôn thì tự thử lại đúng một lần; lỗi mạng/hạn mức thì để Admin quyết định
            AnalysisGeminiClient.Reply a = gemini.analyze(t.out.json(), focus, i == 0);
            if (!a.ok()) {
                error = a.error();
                if (a.retryFormat()) continue;
                break;
            }
            AnalysisValidator.Checked c = new AnalysisValidator(t.snapshot, t.out.ids()).check(a.json());
            rejected = c.rejectedBy();
            if (c.usable()) return report(t, "DONE", null, false, c);
            error = "Nội dung Gemini trả về không qua được bước kiểm tra số liệu nên không hiển thị.";
        }
        AnalysisReport r = report(t, "GEMINI_FAILED", error, t.attempts < MAX_ATTEMPTS, null);
        return new AnalysisReport(r.status(), r.message(), r.retryable(), r.mode(), r.modeLabel(), r.period(), r.model(), r.asOf(), r.sections(), r.now(), r.plan(), r.scenarios(), r.limits(), r.caveats(), rejected.values().stream().mapToInt(Integer::intValue).sum(), rejected, r.dashboard());
    }

    private AnalysisReport report(Ticket t, String status, String message, boolean retryable, AnalysisValidator.Checked c) {
        Period p = t.snapshot.period();
        return new AnalysisReport(status, message, retryable, t.mode, AssistantIntent.valueOf(t.mode).label(), view(p), gemini.model(), LocalDateTime.now().withNano(0),
                c == null ? List.of() : c.sections(), c == null ? List.of() : c.now(), c == null ? List.of() : c.plan(), c == null ? List.of() : c.scenarios(), t.snapshot.limits(),
                c == null ? List.of() : c.caveats(), c == null ? 0 : c.rejected(), c == null ? Map.of() : c.rejectedBy(), "/admin?startDate=" + p.from() + "&endDate=" + p.to());
    }

    private static boolean enough(BusinessAnalysisSnapshot s) {
        Metric m = s.metrics().get("revenue.orders");
        return m != null && m.value().longValue() >= BusinessAnalysisPrivacyFilter.MIN_GROUP;
    }

    private static PeriodView view(Period p) { return new PeriodView(p.from().toString(), p.to().toString(), p.label(), p.text()); }

    private static Period period(PreviewRequest q, LocalDate today) {
        switch (q.period() == null ? "LAST_30" : q.period()) {
            case "THIS_MONTH": return Period.month(today, today);
            case "LAST_MONTH": return Period.month(today.minusMonths(1), today);
            case "LAST_7": return Period.lastDays(today, 7);
            case "LAST_30": return Period.lastDays(today, 30);
            case "THIS_QUARTER": return new Period(LocalDate.of(today.getYear(), (today.getMonthValue() - 1) / 3 * 3 + 1, 1), today, Period.Kind.QUARTER, "Quý này");
            case "CUSTOM":
                try {
                    LocalDate a = LocalDate.parse(q.from()), b = LocalDate.parse(q.to());
                    if (!a.isAfter(b) && !b.isAfter(today) && a.plusDays(MAX_DAYS).isAfter(b)) return new Period(a, b, Period.Kind.CUSTOM, "Khoảng đã chọn");
                } catch (DateTimeParseException | NullPointerException ignored) { /* báo lỗi chung bên dưới */ }
                throw new AnalysisException(400, "BAD_REQUEST", "Khoảng thời gian không hợp lệ (tối đa một năm, không quá hôm nay).");
            default: throw new AnalysisException(400, "BAD_REQUEST", "Khoảng thời gian không hợp lệ.");
        }
    }

    private static void limit(Map<String, Deque<Long>> book, String user, int max, long windowMs, String message) {
        long now = System.currentTimeMillis();
        Deque<Long> times = book.computeIfAbsent(user, k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() > windowMs) times.pollFirst();
            if (times.size() >= max) throw new AnalysisException(429, "TOO_MANY", message);
            times.addLast(now);
        }
    }
}
