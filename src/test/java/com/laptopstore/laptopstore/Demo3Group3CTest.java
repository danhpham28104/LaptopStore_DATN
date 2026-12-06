package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.entity.User;
import com.laptopstore.laptopstore.support.FakeRagServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEMO-3C – Bộ nhớ hội thoại ngắn hạn theo HttpSession: không dùng IP, không lẫn giữa các khách,
 * giới hạn 6 lượt, xóa lịch sử thì xóa cả bộ nhớ, lượt lỗi không được ghi nhớ.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo3Group3CTest {

    static final FakeRagServer RAG = FakeRagServer.get();

    @DynamicPropertySource
    static void ragUrl(DynamicPropertyRegistry r) {
        r.add("rag.service.url", RAG::url);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;

    @BeforeEach
    void reset() {
        RAG.reset();
    }

    private JsonNode send(MockHttpSession session, String message) throws Exception {
        String res = mockMvc.perform(post("/api/ai/chat").session(session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("message", message))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(res);
    }

    private JsonNode lastHistorySent() throws Exception {
        List<FakeRagServer.Recorded> calls = RAG.calls("POST", "/api/chat");
        return objectMapper.readTree(calls.get(calls.size() - 1).body()).get("history");
    }

    @Test
    void memoryIsPerSessionAndNeverSharedBetweenCustomers() throws Exception {
        MockHttpSession a = new MockHttpSession();
        MockHttpSession b = new MockHttpSession();

        send(a, "Tôi có 25 triệu, cần laptop học lập trình");
        assertEquals(0, lastHistorySent().size());

        send(a, "Nếu tăng thêm 3 triệu thì sao?");
        JsonNode h = lastHistorySent();
        assertEquals(2, h.size());
        assertEquals("user", h.get(0).get("role").asText());
        assertEquals("Tôi có 25 triệu, cần laptop học lập trình", h.get(0).get("content").asText());
        assertEquals("assistant", h.get(1).get("role").asText());

        // Khách B (cùng IP 127.0.0.1 trong MockMvc) không thấy ngữ cảnh của A
        send(b, "Laptop văn phòng 15 triệu");
        assertEquals(0, lastHistorySent().size());

        // Lịch sử lưu DB cũng tách theo phiên, không theo IP
        String histB = mockMvc.perform(get("/api/ai/history").session(b))
                .andReturn().getResponse().getContentAsString();
        assertFalse(histB.contains("25 triệu"), "Khách B không được thấy lịch sử của khách A");
        String histA = mockMvc.perform(get("/api/ai/history").session(a))
                .andReturn().getResponse().getContentAsString();
        assertTrue(histA.contains("25 triệu"));
    }

    @Test
    void memoryKeepsOnlyLastSixTurns() throws Exception {
        MockHttpSession s = new MockHttpSession();
        for (int i = 1; i <= 8; i++) send(s, "câu hỏi số " + i);
        send(s, "câu cuối");
        JsonNode h = lastHistorySent();
        assertEquals(12, h.size());
        assertEquals("câu hỏi số 3", h.get(0).get("content").asText());
    }

    @Test
    void recommendedProductIdsAreRememberedForFollowUps() throws Exception {
        RAG.chatHandler = body -> new FakeRagServer.Reply(200,
                "{\"answer\":\"gợi ý\",\"confidenceScore\":0.8,\"citations\":[],\"missingInformation\":[],"
                        + "\"recommendedProducts\":[{\"id\":987654000,\"name\":\"x\",\"price\":1,\"url\":\"\",\"imageUrl\":\"\",\"reason\":\"r\"}]}");
        MockHttpSession s = new MockHttpSession();
        send(s, "laptop 25 triệu");
        send(s, "máy thứ nhất thế nào");
        // Sản phẩm không tồn tại trong DB bị loại ở bước grounding -> không được ghi nhớ
        assertEquals(0, lastHistorySent().get(1).get("productIds").size());
    }

    @Test
    void failedTurnsAreNotRememberedAndErrorsAreFriendly() throws Exception {
        RAG.chatHandler = body -> new FakeRagServer.Reply(500, "{\"error\":\"Traceback (most recent call last): secret\"}");
        MockHttpSession s = new MockHttpSession();
        JsonNode body = send(s, "laptop gaming");
        assertTrue(body.get("fallback").asBoolean());
        String raw = body.toString();
        assertFalse(raw.contains("Traceback") || raw.contains("Exception") || raw.contains("secret"));

        RAG.chatHandler = b -> new FakeRagServer.Reply(200, FakeRagServer.emptyChat());
        send(s, "thử lại");
        assertEquals(0, lastHistorySent().size(), "Lượt lỗi không được đưa vào ngữ cảnh");
    }

    @Test
    void clearingHistoryAlsoClearsShortTermMemory() throws Exception {
        MockHttpSession s = new MockHttpSession();
        send(s, "laptop 20 triệu");
        mockMvc.perform(delete("/api/ai/history").session(s)).andExpect(status().isOk());
        send(s, "câu mới");
        assertEquals(0, lastHistorySent().size());
    }

    @Test
    void rejectsEmptyAndTooLongMessages() throws Exception {
        mockMvc.perform(post("/api/ai/chat").contentType(MediaType.APPLICATION_JSON).content("{\"message\":\"  \"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/ai/chat").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"" + "a".repeat(1001) + "\"}"))
                .andExpect(status().isBadRequest());
        assertTrue(RAG.calls("POST", "/api/chat").isEmpty());
    }

    @Test
    void propagatesLlmUsedFlagFromFastApiAndSetsFalseOnFallback() throws Exception {
        RAG.chatHandler = body -> new FakeRagServer.Reply(200,
                "{\"answer\":\"ok\",\"confidenceScore\":0.9,\"citations\":[],\"missingInformation\":[],"
                        + "\"recommendedProducts\":[],\"mode\":\"recommendation\",\"llmUsed\":true}");
        MockHttpSession s = new MockHttpSession();
        JsonNode ok = send(s, "Tư vấn laptop");
        assertTrue(ok.get("llmUsed").asBoolean(), "llmUsed=true từ FastAPI phải được truyền ra client");

        RAG.chatHandler = body -> new FakeRagServer.Reply(500, "{\"error\":\"boom\"}");
        JsonNode fb = send(s, "Tư vấn laptop lần 2");
        assertTrue(fb.get("fallback").asBoolean());
        assertFalse(fb.get("llmUsed").asBoolean(), "Fallback phải đặt llmUsed=false");
    }

    @Test
    void anonymousMemoryDoesNotLeakIntoAuthenticatedUserOnSameHttpSession() throws Exception {
        String uname = "b9_user_" + UUID.randomUUID().toString().substring(0, 8);
        User u = new User();
        u.setUsername(uname);
        u.setEmail(uname + "@example.com");
        u.setFullName("B9 Test User");
        u.setPhone("0900000001");
        u.setPassword("hashed");
        u.setEnabled(true);
        u.setDeleted(false);
        userRepository.save(u);

        MockHttpSession session = new MockHttpSession();
        // Lượt 1: khách ẩn danh hỏi ngân sách 25 triệu
        send(session, "Tôi có 25 triệu mua laptop lập trình");
        assertEquals(0, lastHistorySent().size());

        // Lượt 2: cùng HttpSession (mô phỏng changeSessionId khi đăng nhập) nhưng đã đổi sang USER:{id}
        mockMvc.perform(post("/api/ai/chat").session(session)
                        .with(SecurityMockMvcRequestPostProcessors.user(uname).roles("USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Nếu tăng ngân sách thêm 3 triệu thì có máy nào tốt hơn không?\"}"))
                .andExpect(status().isOk());

        assertEquals(0, lastHistorySent().size(),
                "Bộ nhớ ngắn hạn của phiên ẩn danh không được rò rỉ sang tài khoản vừa đăng nhập");
    }
}
