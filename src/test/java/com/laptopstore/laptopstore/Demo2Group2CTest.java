package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.OtpService;
import com.laptopstore.laptopstore.Service.OtpValidationException;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Kiểm thử Nhóm 2C (mặc định app.demo.otp.enabled=false):
 * - Dùng SĐT người nhận trong đơn khi hồ sơ tài khoản chưa có SĐT
 * - Không rollback bộ đếm nhập sai (attemptCount tăng thật & khóa ở lần thứ 5)
 * - Gắn chặt (phone, orderId), dùng 1 lần, giới hạn resend & hết hạn
 * - Không lộ demoOtpCode khi app.demo.otp.enabled=false
 * - Bỏ ngang bước OTP -> chặn vào /orders/success và /checkout/sepay
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo2Group2CTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OtpService otpService;
    @Autowired private OrderService orderService;
    @Autowired private OtpRepository otpRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String suffix;
    private User buyerWithoutPhone;
    private Product product;
    private ProductVariant variant;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        Role roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));

        buyerWithoutPhone = new User();
        buyerWithoutPhone.setUsername("nophone_" + suffix);
        buyerWithoutPhone.setEmail("nophone_" + suffix + "@test.local");
        buyerWithoutPhone.setFullName("Buyer No Phone");
        buyerWithoutPhone.setPhone(null); // Chưa cập nhật SĐT trong hồ sơ tài khoản!
        buyerWithoutPhone.setPassword(passwordEncoder.encode("secret123"));
        buyerWithoutPhone.setEnabled(true);
        buyerWithoutPhone.setRoles(Set.of(roleUser));
        buyerWithoutPhone = userRepository.save(buyerWithoutPhone);

        Brand brand = new Brand();
        brand.setName("BRAND_2C_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);

        product = new Product();
        product.setProductCode("OTP2C_" + suffix);
        product.setName("Laptop OTP Test");
        product.setModel("MOD-2C-" + suffix);
        product.setPrice(new BigDecimal("18000000"));
        product.setSalePercent(0);
        product.setStock(10);
        product.setReservedStock(0);
        product.setActive(true);
        product.setBrand(brand);
        product = productRepository.save(product);

        variant = variantRepository.save(new ProductVariant(product, "Black", "512GB", 10));
    }

    @Test
    void usesOrderReceiverPhoneWhenUserProfileHasNoPhoneAndHidesDemoCodeByDefault() throws Exception {
        Order order = orderService.createOrderInstant(buyerWithoutPhone, product, variant, 1,
                "Nguoi Nhan", "10 Le Loi", "(090) 123-4567", PaymentMethod.COD, null);

        // Trang /otp/verify dùng SĐT người nhận đã chuẩn hóa 0901234567 & KHÔNG hiện banner Demo
        mockMvc.perform(get("/otp/verify")
                        .with(user(buyerWithoutPhone.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(model().attribute("phone", "0901234567"))
                .andExpect(model().attribute("demoOtpEnabled", false))
                .andExpect(content().string(not(containsString("CHẾ ĐỘ OTP DEMO"))));

        // POST /otp/send thành công dùng SĐT người nhận, KHÔNG lộ demoOtpCode khi cờ tắt
        mockMvc.perform(post("/otp/send")
                        .with(user(buyerWithoutPhone.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.demoMode").value(false))
                .andExpect(jsonPath("$.alreadyActive").value(false))
                .andExpect(jsonPath("$.demoOtpCode").doesNotExist());

        // Mở lại trang OTP trong vòng 60s (POST /otp/send lần 2) -> trả 200 OK alreadyActive=true, KHÔNG lỗi 400
        mockMvc.perform(post("/otp/send")
                        .with(user(buyerWithoutPhone.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.alreadyActive").value(true))
                .andExpect(jsonPath("$.waitSeconds").isNumber())
                .andExpect(jsonPath("$.demoOtpCode").doesNotExist());

        // Gửi lại chủ động (/otp/resend) ngay lập tức vẫn bị chặn bởi resend cooldown (400)
        mockMvc.perform(post("/otp/resend")
                        .with(user(buyerWithoutPhone.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("Vui lòng chờ")));
    }

    @Test
    void wrongOtpAttemptCounterCommitsWithoutRollbackAndLocksAfterMaxAttempts() {
        Order order = orderService.createOrderInstant(buyerWithoutPhone, product, variant, 1,
                "Nguoi Nhan", "10 Le Loi", "0912345678", PaymentMethod.COD, null);

        // Tạo 1 OTP thật với mã cố định biết trước "654321"
        OtpVerification rec = new OtpVerification("0912345678", passwordEncoder.encode("654321"), LocalDateTime.now().plusMinutes(5));
        rec.setOrderId(order.getId());
        rec = otpRepository.save(rec);

        // Nhập sai 5 lần liên tiếp -> attemptCount phải tăng thật trong DB (không bị rollback!)
        for (int i = 1; i <= 5; i++) {
            assertThrows(OtpValidationException.class,
                    () -> otpService.verifyOtpForOrder("0912345678", order.getId(), "000000"));
            OtpVerification reloaded = otpRepository.findById(rec.getId()).orElseThrow();
            assertEquals(i, reloaded.getAttemptCount(), "attemptCount phải được commit sau lần sai thứ " + i);
        }

        OtpVerification failedRecord = otpRepository.findById(rec.getId()).orElseThrow();
        assertEquals("FAILED", failedRecord.getStatus(), "Sau 5 lần nhập sai trạng thái phải chuyển sang FAILED");

        // Dù nhập đúng mã sau khi FAILED vẫn bị từ chối
        assertThrows(OtpValidationException.class,
                () -> otpService.verifyOtpForOrder("0912345678", order.getId(), "654321"));
    }

    @Test
    void otpBoundToSpecificOrderOneTimeUseAndAbandonedOrderBlockedFromSuccessAndSepay() throws Exception {
        Order order1 = orderService.createOrderInstant(buyerWithoutPhone, product, variant, 1,
                "Nguoi Nhan", "10 Le Loi", "0933334444", PaymentMethod.COD, null);
        Order order2 = orderService.createOrderInstant(buyerWithoutPhone, product, variant, 1,
                "Nguoi Nhan", "10 Le Loi", "0933334444", PaymentMethod.SEPAY, null);

        // Khách bỏ ngang bước OTP (chưa xác thực) -> chặn vào /orders/success và /checkout/sepay
        mockMvc.perform(get("/orders/success")
                        .with(user(buyerWithoutPhone.getUsername()).roles("USER"))
                        .param("orderId", order1.getId().toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/otp/verify?orderId=" + order1.getId()));

        mockMvc.perform(get("/checkout/sepay")
                        .with(user(buyerWithoutPhone.getUsername()).roles("USER"))
                        .param("orderId", order2.getId().toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/otp/verify?orderId=" + order2.getId()));

        // Tạo OTP riêng cho order1
        OtpVerification otp1 = new OtpVerification("0933334444", passwordEncoder.encode("112233"), LocalDateTime.now().plusMinutes(5));
        otp1.setOrderId(order1.getId());
        otpRepository.save(otp1);

        // Không thể dùng mã OTP của order1 để xác thực order2!
        assertThrows(OtpValidationException.class,
                () -> otpService.verifyOtpForOrder("0933334444", order2.getId(), "112233"));

        // Xác thực order1 thành công (lần 1)
        mockMvc.perform(post("/otp/verify")
                        .with(user(buyerWithoutPhone.getUsername()).roles("USER"))
                        .param("orderId", order1.getId().toString())
                        .param("phone", "0933334444")
                        .param("code", "112233"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.redirectUrl").value("/orders/success?orderId=" + order1.getId()));

        assertTrue(orderRepository.findById(order1.getId()).orElseThrow().getOtpVerified());
        assertFalse(orderRepository.findById(order2.getId()).orElseThrow().getOtpVerified());

        // Không thể dùng lại OTP đã xác thực (dùng 1 lần)
        assertThrows(OtpValidationException.class,
                () -> otpService.verifyOtpForOrder("0933334444", order1.getId(), "112233"));
    }
}
