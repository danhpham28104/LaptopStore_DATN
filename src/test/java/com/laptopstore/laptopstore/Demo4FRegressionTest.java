package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.Service.OrderPlacementService;
import com.laptopstore.laptopstore.dto.CheckoutSnapshot;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * [DEMO-4F-C] Hồi quy bổ sung cho DEMO-4F: CSRF, truy cập ẩn danh, giới hạn snapshot mỗi session, hai tab Checkout,
 * tính chất của snapshot (gộp dòng, tuần tự hóa) và dấu vân tay yêu cầu Mua ngay.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4FRegressionTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private CartService cartService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private CheckoutIdempotencyRepository idemRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private TransactionTemplate tx;

    private String sfx;
    private User buyer;
    private Address address;
    private ProductVariant variant;

    @BeforeEach
    void setUp() {
        sfx = UUID.randomUUID().toString().substring(0, 8);
        Role role = roleRepository.findByName("ROLE_USER").orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        Brand b = new Brand();
        b.setName("BRAND_4FC_" + sfx);
        b.setActive(true);
        b = brandRepository.save(b);
        User u = new User();
        u.setUsername("reg4f_" + sfx);
        u.setEmail(u.getUsername() + "@test.local");
        u.setFullName("Reg 4F");
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(role));
        buyer = userRepository.save(u);
        Product p = new Product();
        p.setProductCode("C4F_" + sfx);
        p.setName("Laptop C4F " + sfx);
        p.setModel("C4F-" + sfx);
        p.setPrice(new BigDecimal("12000000"));
        p.setSalePercent(0);
        p.setStock(10);
        p.setReservedStock(0);
        p.setActive(true);
        p.setBrand(b);
        p = productRepository.save(p);
        ProductVariant v = new ProductVariant(p, "Black", "512GB", 10);
        v.setReservedStock(0);
        variant = variantRepository.save(v);
        tx.executeWithoutResult(st -> cartService.addToCart(
                cartService.getOrCreateCart(userRepository.findById(buyer.getId()).orElseThrow()),
                productRepository.findById(variant.getProduct().getId()).orElseThrow(), variant, 1));
        Address a = new Address();
        a.setFullName("Khach C4F");
        a.setPhone("0901234567");
        a.setAddressLine("1 Le Loi");
        a.setWard("P1");
        a.setDistrict("Q1");
        a.setCity("HCM");
        a.setUser(buyer);
        address = addressRepository.save(a);
    }

    private String openCheckout(MockHttpSession s) throws Exception {
        return String.valueOf(mockMvc.perform(get("/checkout").session(s).with(user(buyer.getUsername()).roles("USER")))
                .andReturn().getModelAndView().getModel().get("checkoutToken"));
    }

    private MvcResult place(MockHttpSession s, String token, boolean withCsrf) throws Exception {
        var req = post("/checkout/place").session(s).with(user(buyer.getUsername()).roles("USER"))
                .param("addressId", address.getId().toString()).param("paymentMethod", "COD")
                .param("checkoutToken", token);
        if (withCsrf) req = req.with(csrf());
        return mockMvc.perform(req).andReturn();
    }

    @Test
    void c01_postWithoutCsrfIsForbiddenAndCreatesNothing() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s);
        long orders = orderRepository.count();
        long idem = idemRepository.count();

        assertEquals(403, place(s, token, false).getResponse().getStatus(), "Cart checkout không CSRF -> 403");
        assertEquals(403, mockMvc.perform(post("/checkout/place").with(user(buyer.getUsername()).roles("USER"))
                .param("productId", variant.getProduct().getId().toString()).param("variantId", variant.getId().toString())
                .param("quantity", "1").param("addressId", address.getId().toString()).param("paymentMethod", "COD")
                .param("idempotencyKey", UUID.randomUUID().toString())).andReturn().getResponse().getStatus(),
                "Mua ngay không CSRF -> 403");
        assertEquals(orders, orderRepository.count());
        assertEquals(idem, idemRepository.count());

        // Token chưa bị tiêu thụ bởi request bị chặn -> form hợp lệ vẫn đặt được
        assertTrue(place(s, token, true).getResponse().getRedirectedUrl().startsWith("/otp/verify"));
    }

    @Test
    void c02_anonymousCannotOpenOrPlace() throws Exception {
        MvcResult page = mockMvc.perform(get("/checkout")).andReturn();
        assertTrue(page.getResponse().getStatus() == 302 || page.getResponse().getStatus() == 401
                || page.getResponse().getStatus() == 403, "Ẩn danh không mở được Checkout");
        long orders = orderRepository.count();
        MvcResult r = mockMvc.perform(post("/checkout/place").with(csrf())
                .param("addressId", address.getId().toString()).param("paymentMethod", "COD")
                .param("checkoutToken", UUID.randomUUID().toString())).andReturn();
        assertNotEquals(500, r.getResponse().getStatus());
        assertNotEquals(200, r.getResponse().getStatus());
        assertEquals(orders, orderRepository.count());
    }

    @Test
    void c03_sessionKeepsAtMostTenSnapshotsOldestIsRejected() throws Exception {
        MockHttpSession s = new MockHttpSession();
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < 12; i++) tokens.add(openCheckout(s));
        long orders = orderRepository.count();

        MvcResult oldest = place(s, tokens.get(0), true);
        assertEquals("/checkout", oldest.getResponse().getRedirectedUrl(), "Snapshot cũ nhất đã bị loại khỏi session");
        assertEquals(orders, orderRepository.count());
        assertTrue(place(s, tokens.get(11), true).getResponse().getRedirectedUrl().startsWith("/otp/verify"));
    }

    @Test
    void c04_twoCheckoutTabsOnlyOneOrder() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String tab1 = openCheckout(s);
        String tab2 = openCheckout(s);
        assertNotEquals(tab1, tab2);
        long orders = orderRepository.count();
        long payments = paymentRepository.count();

        assertTrue(place(s, tab1, true).getResponse().getRedirectedUrl().startsWith("/otp/verify"));
        MvcResult second = place(s, tab2, true);
        assertNotEquals(500, second.getResponse().getStatus());
        assertEquals("/checkout", second.getResponse().getRedirectedUrl(), "Tab 2: giỏ đã thành đơn -> không đặt lần hai");
        assertEquals(orders + 1, orderRepository.count());
        assertEquals(payments + 1, paymentRepository.count());
        assertEquals(1, variantRepository.findById(variant.getId()).orElseThrow().getReservedStock());
    }

    @Test
    void c05_snapshotMergesDuplicateLinesAndSurvivesSessionSerialization() throws Exception {
        List<CheckoutSnapshot.Line> lines = List.of(
                new CheckoutSnapshot.Line(1L, 10L, 1, new BigDecimal("100.00"), "A"),
                new CheckoutSnapshot.Line(1L, 10L, 2, new BigDecimal("100"), "A"),
                new CheckoutSnapshot.Line(2L, null, 1, new BigDecimal("50"), "B"));
        CheckoutSnapshot snap = new CheckoutSnapshot("t", 7L, 3L, lines, Instant.now());

        assertTrue(snap.differencesFrom(List.of(
                new CheckoutSnapshot.Line(2L, null, 1, new BigDecimal("50.00"), "B"),
                new CheckoutSnapshot.Line(1L, 10L, 3, new BigDecimal("100"), "A"))).isEmpty(),
                "Gộp dòng trùng, không phụ thuộc thứ tự và scale BigDecimal");
        List<String> diffs = snap.differencesFrom(List.of(new CheckoutSnapshot.Line(1L, 10L, 3, new BigDecimal("100"), "A")));
        assertEquals(1, diffs.size());
        assertTrue(diffs.get(0).startsWith("Đã bị xóa khỏi giỏ: B"));

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(bos)) { oos.writeObject(snap); }
        CheckoutSnapshot back;
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(bos.toByteArray()))) {
            back = (CheckoutSnapshot) ois.readObject();
        }
        assertEquals(snap.canonical(), back.canonical(), "Session lưu/khôi phục không làm đổi snapshot");
        assertEquals(snap.getUserId(), back.getUserId());
    }

    @Test
    void c06_buyNowRequestHashIsDeterministicAndCoversEveryField() {
        String base = OrderPlacementService.requestHash(1L, 2L, 3L, 1, PaymentMethod.COD, 4L, " sale10 ", new BigDecimal("10000000"));
        assertEquals(base, OrderPlacementService.requestHash(1L, 2L, 3L, 1, PaymentMethod.COD, 4L, "SALE10", new BigDecimal("10000000.00")),
                "Chuẩn hóa mã voucher (trim, hoa) và scale đơn giá");
        assertEquals(64, base.length());
        Set<String> variants = new HashSet<>(List.of(
                OrderPlacementService.requestHash(9L, 2L, 3L, 1, PaymentMethod.COD, 4L, "SALE10", new BigDecimal("10000000")),
                OrderPlacementService.requestHash(1L, 9L, 3L, 1, PaymentMethod.COD, 4L, "SALE10", new BigDecimal("10000000")),
                OrderPlacementService.requestHash(1L, 2L, 9L, 1, PaymentMethod.COD, 4L, "SALE10", new BigDecimal("10000000")),
                OrderPlacementService.requestHash(1L, 2L, 3L, 2, PaymentMethod.COD, 4L, "SALE10", new BigDecimal("10000000")),
                OrderPlacementService.requestHash(1L, 2L, 3L, 1, PaymentMethod.SEPAY, 4L, "SALE10", new BigDecimal("10000000")),
                OrderPlacementService.requestHash(1L, 2L, 3L, 1, PaymentMethod.COD, 9L, "SALE10", new BigDecimal("10000000")),
                OrderPlacementService.requestHash(1L, 2L, 3L, 1, PaymentMethod.COD, 4L, null, new BigDecimal("10000000")),
                OrderPlacementService.requestHash(1L, 2L, 3L, 1, PaymentMethod.COD, 4L, "SALE10", new BigDecimal("9000000"))));
        assertEquals(8, variants.size());
        assertFalse(variants.contains(base), "Mỗi trường đều làm đổi dấu vân tay");
    }
}
