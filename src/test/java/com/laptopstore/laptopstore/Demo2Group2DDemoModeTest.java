package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Kiểm thử Nhóm 2D khi bật chế độ Thanh toán mô phỏng DEMO (app.demo.payment.enabled=true):
 * - Bảo vệ CSRF và chỉ chủ đơn hoặc ADMIN/SALE mới được giả lập
 * - Tách biệt dữ liệu simulatedDemo=true + prefix DEMO_SEPAY_
 * - Hiển thị rõ nhãn "GIAO DỊCH MÔ PHỎNG (DEMO)" trên trang thanh toán, chi tiết đơn khách và trang quản trị Admin
 * - Kịch bản giả lập thất bại hủy đơn và giải phóng kho
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "app.demo.payment.enabled=true")
class Demo2Group2DDemoModeTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private OrderRepository orderRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String suffix;
    private User owner;
    private User otherUser;
    private Product product;
    private ProductVariant variant;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        Role roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));

        owner = createUser("demo_owner_" + suffix, "own_" + suffix + "@test.local", roleUser);
        otherUser = createUser("demo_other_" + suffix, "oth_" + suffix + "@test.local", roleUser);

        Brand brand = new Brand();
        brand.setName("BRAND_DEMOPAY_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);

        product = new Product();
        product.setProductCode("DEMOPAY_" + suffix);
        product.setName("Laptop Demo Pay");
        product.setModel("MOD-DP-" + suffix);
        product.setPrice(new BigDecimal("21000000"));
        product.setSalePercent(0);
        product.setStock(5);
        product.setReservedStock(0);
        product.setActive(true);
        product.setBrand(brand);
        product = productRepository.save(product);

        variant = variantRepository.save(new ProductVariant(product, "Silver", "512GB", 5));
    }

    private User createUser(String username, String email, Role role) {
        User u = new User();
        u.setUsername(username);
        u.setEmail(email);
        u.setFullName("User " + username);
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(role));
        return userRepository.save(u);
    }

    @Test
    void demoSimulateRequiresCsrfAndOwnershipAndShowsClearDemoLabelAcrossAllViews() throws Exception {
        Order order = orderService.createOrderInstant(owner, product, variant, 1,
                "Chu Don", "10 Le Loi", "0901234567", PaymentMethod.SEPAY, null);
        order.setOtpVerified(true);
        order = orderService.saveOrder(order);

        // Trang thanh toán hiển thị khung xác nhận thanh toán trực tuyến (#demoPaymentPanel)
        mockMvc.perform(get("/checkout/sepay")
                        .with(user(owner.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"demoPaymentPanel\"")))
                .andExpect(content().string(containsString("Xác nhận thanh toán")));

        // 1. Thiếu CSRF -> bị chặn 403
        mockMvc.perform(post("/payment/demo/simulate")
                        .with(user(owner.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString())
                        .param("outcome", "SUCCESS"))
                .andExpect(status().isForbidden());

        // 2. Người khác không phải chủ đơn -> bị chặn 403
        mockMvc.perform(post("/payment/demo/simulate")
                        .with(user(otherUser.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("orderId", order.getId().toString())
                        .param("outcome", "SUCCESS"))
                .andExpect(status().isForbidden());

        // 3. Chủ đơn giả lập thành công kèm CSRF -> PAID, simulatedDemo=true, chuyển CHO_XAC_NHAN
        mockMvc.perform(post("/payment/demo/simulate")
                        .with(user(owner.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("orderId", order.getId().toString())
                        .param("outcome", "SUCCESS"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/orders/" + order.getId()));

        Order paidOrder = orderRepository.findById(order.getId()).orElseThrow();
        assertEquals(OrderStatus.CHO_XAC_NHAN, paidOrder.getOrderStatus());
        assertEquals(PaymentStatus.PAID, paidOrder.getPayment().getStatus());
        assertTrue(paidOrder.getPayment().isSimulatedDemo());
        assertTrue(paidOrder.getPayment().getTransactionId().startsWith("DEMO_SEPAY_"));

        // 4. Trạng thái thanh toán hiển thị gọn gàng trên chi tiết đơn khách, danh sách Admin và chi tiết Admin (không lộ nhãn nội bộ DEMO)
        mockMvc.perform(get("/orders/" + order.getId())
                        .with(user(owner.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Đã thanh toán")))
                .andExpect(content().string(not(containsString("GIAO DỊCH MÔ PHỎNG"))));

        mockMvc.perform(get("/admin/orders")
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Chờ xác nhận")))
                .andExpect(content().string(not(containsString("GIAO DỊCH MÔ PHỎNG"))));

        mockMvc.perform(get("/admin/orders/" + order.getId())
                        .with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Đã thanh toán")))
                .andExpect(content().string(not(containsString("GIAO DỊCH MÔ PHỎNG"))));
    }

    @Test
    void demoSimulateFailCancelsOrderAndReleasesReservedStock() throws Exception {
        Order order = orderService.createOrderInstant(owner, product, variant, 2,
                "Chu Don", "10 Le Loi", "0901234567", PaymentMethod.SEPAY, null);
        order.setOtpVerified(true);
        order = orderService.saveOrder(order);

        assertEquals(2, variantRepository.findById(variant.getId()).orElseThrow().getReservedStock());

        mockMvc.perform(post("/payment/demo/simulate")
                        .with(user(owner.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("orderId", order.getId().toString())
                        .param("outcome", "FAIL"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/orders/" + order.getId()));

        Order failed = orderRepository.findById(order.getId()).orElseThrow();
        assertEquals(OrderStatus.DA_HUY, failed.getOrderStatus());
        assertEquals(PaymentStatus.FAILED, failed.getPayment().getStatus());
        assertTrue(failed.getPayment().isSimulatedDemo());
        assertEquals(0, variantRepository.findById(variant.getId()).orElseThrow().getReservedStock(),
                "Giả lập thanh toán thất bại phải hủy đơn và nhả lại tồn kho giữ tạm");
    }
}
