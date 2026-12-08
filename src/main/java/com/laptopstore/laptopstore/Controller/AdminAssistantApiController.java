package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.assistant.AssistantAnswer;
import com.laptopstore.laptopstore.assistant.AnalysisReport;
import com.laptopstore.laptopstore.assistant.AssistantService;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisService;
import com.laptopstore.laptopstore.assistant.ChatHistory;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** [DEMO-5B] API của trợ lý kinh doanh. Chỉ ADMIN; hỏi cần CSRF (header {@code X-CSRF-TOKEN}). Không ghi database; hội thoại nằm trong phiên đăng nhập. */
@RestController
@RequestMapping(value = "/admin/api/assistant", produces = MediaType.APPLICATION_JSON_VALUE)
@PreAuthorize("hasRole('ADMIN')")
public class AdminAssistantApiController {

    private static final Logger log = LoggerFactory.getLogger(AdminAssistantApiController.class);

    public record AskRequest(String question, String previousIntent) {}

    /** @param consent chỉ {@code true} (kiểu boolean) mới là đồng ý */
    public record RunRequest(String token, Boolean consent) {}

    /** @param reason DECLINED | FAILED | UNAVAILABLE */
    public record SystemReportRequest(String reason) {}

    /** [Lịch sử] Phần của bản xem trước được giữ lại: số liệu và quyết định, KHÔNG có vé và khối dữ liệu gửi đi. */
    record PreviewNote(String mode, String modeLabel, AssistantAnswer.PeriodView period, List<AssistantAnswer.Metric> kpi, List<String> limits, String state, String reason) {}

    private static final String LEAD = " Báo cáo dưới đây do hệ thống lập, không có phân tích của AI.\n\n";

    private final AssistantService assistant;
    private final BusinessAnalysisService analysis;
    private final ObjectMapper json;

    public AdminAssistantApiController(AssistantService assistant, BusinessAnalysisService analysis, ObjectMapper json) {
        this.assistant = assistant;
        this.analysis = analysis;
        this.json = json;
    }

    // ───────── lịch sử hội thoại của phiên đăng nhập ─────────

    /** Chỉ đọc lại nội dung đã có: không gọi Gemini, không tính lại số liệu. */
    @GetMapping("/history")
    public ChatHistory.View history(HttpServletRequest request, Principal principal) {
        return ChatHistory.of(request, principal.getName()).view();
    }

    /** Xóa hội thoại của chính phiên này; không đụng database. */
    @DeleteMapping("/history")
    public Map<String, Object> clearHistory(HttpServletRequest request, Principal principal) {
        ChatHistory.of(request, principal.getName()).clear();
        return Map.of("success", true);
    }

    private ChatHistory.Entry entry(ChatHistory.Kind kind, String at, Object data) {
        try {
            return new ChatHistory.Entry(kind, at, json.writeValueAsString(data));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Không ghi được lịch sử hội thoại", e);
        }
    }
    private ChatHistory.Entry entry(ChatHistory.Kind kind, Object data) { return entry(kind, Instant.now().toString(), data); }

