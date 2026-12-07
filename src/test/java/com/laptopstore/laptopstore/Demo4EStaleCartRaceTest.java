package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.Service.OrderPlacementService;
import com.laptopstore.laptopstore.entity.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * [DEMO-4E post-review fix 2] Race có điều phối: request checkout A đã nạp giỏ (syncCartPrices, open-in-view)
 * thì request B ở "tab khác" xóa CartItem qua {@code POST /cart/remove}; A tiếp tục, khóa giỏ và tạo đơn.
 *
 * <p>Điểm dừng được điều khiển bằng {@link CountDownLatch} (không dùng sleep): spy trên
 * {@link OrderPlacementService#placeFromCart} chặn A ngay SAU khi controller đã gọi {@code syncCartPrices}
 * và TRƯỚC giao dịch tạo đơn (trước khi khóa giỏ). B chạy trọn vẹn và commit trong lúc A bị chặn.</p>
 *
 * <p>[DEMO-4F-A] Thay đổi yêu cầu có chủ đích: ở DEMO-4E, khi tab khác xóa bớt một món, đơn được tạo với các món còn
 * lại. Từ DEMO-4F, đơn chỉ được tạo đúng nội dung khách đã xác nhận ở trang Checkout (snapshot); giỏ khác đi dưới khóa
 * → từ chối, không ghi gì, yêu cầu khách xác nhận lại. Request A giờ mở trang Checkout trước để có token snapshot.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4EStaleCartRaceTest {

    @Autowired private MockMvc mockMvc;
    @MockitoSpyBean private OrderPlacementService placementSpy;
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
    @Autowired private StockLogRepository stockLogRepository;
    @Autowired private CartRepository cartRepository;
    @Autowired private CartItemRepository cartItemRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private org.springframework.transaction.support.TransactionTemplate tx;

    private String sfx;
    private User buyer;
    private Address address;
    private ProductVariant keepVariant;
    private ProductVariant removeVariant;
    private CartItem keepItem;
    private CartItem removeItem;

    @BeforeEach
    void setUp() {
        sfx = UUID.randomUUID().toString().substring(0, 8);
        Role role = roleRepository.findByName("ROLE_USER").orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        Brand brand = new Brand();
        brand.setName("BRAND_4ER_" + sfx);
        brand.setActive(true);
        brand = brandRepository.save(brand);

        User u = new User();
        u.setUsername("race4e_" + sfx);
        u.setEmail(u.getUsername() + "@test.local");
        u.setFullName("Race 4E");
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(role));
        buyer = userRepository.save(u);

        keepVariant = variant(product(brand, "KEEP", 12_000_000));
        removeVariant = variant(product(brand, "DROP", 8_000_000));
        // Thêm 2 món trong một giao dịch (chỉ là dữ liệu chuẩn bị, không phải phần được kiểm thử)
        tx.executeWithoutResult(st -> {
            Cart cart = cartService.getOrCreateCart(buyer);
            cartService.addToCart(cart, keepVariant.getProduct(), keepVariant, 1);
            cartService.addToCart(cart, removeVariant.getProduct(), removeVariant, 2);
        });
        List<CartItem> items = cartItemRepository.findByCart_Id(cartRepository.findByUser_Id(buyer.getId()).orElseThrow().getId());
        assertEquals(2, items.size(), "Giỏ có 2 sản phẩm");
        keepItem = items.stream().filter(i -> i.getVariant().getId().equals(keepVariant.getId())).findFirst().orElseThrow();
        removeItem = items.stream().filter(i -> i.getVariant().getId().equals(removeVariant.getId())).findFirst().orElseThrow();

        Address a = new Address();
        a.setFullName("Khach Race");
        a.setPhone("0901234567");
        a.setAddressLine("1 Le Loi");
        a.setWard("P1");
        a.setDistrict("Q1");
        a.setCity("HCM");
        a.setUser(buyer);
        address = addressRepository.save(a);
    }

    private Product product(Brand b, String code, long price) {
        Product p = new Product();
        p.setProductCode("R4E_" + code + "_" + sfx);
        p.setName("Laptop R4E " + code + " " + sfx);
        p.setModel("R4E-" + code + "-" + sfx);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(0);
        p.setStock(10);
        p.setReservedStock(0);
        p.setActive(true);
        p.setBrand(b);
        return productRepository.save(p);
    }

    private ProductVariant variant(Product p) {
        ProductVariant v = new ProductVariant(p, "Black", "512GB", 10);
        v.setReservedStock(0);
        return variantRepository.save(v);
    }

    private Voucher voucher(int qty) {
        Voucher v = new Voucher();
        v.setCode("R4E_" + sfx);
        v.setDiscountType("FIXED");
        v.setDiscountValue(new BigDecimal("100000"));
        v.setMinOrderValue(BigDecimal.ZERO);
        v.setQuantity(qty);
        v.setStartDate(LocalDateTime.now().minusDays(1));
        v.setEndDate(LocalDateTime.now().plusDays(5));
        v.setActive(true);
        return voucherRepository.save(v);
    }

    private int reserved(ProductVariant v) {
        return variantRepository.findById(v.getId()).orElseThrow().getReservedStock();
    }

    /**
     * Chạy checkout A trong luồng riêng, chặn A ngay trước placeFromCart, cho B chạy trên luồng test, rồi thả A.
     */
    private MvcResult checkoutWhileOtherTabRuns(String voucherCode, Runnable otherTab) throws Exception {
        CountDownLatch aReachedPlacement = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        doAnswer(inv -> {
            aReachedPlacement.countDown();
            assertTrue(releaseA.await(30, TimeUnit.SECONDS), "A không được thả");
            return inv.callRealMethod();
        }).when(placementSpy).placeFromCart(any(), any(), any(), any(), any(), any(), any(), any());

        org.springframework.mock.web.MockHttpSession session = new org.springframework.mock.web.MockHttpSession();
        String token = String.valueOf(mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/checkout").session(session).with(user(buyer.getUsername()).roles("USER")))
                .andReturn().getModelAndView().getModel().get("checkoutToken"));

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> a = pool.submit(() -> {
                var req = post("/checkout/place").session(session).with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                        .param("addressId", address.getId().toString())
                        .param("paymentMethod", "COD")
                        .param("checkoutToken", token);
                if (voucherCode != null) req = req.param("voucherCode", voucherCode).param("expectedDiscount", "100000");
                return mockMvc.perform(req).andReturn();
            });
            assertTrue(aReachedPlacement.await(30, TimeUnit.SECONDS), "A phải tới điểm dừng (sau syncCartPrices)");
            otherTab.run();                      // B chạy trọn vẹn và commit trong lúc A đang bị chặn
            releaseA.countDown();
            return a.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    private void removeViaOtherTab(CartItem item) {
        try {
            MvcResult b = mockMvc.perform(post("/cart/remove").with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                    .param("itemId", item.getId().toString())).andReturn();
            assertEquals(302, b.getResponse().getStatus(), "Tab B xóa món thành công");
            assertFalse(cartItemRepository.existsById(item.getId()), "B đã commit việc xóa");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** [DEMO-4F-A] Giỏ dưới khóa khác snapshot -> từ chối, không ghi dữ liệu, giỏ còn nguyên món chưa bị xóa. */
    private void assertRejectedBecauseItemRemoved(MvcResult a, long ordersBefore, long paymentsBefore, long logsBefore) {
        int status = a.getResponse().getStatus();
        assertNotEquals(500, status, "Không được HTTP 500");
        assertEquals(302, status);
        assertEquals("/checkout", a.getResponse().getRedirectedUrl(), "Quay về Checkout để khách xác nhận lại");
        Object err = a.getFlashMap().get("error");
        assertNotNull(err);
        assertTrue(err.toString().contains("Đã bị xóa khỏi giỏ"), err.toString());
        assertEquals(Boolean.TRUE, a.getFlashMap().get("checkoutChanged"));

        assertEquals(ordersBefore, orderRepository.count(), "Không tạo đơn");
        assertEquals(paymentsBefore, paymentRepository.count(), "Không tạo Payment");
        assertEquals(logsBefore, stockLogRepository.count(), "Không ghi StockLog");
        assertEquals(0, reserved(keepVariant), "Không giữ kho món còn lại");
        assertEquals(0, reserved(removeVariant), "Không giữ kho món đã bị xóa");
        List<CartItem> left = cartItemRepository.findByCart_Id(keepItem.getCart().getId());
        assertEquals(1, left.size(), "Giỏ giữ nguyên món còn lại để khách xác nhận lại");
        assertEquals(keepVariant.getId(), left.get(0).getVariant().getId());
    }

    // ───────────────────────── kịch bản ─────────────────────────

    @Test
    void otherTabRemovesOneItemWithoutVoucher() throws Exception {
        long ordersBefore = orderRepository.count();
        long paymentsBefore = paymentRepository.count();
        long logsBefore = stockLogRepository.count();
        MvcResult a = checkoutWhileOtherTabRuns(null, () -> removeViaOtherTab(removeItem));
        assertRejectedBecauseItemRemoved(a, ordersBefore, paymentsBefore, logsBefore);
    }

    @Test
    void otherTabRemovesOneItemWithVoucher() throws Exception {
        Voucher v = voucher(5);
        long ordersBefore = orderRepository.count();
        long paymentsBefore = paymentRepository.count();
        long logsBefore = stockLogRepository.count();
        MvcResult a = checkoutWhileOtherTabRuns(v.getCode(), () -> removeViaOtherTab(removeItem));
        assertRejectedBecauseItemRemoved(a, ordersBefore, paymentsBefore, logsBefore);
        assertEquals(5, voucherRepository.findById(v.getId()).orElseThrow().getQuantity(), "Không trừ voucher");
    }

    @Test
    void otherTabRemovesAllItemsSoNoOrderIsCreated() throws Exception {
        Voucher v = voucher(5);
        long ordersBefore = orderRepository.count();
        long paymentsBefore = paymentRepository.count();
        MvcResult a = checkoutWhileOtherTabRuns(v.getCode(), () -> {
            removeViaOtherTab(removeItem);
            removeViaOtherTab(keepItem);
        });
        assertNotEquals(500, a.getResponse().getStatus(), "Không được HTTP 500");
        assertEquals("/checkout", a.getResponse().getRedirectedUrl(), "Giỏ thực tế đã trống -> quay về checkout");
        Object err = a.getFlashMap().get("error");
        assertNotNull(err);
        assertTrue(err.toString().contains("Giỏ hàng trống"), err.toString());
        assertEquals(ordersBefore, orderRepository.count(), "Không tạo đơn");
        assertEquals(paymentsBefore, paymentRepository.count(), "Không tạo Payment");
        assertEquals(0, reserved(keepVariant));
        assertEquals(0, reserved(removeVariant));
        assertEquals(5, voucherRepository.findById(v.getId()).orElseThrow().getQuantity(), "Không trừ voucher");
    }
}
