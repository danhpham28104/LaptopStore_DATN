package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * [DEMO-3] OTP Demo: quay lại/refresh trang OTP trong lúc mã còn hiệu lực vẫn thấy lại mã Demo,
 * chỉ trong CÙNG phiên, đúng mã đang hiệu lực; DB chỉ lưu hash; hết hạn/gửi lại thì không trả mã cũ.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "app.demo.otp.enabled=true")
class Demo3OtpDemoResumeTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private OrderService orderService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private OtpRepository otpRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private User buyer;
    private Order order;
    private static final String PHONE = "0988776655";

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Role roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        buyer = new User();
        buyer.setUsername("otp3_" + suffix);
        buyer.setEmail("otp3_" + suffix + "@test.local");
        buyer.setFullName("OTP Resume");
        buyer.setPassword(passwordEncoder.encode("secret123"));
        buyer.setEnabled(true);
        buyer.setRoles(Set.of(roleUser));
        buyer = userRepository.save(buyer);
        Brand brand = new Brand();
        brand.setName("BRAND_OTP3_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);
        Product p = new Product();
        p.setProductCode("OTP3_" + suffix);
        p.setName("Laptop OTP3");
        p.setModel("MOD-OTP3-" + suffix);
        p.setPrice(new BigDecimal("19000000"));
        p.setSalePercent(0);
        p.setStock(5);
        p.setActive(true);
        p.setBrand(brand);
        p = productRepository.save(p);
        ProductVariant v = variantRepository.save(new ProductVariant(p, "Silver", "512GB", 5));
        order = orderService.createOrderInstant(buyer, p, v, 1, "Khach", "1 Le Loi", PHONE, PaymentMethod.COD, null);
    }

    private JsonNode call(String path, MockHttpSession session) throws Exception {
        String res = mockMvc.perform(post(path).session(session)
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(res);
    }

    private OtpVerification latest() {
        return otpRepository.findLatestByPhoneAndOrderId(PHONE, order.getId()).orElseThrow();
    }

    @Test
    void revisitWithinValidityShowsSameDemoCodeOnlyInSameSession() throws Exception {
        MockHttpSession s1 = new MockHttpSession();
        JsonNode first = call("/otp/send", s1);
        String code = first.get("demoOtpCode").asText();
        assertTrue(code.matches("\\d{6}"));

        // Refresh / quay lại trang trong 60s
        JsonNode again = call("/otp/send", s1);
        assertTrue(again.get("alreadyActive").asBoolean());
        assertEquals(code, again.get("demoOtpCode").asText());
        assertTrue(again.get("demoOtpRestored").asBoolean());
        long left = again.get("expiresInSeconds").asLong();
        assertTrue(left > 0 && left <= 300);

        // Phiên khác (trình duyệt khác) không nhận được mã
        JsonNode other = call("/otp/send", new MockHttpSession());
        assertTrue(other.get("alreadyActive").asBoolean());
        assertFalse(other.has("demoOtpCode"));

        // DB chỉ lưu hash BCrypt, không lưu mã gốc
        OtpVerification rec = latest();
        assertNotEquals(code, rec.getOtpHash());
        assertTrue(rec.getOtpHash().startsWith("$2"));
        assertTrue(passwordEncoder.matches(code, rec.getOtpHash()));

        // Xác thực xong -> mã bị xóa khỏi bộ đệm phiên
        mockMvc.perform(post("/otp/verify").session(s1).with(user(buyer.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()).param("code", code))
                .andExpect(status().isOk());
        assertTrue(s1.getAttribute("DEMO_OTP_CODE_CACHE") == null
                || !((java.util.Map<?, ?>) s1.getAttribute("DEMO_OTP_CODE_CACHE")).containsKey(order.getId()));
    }

    @Test
    void resendReplacesCachedCodeAndOldCodeIsNeverReturned() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String code1 = call("/otp/send", s).get("demoOtpCode").asText();
        Long id1 = latest().getId();

        // Hết thời gian chờ gửi lại
        OtpVerification rec = latest();
        rec.setLastResendAt(LocalDateTime.now().minusSeconds(61));
        otpRepository.save(rec);

        JsonNode resent = call("/otp/resend", s);
        String code2 = resent.get("demoOtpCode").asText();
        assertNotEquals(id1, latest().getId());

        JsonNode refresh = call("/otp/send", s);
        assertTrue(refresh.get("alreadyActive").asBoolean());
        assertEquals(code2, refresh.get("demoOtpCode").asText(), "Phải hiển thị mã MỚI sau khi gửi lại");
        if (!code1.equals(code2)) {
            assertNotEquals(code1, refresh.get("demoOtpCode").asText());
        }
    }

    @Test
    void expiredCodeIsNotRestored() throws Exception {
        MockHttpSession s = new MockHttpSession();
        call("/otp/send", s);
        OtpVerification rec = latest();
        Long oldId = rec.getId();
        rec.setExpiryTime(LocalDateTime.now().minusSeconds(1));
        otpRepository.save(rec);

        JsonNode after = call("/otp/send", s);
        assertFalse(after.get("alreadyActive").asBoolean(), "Mã cũ hết hạn -> tạo mã mới, không khôi phục mã cũ");
        assertFalse(after.has("demoOtpRestored"));
        assertNotEquals(oldId, latest().getId());
    }
}
