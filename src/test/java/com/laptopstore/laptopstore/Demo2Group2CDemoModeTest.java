package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Kiểm thử Nhóm 2C khi bật chế độ OTP DEMO (app.demo.otp.enabled=true).
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "app.demo.otp.enabled=true")
class Demo2Group2CDemoModeTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private OrderService orderService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    @Test
    void demoOtpModeShowsClearLabelAndAllowsEndToEndVerification() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Role roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));

        User buyer = new User();
        buyer.setUsername("demootp_" + suffix);
        buyer.setEmail("demootp_" + suffix + "@test.local");
        buyer.setFullName("Demo OTP User");
        buyer.setPassword(passwordEncoder.encode("secret123"));
        buyer.setEnabled(true);
        buyer.setRoles(Set.of(roleUser));
        buyer = userRepository.save(buyer);

        Brand brand = new Brand();
        brand.setName("BRAND_OTPDEMO_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);

        Product product = new Product();
        product.setProductCode("OTPDEMO_" + suffix);
        product.setName("Laptop Demo OTP");
        product.setModel("MOD-OTPDEMO-" + suffix);
        product.setPrice(new BigDecimal("19000000"));
        product.setSalePercent(0);
        product.setStock(5);
        product.setReservedStock(0);
        product.setActive(true);
        product.setBrand(brand);
        product = productRepository.save(product);

        ProductVariant variant = variantRepository.save(new ProductVariant(product, "Silver", "512GB", 5));

        Order order = orderService.createOrderInstant(buyer, product, variant, 1,
                "Khach Demo", "123 Le Loi", "0988776655", PaymentMethod.COD, null);

        // 1. Trang /otp/verify hiển thị khung mã xác thực (#demoOtpBanner) với nhãn gọn cho người dùng
        mockMvc.perform(get("/otp/verify")
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"demoOtpBanner\"")))
                .andExpect(content().string(containsString("Mã xác thực")))
                .andExpect(content().string(containsString("Điền mã")));

        // 2. Gửi OTP trả về mã demo 6 số
        MvcResult sendRes = mockMvc.perform(post("/otp/send")
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.demoMode").value(true))
                .andReturn();

        JsonNode json = objectMapper.readTree(sendRes.getResponse().getContentAsString());
        String demoCode = json.get("demoOtpCode").asText();
        assertTrue(demoCode.matches("^\\d{6}$"));

        // 3. Xác thực bằng mã demo thành công
        mockMvc.perform(post("/otp/verify")
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString())
                        .param("code", demoCode))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        assertTrue(orderRepository.findById(order.getId()).orElseThrow().getOtpVerified());
    }
}
