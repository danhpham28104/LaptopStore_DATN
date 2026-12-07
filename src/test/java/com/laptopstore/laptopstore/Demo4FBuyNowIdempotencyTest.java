package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.OrderCodeGenerator;
import com.laptopstore.laptopstore.Service.OrderPlacementService;
import com.laptopstore.laptopstore.Service.StockLogService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.StockLogType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * [DEMO-4F-B] Mua ngay chống trùng phía server: một khóa (mỗi lần mở trang Mua ngay) → tối đa một đơn thành công.
 *
 * <p>Mọi request đi qua MockMvc thật. Điểm dừng trong giao dịch dùng spy {@link StockLogService} (được gọi sau khi
 * đã INSERT khóa và giữ kho, trước commit); điểm dừng trước giao dịch dùng spy {@link OrderPlacementService}.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4FBuyNowIdempotencyTest {

    @Autowired private MockMvc mockMvc;
    @MockitoSpyBean private StockLogService stockLogSpy;
    @MockitoSpyBean private OrderCodeGenerator codeGeneratorSpy;
    @MockitoSpyBean private OrderPlacementService placementSpy;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private VoucherUsageRepository voucherUsageRepository;
    @Autowired private StockLogRepository stockLogRepository;
    @Autowired private CheckoutIdempotencyRepository idemRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private TransactionTemplate tx;

    private String sfx;
    private Role role;
    private Brand brand;
    private User buyer;
    private Address address;
    private Product laptop;
    private ProductVariant laptopVariant;

    @BeforeEach
    void setUp() {
        sfx = UUID.randomUUID().toString().substring(0, 8);
        role = roleRepository.findByName("ROLE_USER").orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        Brand b = new Brand();
        b.setName("BRAND_4FB_" + sfx);
        b.setActive(true);
        brand = brandRepository.save(b);
        buyer = newUser("bn4f_");
        address = newAddress(buyer);
        laptop = product("LAP", 10_000_000, 10);
        laptopVariant = variant(laptop, 10);
    }

    // ───────────────────────── dữ liệu ─────────────────────────

    private User newUser(String prefix) {
        User u = new User();
        u.setUsername(prefix + sfx + "_" + UUID.randomUUID().toString().substring(0, 4));
        u.setEmail(u.getUsername() + "@test.local");
        u.setFullName("BuyNow 4F");
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(role));
        return userRepository.save(u);
    }

    private Address newAddress(User owner) {
        Address a = new Address();
        a.setFullName("Khach BN");
        a.setPhone("0901234567");
        a.setAddressLine("1 Le Loi");
        a.setWard("P1");
        a.setDistrict("Q1");
        a.setCity("HCM");
        a.setUser(owner);
        return addressRepository.save(a);
    }

    private Product product(String code, long price, int stock) {
        Product p = new Product();
        p.setProductCode("B4F_" + code + "_" + sfx);
        p.setName("Laptop B4F " + code + " " + sfx);
        p.setModel("B4F-" + code + "-" + sfx);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(0);
        p.setStock(stock);
        p.setReservedStock(0);
        p.setActive(true);
        p.setBrand(brand);
        return productRepository.save(p);
    }

    private ProductVariant variant(Product p, int stock) {
        ProductVariant v = new ProductVariant(p, "Black", "512GB", stock);
        v.setReservedStock(0);
        return variantRepository.save(v);
    }

    private Voucher voucher(int qty) {
        Voucher v = new Voucher();
        v.setCode("B4F_" + sfx);
        v.setDiscountType("FIXED");
        v.setDiscountValue(BigDecimal.valueOf(100_000));
        v.setMinOrderValue(BigDecimal.ZERO);
        v.setQuantity(qty);
        v.setStartDate(LocalDateTime.now().minusDays(1));
        v.setEndDate(LocalDateTime.now().plusDays(5));
        v.setActive(true);
        return voucherRepository.save(v);
    }

    private int reservedVariant() {
        return variantRepository.findById(laptopVariant.getId()).orElseThrow().getReservedStock();
    }

    private long ordersOf(User u) {
        return orderRepository.findByUser_Id(u.getId()).size();
    }

    // ───────────────────────── HTTP ─────────────────────────

    /** Mở trang Mua ngay (một "ý định mua"): trả khóa chống trùng nằm trong hidden input. */
    private String openBuyNow(User u, Product p, ProductVariant v, int qty) throws Exception {
        MockHttpServletRequestBuilder req = get("/checkout/buy-now").with(user(u.getUsername()).roles("USER"))
                .param("productId", p.getId().toString()).param("quantity", String.valueOf(qty));
        if (v != null) req = req.param("variantId", v.getId().toString());
        MvcResult r = mockMvc.perform(req).andReturn();
        assertEquals(200, r.getResponse().getStatus());
        Object key = r.getModelAndView().getModel().get("idempotencyKey");
        assertNotNull(key, "Trang Mua ngay phải phát hành khóa chống trùng");
        assertTrue(r.getResponse().getContentAsString().contains("name=\"idempotencyKey\""), "Form mang hidden idempotencyKey");
        return key.toString();
    }

    private MockHttpServletRequestBuilder buyNowRequest(User u, Address a, Product p, ProductVariant v, int qty, String key) {
        MockHttpServletRequestBuilder req = post("/checkout/place").with(csrf()).with(user(u.getUsername()).roles("USER"))
                .param("productId", p.getId().toString())
                .param("quantity", String.valueOf(qty))
                .param("addressId", a.getId().toString())
                .param("paymentMethod", "COD")
                .param("expectedUnitPrice", p.getFinalPrice().toPlainString());
        if (v != null) req = req.param("variantId", v.getId().toString());
        if (key != null) req = req.param("idempotencyKey", key);
        return req;
    }

    private MvcResult buyNow(String key) throws Exception {
        return mockMvc.perform(buyNowRequest(buyer, address, laptop, laptopVariant, 1, key)).andReturn();
    }

    private Long orderIdOf(MvcResult r) {
        assertNotEquals(500, r.getResponse().getStatus(), "Không được HTTP 500");
        assertEquals(302, r.getResponse().getStatus());
        String url = r.getResponse().getRedirectedUrl();
        assertNotNull(url);
        assertTrue(url.startsWith("/otp/verify?orderId="), "Phải sang OTP: " + url + " | " + r.getFlashMap());
        return Long.valueOf(url.substring(url.indexOf('=') + 1));
    }

    private void assertRejected(MvcResult r, String expectedRedirectPrefix) {
        assertNotEquals(500, r.getResponse().getStatus(), "Không được HTTP 500");
        assertEquals(302, r.getResponse().getStatus());
        assertTrue(r.getResponse().getRedirectedUrl().startsWith(expectedRedirectPrefix), r.getResponse().getRedirectedUrl());
        assertNotNull(r.getFlashMap().get("error") != null ? r.getFlashMap().get("error") : r.getFlashMap().get("priceChangeWarning"),
                "Phải có thông báo");
    }

    private record Counts(long orders, long payments, long stockLogs, long voucherUsages, long idem) {}

    private Counts counts() {
        return new Counts(orderRepository.count(), paymentRepository.count(), stockLogRepository.count(),
                voucherUsageRepository.count(), idemRepository.count());
    }

    private long reserveLogs(Long orderId) {
        return stockLogRepository.findByOrder_Id(orderId).stream().filter(l -> l.getType() == StockLogType.RESERVE).count();
    }

    private List<MvcResult> concurrently(int n, Callable<MvcResult> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch ready = new CountDownLatch(n);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<MvcResult>> fs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                fs.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.call();
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();
            List<MvcResult> out = new ArrayList<>();
            for (Future<MvcResult> f : fs) out.add(f.get(60, TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    // ───────────────────────── 1. cùng khóa, tuần tự (F5 / Back / bfcache) ─────────────────────────

    @Test
    void b01_sameKeySequentialReturnsSameOrder() throws Exception {
        String key = openBuyNow(buyer, laptop, laptopVariant, 1);
        Counts before = counts();

        MvcResult first = buyNow(key);
        Long orderId = orderIdOf(first);
        assertNull(first.getFlashMap().get("orderReplayed"));

        MvcResult again = buyNow(key);                   // F5 "gửi lại biểu mẫu" / Back rồi bấm lại / bfcache
        assertEquals(orderId, orderIdOf(again), "Trả lại đúng đơn cũ");
        assertEquals(Boolean.TRUE, again.getFlashMap().get("orderReplayed"));
        assertNotNull(again.getFlashMap().get("info"));

        Counts after = counts();
        assertEquals(before.orders() + 1, after.orders(), "Đúng 1 đơn");
        assertEquals(before.payments() + 1, after.payments(), "Đúng 1 Payment");
        assertEquals(before.idem() + 1, after.idem());
        assertEquals(1, reserveLogs(orderId), "Đúng 1 StockLog RESERVE");
        assertEquals(1, reservedVariant(), "Giữ kho đúng 1 lần");
        CheckoutIdempotency row = idemRepository.findByUserIdAndIdemKey(buyer.getId(), key).orElseThrow();
        assertEquals(orderId, row.getOrderId());
        assertEquals(64, row.getRequestHash().length());
    }

    // ───────────────────────── 2. cùng khóa, đồng thời (double-click) ─────────────────────────

    @Test
    void b02_sameKeyConcurrentCreatesAtMostOneOrder() throws Exception {
        for (int round = 0; round < 5; round++) {
            String key = openBuyNow(buyer, laptop, laptopVariant, 1);
            Counts before = counts();
            int reservedBefore = reservedVariant();

            List<MvcResult> results = concurrently(4, () -> buyNow(key));

            Set<Long> orderIds = new HashSet<>();
            int replays = 0;
            for (MvcResult r : results) {
                assertNotEquals(500, r.getResponse().getStatus(), "Vòng " + round + ": không 500");
                String url = r.getResponse().getRedirectedUrl();
                if (url.startsWith("/otp/verify?orderId=")) {
                    orderIds.add(orderIdOf(r));
                    if (Boolean.TRUE.equals(r.getFlashMap().get("orderReplayed"))) replays++;
                } else {
                    // Request trùng hết thời gian chờ khóa: thông báo "đang xử lý", không tạo đơn
                    assertTrue(url.startsWith("/product/"), url);
                    assertTrue(r.getFlashMap().get("error").toString().contains("đang được xử lý"), r.getFlashMap().toString());
                }
            }
            assertEquals(1, orderIds.size(), "Vòng " + round + ": mọi request thành công cùng trỏ về MỘT đơn");
            assertTrue(replays >= 1 || results.size() == 1);
            Counts after = counts();
            assertEquals(before.orders() + 1, after.orders(), "Vòng " + round + ": đúng 1 đơn");
            assertEquals(before.payments() + 1, after.payments());
            assertEquals(before.idem() + 1, after.idem());
            assertEquals(reservedBefore + 1, reservedVariant(), "Vòng " + round + ": giữ kho đúng 1 lần");
            assertEquals(1, reserveLogs(orderIds.iterator().next()));
        }
    }

    // ───────────────────────── 3. hai tab ─────────────────────────

    @Test
    void b03_duplicatedTabSharesKeyButTwoFreshTabsAreTwoIntentionalPurchases() throws Exception {
        // Tab nhân bản (Duplicate tab / khôi phục phiên) mang cùng khóa -> 1 đơn
        String key = openBuyNow(buyer, laptop, laptopVariant, 1);
        Long o1 = orderIdOf(buyNow(key));
        Long o1again = orderIdOf(buyNow(key));
        assertEquals(o1, o1again);

        // Hai tab mở mới độc lập = hai ý định mua -> hai đơn (mua có chủ đích, không bị chặn)
        String tabA = openBuyNow(buyer, laptop, laptopVariant, 1);
        String tabB = openBuyNow(buyer, laptop, laptopVariant, 1);
        assertNotEquals(tabA, tabB, "Mỗi lần mở trang có khóa riêng");
        Long oa = orderIdOf(buyNow(tabA));
        Long ob = orderIdOf(buyNow(tabB));
        assertNotEquals(oa, ob);
        assertEquals(3, ordersOf(buyer));
        assertEquals(3, reservedVariant());
    }

    // ───────────────────────── 4. cùng khóa, nội dung khác ─────────────────────────

    @Test
    void b04_sameKeyWithDifferentPayloadIsRejected() throws Exception {
        String key = openBuyNow(buyer, laptop, laptopVariant, 1);
        Long orderId = orderIdOf(buyNow(key));
        Counts before = counts();

        MvcResult changedQty = mockMvc.perform(buyNowRequest(buyer, address, laptop, laptopVariant, 2, key)).andReturn();
        assertRejected(changedQty, "/product/");
        assertTrue(changedQty.getFlashMap().get("error").toString().contains("khác với lần gửi trước"));

        Address other = newAddress(buyer);
        MvcResult changedAddr = mockMvc.perform(buyNowRequest(buyer, other, laptop, laptopVariant, 1, key)).andReturn();
        assertRejected(changedAddr, "/product/");

        MvcResult sepay = mockMvc.perform(post("/checkout/place").with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                .param("productId", laptop.getId().toString()).param("variantId", laptopVariant.getId().toString())
                .param("quantity", "1").param("addressId", address.getId().toString()).param("paymentMethod", "SEPAY")
                .param("expectedUnitPrice", laptop.getFinalPrice().toPlainString()).param("idempotencyKey", key)).andReturn();
        assertRejected(sepay, "/product/");

        assertEquals(before, counts(), "Không tạo thêm gì");
        assertEquals(orderId, idemRepository.findByUserIdAndIdemKey(buyer.getId(), key).orElseThrow().getOrderId());
    }

    // ───────────────────────── 5. hai khóa khác nhau ─────────────────────────

    @Test
    void b05_twoDifferentKeysCreateTwoOrders() throws Exception {
        Long a = orderIdOf(buyNow(openBuyNow(buyer, laptop, laptopVariant, 1)));
        Long b = orderIdOf(buyNow(openBuyNow(buyer, laptop, laptopVariant, 1)));
        assertNotEquals(a, b);
        assertEquals(2, reservedVariant());
    }

    // ───────────────────────── 6. hai user cùng khóa ─────────────────────────

    @Test
    void b06_twoUsersWithSameKeyAreIndependent() throws Exception {
        User other = newUser("bn4f_o_");
        Address otherAddr = newAddress(other);
        String key = openBuyNow(buyer, laptop, laptopVariant, 1);

        Long mine = orderIdOf(buyNow(key));
        // Người khác dùng đúng khóa đó (bị lộ/đoán) -> KHÔNG nhận lại đơn của buyer, chỉ tạo đơn của chính họ
        Long theirs = orderIdOf(mockMvc.perform(buyNowRequest(other, otherAddr, laptop, laptopVariant, 1, key)).andReturn());
        assertNotEquals(mine, theirs);
        assertEquals(other.getId(), orderRepository.findById(theirs).orElseThrow().getUser().getId());
        assertEquals(buyer.getId(), orderRepository.findById(mine).orElseThrow().getUser().getId());
        // Gửi lại của mỗi người trả về đúng đơn của người đó
        assertEquals(theirs, orderIdOf(mockMvc.perform(buyNowRequest(other, otherAddr, laptop, laptopVariant, 1, key)).andReturn()));
        assertEquals(mine, orderIdOf(buyNow(key)));
        assertEquals(1, idemRepository.countByUserIdAndIdemKey(buyer.getId(), key));
        assertEquals(1, idemRepository.countByUserIdAndIdemKey(other.getId(), key));
    }

    // ───────────────────────── 7. thử lại khi request đầu còn chạy / mạng chậm ─────────────────────────

    @Test
    void b07_retryWhileFirstRequestIsStillCommittingGetsTheSameOrder() throws Exception {
        String key = openBuyNow(buyer, laptop, laptopVariant, 1);
        Counts before = counts();

        // Request 1 dừng TRONG giao dịch (đã INSERT khóa, đã giữ kho, chưa commit) như khi máy chủ/mạng chậm
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(inv -> {
            if (first.compareAndSet(true, false)) {
                inside.countDown();
                assertTrue(release.await(30, TimeUnit.SECONDS));
            }
            return inv.callRealMethod();
        }).when(stockLogSpy).logVariant(any(), any(), any(), any(), anyInt(), anyInt(), any(), any());

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> slow = pool.submit(() -> buyNow(key));
            assertTrue(inside.await(30, TimeUnit.SECONDS), "Request 1 phải dừng trong giao dịch");
            // Khách hết kiên nhẫn, bấm lại (client timeout -> retry cùng khóa)
            Future<MvcResult> retry = pool.submit(() -> buyNow(key));
            Thread.sleep(300);                             // cho retry chạm tới chỉ mục unique và chờ khóa
            assertFalse(retry.isDone(), "Retry phải CHỜ giao dịch đầu (khóa unique), không tạo đơn song song");
            release.countDown();

            Long a = orderIdOf(slow.get(60, TimeUnit.SECONDS));
            MvcResult r = retry.get(60, TimeUnit.SECONDS);
            Long b = orderIdOf(r);
            assertEquals(a, b, "Retry nhận lại đúng đơn");
            assertEquals(Boolean.TRUE, r.getFlashMap().get("orderReplayed"));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        Counts after = counts();
        assertEquals(before.orders() + 1, after.orders());
        assertEquals(before.payments() + 1, after.payments());
        assertEquals(1, reservedVariant());
    }

    // ───────────────────────── 8. thử lại sau rollback ─────────────────────────

    @Test
    void b08_keyIsReusableAfterRollback() throws Exception {
        Product scarce = product("SCARCE", 5_000_000, 1);
        ProductVariant sv = variant(scarce, 1);
        String key = openBuyNow(buyer, scarce, sv, 1);
        // Người khác mua hết trước khi khách bấm đặt
        tx.executeWithoutResult(st -> {
            ProductVariant v = variantRepository.findById(sv.getId()).orElseThrow();
            v.setReservedStock(1);
            variantRepository.save(v);
        });
        Counts before = counts();

        MvcResult fail = mockMvc.perform(buyNowRequest(buyer, address, scarce, sv, 1, key)).andReturn();
        assertRejected(fail, "/product/");
        assertTrue(fail.getFlashMap().get("error").toString().contains("không đủ tồn kho"));
        assertEquals(before, counts(), "Rollback toàn bộ, kể cả bản ghi khóa");
        assertTrue(idemRepository.findByUserIdAndIdemKey(buyer.getId(), key).isEmpty());

        // Hàng về lại -> khách bấm lại đúng form cũ -> thành công
        tx.executeWithoutResult(st -> {
            ProductVariant v = variantRepository.findById(sv.getId()).orElseThrow();
            v.setReservedStock(0);
            variantRepository.save(v);
        });
        Long orderId = orderIdOf(mockMvc.perform(buyNowRequest(buyer, address, scarce, sv, 1, key)).andReturn());
        assertEquals(orderId, idemRepository.findByUserIdAndIdemKey(buyer.getId(), key).orElseThrow().getOrderId());
    }

    // ───────────────────────── 9. thử lại do trùng mã đơn ─────────────────────────

    @Test
    void b09_orderCodeRetryKeepsSingleIdempotencyRow() throws Exception {
        Long existing = orderIdOf(buyNow(openBuyNow(buyer, laptop, laptopVariant, 1)));
        String takenCode = orderRepository.findById(existing).orElseThrow().getOrderCode();
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(inv -> first.compareAndSet(true, false) ? takenCode : inv.callRealMethod())
                .when(codeGeneratorSpy).generate();

        String key = openBuyNow(buyer, laptop, laptopVariant, 1);
        Counts before = counts();
        Long orderId = orderIdOf(buyNow(key));

        assertNotEquals(takenCode, orderRepository.findById(orderId).orElseThrow().getOrderCode());
        Counts after = counts();
        assertEquals(before.orders() + 1, after.orders());
        assertEquals(before.idem() + 1, after.idem(), "Lần thử bị trùng mã đã rollback cả bản ghi khóa");
        assertEquals(orderId, idemRepository.findByUserIdAndIdemKey(buyer.getId(), key).orElseThrow().getOrderId());
        assertEquals(2, reservedVariant(), "Lần thử rollback không để lại giữ kho");
    }

    // ───────────────────────── 10. Payment / StockLog / Voucher đúng một lần ─────────────────────────

    @Test
    void b10_voucherPaymentAndStockLogAreAppliedOnce() throws Exception {
        Voucher v = voucher(5);
        String key = openBuyNow(buyer, laptop, laptopVariant, 1);
        Counts before = counts();

        List<MvcResult> rs = concurrently(3, () -> mockMvc.perform(
                buyNowRequest(buyer, address, laptop, laptopVariant, 1, key).param("voucherCode", v.getCode()).param("expectedDiscount", "100000")).andReturn());
        rs.forEach(r -> assertNotEquals(500, r.getResponse().getStatus()));
        MvcResult again = mockMvc.perform(
                buyNowRequest(buyer, address, laptop, laptopVariant, 1, key).param("voucherCode", v.getCode()).param("expectedDiscount", "100000")).andReturn();
        Long orderId = orderIdOf(again);

        Counts after = counts();
        assertEquals(before.orders() + 1, after.orders());
        assertEquals(before.payments() + 1, after.payments());
        assertEquals(before.voucherUsages() + 1, after.voucherUsages());
        assertEquals(4, voucherRepository.findById(v.getId()).orElseThrow().getQuantity(), "Voucher trừ đúng 1 lần");
        assertEquals(1, reserveLogs(orderId));
        assertEquals(0, new BigDecimal("9900000").compareTo(orderRepository.findById(orderId).orElseThrow().getTotalAmount()));
    }

    // ───────────────────────── 11. OTP / SePay ─────────────────────────

    @Test
    void b11_sepayOrderAndOtpPageWorkForOriginalAndReplay() throws Exception {
        String key = openBuyNow(buyer, laptop, laptopVariant, 1);
        MockHttpServletRequestBuilder req = post("/checkout/place").with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                .param("productId", laptop.getId().toString()).param("variantId", laptopVariant.getId().toString())
                .param("quantity", "1").param("addressId", address.getId().toString()).param("paymentMethod", "SEPAY")
                .param("expectedUnitPrice", laptop.getFinalPrice().toPlainString()).param("idempotencyKey", key);
        Long orderId = orderIdOf(mockMvc.perform(req).andReturn());
        Order o = orderRepository.findById(orderId).orElseThrow();
        assertEquals(PaymentMethod.SEPAY, o.getPayment().getMethod());
        assertEquals(OrderStatus.CHO_THANH_TOAN, o.getOrderStatus());
        assertTrue(o.getOrderCode().matches("^DH\\d{8}-\\d{4}$"), "Mã đơn đúng định dạng SePay");

        MvcResult replay = mockMvc.perform(req).andReturn();
        assertEquals(orderId, orderIdOf(replay));
        MvcResult otp = mockMvc.perform(get("/otp/verify").param("orderId", orderId.toString())
                .with(user(buyer.getUsername()).roles("USER"))).andReturn();
        assertEquals(200, otp.getResponse().getStatus(), "Trang OTP mở được cho đơn được trả lại");
    }

    // ───────────────────────── khóa thiếu / sai, giá đổi dưới khóa, tồn kho dưới khóa ─────────────────────────

    @Test
    void b13_missingOrMalformedKeyIsRejectedWithoutOrder() throws Exception {
        Counts before = counts();
        assertRejected(buyNow(null), "/product/");
        assertRejected(buyNow("short"), "/product/");
        assertRejected(buyNow("<script>alert(1)</script>-xxxxxxxxxxxx"), "/product/");
        assertRejected(buyNow("x".repeat(65)), "/product/");
        assertEquals(before, counts());
        // Địa chỉ của người khác vẫn bị chặn 400 TRƯỚC khi xét khóa (giữ hợp đồng DEMO-1)
        User other = newUser("bn4f_x_");
        Address foreign = newAddress(other);
        assertEquals(400, mockMvc.perform(buyNowRequest(buyer, foreign, laptop, laptopVariant, 1, null)).andReturn()
                .getResponse().getStatus());
    }

    @Test
    void b14_priceChangedInsideRaceWindowIsRejectedAndKeyFreed() throws Exception {
        String key = openBuyNow(buyer, laptop, laptopVariant, 1);
        Counts before = counts();
        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(inv -> {
            if (first.compareAndSet(true, false)) {
                reached.countDown();
                assertTrue(release.await(30, TimeUnit.SECONDS));
            }
            return inv.callRealMethod();
        }).when(placementSpy).placeInstantIdempotent(any(), any(), any(), anyInt(), any(), any(), any(), any(), any(), any(), any(), any(), any());

        ExecutorService pool = Executors.newSingleThreadExecutor();
        MvcResult r;
        try {
            Future<MvcResult> f = pool.submit(() -> buyNow(key));
            assertTrue(reached.await(30, TimeUnit.SECONDS));
            tx.executeWithoutResult(st -> {
                Product p = productRepository.findById(laptop.getId()).orElseThrow();
                p.setPrice(BigDecimal.valueOf(11_000_000));
                productRepository.save(p);
            });
            release.countDown();
            r = f.get(60, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertRejected(r, "/checkout/buy-now?productId=" + laptop.getId());
        assertEquals(Boolean.TRUE, r.getFlashMap().get("priceChanged"));
        assertEquals(before, counts(), "Không tạo đơn với giá khách chưa thấy; khóa được giải phóng");
        assertEquals(0, reservedVariant());
    }

    @Test
    void b15_concurrentBuyersOfSameProductDoNotLoseReservation() throws Exception {
        Product plain = product("PLAIN", 2_000_000, 10);  // không có biến thể: giữ kho cấp Product
        User other = newUser("bn4f_c_");
        Address otherAddr = newAddress(other);
        String key1 = openBuyNow(buyer, plain, null, 1);
        String key2 = openBuyNow(other, plain, null, 1);

        CountDownLatch reached = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(inv -> {
            if (first.compareAndSet(true, false)) {      // request 1 đã nạp Product vào OSIV, dừng trước giao dịch
                reached.countDown();
                assertTrue(release.await(30, TimeUnit.SECONDS));
            }
            return inv.callRealMethod();
        }).when(placementSpy).placeInstantIdempotent(any(), any(), any(), anyInt(), any(), any(), any(), any(), any(), any(), any(), any(), any());

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> f = pool.submit(() -> mockMvc.perform(buyNowRequest(buyer, address, plain, null, 1, key1)).andReturn());
            assertTrue(reached.await(30, TimeUnit.SECONDS));
            orderIdOf(mockMvc.perform(buyNowRequest(other, otherAddr, plain, null, 1, key2)).andReturn());
            release.countDown();
            orderIdOf(f.get(60, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertEquals(2, productRepository.findById(plain.getId()).orElseThrow().getReservedStock(),
                "Giữ kho cộng dồn đúng: không ghi đè bằng Product cũ trong OSIV");
    }

    @Test
    void b16_buyNowVoucherDiscountMustMatchPreview() throws Exception {
        Voucher v = voucher(5);
        String key = openBuyNow(buyer, laptop, laptopVariant, 1);
        assertTrue(mockMvc.perform(get("/checkout/buy-now").with(user(buyer.getUsername()).roles("USER"))
                        .param("productId", laptop.getId().toString()).param("variantId", laptopVariant.getId().toString()))
                .andReturn().getResponse().getContentAsString().contains("name=\"expectedDiscount\""));
        Counts before = counts();

        // Mã được gửi nhưng khách chưa thấy mức giảm
        MvcResult notPreviewed = mockMvc.perform(buyNowRequest(buyer, address, laptop, laptopVariant, 1, key)
                .param("voucherCode", v.getCode())).andReturn();
        assertRejected(notPreviewed, "/checkout/buy-now?productId=" + laptop.getId());

        // Admin đổi mức giảm sau khi khách xem trước 100.000 ₫ -> từ chối, rollback lượt voucher và khóa
        v.setDiscountValue(BigDecimal.valueOf(40_000));
        voucherRepository.save(v);
        MvcResult changed = mockMvc.perform(buyNowRequest(buyer, address, laptop, laptopVariant, 1, key)
                .param("voucherCode", v.getCode()).param("expectedDiscount", "100000")).andReturn();
        assertRejected(changed, "/checkout/buy-now?productId=" + laptop.getId());
        assertTrue(changed.getFlashMap().get("error").toString().contains("100000 ₫ → 40000 ₫"));
        assertEquals(before, counts(), "Không ghi gì, khóa vẫn dùng lại được");
        assertEquals(5, voucherRepository.findById(v.getId()).orElseThrow().getQuantity());
        assertEquals(0, reservedVariant());

        // Khách xem lại mức giảm mới (40.000 ₫) và đặt -> thành công với đúng mức đó
        Long orderId = orderIdOf(mockMvc.perform(buyNowRequest(buyer, address, laptop, laptopVariant, 1, key)
                .param("voucherCode", v.getCode()).param("expectedDiscount", "40000")).andReturn());
        assertEquals(0, new BigDecimal("40000").compareTo(orderRepository.findById(orderId).orElseThrow().getDiscount()));
    }
}
