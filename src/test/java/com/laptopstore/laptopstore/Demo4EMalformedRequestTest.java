package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.config.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.ModelAndView;

import java.util.Map;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * [DEMO-4E post-review fix 2] Request sai dạng phải trả đúng mã 4xx, không phải 500; lỗi lập trình thật vẫn là 500.
 *
 * <p>Mỗi case ghi expected status trong tên/assert. Trước bản sửa: các case "id không phải số" và "JSON hỏng"
 * trả 500 (đã chạy test này trên mã cũ để xác nhận).</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4EMalformedRequestTest {

    @Autowired private MockMvc mockMvc;

    // ───────── ID không phải số (MethodArgumentTypeMismatchException) – expected 400 ─────────

    @Test
    void nonNumericIdOnHtmlPagesReturns400ErrorPage() throws Exception {
        mockMvc.perform(get("/orders/abc").with(user("u4e").roles("USER")))
                .andExpect(status().isBadRequest())                       // expected 400 (trước sửa: 500)
                .andExpect(view().name("error"))
                .andExpect(model().attribute("statusCode", 400))
                .andExpect(model().attribute("message", not(containsString("java.lang"))));
        mockMvc.perform(get("/product/abc"))
                .andExpect(status().isBadRequest())                       // expected 400 (trước sửa: 500)
                .andExpect(view().name("error"))
                .andExpect(model().attribute("statusCode", 400));
    }

    @Test
    void nonNumericIdOnApiReturns400Json() throws Exception {
        mockMvc.perform(get("/api/products/abc"))
                .andExpect(status().isBadRequest())                       // expected 400 (trước sửa: 500)
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message", not(containsString("NumberFormatException"))))
                .andExpect(jsonPath("$.message", not(containsString("java.lang"))));
    }

    // ───────── JSON body không hợp lệ (HttpMessageNotReadableException) – expected 400 ─────────

    @Test
    void malformedJsonBodyOnApiReturns400WithoutParserDetails() throws Exception {
        MvcResult r = mockMvc.perform(post("/api/ai/chat").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{bad"))
                .andExpect(status().isBadRequest())                       // expected 400 (trước sửa: 500)
                .andExpect(jsonPath("$.status").value(400))
                .andReturn();
        String body = r.getResponse().getContentAsString();
        assertFalse(body.contains("JSON parse error"), body);
        assertFalse(body.contains("Unexpected character"), body);
        assertFalse(body.contains("com.fasterxml"), body);
    }

    // ───────── Các mã đã đúng từ trước – không được đổi ─────────

    @Test
    void missingRequiredParameterStays400() throws Exception {
        mockMvc.perform(post("/checkout/place").with(csrf()).with(user("u4e").roles("USER"))
                        .param("paymentMethod", "COD"))                    // thiếu addressId
                .andExpect(status().isBadRequest())                       // expected 400
                .andExpect(view().name("error"));
    }

    @Test
    void wrongMethodStays405WithAllowAndWrongContentTypeStays415() throws Exception {
        mockMvc.perform(post("/admin/products/1/import-price").with(csrf()).with(user("a").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isMethodNotAllowed())                 // expected 405
                .andExpect(header().string("Allow", containsString("PUT")));
        mockMvc.perform(put("/admin/products/1/import-price").with(csrf()).with(user("a").roles("ADMIN"))
                        .contentType(MediaType.TEXT_PLAIN).content("1"))
                .andExpect(status().isUnsupportedMediaType());            // expected 415
    }

    @Test
    void unknownEndpointStays404ForHtmlAndApi() throws Exception {
        mockMvc.perform(get("/khong-ton-tai-4e"))
                .andExpect(status().isNotFound())                         // expected 404
                .andExpect(view().name("error"));
        mockMvc.perform(get("/api/khong-ton-tai-4e"))
                .andExpect(status().isNotFound())                         // expected 404
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void importPriceApiContractIsUnchanged() throws Exception {
        // Controller tự xử lý trước GlobalExceptionHandler: giữ nguyên mã lỗi riêng đã nghiệm thu
        mockMvc.perform(put("/admin/products/abc/import-price").with(csrf()).with(user("a").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"importPrice\":\"1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_ID"))
                .andExpect(jsonPath("$.field").value("importPrice"));
        mockMvc.perform(put("/admin/products/1/import-price").with(csrf()).with(user("a").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"importPrice\":"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("MALFORMED_JSON"));
        mockMvc.perform(put("/admin/products/1/import-price").with(csrf()).with(user("s").roles("SALE"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"importPrice\":\"1\"}"))
                .andExpect(status().isForbidden());                       // expected 403 (RBAC không đổi)
    }

    // ───────── Lỗi lập trình thật vẫn là 500, không lộ chi tiết ─────────

    @Test
    void genuineServerErrorsStay500WithoutLeakingDetails() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        MockHttpServletRequest api = new MockHttpServletRequest("GET", "/api/products/1");
        Object r1 = handler.handleGenericException(new IllegalStateException("SELECT * FROM users password=secret"), api);
        ResponseEntity<?> e1 = assertInstanceOf(ResponseEntity.class, r1);
        assertEquals(500, e1.getStatusCode().value());
        assertFalse(String.valueOf(e1.getBody()).contains("password"), "Không lộ thông tin nội bộ");

        // Lỗi chuyển kiểu phát sinh trong mã nội bộ (không phải tham số request) -> vẫn 500
        MockHttpServletRequest page = new MockHttpServletRequest("GET", "/orders");
        Object r2 = handler.handleGenericException(
                new org.springframework.beans.TypeMismatchException("x", Long.class), page);
        ModelAndView m2 = assertInstanceOf(ModelAndView.class, r2);
        assertEquals(500, m2.getStatus().value());

        // HttpMessageNotReadableException khi ĐỌC PHẢN HỒI từ dịch vụ khác (không phải body của request) -> vẫn 500
        org.springframework.http.client.ClientHttpResponse upstream =
                new org.springframework.mock.http.client.MockClientHttpResponse(new byte[0], 200);
        Object r3 = handler.handleGenericException(
                new org.springframework.http.converter.HttpMessageNotReadableException("bad upstream", upstream), api);
        ResponseEntity<?> e3 = assertInstanceOf(ResponseEntity.class, r3);
        assertEquals(500, e3.getStatusCode().value());
        assertEquals(500, ((Map<?, ?>) e3.getBody()).get("status"));
    }
}
