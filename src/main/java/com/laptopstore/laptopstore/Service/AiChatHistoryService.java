package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.AiChatHistoryRepository;
import com.laptopstore.laptopstore.entity.AiChatHistory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Service quản lý lịch sử chat AI.
 * Mọi thao tác lưu/xóa lịch sử đều qua service này để dễ mở rộng sau này.
 */
@Service
public class AiChatHistoryService {

    private static final Logger log = LoggerFactory.getLogger(AiChatHistoryService.class);

    /** Giới hạn số bản ghi lịch sử trả về để không quá tải */
    private static final int MAX_HISTORY_RECORDS = 100;

    private final AiChatHistoryRepository repository;

    public AiChatHistoryService(AiChatHistoryRepository repository) {
        this.repository = repository;
    }

    /**
     * Lưu tin nhắn của user vào lịch sử.
     */
    public void saveUserMessage(String conversationKey, String clientIp, Long userId, String message) {
        try {
            AiChatHistory entry = new AiChatHistory();
            entry.setConversationKey(conversationKey);
            entry.setClientIp(clientIp);
            entry.setUserId(userId);
            entry.setRole("user");
            entry.setMessage(message);
            repository.save(entry);
        } catch (Exception e) {
            log.error("[AiChatHistory] Lỗi khi lưu message user (key={}): {}", conversationKey, e.getMessage());
        }
    }

    /**
     * Lưu phản hồi của assistant vào lịch sử.
     *
     * @param answer       Câu trả lời text (hiển thị với user)
     * @param responseJson  JSON đầy đủ của response từ RAG (để restore UI sau)
     * @param confidenceScore Độ tin cậy từ RAG
     */
    public void saveAssistantMessage(String conversationKey, String clientIp, Long userId,
                                     String answer, String responseJson, Double confidenceScore) {
        try {
            AiChatHistory entry = new AiChatHistory();
            entry.setConversationKey(conversationKey);
            entry.setClientIp(clientIp);
            entry.setUserId(userId);
            entry.setRole("assistant");
            entry.setMessage(answer != null ? answer : "");
            entry.setResponseJson(responseJson);
            entry.setConfidenceScore(confidenceScore);
            repository.save(entry);
        } catch (Exception e) {
            log.error("[AiChatHistory] Lỗi khi lưu response assistant (key={}): {}", conversationKey, e.getMessage());
        }
    }

    public void saveAssistantMessage(String conversationKey, String clientIp, Long userId,
                                     String answer, String responseJson) {
        saveAssistantMessage(conversationKey, clientIp, userId, answer, responseJson, null);
    }

    /**
     * Lấy lịch sử chat theo conversationKey (giới hạn MAX_HISTORY_RECORDS bản ghi gần nhất).
     */
    public List<AiChatHistory> getHistory(String conversationKey) {
        try {
            return repository.findRecentByConversationKey(conversationKey, MAX_HISTORY_RECORDS);
        } catch (Exception e) {
            log.error("[AiChatHistory] Lỗi khi lấy lịch sử (key={}): {}", conversationKey, e.getMessage());
            return List.of();
        }
    }

    /**
     * Ẩn lịch sử hội thoại khỏi khung chat khách hàng nhưng vẫn giữ lại dữ liệu phục vụ AI Chat Insights.
     */
    public void clearHistory(String conversationKey) {
        if (conversationKey == null || conversationKey.isBlank()) return;
        try {
            String rawArchived = "ARCHIVED:" + System.currentTimeMillis() + ":" + conversationKey;
            String archivedKey = rawArchived.length() > 100 ? rawArchived.substring(0, 100) : rawArchived;
            repository.archiveByConversationKey(conversationKey, archivedKey);
            log.info("[AiChatHistory] Đã lưu trữ (ẩn khỏi chat) lịch sử cho key={}", conversationKey);
        } catch (Exception e) {
            log.error("[AiChatHistory] Lỗi khi ẩn lịch sử (key={}): {}", conversationKey, e.getMessage());
        }
    }
}
