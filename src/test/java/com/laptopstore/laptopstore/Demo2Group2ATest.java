package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Bộ kiểm thử tích hợp trên H2 cho GD2 DEMO-2 Nhóm 2A:
 * Giá thống nhất, cảnh báo đổi giá, biến thể hợp lệ, sản phẩm ẩn, tồn khả dụng, giữ/giải phóng kho & đồng thời.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo2Group2ATest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private CartService cartService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private CartRepository cartRepository;
    @Autowired private CartItemRepository cartItemRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String suffix;
    private Role roleUser;
    private Brand brand;
    private User buyer1;
    private User buyer2;
    private Address addr1;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));

        brand = new Brand();
        brand.setName("BRAND_2A_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);

        buyer1 = createUser("buyer1_2a_" + suffix, "b1_" + suffix + "@test.local");
        buyer2 = createUser("buyer2_2a_" + suffix, "b2_" + suffix + "@test.local");

        addr1 = new Address();
        addr1.setUser(buyer1);
        addr1.setFullName("Buyer One");
        addr1.setPhone("0901234567");
        addr1.setAddressLine("10 Le Loi");
        addr1.setWard("P1");
        addr1.setDistrict("Q1");
        addr1.setCity("HCM");
        addr1 = addressRepository.save(addr1);
    }

    private User createUser(String username, String email) {
        User u = new User();
        u.setUsername(username);
        u.setEmail(email);
        u.setFullName("Test " + username);
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(roleUser));
        return userRepository.save(u);
    }

    private Product createProduct(String code, BigDecimal price, int salePercent, int stock, boolean active) {
        Product p = new Product();
        p.setProductCode(code + "_" + suffix);
        p.setName("Laptop " + code);
        p.setModel("MOD-" + code + "-" + suffix);
        p.setPrice(price);
        p.setSalePercent(salePercent);
        p.setStock(stock);
        p.setReservedStock(0);
        p.setActive(active);
        p.setBrand(brand);
        return productRepository.save(p);
    }

    private ProductVariant createVariant(Product p, String color, String storage, int stock) {
        ProductVariant v = new ProductVariant(p, color, storage, stock);
        v.setReservedStock(0);
        return variantRepository.save(v);
    }

    @Test
    void priceChangeInCartRequiresConfirmationAndUsesBackendPrice() throws Exception {
        Product p = createProduct("PRICE", new BigDecimal("20000000"), 0, 5, true);
        ProductVariant v = createVariant(p, "Silver", "512GB", 5);

        Cart cart = cartService.getOrCreateCart(buyer1);
        cartService.addToCart(cart, p, v, 1);

        // Admin tăng giá sản phẩm từ 20tr -> 22tr sau khi khách đã thêm vào giỏ
        p.setPrice(new BigDecimal("22000000"));
        productRepository.save(p);

        long ordersBefore = orderRepository.count();

        // Chưa xác nhận đổi giá -> chặn tạo đơn, redirect về /checkout kèm cảnh báo
        mockMvc.perform(post("/checkout/place")
                        .with(user(buyer1.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("addressId", addr1.getId().toString())
                        .param("paymentMethod", "COD")
                        .param("expectedSubtotal", "20000000"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/checkout"))
                .andExpect(flash().attributeExists("priceChangeWarning"));

        assertEquals(ordersBefore, orderRepository.count(), "Không được tạo đơn khi giá vừa đổi mà khách chưa xác nhận");

        // [DEMO-4F-A] Khách được đưa lại trang Checkout (thấy giá mới) -> form mang token snapshot mới
        org.springframework.mock.web.MockHttpSession session = new org.springframework.mock.web.MockHttpSession();
        String token = String.valueOf(mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/checkout").session(session).with(user(buyer1.getUsername()).roles("USER")))
                .andReturn().getModelAndView().getModel().get("checkoutToken"));

        // Sau khi khách xác nhận (confirmPriceChange=true) -> tạo đơn với giá mới 22tr từ Backend
        mockMvc.perform(post("/checkout/place")
                        .session(session)
                        .with(user(buyer1.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("addressId", addr1.getId().toString())
                        .param("paymentMethod", "COD")
                        .param("expectedSubtotal", "22000000")
                        .param("confirmPriceChange", "true")
                        .param("checkoutToken", token))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrlPattern("/otp/verify?orderId=*"));

        Order created = orderRepository.findByUser_Id(buyer1.getId()).get(0);
        assertEquals(0, new BigDecimal("22000000").compareTo(created.getTotalAmount()),
                "Đơn hàng phải dùng đúng giá hiện tại từ Backend (22.000.000)");
    }

    @Test
    void hiddenProductAndZeroStockAndWrongVariantAreBlocked() throws Exception {
        // 1. Sản phẩm bị ẩn (active = false)
        Product hidden = createProduct("HIDDEN", new BigDecimal("15000000"), 0, 5, false);
        mockMvc.perform(post("/api/cart/add")
                        .with(user(buyer1.getUsername()).roles("USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":" + hidden.getId() + ",\"quantity\":1}"))
                .andExpect(status().isBadRequest());
        assertThrows(IllegalStateException.class, () ->
                orderService.createOrderInstant(buyer1, hidden, null, 1, "A", "Addr", "0901234567", PaymentMethod.COD, null));

        // 2. Sản phẩm tồn kho = 0
        Product zeroStock = createProduct("ZERO", new BigDecimal("15000000"), 0, 0, true);
        assertThrows(IllegalStateException.class, () ->
                orderService.createOrderInstant(buyer1, zeroStock, null, 1, "A", "Addr", "0901234567", PaymentMethod.COD, null));

        // 3. Biến thể sai (variant của sản phẩm B gắn vào sản phẩm A)
        Product prodA = createProduct("PRODA", new BigDecimal("18000000"), 0, 5, true);
        createVariant(prodA, "Black", "512GB", 5);
        Product prodB = createProduct("PRODB", new BigDecimal("25000000"), 0, 5, true);
        ProductVariant varOfB = createVariant(prodB, "White", "1TB", 5);

        mockMvc.perform(post("/api/cart/add")
                        .with(user(buyer1.getUsername()).roles("USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productId\":" + prodA.getId() + ",\"variantId\":" + varOfB.getId() + ",\"quantity\":1}"))
                .andExpect(status().isBadRequest());

        assertThrows(IllegalArgumentException.class, () ->
                orderService.createOrderInstant(buyer1, prodA, varOfB, 1, "A", "Addr", "0901234567", PaymentMethod.COD, null));
    }

    @Test
    void twoConcurrentBuyersOrderingLastLaptopOnlyOneSucceeds() throws Exception {
        Product lastLaptop = createProduct("LAST1", new BigDecimal("30000000"), 10, 1, true);
        ProductVariant lastVariant = createVariant(lastLaptop, "Grey", "1TB", 1);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);

        Callable<Void> task1 = () -> {
            ready.countDown();
            start.await(5, TimeUnit.SECONDS);
            try {
                orderService.createOrderInstant(buyer1, lastLaptop, lastVariant, 1,
                        "Buyer 1", "Addr 1", "0901111111", PaymentMethod.SEPAY, null);
                successCount.incrementAndGet();
            } catch (Exception e) {
                failCount.incrementAndGet();
            }
            return null;
        };

        Callable<Void> task2 = () -> {
            ready.countDown();
            start.await(5, TimeUnit.SECONDS);
            try {
                orderService.createOrderInstant(buyer2, lastLaptop, lastVariant, 1,
                        "Buyer 2", "Addr 2", "0902222222", PaymentMethod.SEPAY, null);
                successCount.incrementAndGet();
            } catch (Exception e) {
                failCount.incrementAndGet();
            }
            return null;
        };

        Future<Void> f1 = pool.submit(task1);
        Future<Void> f2 = pool.submit(task2);
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        f1.get(15, TimeUnit.SECONDS);
        f2.get(15, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(1, successCount.get(), "Chỉ đúng 1 khách được đặt thành công máy cuối cùng");
        assertEquals(1, failCount.get(), "Khách thứ 2 phải bị từ chối vì hết tồn khả dụng");

        ProductVariant reloaded = variantRepository.findById(lastVariant.getId()).orElseThrow();
        assertEquals(1, reloaded.getStock(), "Tồn vật lý vẫn là 1 trước khi Admin xác nhận");
        assertEquals(1, reloaded.getReservedStock(), "Tồn giữ tạm phải là 1");
        assertEquals(0, reloaded.getAvailableStock(), "Tồn khả dụng còn 0");
    }

    @Test
    void reservationLifecycleReleaseOnCancelAndDeductOnceOnConfirm() {
        Product p = createProduct("LIFE", new BigDecimal("20000000"), 0, 3, true);
        ProductVariant v = createVariant(p, "Black", "512GB", 3);

        // 1. Đặt đơn 1 máy -> reserve (stock=3, reserved=1, available=2)
        Order o1 = orderService.createOrderInstant(buyer1, p, v, 1, "B1", "Addr", "0901234567", PaymentMethod.COD, null);
        ProductVariant afterOrder1 = variantRepository.findById(v.getId()).orElseThrow();
        assertEquals(3, afterOrder1.getStock());
        assertEquals(1, afterOrder1.getReservedStock());
        assertEquals(2, afterOrder1.getAvailableStock());

        // 2. Hủy đơn khi chưa trừ kho vật lý -> giải phóng reservedStock về 0, stock vẫn là 3
        orderService.cancelOrder(o1.getId());
        ProductVariant afterCancel = variantRepository.findById(v.getId()).orElseThrow();
        assertEquals(3, afterCancel.getStock());
        assertEquals(0, afterCancel.getReservedStock());
        assertEquals(3, afterCancel.getAvailableStock());

        // 3. Đặt đơn mới 2 máy -> xác nhận DA_XAC_NHAN -> reserved=0, stock=1, inventoryDeducted=true
        Order o2 = orderService.createOrderInstant(buyer1, p, v, 2, "B1", "Addr", "0901234567", PaymentMethod.COD, null);
        orderService.updateOrderStatus(o2.getId(), OrderStatus.DA_XAC_NHAN, "Admin", null);
        ProductVariant afterConfirm = variantRepository.findById(v.getId()).orElseThrow();
        assertEquals(1, afterConfirm.getStock());
        assertEquals(0, afterConfirm.getReservedStock());

        // Chuyển tiếp qua CHUAN_BI_HANG -> DANG_GIAO_HANG -> DA_GIAO_HANG -> HOAN_THANH: không trừ kho trùng
        orderService.updateOrderStatus(o2.getId(), OrderStatus.CHUAN_BI_HANG, "Admin", null);
        orderService.updateOrderStatus(o2.getId(), OrderStatus.DANG_GIAO_HANG, "Admin", null);
        orderService.updateOrderStatus(o2.getId(), OrderStatus.DA_GIAO_HANG, "Admin", null);
        orderService.updateOrderStatus(o2.getId(), OrderStatus.HOAN_THANH, "Admin", null);

        ProductVariant afterComplete = variantRepository.findById(v.getId()).orElseThrow();
        assertEquals(1, afterComplete.getStock(), "Không được trừ kho trùng ở các bước tiếp theo");
        assertEquals(0, afterComplete.getReservedStock());
    }

    @Test
    void cartPageWithItemsRenders200AndSyncsPriceChangeWithoutOrphanRemovalError() throws Exception {
        Product p = createProduct("CARTVIEW", new BigDecimal("20000000"), 0, 5, true);
        ProductVariant v = createVariant(p, "Silver", "512GB", 5);

        Cart cart = cartService.getOrCreateCart(buyer1);
        cartService.addToCart(cart, p, v, 1);

        // 1. Mở GET /cart khi có sản phẩm -> không lỗi HTTP 500 Hibernate orphanRemoval
        mockMvc.perform(get("/cart").with(user(buyer1.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Laptop CARTVIEW")));

        // 2. Admin đổi giá 20tr -> 22.5tr rồi khách mở lại GET /cart -> tự đồng bộ giá & trả về 200 OK
        p.setPrice(new BigDecimal("22500000"));
        productRepository.save(p);

        mockMvc.perform(get("/cart").with(user(buyer1.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("warning"))
                .andExpect(model().attributeExists("priceChanges"))
                .andExpect(content().string(containsString("Laptop CARTVIEW")));

        CartItem synced = cartItemRepository.findByCart_Id(cart.getId()).get(0);
        assertEquals(0, new BigDecimal("22500000").compareTo(synced.getUnitPriceAtAdd()),
                "unitPriceAtAdd trong DB phải được đồng bộ sang giá mới 22.500.000");
    }
}
