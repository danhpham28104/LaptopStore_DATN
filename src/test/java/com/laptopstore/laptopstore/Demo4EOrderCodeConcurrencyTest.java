package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Controller.SePayWebhookController;
import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import com.laptopstore.laptopstore.enums.StockLogType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;

/**
 * [DEMO-4E-A] Mã đơn hàng: tính duy nhất, thử lại khi trùng khóa, tính toàn vẹn khi đồng thời (H2).
 *
 * <p>Phân biệt 4 lớp bảo vệ được kiểm ở đây:</p>
 * <ol>
 *   <li>Cơ chế sinh mã ({@link OrderCodeGenerator}) – E-A01..E-A03.</li>
 *   <li>Unique constraint {@code orders.order_code} – E-A04, E-A07, E-A08 (insert thật bị DB từ chối).</li>
 *   <li>Giao dịch: lần thử lỗi rollback toàn bộ giữ kho/voucher/Payment – E-A04, E-A06.</li>
 *   <li>Idempotency checkout giỏ hàng (khóa giỏ) – E-A09, E-A11.</li>
 * </ol>
 * Lưu ý: chạy trên H2 (MODE=MySQL). Hành vi khóa và chờ khóa của InnoDB cần xác minh riêng trên MySQL thử nghiệm.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4EOrderCodeConcurrencyTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private OrderPlacementService placementService;
    @Autowired private OrderCodeGenerator orderCodeGenerator;
    @Autowired private PaymentStatusCheckService paymentStatusCheckService;
    @Autowired private CartService cartService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private VoucherUsageRepository voucherUsageRepository;
    @Autowired private StockLogRepository stockLogRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private CartRepository cartRepository;
    @Autowired private CartItemRepository cartItemRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String suffix;
    private Role roleUser;
    private Brand brand;
    private User buyer;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        brand = new Brand();
        brand.setName("BRAND_4E_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);
        buyer = createUser("buyer_4e_" + suffix);
    }

    @AfterEach
    void resetGenerator() {
        ReflectionTestUtils.invokeMethod(orderCodeGenerator, "setRandomSourceForTest", (Object) null);
    }

    // ───────────────────────── helpers ─────────────────────────

    private User createUser(String username) {
        User u = new User();
        u.setUsername(username);
        u.setEmail(username + "@test.local");
        u.setFullName("Test " + username);
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(roleUser));
        return userRepository.save(u);
    }

    private Product createProduct(String code, long price, int stock) {
        Product p = new Product();
        p.setProductCode(code + "_" + suffix);
        p.setName("Laptop4E " + code + " " + suffix);
        p.setModel("MOD4E-" + code + "-" + suffix);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(0);
        p.setStock(stock);
        p.setReservedStock(0);
        p.setActive(true);
        p.setBrand(brand);
        return productRepository.save(p);
    }

    private ProductVariant createVariant(Product p, int stock) {
        ProductVariant v = new ProductVariant(p, "Black", "512GB", stock);
        v.setReservedStock(0);
        return variantRepository.save(v);
    }

    private Voucher createVoucher(String code, int qty) {
        Voucher v = new Voucher();
        v.setCode(code + "_" + suffix);
        v.setDiscountType("FIXED");
        v.setDiscountValue(new BigDecimal("100000"));
        v.setMinOrderValue(BigDecimal.ZERO);
        v.setQuantity(qty);
        v.setStartDate(LocalDateTime.now().minusDays(1));
        v.setEndDate(LocalDateTime.now().plusDays(30));
        v.setActive(true);
        return voucherRepository.save(v);
    }

    /** Một mã hợp lệ chắc chắn chưa có trong DB (sinh từ generator thật). */
    private String freshCode() {
        return orderCodeGenerator.generate();
    }

    private int reservedOf(ProductVariant v) {
        return variantRepository.findById(v.getId()).orElseThrow().getReservedStock();
    }

    private int voucherQty(Voucher v) {
        return voucherRepository.findById(v.getId()).orElseThrow().getQuantity();
    }

    private long reserveLogs(Order o) {
        return stockLogRepository.findByOrder_Id(o.getId()).stream()
                .filter(l -> l.getType() == StockLogType.RESERVE).count();
    }

    private static Pattern sepayPattern() {
        return (Pattern) ReflectionTestUtils.getField(SePayWebhookController.class, "ORDER_CODE_PATTERN");
    }

    private void addToCart(User u, Product p, ProductVariant v, int qty) {
        Cart cart = cartService.getOrCreateCart(u);
        cartService.addToCart(cart, p, v, qty);
    }

    private int cartItemCount(User u) {
        return cartRepository.findByUser_Id(u.getId()).map(c -> cartItemRepository.findByCart_Id(c.getId()).size()).orElse(0);
    }

    // ───────────────────────── 1. Cơ chế sinh mã ─────────────────────────

    @Test
    void eA01_generatesManySequentialCodesUniqueAndSepayCompatible() {
        Set<String> used = new HashSet<>();
        LocalDate day = LocalDate.of(2026, 12, 7);
        Pattern sepay = sepayPattern();
        for (int i = 0; i < 3000; i++) {
            String code = ReflectionTestUtils.invokeMethod(orderCodeGenerator, "generate", day,
                    (java.util.function.Predicate<String>) used::contains,
                    (Supplier<Set<String>>) () -> used);
            assertNotNull(code);
            assertTrue(OrderCodeGenerator.isValidFormat(code), "Sai định dạng: " + code);
            Matcher m = sepay.matcher("CK " + code + " thanh toan");
            assertTrue(m.find() && m.group().equals(code), "Regex SePay phải bóc đúng toàn bộ mã: " + code);
            assertTrue(used.add(code), "Trùng mã: " + code);
        }
        assertEquals(3000, used.size());
    }

    @Test
    void eA02_intentionalCollisionFallsBackToScanAndStaysWellFormed() {
        // Nguồn ngẫu nhiên luôn trả 0 -> luôn đề xuất DHyyyyMMdd-1000 (trùng có chủ đích)
        ReflectionTestUtils.invokeMethod(orderCodeGenerator, "setRandomSourceForTest",
                (java.util.function.IntUnaryOperator) bound -> 0);
        LocalDate day = LocalDate.of(2026, 12, 7);
        Set<String> used = new HashSet<>(List.of("DH20261207-1000", "DH20261207-1001"));
        AtomicInteger existsCalls = new AtomicInteger();
        String code = ReflectionTestUtils.invokeMethod(orderCodeGenerator, "generate", day,
                (java.util.function.Predicate<String>) c -> { existsCalls.incrementAndGet(); return used.contains(c); },
                (Supplier<Set<String>>) () -> used);
        assertEquals("DH20261207-1002", code, "Sau 20 lần trùng phải quét tìm chỗ trống kế tiếp");
        assertEquals(20, existsCalls.get(), "Đúng 20 lần thử ngẫu nhiên trước khi quét");
    }

    @Test
    void eA03_dailyCapacityExhaustedThrowsClearErrorInsteadOfMalformedCode() {
        LocalDate day = LocalDate.of(2026, 12, 7);
        Set<String> all = new HashSet<>();
        for (int n = OrderCodeGenerator.MIN_SERIAL; n <= OrderCodeGenerator.MAX_SERIAL; n++) {
            all.add(OrderCodeGenerator.format(day, n));
        }
        assertEquals(9000, all.size());
        assertEquals(9000, OrderCodeGenerator.CAPACITY_PER_DAY);
        OrderCodeGenerator.OrderCodeExhaustedException ex = assertThrows(OrderCodeGenerator.OrderCodeExhaustedException.class,
                () -> ReflectionTestUtils.invokeMethod(orderCodeGenerator, "generate", day,
                        (java.util.function.Predicate<String>) all::contains,
                        (Supplier<Set<String>>) () -> all));
        assertTrue(ex.getMessage().contains("9000"));
        assertInstanceOf(IllegalStateException.class, ex, "Controller bắt IllegalStateException để hiện thông báo");
        assertThrows(IllegalArgumentException.class, () -> OrderCodeGenerator.format(day, 10000));
        assertThrows(IllegalArgumentException.class, () -> OrderCodeGenerator.format(day, 999));
    }

    @Test
    void eA03b_generatorSkipsCodesAlreadyInDatabase() {
        Product p = createProduct("GEN", 10_000_000, 10);
        ProductVariant v = createVariant(p, 10);
        Order existing = orderService.createOrderInstant(buyer, p, v, 1, "B", "Addr", "0901234567", PaymentMethod.COD, null);
        int serial = Integer.parseInt(existing.getOrderCode().substring(existing.getOrderCode().length() - 4));
        // Ép nguồn ngẫu nhiên đề xuất đúng mã đã có trong DB ở lần đầu, sau đó mã khác
        AtomicInteger calls = new AtomicInteger();
        ReflectionTestUtils.invokeMethod(orderCodeGenerator, "setRandomSourceForTest",
                (java.util.function.IntUnaryOperator) bound -> calls.getAndIncrement() == 0
                        ? serial - OrderCodeGenerator.MIN_SERIAL
                        : (serial - OrderCodeGenerator.MIN_SERIAL + 1) % bound);
        String code = orderCodeGenerator.generate(existing.getCreatedAt().toLocalDate());
        assertNotEquals(existing.getOrderCode(), code, "Phải bỏ qua mã đã có trong DB");
        assertTrue(orderCodeGenerator.countUsed(existing.getCreatedAt().toLocalDate()) >= 1);
    }

    // ───────────────────────── 2+3. Unique constraint + retry + transaction ─────────────────────────

    @Test
    void eA04_duplicateKeyAtInsertIsRetriedWithoutDoubleReserveVoucherOrPayment() {
        Product p = createProduct("DUP", 10_000_000, 10);
        ProductVariant v = createVariant(p, 10);
        Voucher voucher = createVoucher("V4E_DUP", 5);
        Order existing = orderService.createOrderInstant(buyer, p, v, 1, "B", "Addr", "0901234567", PaymentMethod.COD, null);
        String takenCode = existing.getOrderCode();
        String freeCode = freshCode();

        int reservedBefore = reservedOf(v);
        int voucherBefore = voucherQty(voucher);
        long ordersBefore = orderRepository.count();
        long paymentsBefore = paymentRepository.count();
        long usagesBefore = voucherUsageRepository.count();

        Iterator<String> codes = List.of(takenCode, freeCode).iterator();
        AtomicInteger attempts = new AtomicInteger();
        Order created = placementService.executeWithOrderCodeRetry(code -> {
            attempts.incrementAndGet();
            return orderService.createOrderInstant(buyer, p, v, 2, "B", "Addr", "0901234567",
                    PaymentMethod.COD, voucher.getCode(), code);
        }, codes::next);

        assertEquals(2, attempts.get(), "Lần 1 bị unique constraint từ chối, lần 2 thành công");
        assertEquals(freeCode, created.getOrderCode());
        assertEquals(ordersBefore + 1, orderRepository.count(), "Không có đơn nửa chừng từ lần thử lỗi");
        assertEquals(paymentsBefore + 1, paymentRepository.count(), "Không tạo Payment hai lần");
        assertEquals(usagesBefore + 1, voucherUsageRepository.count(), "Không ghi VoucherUsage hai lần");
        assertEquals(reservedBefore + 2, reservedOf(v), "Chỉ giữ kho một lần");
        assertEquals(voucherBefore - 1, voucherQty(voucher), "Chỉ trừ một lượt voucher");
        assertEquals(1, reserveLogs(created), "Chỉ một StockLog RESERVE");
        assertEquals(1, orderRepository.findAll().stream().filter(o -> takenCode.equals(o.getOrderCode())).count(),
                "Mã đã tồn tại vẫn chỉ thuộc về đơn cũ");
    }

    @Test
    void eA05_cartCheckoutRetryRestoresCartAndReservesOnce() {
        Product p = createProduct("CARTDUP", 8_000_000, 10);
        ProductVariant v = createVariant(p, 10);
        addToCart(buyer, p, v, 3);
        Order existing = orderService.createOrderInstant(createUser("other_" + suffix), p, v, 1,
                "O", "Addr", "0901234567", PaymentMethod.COD, null);
        int reservedBefore = reservedOf(v);
        long ordersBefore = orderRepository.count();

        Iterator<String> codes = List.of(existing.getOrderCode(), freshCode()).iterator();
        AtomicInteger attempts = new AtomicInteger();
        Order created = placementService.executeWithOrderCodeRetry(code -> {
            attempts.incrementAndGet();
            if (attempts.get() == 2) {
                assertEquals(1, cartItemCount(buyer), "Giỏ hàng phải được khôi phục sau khi lần 1 rollback");
            }
            return orderService.createOrderFromCart(buyer, "B", "Addr", "0901234567", PaymentMethod.COD, null, code);
        }, codes::next);

        assertEquals(2, attempts.get());
        assertEquals(ordersBefore + 1, orderRepository.count());
        assertEquals(reservedBefore + 3, reservedOf(v), "Giữ kho đúng một lần cho 3 máy");
        assertEquals(0, cartItemCount(buyer), "Giỏ được xóa đúng một lần sau khi tạo đơn thành công");
        assertNotEquals(existing.getOrderCode(), created.getOrderCode());
    }

    @Test
    void eA06_otherIntegrityErrorsAreNotRetriedAndExhaustedRetriesLeaveNoTrace() {
        // Lỗi toàn vẹn KHÔNG liên quan mã đơn -> ném ngay, không thử lại
        AtomicInteger attempts = new AtomicInteger();
        String unused = freshCode();
        assertThrows(DataIntegrityViolationException.class, () -> placementService.executeWithOrderCodeRetry(code -> {
            attempts.incrementAndGet();
            throw new DataIntegrityViolationException("FK_ORDER_USER violation");
        }, () -> unused));
        assertEquals(1, attempts.get(), "Không được thử lại mù khi lỗi không phải trùng mã");

        // Trùng mã liên tục -> hết lượt thử, báo lỗi thân thiện, không để lại dữ liệu
        Product p = createProduct("EXH", 5_000_000, 5);
        ProductVariant v = createVariant(p, 5);
        Voucher voucher = createVoucher("V4E_EXH", 3);
        String taken = orderService.createOrderInstant(buyer, p, v, 1, "B", "Addr", "0901234567", PaymentMethod.COD, null).getOrderCode();
        int reservedBefore = reservedOf(v);
        int voucherBefore = voucherQty(voucher);
        long ordersBefore = orderRepository.count();
        long paymentsBefore = paymentRepository.count();
        AtomicInteger tries = new AtomicInteger();

        OrderPlacementService.OrderCodeConflictException ex = assertThrows(OrderPlacementService.OrderCodeConflictException.class,
                () -> placementService.executeWithOrderCodeRetry(code -> {
                    tries.incrementAndGet();
                    return orderService.createOrderInstant(buyer, p, v, 1, "B", "Addr", "0901234567",
                            PaymentMethod.COD, voucher.getCode(), code);
                }, () -> taken));
        assertEquals(OrderPlacementService.MAX_ATTEMPTS, tries.get());
        assertInstanceOf(IllegalStateException.class, ex);
        assertEquals(ordersBefore, orderRepository.count());
        assertEquals(paymentsBefore, paymentRepository.count());
        assertEquals(reservedBefore, reservedOf(v));
        assertEquals(voucherBefore, voucherQty(voucher));
    }

    @Test
    void eA07_concurrentRequestsCollidingOnSameCodeAllSucceedExactlyOnce() throws Exception {
        int threads = 6;
        Product p = createProduct("CONC", 12_000_000, 20);
        ProductVariant v = createVariant(p, 20);
        Voucher voucher = createVoucher("V4E_CONC", 10);
        List<User> buyers = new ArrayList<>();
        for (int i = 0; i < threads; i++) buyers.add(createUser("conc_" + i + "_" + suffix));
        String sharedCode = freshCode(); // mọi request đều nhận CÙNG mã ở lần thử đầu

        int reservedBefore = reservedOf(v);
        int voucherBefore = voucherQty(voucher);
        long paymentsBefore = paymentRepository.count();
        AtomicInteger totalAttempts = new AtomicInteger();

        List<Order> created = runConcurrently(threads, i -> {
            AtomicInteger n = new AtomicInteger();
            return placementService.executeWithOrderCodeRetry(code -> {
                totalAttempts.incrementAndGet();
                return orderService.createOrderInstant(buyers.get(i), p, v, 1, "B" + i, "Addr", "0901234567",
                        PaymentMethod.COD, voucher.getCode(), code);
            }, () -> n.getAndIncrement() == 0 ? sharedCode : orderCodeGenerator.generate());
        });

        assertEquals(threads, created.size(), "Tất cả request đều tạo được đơn");
        assertEquals(threads, created.stream().map(Order::getOrderCode).distinct().count(), "Mã đơn phải khác nhau");
        assertEquals(1, created.stream().filter(o -> sharedCode.equals(o.getOrderCode())).count(),
                "Chỉ đúng 1 request giữ được mã dùng chung");
        assertTrue(totalAttempts.get() >= 2 * threads - 1, "Các request thua phải thử lại (đã đi qua unique constraint)");
        assertEquals(reservedBefore + threads, reservedOf(v), "Giữ kho đúng 1 lần mỗi đơn");
        assertEquals(voucherBefore - threads, voucherQty(voucher), "Trừ voucher đúng 1 lần mỗi đơn");
        assertEquals(paymentsBefore + threads, paymentRepository.count(), "Đúng 1 Payment mỗi đơn");
        for (Order o : created) assertEquals(1, reserveLogs(o));
    }

    @Test
    void eA08_concurrentDifferentProductsCollidingOnSameCode() throws Exception {
        // Mỗi request một sản phẩm riêng -> không bị khóa sản phẩm tuần tự hóa, va chạm xảy ra đúng ở insert orders
        int threads = 4;
        List<Product> products = new ArrayList<>();
        List<ProductVariant> variants = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Product p = createProduct("PAR" + i, 9_000_000, 5);
            products.add(p);
            variants.add(createVariant(p, 5));
        }
        String sharedCode = freshCode();
        List<Order> created = runConcurrently(threads, i -> {
            AtomicInteger n = new AtomicInteger();
            return placementService.executeWithOrderCodeRetry(code -> orderService.createOrderInstant(buyer,
                    products.get(i), variants.get(i), 1, "B", "Addr", "0901234567", PaymentMethod.COD, null, code),
                    () -> n.getAndIncrement() == 0 ? sharedCode : orderCodeGenerator.generate());
        });
        assertEquals(threads, created.size());
        assertEquals(threads, created.stream().map(Order::getOrderCode).distinct().count());
        for (ProductVariant v : variants) assertEquals(1, reservedOf(v), "Mỗi sản phẩm giữ đúng 1 máy");
    }

    // ───────────────────────── 4. Idempotency checkout giỏ hàng ─────────────────────────

    @Test
    void eA09_doubleSubmitCartCheckoutCreatesSingleOrder() throws Exception {
        Product p = createProduct("DBL", 15_000_000, 10);
        ProductVariant v = createVariant(p, 10);
        Voucher voucher = createVoucher("V4E_DBL", 5);
        addToCart(buyer, p, v, 2);
        int reservedBefore = reservedOf(v);
        int voucherBefore = voucherQty(voucher);
        long paymentsBefore = paymentRepository.count();
        long ordersBefore = orderRepository.count();

        AtomicInteger rejected = new AtomicInteger();
        List<Order> created = runConcurrently(2, i -> {
            try {
                return placementService.placeFromCart(buyer, "B", "Addr", "0901234567", PaymentMethod.COD, voucher.getCode());
            } catch (IllegalStateException ex) {
                assertTrue(ex.getMessage().contains("Giỏ hàng trống"), ex.getMessage());
                rejected.incrementAndGet();
                return null;
            }
        });

        assertEquals(1, created.size(), "Chỉ 1 đơn được tạo");
        assertEquals(1, rejected.get(), "Request trùng bị từ chối với thông báo giỏ trống");
        assertEquals(ordersBefore + 1, orderRepository.count());
        assertEquals(paymentsBefore + 1, paymentRepository.count(), "Không tạo Payment hai lần");
        assertEquals(reservedBefore + 2, reservedOf(v), "Không giữ kho hai lần");
        assertEquals(voucherBefore - 1, voucherQty(voucher), "Không trừ voucher hai lần");
    }

    @Test
    void eA10_orderCreatedAfterRetryIsMatchedBySepayWebhookAndOtpFlowUnaffected() {
        Product p = createProduct("SEPAY", 20_000_000, 5);
        ProductVariant v = createVariant(p, 5);
        String taken = orderService.createOrderInstant(buyer, p, v, 1, "B", "Addr", "0901234567", PaymentMethod.COD, null).getOrderCode();
        Iterator<String> codes = List.of(taken, freshCode()).iterator();
        Order order = placementService.executeWithOrderCodeRetry(code -> orderService.createOrderInstant(buyer, p, v, 1,
                "B", "Addr", "0901234567", PaymentMethod.SEPAY, null, code), codes::next);

        // Nội dung chuyển khoản thực tế: regex của SePayWebhookController bóc đúng mã đơn
        Matcher m = sepayPattern().matcher("MBVCB.123 " + order.getOrderCode() + " chuyen tien");
        assertTrue(m.find());
        assertEquals(order.getOrderCode(), m.group());

        Order verified = orderRepository.findById(order.getId()).orElseThrow();
        verified.setOtpVerified(true);
        orderService.saveOrder(verified);
        PaymentStatusCheckService.WebhookProcessResult res = paymentStatusCheckService.handlePaymentWebhook(
                order.getOrderCode(), "TXN-4E-" + suffix, "SUCCESS", order.getTotalAmount().longValue());
        assertTrue(res.accepted(), res.toString());
        assertEquals("PAID", res.outcome());
        assertEquals(PaymentStatus.PAID, paymentRepository.findByOrder_Id(order.getId()).getStatus());
    }

    @Test
    void eA11_checkoutEndpointUsesPlacementAndRejectsResubmit() throws Exception {
        Product p = createProduct("WEB", 11_000_000, 10);
        ProductVariant v = createVariant(p, 10);
        addToCart(buyer, p, v, 1);
        Address a = new Address();
        a.setFullName("Khach 4E");
        a.setPhone("0901234567");
        a.setAddressLine("1 Le Loi");
        a.setWard("P1");
        a.setDistrict("Q1");
        a.setCity("HCM");
        a.setUser(buyer);
        a = addressRepository.save(a);
        long ordersBefore = orderRepository.count();
        // [DEMO-4F-A] Form Checkout mang token snapshot phát hành lúc mở trang
        org.springframework.mock.web.MockHttpSession session = new org.springframework.mock.web.MockHttpSession();
        String token = String.valueOf(mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/checkout").session(session).with(user(buyer.getUsername()).roles("USER")))
                .andReturn().getModelAndView().getModel().get("checkoutToken"));

        mockMvc.perform(post("/checkout/place").session(session).with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                        .param("addressId", a.getId().toString())
                        .param("paymentMethod", "COD")
                        .param("checkoutToken", token))
                .andExpect(redirectedUrlPattern("/otp/verify?orderId=*"));
        assertEquals(ordersBefore + 1, orderRepository.count());

        // Gửi lại form (F5 / bấm lại) -> token đã tiêu thụ, không tạo đơn thứ hai, không lỗi 500
        mockMvc.perform(post("/checkout/place").session(session).with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                        .param("addressId", a.getId().toString())
                        .param("paymentMethod", "COD")
                        .param("checkoutToken", token))
                .andExpect(redirectedUrl("/checkout"));
        assertEquals(ordersBefore + 1, orderRepository.count());
        assertEquals(1, reservedOf(v));
    }

    // ───────────────────────── concurrency harness ─────────────────────────

    private List<Order> runConcurrently(int threads, java.util.function.IntFunction<Order> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Order>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(10, TimeUnit.SECONDS);
                return task.apply(idx);
            }));
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        start.countDown();
        List<Order> result = new ArrayList<>();
        try {
            for (Future<Order> f : futures) {
                Order o = f.get(60, TimeUnit.SECONDS);
                if (o != null) result.add(o);
            }
        } finally {
            pool.shutdownNow();
        }
        return result;
    }
}
