package com.laptopstore.laptopstore.Controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.AiChatHistoryService;
import com.laptopstore.laptopstore.Service.AiChatMemoryService;
import com.laptopstore.laptopstore.Service.AnalyticsEventService;
import com.laptopstore.laptopstore.Service.RagGroundingService;
import com.laptopstore.laptopstore.Service.RagIntegrationService;
import com.laptopstore.laptopstore.Service.UserService;
import com.laptopstore.laptopstore.dto.ChatHistoryItemDto;
import com.laptopstore.laptopstore.dto.ChatRequestDto;
import com.laptopstore.laptopstore.dto.ChatResponseDto;
import com.laptopstore.laptopstore.entity.AiChatHistory;
import com.laptopstore.laptopstore.entity.User;
import com.laptopstore.laptopstore.util.ClientIpUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * REST Controller xử lý yêu cầu chat AI từ frontend.
 * <p>
 * Endpoint chính: POST /api/ai/chat
 * Endpoint history: GET /api/ai/history | DELETE /api/ai/history
 * <p>
 * [DEMO-3C]
 * - Định danh hội thoại: USER:{id} khi đăng nhập, SESSION:{hash(sessionId)} khi chưa đăng nhập
 *   (trước đây dùng IP -> nhiều khách chung mạng bị lẫn lịch sử).
 * - Bộ nhớ ngắn hạn 6 lượt nằm trong HttpSession, gửi kèm mỗi câu hỏi sang FastAPI.
 * [DEMO-3A] Kết quả AI được xác minh lại với DB (RagGroundingService) trước khi trả về.
 * [DEMO-3D] Không bao giờ trả stack trace; đo thời gian xử lý.
 */
@RestController
@RequestMapping("/api/ai")
public class RagChatController {

    private static final Logger log = LoggerFactory.getLogger(RagChatController.class);
    static final int MAX_MESSAGE_LENGTH = 1000;

    private final RagIntegrationService ragIntegrationService;
    private final AiChatHistoryService aiChatHistoryService;
    private final UserService userService;
    private final ObjectMapper objectMapper;
    private final AnalyticsEventService analyticsEventService;
    private final RagGroundingService ragGroundingService;
    private final AiChatMemoryService memoryService;

    public RagChatController(RagIntegrationService ragIntegrationService,
                             AiChatHistoryService aiChatHistoryService,
                             UserService userService,
                             ObjectMapper objectMapper,
                             AnalyticsEventService analyticsEventService,
                             RagGroundingService ragGroundingService,
                             AiChatMemoryService memoryService) {
        this.ragIntegrationService = ragIntegrationService;
        this.aiChatHistoryService = aiChatHistoryService;
        this.userService = userService;
        this.objectMapper = objectMapper;
        this.analyticsEventService = analyticsEventService;
        this.ragGroundingService = ragGroundingService;
        this.memoryService = memoryService;
    }

    // ─────────────────────────────────────────────────────────────────────────
    // POST /api/ai/chat
    // ─────────────────────────────────────────────────────────────────────────

