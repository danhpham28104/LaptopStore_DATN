package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.support.FakeRagServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** DEMO-3D – Gemini/FastAPI treo: Spring cắt theo timeout cấu hình và trả fallback, không treo request. */
@SpringBootTest
@AutoConfigureMockMvc
class Demo3Group3DTimeoutTest {

    static final FakeRagServer RAG = FakeRagServer.get();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("rag.service.url", RAG::url);
        r.add("rag.service.chat-timeout-ms", () -> "1000");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void slowAiIsCutByReadTimeout() throws Exception {
        RAG.reset();
        RAG.chatHandler = body -> new FakeRagServer.Reply(200, FakeRagServer.emptyChat(), 3000);
        long t0 = System.currentTimeMillis();
        String res = mockMvc.perform(post("/api/ai/chat").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"laptop văn phòng\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long elapsed = System.currentTimeMillis() - t0;
        JsonNode body = objectMapper.readTree(res);
        assertTrue(body.get("fallback").asBoolean());
        assertTrue(elapsed < 2500, "Phải cắt ở ~1s, thực tế " + elapsed + " ms");
        RAG.reset();
    }
}
