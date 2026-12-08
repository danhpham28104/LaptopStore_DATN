package com.laptopstore.laptopstore.assistant;

import com.laptopstore.laptopstore.assistant.AssistantAnswer.Ai;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static com.laptopstore.laptopstore.assistant.AssistantIntent.*;

/**
 * [DEMO-5B] Trợ lý AI kinh doanh: câu hỏi → (luật tiếng Việt, không hiểu thì Gemini) → một ý định trong danh sách đóng → Java đọc số liệu → câu trả lời.
 * Không có giao dịch ghi nào; Gemini hỏng thì trợ lý vẫn trả lời mọi câu bộ luật hiểu được.
 */
@Service
public class AssistantService {

    public static final int MAX_QUESTION = 500;
    private static final int MAX_PER_MINUTE = 30;
    private static final Logger log = LoggerFactory.getLogger(AssistantService.class);

    /** Câu hỏi không hợp lệ (trống, quá dài). */
    public static class BadQuestionException extends RuntimeException { BadQuestionException(String m) { super(m); } }
    public static class TooManyQuestionsException extends RuntimeException { TooManyQuestionsException() { super("Bạn hỏi hơi nhanh. Vui lòng đợi một lát rồi hỏi tiếp."); } }

    public record AiStatus(boolean configured, String model, String lastResult, String label) {}

    /** Những câu hỏi có thể "hỏi nối" chỉ bằng cách đổi thời gian: "còn tháng trước thì sao?". */
    private static final Set<AssistantIntent> FOLLOW_UP = EnumSet.of(REVENUE, REVENUE_COMPARE, TOP_PRODUCTS, PROFIT, ORDERS, BUSINESS_SUMMARY);

    private final AssistantDataService data;
    private final GeminiIntentClient gemini;
    private final Map<String, Deque<Long>> asked = new ConcurrentHashMap<>();

    public AssistantService(AssistantDataService data, GeminiIntentClient gemini) {
        this.data = data;
        this.gemini = gemini;
    }

    public AiStatus aiStatus() {
        GeminiIntentClient.Status last = gemini.lastStatus();
        return new AiStatus(gemini.configured(), gemini.configured() ? gemini.model() : null, last == null ? null : last.name(),
                !gemini.configured() ? "Chế độ ngoại tuyến (chưa cấu hình Gemini)" : last == null ? "Gemini đã cấu hình, chưa gọi lần nào"
                        : last == GeminiIntentClient.Status.USED ? "Gemini hoạt động (" + gemini.model() + ")" : "Gemini không phản hồi – đang dùng bộ luật nội bộ");
    }

    public List<String> starters() { return AssistantDataService.STARTERS; }

    /** @param previousIntent ý định của câu trước (do trình duyệt gửi lại), chỉ dùng để hiểu câu hỏi nối */
    public AssistantAnswer ask(String question, String previousIntent, String user) {
        String q = question == null ? "" : question.strip();
        if (q.isEmpty()) throw new BadQuestionException("Vui lòng nhập câu hỏi.");
        if (q.length() > MAX_QUESTION) throw new BadQuestionException("Câu hỏi tối đa " + MAX_QUESTION + " ký tự.");
        limit(user);

        long start = System.nanoTime();
        LocalDate today = LocalDate.now();
        QuestionParser.Parsed p = QuestionParser.parse(q, today);
        AssistantIntent intent = p.intent();
        Period period = p.periods().isEmpty() ? null : p.periods().get(0), second = p.periods().size() > 1 ? p.periods().get(1) : null;
        Integer limit = p.limit();
        String by = intent == UNKNOWN ? "NONE" : "RULES";
        Ai ai = new Ai("NOT_NEEDED", null);

        if (intent == UNKNOWN && (period != null || p.future())) {
            AssistantIntent prev = followUp(previousIntent);
            if (prev != null) {
                intent = prev;
                by = "RULES";
            }
        }
        if (intent == UNKNOWN) {
            GeminiIntentClient.Result r = gemini.classify(q);
            ai = new Ai(r.status().name(), r.message());
            if (r.status() == GeminiIntentClient.Status.USED) {
                intent = r.intent();
                by = "GEMINI";
                if (period == null) period = named(r.period(), r.days(), today);
                if (limit == null) limit = r.limit();
            }
        }
        boolean open = intent == ANALYSIS || intent == STRATEGY;
        if (open && (period == null || period.to().isBefore(today.minusDays(62)))) period = Period.lastDays(today, 30); // "kế hoạch tháng 1" nói về tương lai: căn cứ là 30 ngày gần nhất
        AssistantAnswer a = compose(intent, period, second, limit, q, p.future() && period == null, ai, today).with(by, ai);
        log.info("[Assistant] user={} intent={} by={} ai={} {}ms", user, intent, by, ai.status(), (System.nanoTime() - start) / 1_000_000); // không ghi câu hỏi và số liệu
        return a;
    }

