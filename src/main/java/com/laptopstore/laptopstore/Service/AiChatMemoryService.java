package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.dto.ChatResponseDto;
import com.laptopstore.laptopstore.dto.RecommendedProductDto;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.util.WebUtils;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * [DEMO-3C] Bộ nhớ hội thoại ngắn hạn của chatbot, gắn với HttpSession của TỪNG khách.
 * <ul>
 *   <li>Không dùng IP làm định danh (nhiều khách chung mạng sẽ bị lẫn lịch sử).</li>
 *   <li>Giữ tối đa N lượt hỏi–đáp (mặc định 6), gửi kèm mỗi câu hỏi sang FastAPI; FastAPI không lưu trạng thái.</li>
 *   <li>Đăng xuất/hết phiên -> bộ nhớ ngắn hạn mất theo phiên; xóa lịch sử -> xóa cả bộ nhớ.</li>
 * </ul>
 */
@Service
public class AiChatMemoryService {

    static final String SESSION_ATTR = "AI_CHAT_SHORT_TERM_MEMORY";
    static final String SESSION_KEY_ATTR = "AI_CHAT_SHORT_TERM_MEMORY_KEY";
    private static final int MAX_CONTENT_CHARS = 600;

    private final int maxTurns;

    public AiChatMemoryService(@Value("${app.ai.memory.max-turns:6}") int maxTurns) {
        this.maxTurns = Math.max(1, maxTurns);
    }

    public record Turn(String role, String content, List<Long> productIds) implements Serializable {}

    @SuppressWarnings("unchecked")
    private Deque<Turn> deque(HttpSession session, String conversationKey) {
        Object owner = session.getAttribute(SESSION_KEY_ATTR);
        if (conversationKey != null && !Objects.equals(owner, conversationKey)) {
            Deque<Turn> fresh = new ArrayDeque<>();
            session.setAttribute(SESSION_KEY_ATTR, conversationKey);
            session.setAttribute(SESSION_ATTR, fresh);
            return fresh;
        }
        Object o = session.getAttribute(SESSION_ATTR);
        if (o instanceof Deque<?> d) return (Deque<Turn>) d;
        Deque<Turn> d = new ArrayDeque<>();
        if (conversationKey != null) {
            session.setAttribute(SESSION_KEY_ATTR, conversationKey);
        }
        session.setAttribute(SESSION_ATTR, d);
        return d;
    }

    /** Lịch sử gửi sang FastAPI (định dạng HistoryTurn của FastAPI), gắn chặt với conversationKey hiện tại. */
    public List<Map<String, Object>> historyForRag(HttpSession session) {
        return historyForRag(session, null);
    }

    public List<Map<String, Object>> historyForRag(HttpSession session, String conversationKey) {
        synchronized (WebUtils.getSessionMutex(session)) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Turn t : deque(session, conversationKey)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("role", t.role());
                m.put("content", t.content());
                m.put("productIds", t.productIds());
                out.add(m);
            }
            return out;
        }
    }

    public void remember(HttpSession session, String userMessage, ChatResponseDto response) {
        remember(session, null, userMessage, response);
    }

    public void remember(HttpSession session, String conversationKey, String userMessage, ChatResponseDto response) {
        if (response == null || response.isFallback()) return; // không lưu lượt lỗi để ngữ cảnh luôn nhất quán
        List<Long> ids = new ArrayList<>();
        if (response.getComparisonProducts() != null && !response.getComparisonProducts().isEmpty()) {
            response.getComparisonProducts().forEach(p -> { if (p.getId() != null) ids.add(p.getId()); });
        } else if (response.getRecommendedProducts() != null) {
            for (RecommendedProductDto p : response.getRecommendedProducts()) {
                if (p.getId() != null) ids.add(p.getId());
            }
        }
        synchronized (WebUtils.getSessionMutex(session)) {
            Deque<Turn> d = deque(session, conversationKey);
            d.addLast(new Turn("user", truncate(userMessage), List.of()));
            d.addLast(new Turn("assistant", truncate(response.getAnswer()), List.copyOf(ids)));
            while (d.size() > maxTurns * 2) d.removeFirst();
            session.setAttribute(SESSION_ATTR, d); // đánh dấu thay đổi cho session store
        }
    }

    public void clear(HttpSession session) {
        if (session != null) {
            session.removeAttribute(SESSION_ATTR);
            session.removeAttribute(SESSION_KEY_ATTR);
        }
    }

    public int size(HttpSession session) {
        synchronized (WebUtils.getSessionMutex(session)) {
            return deque(session, null).size();
        }
    }

    /** Khóa hội thoại cho khách vãng lai: hash của session id (không lộ session id thật trong DB/log). */
    public static String anonymousKey(HttpSession session) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(session.getId().getBytes(StandardCharsets.UTF_8));
            return "SESSION:" + HexFormat.of().formatHex(h, 0, 12);
        } catch (Exception e) {
            return "SESSION:" + Integer.toHexString(session.getId().hashCode());
        }
    }

    private static String truncate(String s) {
        if (s == null) return "";
        String t = s.strip();
        return t.length() > MAX_CONTENT_CHARS ? t.substring(0, MAX_CONTENT_CHARS) : t;
    }
}
