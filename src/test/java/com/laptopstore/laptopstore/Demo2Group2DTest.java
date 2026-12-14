package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.PaymentService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Kiểm thử Nhóm 2D (mặc định app.demo.payment.enabled=false):
 * - Cấu hình SePay đọc từ properties (không hardcode)
 * - Xác thực HMAC-SHA256, đối soát thiếu tiền / thừa tiền / đúng tiền / trùng TXN / giao dịch đến muộn sau hủy
 * - Không gia hạn paymentDeadline khi refresh /checkout/sepay
 * - Chặn tuyệt đối endpoint mô phỏng /payment/demo/simulate ngoài profile demo-test
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo2Group2DTest {

    private static final String TEST_SECRET = "test-webhook-secret";

    @Autowired private MockMvc mockMvc;
    @Autowired private PaymentService paymentService;
    @Autowired private OrderService orderService;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String suffix;
    private User buyer;
    private Product product;
    private ProductVariant variant;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        Role roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));

        buyer = new User();
        buyer.setUsername("sepay_" + suffix);
        buyer.setEmail("sepay_" + suffix + "@test.local");
        buyer.setFullName("SePay Buyer");
        buyer.setPhone("0901234567");
        buyer.setPassword(passwordEncoder.encode("secret123"));
        buyer.setEnabled(true);
        buyer.setRoles(Set.of(roleUser));
        buyer = userRepository.save(buyer);

        Brand brand = new Brand();
        brand.setName("BRAND_2D_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);

        product = new Product();
        product.setProductCode("SEPAY2D_" + suffix);
        product.setName("Laptop SePay Test");
        product.setModel("MOD-2D-" + suffix);
        product.setPrice(new BigDecimal("25000000"));
        product.setSalePercent(0);
        product.setStock(10);
        product.setReservedStock(0);
        product.setActive(true);
        product.setBrand(brand);
        product = productRepository.save(product);

        variant = variantRepository.save(new ProductVariant(product, "Black", "1TB", 10));
    }

    private String sign(String rawBody) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(rawBody.getBytes(StandardCharsets.UTF_8)));
    }

    private Order createOtpVerifiedSepayOrder() {
        Order order = orderService.createOrderInstant(buyer, product, variant, 1,
                "Khach SePay", "10 Le Loi", "0901234567", PaymentMethod.SEPAY, null);
        order.setOtpVerified(true);
        return orderService.saveOrder(order);
    }

    @Test
    void sepayQrReadsFromConfiguredPropertiesNotHardcoded() {
        String qr = paymentService.generatePaymentQR(25000000L, "DH-TEST-01");
        assertTrue(qr.startsWith("https://example.test/qr?"), "URL QR phải đọc từ payment.sepay.qr-base-url");
        assertTrue(qr.contains("acc=TEST_VA"), "Số tài khoản phải đọc từ payment.sepay.va-account");
        assertTrue(qr.contains("bank=TEST_BANK"), "Ngân hàng phải đọc từ payment.sepay.bank-code");
        assertFalse(qr.contains("5282587777"), "Không được hardcode số tài khoản cũ");
    }

    @Test
    void webhookRejectsUnderpaidOverpaidMissingTxnAndConfirmsExactAmountIdempotently() throws Exception {
        Order order = createOtpVerifiedSepayOrder();

        // 1. Chữ ký sai -> 401
        String badBody = "{\"orderCode\":\"" + order.getOrderCode() + "\",\"transactionId\":\"TXN-BAD-" + suffix + "\",\"status\":\"SUCCESS\",\"amount\":25000000}";
        mockMvc.perform(post("/payment/webhook/sepay")
                        .header("X-SePay-Signature", "invalid-sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badBody))
                .andExpect(status().isUnauthorized());

        // 2. Thiếu transactionId -> 400
        String noTxnBody = "{\"orderCode\":\"" + order.getOrderCode() + "\",\"status\":\"SUCCESS\",\"amount\":25000000}";
        mockMvc.perform(post("/payment/webhook/sepay")
                        .header("X-SePay-Signature", sign(noTxnBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(noTxnBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.outcome").value("MISSING_TRANSACTION_ID"));

        // 3. Thanh toán THIẾU TIỀN (10tr / 25tr) -> KHÔNG xác nhận PAID, lưu đối soát UNDERPAID
        String underBody = "{\"orderCode\":\"" + order.getOrderCode() + "\",\"transactionId\":\"TXN-UNDER-" + suffix + "\",\"status\":\"SUCCESS\",\"amount\":10000000}";
        mockMvc.perform(post("/payment/webhook/sepay")
                        .header("X-SePay-Signature", sign(underBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(underBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.outcome").value("UNDERPAID"));

        Order afterUnder = orderRepository.findById(order.getId()).orElseThrow();
        assertEquals(OrderStatus.CHO_THANH_TOAN, afterUnder.getOrderStatus());
        assertEquals(PaymentStatus.PENDING, afterUnder.getPayment().getStatus());
        assertTrue(afterUnder.getPayment().getReconciliationNote().contains("thiếu tiền"));

        // 4. Thanh toán THỪA TIỀN (26tr / 25tr) -> KHÔNG tự xác nhận PAID, lưu đối soát OVERPAID
        String overBody = "{\"orderCode\":\"" + order.getOrderCode() + "\",\"transactionId\":\"TXN-OVER-" + suffix + "\",\"status\":\"SUCCESS\",\"amount\":26000000}";
        mockMvc.perform(post("/payment/webhook/sepay")
                        .header("X-SePay-Signature", sign(overBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(overBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.outcome").value("OVERPAID"));

        Order afterOver = orderRepository.findById(order.getId()).orElseThrow();
        assertEquals(OrderStatus.CHO_THANH_TOAN, afterOver.getOrderStatus());
        assertEquals(PaymentStatus.PENDING, afterOver.getPayment().getStatus());
        assertTrue(afterOver.getPayment().getReconciliationNote().contains("thừa tiền"));

        // 4b. [DEMO-5A-E, D-10/D-11 đã chốt 2026-12-08] Đơn đã nhận dư (36tr): chuyển thêm đúng 25tr KHÔNG tự thành PAID, chỉ ADMIN được chấp nhận.
        // Trước đó bước này là PAID. Các kiểm tra PAID bên dưới giữ nguyên, trên một đơn chưa nhận tiền nào.
        String moreBody = "{\"orderCode\":\"" + order.getOrderCode() + "\",\"transactionId\":\"TXN-MORE-" + suffix + "\",\"status\":\"SUCCESS\",\"amount\":25000000}";
        mockMvc.perform(post("/payment/webhook/sepay")
                        .header("X-SePay-Signature", sign(moreBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(moreBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.outcome").value("OVERPAID"));
        assertEquals(PaymentStatus.PENDING, orderRepository.findById(order.getId()).orElseThrow().getPayment().getStatus());
        order = createOtpVerifiedSepayOrder();

        // 5. Thanh toán ĐÚNG SỐ TIỀN (25tr) -> Xác nhận PAID, simulatedDemo=false, chuyển CHO_XAC_NHAN
        String exactTxn = "TXN-EXACT-" + suffix;
        String exactBody = "{\"orderCode\":\"" + order.getOrderCode() + "\",\"transactionId\":\"" + exactTxn + "\",\"status\":\"SUCCESS\",\"amount\":25000000}";
        mockMvc.perform(post("/payment/webhook/sepay")
                        .header("X-SePay-Signature", sign(exactBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(exactBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.outcome").value("PAID"));

        Order afterExact = orderRepository.findById(order.getId()).orElseThrow();
        assertEquals(OrderStatus.CHO_XAC_NHAN, afterExact.getOrderStatus());
        assertEquals(PaymentStatus.PAID, afterExact.getPayment().getStatus());
        assertFalse(afterExact.getPayment().isSimulatedDemo(), "Giao dịch webhook thật phải có simulatedDemo=false");

        // 6. Gửi lại đúng giao dịch trùng (Idempotency) -> DUPLICATE
        mockMvc.perform(post("/payment/webhook/sepay")
                        .header("X-SePay-Signature", sign(exactBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(exactBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("DUPLICATE"));
    }

    @Test
    void lateWebhookAfterCancelledOrderRecordsReconciliationAndDoesNotMarkPaid() throws Exception {
        Order order = createOtpVerifiedSepayOrder();
        orderService.cancelOrder(order.getId());

        String lateBody = "{\"orderCode\":\"" + order.getOrderCode() + "\",\"transactionId\":\"TXN-LATE-" + suffix + "\",\"status\":\"SUCCESS\",\"amount\":25000000}";
        mockMvc.perform(post("/payment/webhook/sepay")
                        .header("X-SePay-Signature", sign(lateBody))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(lateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.outcome").value("LATE_AFTER_CANCEL"));

        Order reloaded = orderRepository.findById(order.getId()).orElseThrow();
        assertEquals(OrderStatus.DA_HUY, reloaded.getOrderStatus());
        assertFalse(reloaded.getPayment().getStatus().isPaid());
        assertTrue(reloaded.getPayment().getReconciliationNote().contains("đến muộn"));
    }

    @Test
    void refreshingSepayPageDoesNotExtendPaymentDeadlineAndDemoEndpointBlockedByDefault() throws Exception {
        Order order = createOtpVerifiedSepayOrder();
        LocalDateTime fixedDeadline = LocalDateTime.now().plusMinutes(7).withNano(0);
        order.setPaymentDeadline(fixedDeadline);
        orderService.saveOrder(order);

        // Refresh trang /checkout/sepay 2 lần liên tiếp -> deadline KHÔNG được gia hạn lại thành +15 phút
        mockMvc.perform(get("/checkout/sepay")
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(model().attribute("demoPaymentEnabled", false));

        mockMvc.perform(get("/checkout/sepay")
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("orderId", order.getId().toString()))
                .andExpect(status().isOk());

        LocalDateTime afterRefresh = orderRepository.findById(order.getId()).orElseThrow().getPaymentDeadline();
        assertEquals(fixedDeadline, afterRefresh.withNano(0), "Refresh /checkout/sepay tuyệt đối không được gia hạn paymentDeadline");

        // Endpoint mô phỏng bị khóa cứng (403) khi app.demo.payment.enabled=false
        mockMvc.perform(post("/payment/demo/simulate")
                        .with(user(buyer.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("orderId", order.getId().toString())
                        .param("outcome", "SUCCESS"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("chưa khả dụng")));
    }
}