    private AssistantAnswer compose(AssistantIntent intent, Period period, Period second, Integer limit, String q, boolean future, Ai ai, LocalDate today) {
        return switch (intent) {
            case HELP -> text(intent, "Xin chào! Tôi trả lời các câu hỏi về doanh thu, sản phẩm bán chạy, lợi nhuận, tồn kho, đơn hàng, đối soát và khuyến mãi của cửa hàng. Bạn thử một câu dưới đây nhé.");
            case REFUSE_WRITE -> text(intent, "Tôi chỉ đọc và tổng hợp số liệu, không tạo, sửa hay xóa dữ liệu và không chạy lệnh SQL. Bạn hãy thao tác trên trang quản trị tương ứng.");
            case REFUSE_PRIVATE -> text(intent, "Tôi không cung cấp thông tin cá nhân của khách hàng, mật khẩu hay khóa bảo mật. Tôi có thể giúp với số liệu tổng hợp của cửa hàng.");
            case REFUSE_FORECAST -> text(intent, "Tôi chưa dự báo được tương lai vì hệ thống chưa có mô hình dự báo đã kiểm chứng. Tôi có thể cho bạn xem số liệu đã có để tự đánh giá.");
            case UNKNOWN -> text(intent, future ? "Khoảng thời gian bạn hỏi chưa tới nên chưa có số liệu."
                    : "Tôi chưa hiểu câu hỏi này." + switch (ai.status()) {
                case "OFF" -> " Trợ lý đang chạy ngoại tuyến (chưa kết nối Gemini) nên chỉ hiểu các nhóm câu hỏi như bên dưới.";
                case "FAILED" -> " Gemini hiện không phản hồi nên tôi chỉ hiểu các nhóm câu hỏi như bên dưới.";
                default -> " Bạn thử hỏi theo các mẫu bên dưới nhé.";
            });
            case VOUCHERS, VOUCHER_STRATEGY -> data.answer(new AssistantDataService.Query(intent, period, second, limit, q), today); // "voucher hết hạn 31/12" hỏi về hạn dùng, không phải số liệu tương lai
            default -> future ? text(intent, "Khoảng thời gian bạn hỏi chưa tới nên chưa có số liệu.")
                    : data.answer(new AssistantDataService.Query(intent, period, second, limit, q), today);
        };
    }

    private static AssistantAnswer text(AssistantIntent intent, String t) {
        return new AssistantDataService.Draft(intent, null, null).say(t).suggest(AssistantDataService.STARTERS.toArray(String[]::new)).build();
    }

    private static AssistantIntent followUp(String previous) {
        return FOLLOW_UP.stream().filter(i -> i.name().equals(previous)).findFirst().orElse(null);
    }

    private static Period named(String name, Integer days, LocalDate today) {
        return switch (name == null ? "NONE" : name) {
            case "TODAY" -> Period.day(today, "Hôm nay");
            case "YESTERDAY" -> Period.day(today.minusDays(1), "Hôm qua");
            case "THIS_WEEK" -> Period.week(today, today, "Tuần này");
            case "LAST_WEEK" -> Period.week(today.minusWeeks(1), today, "Tuần trước");
            case "THIS_MONTH" -> Period.month(today, today);
            case "LAST_MONTH" -> Period.month(today.minusMonths(1), today);
            case "THIS_YEAR" -> new Period(today.withDayOfYear(1), today, Period.Kind.YEAR, "Năm nay");
            case "LAST_N_DAYS" -> days == null ? null : Period.lastDays(today, days);
            default -> null;
        };
    }

    private void limit(String user) {
        long now = System.currentTimeMillis();
        Deque<Long> times = asked.computeIfAbsent(user, k -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && now - times.peekFirst() > 60_000) times.pollFirst();
            if (times.size() >= MAX_PER_MINUTE) throw new TooManyQuestionsException();
            times.addLast(now);
        }
    }
}