    @PostMapping("/chat")
    public ResponseEntity<?> chat(@RequestBody(required = false) ChatRequestDto request,
                                  HttpServletRequest httpRequest) {
        long start = System.currentTimeMillis();

        if (request == null || request.getMessage() == null || request.getMessage().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Tin nhắn không được để trống."));
        }
        String message = request.getMessage().strip();
        if (message.length() > MAX_MESSAGE_LENGTH) {
            return ResponseEntity.badRequest().body(Map.of("error",
                    "Tin nhắn quá dài (tối đa " + MAX_MESSAGE_LENGTH + " ký tự)."));
        }
        request.setMessage(message);

        HttpSession session = httpRequest.getSession(true);
        String clientIp = ClientIpUtil.getClientIp(httpRequest);
        Long userId = currentUserId();
        String conversationKey = userId != null ? "USER:" + userId : AiChatMemoryService.anonymousKey(session);

        if (request.getTopK() == null || request.getTopK() <= 0 || request.getTopK() > 10) {
            request.setTopK(5);
        }
        request.setSessionId(conversationKey);
        log.info("[RAG] Chat | key={} | len={}", conversationKey, message.length());

        String analyticsSession = AnalyticsEventService.extractSessionId(httpRequest);
        safe(() -> analyticsEventService.trackAiChat(analyticsSession != null ? analyticsSession : conversationKey, userId, clientIp));
        safe(() -> aiChatHistoryService.saveUserMessage(conversationKey, clientIp, userId, message));

        // [DEMO-5D / D-4] Đồng bộ kịp thời giá khuyến mãi đang chạy trước khi FastAPI lọc ngân sách / trả lời
        safe(ragGroundingService::syncChangedCampaignPricesIfNeeded);

        // Ngữ cảnh ngắn hạn của CHÍNH phiên & định danh hiện tại (tránh rò rỉ ngữ cảnh qua đăng nhập)
        List<Map<String, Object>> history = memoryService.historyForRag(session, conversationKey);
        ChatResponseDto response = ragIntegrationService.chat(request, Map.of("history", history));
        try {
            response = ragGroundingService.ground(response);
        } catch (Exception e) {
            log.error("[RAG] Lỗi xác minh kết quả AI với DB: {}", e.getMessage());
            response = RagIntegrationService.buildFallback("Không xác minh được dữ liệu sản phẩm. Vui lòng thử lại.");
        }
        memoryService.remember(session, conversationKey, message, response);
        response.setElapsedMs(System.currentTimeMillis() - start);

        final ChatResponseDto finalResponse = response;
        safe(() -> {
            String json = objectMapper.writeValueAsString(finalResponse);
            aiChatHistoryService.saveAssistantMessage(conversationKey, clientIp, userId,
                    finalResponse.getAnswer(), json, finalResponse.getConfidenceScore());
        });
        if (finalResponse.getRecommendedProducts() != null && !finalResponse.getRecommendedProducts().isEmpty()) {
            safe(() -> {
                List<Long> ids = finalResponse.getRecommendedProducts().stream()
                        .map(p -> p.getId()).filter(Objects::nonNull).collect(Collectors.toList());
                if (!ids.isEmpty()) {
                    analyticsEventService.trackAiProductRecommended(
                            analyticsSession != null ? analyticsSession : conversationKey,
                            userId, objectMapper.writeValueAsString(ids));
                }
            });
        }
        log.info("[RAG] Chat xong | key={} | fallback={} | products={} | {} ms", conversationKey,
                response.isFallback(),
                response.getRecommendedProducts() != null ? response.getRecommendedProducts().size() : 0,
                response.getElapsedMs());
        return ResponseEntity.ok(response);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // GET /api/ai/history
    // ─────────────────────────────────────────────────────────────────────────

    @GetMapping("/history")
    public ResponseEntity<List<ChatHistoryItemDto>> getHistory(HttpServletRequest httpRequest) {
        HttpSession session = httpRequest.getSession(false);
        Long userId = currentUserId();
        if (userId == null && session == null) {
            return ResponseEntity.ok(List.of()); // khách mới, chưa có phiên -> chưa có lịch sử
        }
        String conversationKey = userId != null ? "USER:" + userId : AiChatMemoryService.anonymousKey(session);
        List<AiChatHistory> history = aiChatHistoryService.getHistory(conversationKey);
        List<ChatHistoryItemDto> dtos = history.stream()
                .map(h -> new ChatHistoryItemDto(h.getId(), h.getRole(), h.getMessage(), h.getResponseJson(), h.getCreatedAt()))
                .collect(Collectors.toList());
        return ResponseEntity.ok(dtos);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // DELETE /api/ai/history
    // ─────────────────────────────────────────────────────────────────────────

    @DeleteMapping("/history")
    public ResponseEntity<Map<String, Object>> clearHistory(HttpServletRequest httpRequest) {
        HttpSession session = httpRequest.getSession(false);
        Long userId = currentUserId();
        if (session != null) memoryService.clear(session);
        if (userId == null && session == null) {
            return ResponseEntity.ok(Map.of("success", true, "message", "Đã xóa lịch sử chat."));
        }
        String conversationKey = userId != null ? "USER:" + userId : AiChatMemoryService.anonymousKey(session);
        aiChatHistoryService.clearHistory(conversationKey);
        log.info("[RAG] Đã xóa lịch sử cho key={}", conversationKey);
        return ResponseEntity.ok(Map.of("success", true, "message", "Đã xóa lịch sử chat."));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Helper
    // ─────────────────────────────────────────────────────────────────────────

    private Long currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !"anonymousUser".equals(auth.getPrincipal())) {
            User user = userService.findByUsername(auth.getName()).orElse(null);
            if (user != null) return user.getId();
        }
        return null;
    }

    @FunctionalInterface
    private interface UnsafeRunnable {
        void run() throws Exception;
    }

    private static void safe(UnsafeRunnable r) {
        try {
            r.run();
        } catch (Exception e) {
            log.warn("[RAG] Bỏ qua lỗi phụ (lưu lịch sử/analytics): {}", e.getMessage());
        }
    }
}