    @PostMapping(value = "/ask", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AssistantAnswer ask(@RequestBody AskRequest body, Principal principal, HttpServletRequest request) {
        ChatHistory h = ChatHistory.of(request, principal.getName());
        ChatHistory.Turn t = h.begin(body.question(), "Đang đọc số liệu…");
        try {
            AssistantAnswer a = assistant.ask(body.question(), body.previousIntent(), principal.getName());
            h.add(t, entry(ChatHistory.Kind.USER, t.since(), body.question().strip()), entry(ChatHistory.Kind.ANSWER, a));
            return a;
        } finally {
            h.end(t);
        }
    }

    /** [5B+] Bước 1: xem trước số liệu và ĐÚNG những gì sẽ gửi cho Gemini. Không gửi gì ra ngoài. */
    @PostMapping(value = "/analysis/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    public BusinessAnalysisService.Preview preview(@RequestBody BusinessAnalysisService.PreviewRequest body, Principal principal, HttpServletRequest request) {
        ChatHistory h = ChatHistory.of(request, principal.getName());
        boolean replace = Boolean.TRUE.equals(body.replace()), button = !replace && (body.question() == null || body.question().isBlank()); // câu gõ tay đã nằm trong lịch sử từ /ask
        String label = "STRATEGY".equals(body.mode()) ? "Đề xuất chiến lược tháng tới" : "Phân tích kinh doanh bằng Gemini";
        ChatHistory.Turn t = h.begin(button ? label : null, "Đang tổng hợp số liệu…");
        try {
            BusinessAnalysisService.Preview p = analysis.preview(body, principal.getName());
            if (button) h.add(t, entry(ChatHistory.Kind.USER, t.since(), label));
            h.addPreview(t, entry(ChatHistory.Kind.PREVIEW, new PreviewNote(p.mode(), p.modeLabel(), p.period(), p.kpi(), p.limits(), p.token() == null ? "UNAVAILABLE" : "WAITING", p.reason())), p.report(), replace);
            return p;
        } finally {
            h.end(t);
        }
    }

    /** [5B+] Bước 2: Admin đồng ý thì mới gửi, và chỉ gửi đúng khối dữ liệu đã xem trước. */
    @PostMapping(value = "/analysis/run", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AnalysisReport run(@RequestBody RunRequest body, Principal principal, HttpServletRequest request) {
        ChatHistory h = ChatHistory.of(request, principal.getName());
        ChatHistory.Turn t = h.begin(null, "Gemini đang phân tích…");
        try {
            AnalysisReport r = analysis.run(body.token(), Boolean.TRUE.equals(body.consent()), principal.getName());
            if (!"GEMINI_OFF".equals(r.status())) h.decidePreview(t, "SENT");
            h.add(t, "DONE".equals(r.status()) ? entry(ChatHistory.Kind.REPORT, r) : entry(ChatHistory.Kind.NOTICE, "Gemini chưa phân tích được: " + r.message() + " Không có nhận định AI nào được tạo."));
            return r;
        } finally {
            h.end(t);
        }
    }

    /** [5B+] Admin chọn xem báo cáo do hệ thống lập thay cho Gemini: chính báo cáo đã tính lúc xem trước, không gửi gì ra ngoài. */
    @PostMapping(value = "/analysis/system-report", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> systemReport(@RequestBody SystemReportRequest body, Principal principal, HttpServletRequest request) {
        ChatHistory h = ChatHistory.of(request, principal.getName());
        AssistantAnswer report = h.previewReport();
        String why = switch (body.reason() == null ? "" : body.reason()) {
            case "DECLINED" -> "Đã chọn không gửi cho Gemini.";
            case "FAILED" -> "Gemini chưa phân tích được.";
            case "UNAVAILABLE" -> "Chưa dùng được Gemini cho lần này.";
            default -> null;
        };
        if (why == null) return error(HttpStatus.BAD_REQUEST, "Yêu cầu không hợp lệ.");
        if (report == null) return error(HttpStatus.CONFLICT, "Chưa có bản xem trước nào.");
        ChatHistory.Turn t = h.begin(null, "Đang lập báo cáo…");
        try {
            AssistantAnswer a = report.withLead(why + LEAD);
            if ("DECLINED".equals(body.reason())) h.decidePreview(t, "DECLINED");
            h.add(t, entry(ChatHistory.Kind.ANSWER, a));
            return ResponseEntity.ok(a);
        } finally {
            h.end(t);
        }
    }

    /** Admin chuyển trang khi Gemini chưa trả lời xong: chuyện bình thường, kết quả đã nằm trong lịch sử. Không phải lỗi 500. */
    @ExceptionHandler(org.springframework.web.context.request.async.AsyncRequestNotUsableException.class)
    public void browserLeft() { log.debug("[Assistant] Trình duyệt rời trang trước khi nhận kết quả"); }

    @ExceptionHandler(BusinessAnalysisService.AnalysisException.class)
    public ResponseEntity<Map<String, Object>> analysisError(BusinessAnalysisService.AnalysisException e) {
        HttpStatus s = HttpStatus.valueOf(e.status);
        return ResponseEntity.status(s).contentType(MediaType.APPLICATION_JSON).body(Map.of("success", false, "status", e.status, "code", e.code, "message", e.getMessage()));
    }

    @GetMapping("/status")
    public AssistantService.AiStatus status() {
        return assistant.aiStatus();
    }

    @GetMapping("/suggestions")
    public Map<String, Object> suggestions() {
        return Map.of("suggestions", assistant.starters());
    }

    @ExceptionHandler(AssistantService.BadQuestionException.class)
    public ResponseEntity<Map<String, Object>> badQuestion(AssistantService.BadQuestionException e) { return error(HttpStatus.BAD_REQUEST, e.getMessage()); }

    @ExceptionHandler(AssistantService.TooManyQuestionsException.class)
    public ResponseEntity<Map<String, Object>> tooMany(AssistantService.TooManyQuestionsException e) { return error(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()); }

    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    public ResponseEntity<Map<String, Object>> dataError(org.springframework.dao.DataAccessException e) {
        log.error("[Assistant] Lỗi đọc số liệu", e);
        return error(HttpStatus.SERVICE_UNAVAILABLE, "Chưa đọc được số liệu. Vui lòng thử lại sau.");
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus s, String message) {
        return ResponseEntity.status(s).contentType(MediaType.APPLICATION_JSON).body(Map.of("success", false, "status", s.value(), "message", message));
    }
}
