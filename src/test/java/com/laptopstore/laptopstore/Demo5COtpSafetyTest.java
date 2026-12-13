package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.EmailService;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5CSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** [DEMO-5C-0, P0-3] Nhật ký không chứa OTP/SĐT đầy đủ; OTP demo không bao giờ thành OTP production; không giả vờ đã gửi SMS. */
@ExtendWith(OutputCaptureExtension.class)
class Demo5COtpSafetyTest extends Demo5CSupport {

    private static final String PHONE = "0987654321";

    @Autowired private ObjectMapper json;
    @Autowired private PasswordEncoder encoder;
    @Autowired private EmailService emailService;

    private Order order;

    @BeforeEach
    void newOrder() {
        order = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1, "A", "B", PHONE, PaymentMethod.COD, null);
    }

    private MvcResult send(String path) throws Exception {
        return perform(post(path).param("orderId", order.getId().toString()).with(user(buyer.getUsername()).roles("USER")));
    }

    private JsonNode body(MvcResult r) throws Exception { return json.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8)); }

    private int otpRows() { return jdbc.queryForObject("SELECT COUNT(*) FROM otp_verification WHERE order_id = ?", Integer.class, order.getId()); }

    /** Không số 6 chữ số nào trong log mở được mã băm trong database. */
    private void assertLogClean(String log) {
        assertFalse(log.contains(PHONE), "lộ SĐT đầy đủ");
        var hashes = jdbc.queryForList("SELECT otp_hash FROM otp_verification WHERE order_id = ?", String.class, order.getId());
        Pattern.compile("(?<!\\d)\\d{6}(?!\\d)").matcher(log).results().map(m -> m.group()).distinct().forEach(code ->
                hashes.forEach(h -> assertFalse(encoder.matches(code, h), "lộ mã OTP trong nhật ký")));
    }

    @ParameterizedTest
    @CsvSource({"false", "true"})
    void o01_nhat_ky_khong_co_OTP_va_SDT_day_du(boolean demo, CapturedOutput out) throws Exception {
        demoOtp(demo);
        assertEquals(200, send("/otp/send").getResponse().getStatus());
        assertEquals(1, otpRows());
        assertLogClean(out.getAll());
    }

    @Test
    void o02_demo_co_lap_van_chay_du_vong() throws Exception {
        demoOtp(true);
        JsonNode r = body(send("/otp/send"));
        assertTrue(r.path("demoMode").asBoolean() && r.path("demoOtpCode").asText().matches("\\d{6}"), r.toString());
        MvcResult ok = perform(post("/otp/verify").param("orderId", order.getId().toString()).param("code", r.path("demoOtpCode").asText())
                .with(user(buyer.getUsername()).roles("USER")));
        assertEquals(200, ok.getResponse().getStatus());
        assertTrue(orderRepository.findById(order.getId()).orElseThrow().getOtpVerified());
    }

    /** Chưa có nhà cung cấp SMS và không phải demo cô lập: nói thật là chưa gửi được, không tạo mã mà không ai nhận được. */
    @Test
    void o03_ngoai_demo_khong_gia_vo_da_gui_SMS(CapturedOutput out) throws Exception {
        isolated(false);
        for (String path : new String[]{"/otp/send", "/otp/resend"}) {
            MvcResult r = send(path);
            assertEquals(503, r.getResponse().getStatus(), path);
            JsonNode b = body(r);
            assertFalse(b.path("success").asBoolean(true));
            assertTrue(b.path("message").asText().contains("SMS") && b.path("demoOtpCode").isMissingNode(), b.toString());
        }
        assertEquals(0, otpRows());
        assertFalse(orderRepository.findById(order.getId()).orElseThrow().getOtpVerified());
        assertLogClean(out.getAll());
    }

    /** Bật nhầm cờ OTP demo ngoài môi trường cô lập, hoặc khi đang nhận tiền thật: mã không được hiện ra cho người dùng. */
    @ParameterizedTest
    @CsvSource({"false,demo", "false,disabled", "false,sepay", "true,sepay", "true,' SePay '"})
    void o04_cau_hinh_sai_khong_bien_OTP_demo_thanh_OTP_that(boolean isolated, String mode, CapturedOutput out) throws Exception {
        demoOtp(true);
        isolated(isolated);
        webhook(mode, STRONG);
        assertFalse(otpService.isDemoModeEnabled());
        MvcResult page = perform(get("/otp/verify").param("orderId", order.getId().toString()).with(user(buyer.getUsername()).roles("USER")));
        assertFalse(page.getResponse().getContentAsString(StandardCharsets.UTF_8).contains("id=\"demoOtpBanner\""));
        MvcResult r = send("/otp/send");
        assertEquals(503, r.getResponse().getStatus());
        assertFalse(r.getResponse().getContentAsString(StandardCharsets.UTF_8).contains("demoOtpCode"));
        assertEquals(0, otpRows());
        assertLogClean(out.getAll());
    }

    @Test
    void o05_khong_co_OTP_thi_khong_xac_thuc_duoc() throws Exception {
        isolated(false);
        MvcResult r = perform(post("/otp/verify").param("orderId", order.getId().toString()).param("code", "000000").with(user(buyer.getUsername()).roles("USER")));
        assertEquals(400, r.getResponse().getStatus());
        assertFalse(orderRepository.findById(order.getId()).orElseThrow().getOtpVerified());
    }

    @Test
    void o06_xac_thuc_OTP_thanh_cong_khong_ghi_SDT(CapturedOutput out) throws Exception {
        demoOtp(true);
        String code = body(send("/otp/send")).path("demoOtpCode").asText();
        MvcResult r = perform(post("/otp/verify").param("orderId", order.getId().toString()).param("code", code).with(user(buyer.getUsername()).roles("USER")));
        assertEquals(200, r.getResponse().getStatus());
        assertFalse(out.getAll().contains(PHONE));
        assertFalse(out.getAll().contains(code));
    }

    /** Mã đặt lại mật khẩu cũng là một loại OTP: email giả lập không được in nội dung ra nhật ký. */
    @Test
    void o07_email_gia_lap_khong_in_ma_dat_lai_mat_khau(CapturedOutput out) {
        set(emailService, "sendGridKey", "MOCK_KEY");
        try {
            emailService.sendEmail("nguyenvana.bimat@test.local", "Mã khôi phục", "Mã đặt lại mật khẩu của bạn là: 482913");
        } finally {
            set(emailService, "sendGridKey", "test-disabled");
        }
        assertFalse(out.getAll().contains("482913") || out.getAll().contains("nguyenvana.bimat@test.local"));
    }

    /** Nhật ký truy cập/proxy ghi lại URL: số điện thoại và mã OTP không được nằm trên URL. */
    @Test
    void o08_trang_OTP_khong_dua_SDT_hay_ma_len_URL() throws Exception {
        String html = perform(get("/otp/verify").param("orderId", order.getId().toString()).with(user(buyer.getUsername()).roles("USER")))
                .getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(Pattern.compile("/otp/(send|resend|verify)\\?").matcher(html).find());
    }
}
