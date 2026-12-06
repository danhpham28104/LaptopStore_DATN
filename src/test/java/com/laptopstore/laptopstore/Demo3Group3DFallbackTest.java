package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * DEMO-3D – Website không sập khi dịch vụ AI tắt (cấu hình test: rag.service.url=http://127.0.0.1:18000, không có gì lắng nghe).
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo3Group3DFallbackTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void chatReturnsFriendlyFallbackQuicklyWhenAiServiceIsDown() throws Exception {
        long t0 = System.currentTimeMillis();
        String res = mockMvc.perform(post("/api/ai/chat").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"laptop gaming 25 triệu\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long elapsed = System.currentTimeMillis() - t0;
        JsonNode body = objectMapper.readTree(res);
        assertTrue(body.get("fallback").asBoolean());
        assertTrue(body.get("answer").asText().contains("chưa sẵn sàng"));
        assertEquals(0, body.get("recommendedProducts").size());
        assertFalse(res.contains("Exception") || res.contains("127.0.0.1") || res.contains("Connection refused"));
        assertTrue(elapsed < 5000, "Fallback phải nhanh, thực tế " + elapsed + " ms");
    }

    @Test
    void storefrontStillWorksWhenAiServiceIsDown() throws Exception {
        mockMvc.perform(get("/")).andExpect(status().isOk());
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void adminSyncReportsServiceDownInsteadOfFakeSuccess() throws Exception {
        mockMvc.perform(post("/admin/products/sync-rag").with(csrf()))
                .andExpect(redirectedUrl("/admin/products?syncError=true"))
                .andExpect(flash().attribute("errorMessage",
                        org.hamcrest.Matchers.containsString("Không kết nối được dịch vụ AI RAG")));
        String status = mockMvc.perform(get("/admin/products/rag-sync-status"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode json = objectMapper.readTree(status);
        assertFalse(json.get("reachable").asBoolean());
        assertFalse(json.get("inSync").asBoolean());
    }
}
