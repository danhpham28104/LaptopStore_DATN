package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.Service.CheckoutSnapshotService;
import com.laptopstore.laptopstore.Service.OrderPlacementService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * [DEMO-4F-A] Checkout chỉ tạo đơn đúng nội dung khách đã xác nhận (snapshot phía server, so khớp dưới khóa giỏ).
 *
 * <p>Mọi request đi qua MockMvc thật (Security + CSRF + OSIV). Token snapshot lấy từ {@code GET /checkout} trong cùng
 * {@link MockHttpSession}. Race được điều phối bằng {@link CountDownLatch} trên spy {@link OrderPlacementService}
 * (điểm dừng: sau mọi kiểm tra của controller, trước giao dịch tạo đơn).</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4FCheckoutSnapshotTest {

    @Autowired private MockMvc mockMvc;
    @MockitoSpyBean private OrderPlacementService placementSpy;
    @Autowired private CheckoutSnapshotService snapshotService;
    @Autowired private CartService cartService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderItemRepository orderItemRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private VoucherUsageRepository voucherUsageRepository;
    @Autowired private StockLogRepository stockLogRepository;
    @Autowired private CartRepository cartRepository;
    @Autowired private CartItemRepository cartItemRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private TransactionTemplate tx;

    private String sfx;
    private Role role;
    private Brand brand;
    private User buyer;
    private Address address;
    private ProductVariant laptop;   // 10.000.000
    private ProductVariant mouse;    //    500.000
    private ProductVariant bag;      //    500.000 (cùng giá với mouse)

    @BeforeEach
    void setUp() {
        sfx = UUID.randomUUID().toString().substring(0, 8);
        role = roleRepository.findByName("ROLE_USER").orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        Brand b = new Brand();
        b.setName("BRAND_4F_" + sfx);
        b.setActive(true);
        brand = brandRepository.save(b);

        buyer = newUser("snap4f_");
        address = newAddress(buyer);
        laptop = variant(product("LAP", 10_000_000));
        mouse = variant(product("MOU", 500_000));
        bag = variant(product("BAG", 500_000));
        addToCart(buyer, laptop, 1);
        addToCart(buyer, mouse, 1);
    }

    @AfterEach
    void resetClock() {
        snapshotService.setClockForTest(null);
    }

    // ───────────────────────── dữ liệu ─────────────────────────

    private User newUser(String prefix) {
        User u = new User();
        u.setUsername(prefix + sfx + "_" + UUID.randomUUID().toString().substring(0, 4));
        u.setEmail(u.getUsername() + "@test.local");
        u.setFullName("Snapshot 4F");
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(role));
        return userRepository.save(u);
    }

    private Address newAddress(User owner) {
        Address a = new Address();
        a.setFullName("Khach 4F");
        a.setPhone("0901234567");
        a.setAddressLine("1 Le Loi");
        a.setWard("P1");
        a.setDistrict("Q1");
        a.setCity("HCM");
        a.setUser(owner);
        return addressRepository.save(a);
    }

    private Product product(String code, long price) {
        Product p = new Product();
        p.setProductCode("S4F_" + code + "_" + sfx);
        p.setName("SP 4F " + code + " " + sfx);
        p.setModel("S4F-" + code + "-" + sfx);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(0);
        p.setStock(10);
        p.setReservedStock(0);
        p.setActive(true);
        p.setBrand(brand);
        return productRepository.save(p);
    }

    private ProductVariant variant(Product p) {
        ProductVariant v = new ProductVariant(p, "Black", "Std", 10);
        v.setReservedStock(0);
        return variantRepository.save(v);
    }

    private void addToCart(User u, ProductVariant v, int qty) {
        tx.executeWithoutResult(st -> {
            Cart cart = cartService.getOrCreateCart(userRepository.findById(u.getId()).orElseThrow());
            cartService.addToCart(cart, v.getProduct(), v, qty);
        });
    }

    private Voucher voucher(long fixedDiscount, int qty) {
        Voucher v = new Voucher();
        v.setCode("S4F_" + sfx);
        v.setDiscountType("FIXED");
        v.setDiscountValue(BigDecimal.valueOf(fixedDiscount));
        v.setMinOrderValue(BigDecimal.ZERO);
        v.setQuantity(qty);
        v.setStartDate(LocalDateTime.now().minusDays(1));
        v.setEndDate(LocalDateTime.now().plusDays(5));
        v.setActive(true);
        return voucherRepository.save(v);
    }

    private CartItem cartItemOf(User u, ProductVariant v) {
        Long cartId = cartRepository.findByUser_Id(u.getId()).orElseThrow().getId();
        return cartItemRepository.findByCart_Id(cartId).stream()
                .filter(i -> i.getVariant().getId().equals(v.getId())).findFirst().orElseThrow();
    }

    private int reserved(ProductVariant v) {
        return variantRepository.findById(v.getId()).orElseThrow().getReservedStock();
    }

    // ───────────────────────── HTTP ─────────────────────────

    /** Mở trang Checkout như trình duyệt: trả token snapshot đã đặt trong model/hidden input. */
    private String openCheckout(MockHttpSession session, User u) throws Exception {
        MvcResult r = mockMvc.perform(get("/checkout").session(session).with(user(u.getUsername()).roles("USER")))
                .andReturn();
        assertEquals(200, r.getResponse().getStatus(), "Trang Checkout mở được");
        Object token = r.getModelAndView().getModel().get("checkoutToken");
        assertNotNull(token, "Checkout phải phát hành token snapshot");
        assertTrue(r.getResponse().getContentAsString().contains("name=\"checkoutToken\""),
                "Form phải mang hidden input checkoutToken");
        return token.toString();
    }

    private MockHttpServletRequestBuilder placeRequest(MockHttpSession session, User u, Address addr, String token) {
        MockHttpServletRequestBuilder req = post("/checkout/place").session(session).with(csrf())
                .with(user(u.getUsername()).roles("USER"))
                .param("addressId", addr.getId().toString())
                .param("paymentMethod", "COD");
        if (token != null) req = req.param("checkoutToken", token);
        return req;
    }

    private MvcResult place(MockHttpSession session, String token) throws Exception {
        return mockMvc.perform(placeRequest(session, buyer, address, token)).andReturn();
    }

    private record Counts(long orders, long payments, long stockLogs, long voucherUsages) {}

    private Counts counts() {
        return new Counts(orderRepository.count(), paymentRepository.count(),
                stockLogRepository.count(), voucherUsageRepository.count());
    }

    private Long orderIdOf(MvcResult r) {
        assertEquals(302, r.getResponse().getStatus());
        String url = r.getResponse().getRedirectedUrl();
        assertNotNull(url);
        assertTrue(url.startsWith("/otp/verify?orderId="), "Phải tạo đơn và sang OTP: " + url);
        return Long.valueOf(url.substring(url.indexOf('=') + 1));
    }

    /** Bị từ chối đúng cách: không 500, quay về /checkout, có thông báo, KHÔNG ghi bất kỳ dữ liệu nghiệp vụ nào. */
    @SuppressWarnings("unchecked")
    private List<String> assertRejected(MvcResult r, Counts before) {
        assertNotEquals(500, r.getResponse().getStatus(), "Không được HTTP 500");
        assertEquals(302, r.getResponse().getStatus());
        assertEquals("/checkout", r.getResponse().getRedirectedUrl(), "Quay về Checkout để xác nhận lại");
        assertNotNull(r.getFlashMap().get("error"), "Phải có thông báo cho khách");
        Counts after = counts();
        assertEquals(before.orders(), after.orders(), "Không tạo Order");
        assertEquals(before.payments(), after.payments(), "Không tạo Payment");
        assertEquals(before.stockLogs(), after.stockLogs(), "Không ghi StockLog");
        assertEquals(before.voucherUsages(), after.voucherUsages(), "Không ghi VoucherUsage");
        assertEquals(0, reserved(laptop), "Không giữ kho laptop");
        assertEquals(0, reserved(mouse), "Không giữ kho mouse");
        assertEquals(0, reserved(bag), "Không giữ kho bag");
        Object changes = r.getFlashMap().get("checkoutChanges");
        return changes == null ? List.of() : (List<String>) changes;
    }

    private void assertCartUntouched(int expectedLines) {
        Long cartId = cartRepository.findByUser_Id(buyer.getId()).orElseThrow().getId();
        assertEquals(expectedLines, cartItemRepository.findByCart_Id(cartId).size(), "Không xóa CartItem khi từ chối");
    }

    /** Chặn request đặt hàng ngay trước giao dịch (đã qua mọi kiểm tra controller), chạy {@code meanwhile}, rồi thả. */
    private MvcResult placeWhile(MockHttpSession session, String token, String voucher, String expectedDiscount,
                                 Runnable meanwhile) throws Exception {
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean first = new java.util.concurrent.atomic.AtomicBoolean(true);
        doAnswer(inv -> {
            if (first.compareAndSet(true, false)) {      // chỉ chặn request được điều phối; request khác chạy thẳng
                reached.countDown();
                assertTrue(release.await(30, TimeUnit.SECONDS), "Request không được thả");
            }
            return inv.callRealMethod();
        }).when(placementSpy).placeFromCart(any(), any(), any(), any(), any(), any(), any(), any());

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> f = pool.submit(() -> {
                MockHttpServletRequestBuilder req = placeRequest(session, buyer, address, token);
                if (voucher != null) req = req.param("voucherCode", voucher);
                if (expectedDiscount != null) req = req.param("expectedDiscount", expectedDiscount);
                return mockMvc.perform(req).andReturn();
            });
            assertTrue(reached.await(30, TimeUnit.SECONDS), "Request phải tới điểm dừng trước giao dịch");
            meanwhile.run();
            release.countDown();
            return f.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private void otherTab(MockHttpServletRequestBuilder req) {
        try {
            MvcResult r = mockMvc.perform(req.with(csrf()).with(user(buyer.getUsername()).roles("USER"))).andReturn();
            assertTrue(r.getResponse().getStatus() < 400, "Tab khác thao tác thành công");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ───────────────────────── 1. luồng bình thường ─────────────────────────

    @Test
    void a01_normalFlowCreatesExactlyConfirmedOrderAndConsumesToken() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Counts before = counts();

        Long orderId = orderIdOf(place(s, token));

        assertEquals(before.orders() + 1, orderRepository.count());
        assertEquals(before.payments() + 1, paymentRepository.count());
        List<OrderItem> items = orderItemRepository.findByOrder_Id(orderId);
        assertEquals(2, items.size());
        Order o = orderRepository.findById(orderId).orElseThrow();
        assertEquals(0, new BigDecimal("10500000").compareTo(o.getTotalAmount()));
        assertEquals(1, reserved(laptop));
        assertEquals(1, reserved(mouse));
        assertCartUntouched(0);

        // Gửi lại đúng form cũ (Back / bfcache / F5) -> token đã tiêu thụ, không có đơn thứ hai
        addToCart(buyer, laptop, 1);
        Counts afterFirst = counts();
        MvcResult replay = place(s, token);
        assertRejected2(replay, afterFirst);
        assertTrue(replay.getFlashMap().get("error").toString().contains("đã được sử dụng"),
                replay.getFlashMap().get("error").toString());
    }

    /** Như assertRejected nhưng không đòi kho = 0 (đã có đơn hợp lệ trước đó). */
    private void assertRejected2(MvcResult r, Counts before) {
        assertNotEquals(500, r.getResponse().getStatus());
        assertEquals("/checkout", r.getResponse().getRedirectedUrl());
        Counts after = counts();
        assertEquals(before, after, "Không ghi Order/Payment/StockLog/VoucherUsage");
    }

    // ───────────────────────── 2–6. giỏ thay đổi ─────────────────────────

    @Test
    void a02_itemRemovedBeforeSubmitIsRejectedWithDifference() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        otherTab(post("/cart/remove").param("itemId", cartItemOf(buyer, mouse).getId().toString()));
        Counts before = counts();

        List<String> changes = assertRejected(place(s, token), before);
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("Đã bị xóa khỏi giỏ")), changes.toString());
        assertCartUntouched(1);
    }

    @Test
    void a03_itemRemovedInsideRaceWindowIsRejectedUnderLock() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Counts before = counts();
        CartItem toRemove = cartItemOf(buyer, mouse);

        MvcResult r = placeWhile(s, token, null, null,
                () -> otherTab(post("/cart/remove").param("itemId", toRemove.getId().toString())));

        List<String> changes = assertRejected(r, before);
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("Đã bị xóa khỏi giỏ")), changes.toString());
        assertCartUntouched(1);
    }

    @Test
    void a04_itemAddedInAnotherTabIsRejected() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        addToCart(buyer, bag, 1);
        Counts before = counts();

        List<String> changes = assertRejected(place(s, token), before);
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("Được thêm vào giỏ")), changes.toString());
        assertCartUntouched(3);
    }

    @Test
    void a04b_itemAddedInsideRaceWindowIsRejectedUnderLock() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Counts before = counts();

        MvcResult r = placeWhile(s, token, null, null, () -> addToCart(buyer, bag, 1));

        List<String> changes = assertRejected(r, before);
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("Được thêm vào giỏ")), changes.toString());
    }

    @Test
    void a05_quantityChangedIsRejected() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        addToCart(buyer, mouse, 1); // mouse: 1 -> 2
        Counts before = counts();

        List<String> changes = assertRejected(place(s, token), before);
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("Số lượng") && c.contains("1 → 2")), changes.toString());
    }

    @Test
    void a06_sameSubtotalButDifferentItemsIsRejected() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        // Đổi mouse (500k) lấy bag (500k): tổng tiền giữ nguyên 10.500.000
        otherTab(post("/cart/remove").param("itemId", cartItemOf(buyer, mouse).getId().toString()));
        addToCart(buyer, bag, 1);
        Counts before = counts();

        MvcResult r = mockMvc.perform(placeRequest(s, buyer, address, token)
                .param("expectedSubtotal", "10500000")).andReturn();

        List<String> changes = assertRejected(r, before);
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("Đã bị xóa khỏi giỏ")), changes.toString());
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("Được thêm vào giỏ")), changes.toString());
    }

    // ───────────────────────── 7. giá thay đổi ─────────────────────────

    @Test
    void a07_priceChangedBeforeSubmitUsesExistingConfirmFlowThenNewSnapshot() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String oldToken = openCheckout(s, buyer);
        Product p = productRepository.findById(mouse.getProduct().getId()).orElseThrow();
        p.setPrice(BigDecimal.valueOf(700_000));
        productRepository.save(p);
        Counts before = counts();

        MvcResult warned = place(s, oldToken);
        assertEquals("/checkout", warned.getResponse().getRedirectedUrl());
        assertNotNull(warned.getFlashMap().get("priceChangeWarning"), "Giữ luồng cảnh báo đổi giá DEMO-2");
        assertEquals(before, counts());

        // Token cũ + tích xác nhận (giả mạo) vẫn bị từ chối: khách chưa từng thấy giá 700k
        MvcResult forged = mockMvc.perform(placeRequest(s, buyer, address, oldToken)
                .param("confirmPriceChange", "true")).andReturn();
        List<String> changes = assertRejected(forged, before);
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("Giá ")), changes.toString());

        // Mở lại Checkout (thấy giá mới) rồi xác nhận -> đơn đúng giá mới
        String newToken = openCheckout(s, buyer);
        Long orderId = orderIdOf(mockMvc.perform(placeRequest(s, buyer, address, newToken)
                .param("confirmPriceChange", "true")).andReturn());
        assertEquals(0, new BigDecimal("10700000").compareTo(orderRepository.findById(orderId).orElseThrow().getTotalAmount()));
    }

    @Test
    void a07b_priceChangedInsideRaceWindowIsRejectedUnderLock() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Counts before = counts();

        MvcResult r = placeWhile(s, token, null, null, () -> tx.executeWithoutResult(st -> {
            Product p = productRepository.findById(mouse.getProduct().getId()).orElseThrow();
            p.setPrice(BigDecimal.valueOf(900_000));
            productRepository.save(p);
        }));

        List<String> changes = assertRejected(r, before);
        assertTrue(changes.stream().anyMatch(c -> c.startsWith("Giá ")), changes.toString());
    }

    // ───────────────────────── 8. voucher ─────────────────────────

    @Test
    void a08_voucherPreviewMatchesThenOrderCreated() throws Exception {
        Voucher v = voucher(100_000, 5);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Long orderId = orderIdOf(mockMvc.perform(placeRequest(s, buyer, address, token)
                .param("voucherCode", v.getCode()).param("expectedDiscount", "100000")).andReturn());
        Order o = orderRepository.findById(orderId).orElseThrow();
        assertEquals(0, new BigDecimal("100000").compareTo(o.getDiscount()));
        assertEquals(4, voucherRepository.findById(v.getId()).orElseThrow().getQuantity());
    }

    @Test
    void a08b_voucherDiscountChangedAfterPreviewIsRejected() throws Exception {
        Voucher v = voucher(100_000, 5);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        // Admin đổi mức giảm sau khi khách đã xem trước 100.000 ₫
        v.setDiscountValue(BigDecimal.valueOf(50_000));
        voucherRepository.save(v);
        Counts before = counts();

        MvcResult r = mockMvc.perform(placeRequest(s, buyer, address, token)
                .param("voucherCode", v.getCode()).param("expectedDiscount", "100000")).andReturn();

        List<String> changes = assertRejected(r, before);
        assertTrue(changes.stream().anyMatch(c -> c.contains("100000 ₫ → 50000 ₫")), changes.toString());
        assertEquals(5, voucherRepository.findById(v.getId()).orElseThrow().getQuantity(), "Rollback: không trừ lượt voucher");
        assertCartUntouched(2);
    }

    @Test
    void a08c_voucherChangedInsideRaceWindowIsRejectedAndRolledBack() throws Exception {
        Voucher v = voucher(100_000, 5);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Counts before = counts();

        MvcResult r = placeWhile(s, token, v.getCode(), "100000", () -> {
            Voucher fresh = voucherRepository.findById(v.getId()).orElseThrow();
            fresh.setDiscountValue(BigDecimal.valueOf(30_000));
            voucherRepository.save(fresh);
        });

        assertRejected(r, before);
        assertEquals(5, voucherRepository.findById(v.getId()).orElseThrow().getQuantity(), "Rollback: không trừ lượt voucher");
    }

    @Test
    void a08d_voucherOutOfUsesIsRejected() throws Exception {
        Voucher v = voucher(100_000, 1);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        v.setQuantity(0); // người khác vừa dùng lượt cuối
        voucherRepository.save(v);
        Counts before = counts();

        MvcResult r = mockMvc.perform(placeRequest(s, buyer, address, token)
                .param("voucherCode", v.getCode()).param("expectedDiscount", "100000")).andReturn();

        assertRejected(r, before);
        assertEquals(0, voucherRepository.findById(v.getId()).orElseThrow().getQuantity());
    }

    @Test
    void a08e_voucherRemovedOrNotPreviewedIsRejected() throws Exception {
        Voucher v = voucher(100_000, 5);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Counts before = counts();

        // Mã được gửi nhưng khách chưa từng thấy mức giảm
        MvcResult notPreviewed = mockMvc.perform(placeRequest(s, buyer, address, token)
                .param("voucherCode", v.getCode())).andReturn();
        assertRejected(notPreviewed, before);

        // Khách đã thấy mức giảm nhưng mã bị gỡ khỏi form
        MvcResult removed = mockMvc.perform(placeRequest(s, buyer, address, token)
                .param("expectedDiscount", "100000")).andReturn();
        List<String> changes = assertRejected(removed, before);
        assertTrue(changes.stream().anyMatch(c -> c.contains("bị gỡ")), changes.toString());
        assertEquals(5, voucherRepository.findById(v.getId()).orElseThrow().getQuantity());
    }

    // ───────────────────────── 9. double-submit ─────────────────────────

    @Test
    void a09_concurrentDoubleSubmitWithSameSnapshotCreatesOneOrder() throws Exception {
        Voucher v = voucher(100_000, 5);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Counts before = counts();

        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<MvcResult>> fs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                fs.add(pool.submit(() -> {
                    go.await();
                    return mockMvc.perform(placeRequest(s, buyer, address, token)
                            .param("voucherCode", v.getCode()).param("expectedDiscount", "100000")).andReturn();
                }));
            }
            go.countDown();
            int created = 0;
            for (Future<MvcResult> f : fs) {
                MvcResult r = f.get(60, TimeUnit.SECONDS);
                assertNotEquals(500, r.getResponse().getStatus(), "Không được HTTP 500");
                assertEquals(302, r.getResponse().getStatus());
                if (r.getResponse().getRedirectedUrl().startsWith("/otp/verify")) created++;
                else assertEquals("/checkout", r.getResponse().getRedirectedUrl());
            }
            assertEquals(1, created, "Đúng 1 đơn");
        } finally {
            pool.shutdownNow();
        }
        assertEquals(before.orders() + 1, orderRepository.count());
        assertEquals(before.payments() + 1, paymentRepository.count());
        assertEquals(before.voucherUsages() + 1, voucherUsageRepository.count());
        assertEquals(4, voucherRepository.findById(v.getId()).orElseThrow().getQuantity(), "Voucher trừ đúng 1 lần");
        assertEquals(1, reserved(laptop), "Giữ kho đúng 1 lần");
        assertEquals(1, reserved(mouse));
    }

    // ───────────────────────── 10–12. token không hợp lệ ─────────────────────────

    @Test
    void a10_missingOrForgedTokenIsRejected() throws Exception {
        MockHttpSession s = new MockHttpSession();
        openCheckout(s, buyer);
        Counts before = counts();

        assertRejected(place(s, null), before);
        assertRejected(place(s, UUID.randomUUID().toString()), before);
        assertRejected(place(s, "<script>alert(1)</script>"), before);

        // Token thật nhưng mức giảm giả mạo sai định dạng -> từ chối, không 500
        String token = openCheckout(s, buyer);
        assertRejected(mockMvc.perform(placeRequest(s, buyer, address, token)
                .param("expectedDiscount", "-1e9")).andReturn(), before);
        assertCartUntouched(2);
    }

    @Test
    void a11_snapshotOfUserACannotBeUsedByUserB() throws Exception {
        User other = newUser("snap4f_b_");
        Address otherAddr = newAddress(other);
        addToCart(other, laptop, 1);
        addToCart(other, mouse, 1);

        MockHttpSession s = new MockHttpSession();
        String tokenA = openCheckout(s, buyer);
        Counts before = counts();

        // B đăng nhập trên cùng trình duyệt (cùng session) và gửi token của A
        MvcResult sameSession = mockMvc.perform(placeRequest(s, other, otherAddr, tokenA)).andReturn();
        assertRejected(sameSession, before);
        assertTrue(sameSession.getFlashMap().get("error").toString().contains("không thuộc tài khoản"));

        // B ở session riêng biết token của A -> không tồn tại trong session của B
        assertRejected(mockMvc.perform(placeRequest(new MockHttpSession(), other, otherAddr, tokenA)).andReturn(), before);

        // Token của A vẫn dùng được cho chính A
        orderIdOf(place(s, tokenA));
    }

    @Test
    void a12_expiredSnapshotIsRejected() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        snapshotService.setClockForTest(Clock.offset(Clock.systemUTC(), Duration.ofMinutes(31)));
        Counts before = counts();

        MvcResult r = place(s, token);
        assertRejected(r, before);
        assertTrue(r.getFlashMap().get("error").toString().contains("hết hạn"));
    }

    // ───────────────────────── 14. OTP / COD / SePay ─────────────────────────

    @Test
    void a14_otpPageAndSepayStillWork() throws Exception {
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        MvcResult r = mockMvc.perform(post("/checkout/place").session(s).with(csrf())
                .with(user(buyer.getUsername()).roles("USER"))
                .param("addressId", address.getId().toString())
                .param("paymentMethod", "SEPAY")
                .param("checkoutToken", token)).andReturn();
        Long orderId = orderIdOf(r);
        Order o = orderRepository.findById(orderId).orElseThrow();
        assertEquals(PaymentMethod.SEPAY, o.getPayment().getMethod());

        MvcResult otp = mockMvc.perform(get("/otp/verify").session(s).param("orderId", orderId.toString())
                .with(user(buyer.getUsername()).roles("USER"))).andReturn();
        assertEquals(200, otp.getResponse().getStatus(), "Trang OTP mở được cho đơn vừa tạo");
    }

    // ───────────────────────── tồn kho dưới khóa (OSIV) ─────────────────────────

    @Test
    void a15_reservationByAnotherBuyerInsideRaceWindowIsNotLost() throws Exception {
        User other = newUser("snap4f_c_");
        Address otherAddr = newAddress(other);
        addToCart(other, laptop, 1);

        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        MockHttpSession s2 = new MockHttpSession();
        String token2 = openCheckout(s2, other);

        MvcResult r = placeWhile(s, token, null, null, () -> {
            try {
                // Người mua khác đặt cùng laptop và commit trong lúc request đầu đang chờ (đã nạp entity vào OSIV)
                MvcResult r2 = mockMvc.perform(placeRequest(s2, other, otherAddr, token2)).andReturn();
                assertTrue(r2.getResponse().getRedirectedUrl().startsWith("/otp/verify"), "Người mua khác đặt được");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        orderIdOf(r);
        assertEquals(2, reserved(laptop), "Giữ kho cộng dồn đúng: không mất cập nhật do entity cũ trong OSIV");
        assertEquals(1, reserved(mouse));
    }
    @Test
    void a15b_productWithoutVariantReservationInsideRaceWindowIsNotLost() throws Exception {
        Product plain = product("PLAIN", 300_000);           // sản phẩm không có biến thể: giữ kho ở cấp Product
        User other = newUser("snap4f_d_");
        Address otherAddr = newAddress(other);
        tx.executeWithoutResult(st -> {
            for (User u : List.of(buyer, other)) {
                Cart c = cartService.getOrCreateCart(userRepository.findById(u.getId()).orElseThrow());
                cartService.addToCart(c, productRepository.findById(plain.getId()).orElseThrow(), null, 1);
            }
        });

        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        MockHttpSession s2 = new MockHttpSession();
        String token2 = openCheckout(s2, other);

        MvcResult r = placeWhile(s, token, null, null, () -> {
            try {
                MvcResult r2 = mockMvc.perform(placeRequest(s2, other, otherAddr, token2)).andReturn();
                assertTrue(r2.getResponse().getRedirectedUrl().startsWith("/otp/verify"), "Người mua khác đặt được");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        orderIdOf(r);
        assertEquals(2, productRepository.findById(plain.getId()).orElseThrow().getReservedStock(),
                "Giữ kho cấp Product cộng dồn đúng (không ghi đè bằng giá trị cũ trong OSIV)");
    }
}
