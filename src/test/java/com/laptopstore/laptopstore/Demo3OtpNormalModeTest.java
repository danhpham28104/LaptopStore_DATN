package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** [DEMO-3] Môi trường thường (app.demo.otp.enabled=false): KHÔNG bao giờ trả hoặc lưu mã OTP gốc trong phiên. */
@SpringBootTest
@AutoConfigureMockMvc
class Demo3OtpNormalModeTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    @Test
    void codeIsNeverExposedOrCachedWhenDemoDisabled() throws Exception {
        String sfx = UUID.randomUUID().toString().substring(0, 8);
        Role role = roleRepository.findByName("ROLE_USER").orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        User u = new User();
        u.setUsername("otpn_" + sfx);
        u.setEmail("otpn_" + sfx + "@test.local");
        u.setFullName("N");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(role));
        u = userRepository.save(u);
        Brand b = new Brand();
        b.setName("B_OTPN_" + sfx);
        b.setActive(true);
        b = brandRepository.save(b);
        Product p = new Product();
        p.setProductCode("OTPN_" + sfx);
        p.setName("Laptop OTPN");
        p.setModel("MOD-OTPN-" + sfx);
        p.setPrice(new BigDecimal("10000000"));
        p.setSalePercent(0);
        p.setStock(3);
        p.setActive(true);
        p.setBrand(b);
        p = productRepository.save(p);
        ProductVariant v = variantRepository.save(new ProductVariant(p, "Black", "512GB", 3));
        Order o = orderService.createOrderInstant(u, p, v, 1, "K", "1 A", "0911222333", PaymentMethod.COD, null);

        MockHttpSession s = new MockHttpSession();
        for (int i = 0; i < 2; i++) {
            String res = mockMvc.perform(post("/otp/send").session(s).with(user(u.getUsername()).roles("USER"))
                            .param("orderId", o.getId().toString()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertFalse(res.contains("demoOtpCode"), "Không được lộ mã OTP khi tắt chế độ Demo");
        }
        assertNull(s.getAttribute("DEMO_OTP_CODE_CACHE"));
    }
}
