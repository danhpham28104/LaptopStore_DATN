package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.assistant.AssistantAnswer;
import com.laptopstore.laptopstore.assistant.AnalysisReport;
import com.laptopstore.laptopstore.assistant.AssistantService;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.Map;

/** [DEMO-5B] API của trợ lý kinh doanh. Chỉ ADMIN; hỏi cần CSRF (header {@code X-CSRF-TOKEN}). Không có thao tác ghi nào. */
@RestController
@RequestMapping(value = "/admin/api/assistant", produces = MediaType.APPLICATION_JSON_VALUE)
@PreAuthorize("hasRole('ADMIN')")
public class AdminAssistantApiController {

    private static final Logger log = LoggerFactory.getLogger(AdminAssistantApiController.class);

    public record AskRequest(String question, String previousIntent) {}

    /** @param consent chỉ {@code true} (kiểu boolean) mới là đồng ý */
    public record RunRequest(String token, Boolean consent) {}

    private final AssistantService assistant;
    private final BusinessAnalysisService analysis;

    public AdminAssistantApiController(AssistantService assistant, BusinessAnalysisService analysis) {
        this.assistant = assistant;
        this.analysis = analysis;
    }

    @PostMapping(value = "/ask", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AssistantAnswer ask(@RequestBody AskRequest body, Principal principal) {
        return assistant.ask(body.question(), body.previousIntent(), principal.getName());
    }

    /** [5B+] Bước 1: xem trước số liệu và ĐÚNG những gì sẽ gửi cho Gemini. Không gửi gì ra ngoài. */
    @PostMapping(value = "/analysis/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    public BusinessAnalysisService.Preview preview(@RequestBody BusinessAnalysisService.PreviewRequest body, Principal principal) {
        return analysis.preview(body, principal.getName());
    }

    /** [5B+] Bước 2: Admin đồng ý thì mới gửi, và chỉ gửi đúng khối dữ liệu đã xem trước. */
    @PostMapping(value = "/analysis/run", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AnalysisReport run(@RequestBody RunRequest body, Principal principal) {
        return analysis.run(body.token(), Boolean.TRUE.equals(body.consent()), principal.getName());
    }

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
