package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.entity.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * [DEMO-4E-A, sửa sau review] Kiểm thử ở tầng WEB (MockMvc, có open-in-view như ứng dụng thật):
 * <ul>
 *   <li>Hai request "Đặt hàng" từ giỏ gửi ĐỒNG THỜI: đúng 1 đơn, request còn lại được chuyển về /checkout
 *       với thông báo – không HTTP 500 (trước đây: {@code ObjectOptimisticLockingFailureException} → 500 do
 *       giỏ hàng cũ trong persistence context của open-in-view).</li>
 *   <li>Lỗi framework 4xx (sai Content-Type, sai method) trả đúng 415/405 thay vì 500.</li>
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4EWebDoubleSubmitTest {

    private static final int ROUNDS = 5;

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
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private Role roleUser;
    private Brand brand;

    @BeforeEach
    void setUp() {
        roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        brand = new Brand();
        brand.setName("BRAND_4EW_" + UUID.randomUUID().toString().substring(0, 8));
        brand.setActive(true);
        brand = brandRepository.save(brand);
    }

    @Test
    void concurrentWebDoubleSubmitFromCartCreatesOneOrderAndNever500() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            String sfx = UUID.randomUUID().toString().substring(0, 8);
            User u = new User();
            u.setUsername("web4e_" + sfx);
            u.setEmail(u.getUsername() + "@test.local");
            u.setFullName("Web 4E");
            u.setPhone("0901234567");
            u.setPassword(passwordEncoder.encode("secret123"));
            u.setEnabled(true);
            u.setRoles(Set.of(roleUser));
            u = userRepository.save(u);

            Product p = new Product();
            p.setProductCode("W4E_" + sfx);
            p.setName("Laptop W4E " + sfx);
            p.setModel("W4E-" + sfx);
            p.setPrice(new BigDecimal("10000000"));
            p.setSalePercent(0);
            p.setStock(10);
            p.setReservedStock(0);
            p.setActive(true);
            p.setBrand(brand);
            p = productRepository.save(p);
            ProductVariant v = new ProductVariant(p, "Black", "512GB", 10);
            v.setReservedStock(0);
            v = variantRepository.save(v);

            Voucher voucher = new Voucher();
            voucher.setCode("W4E_" + sfx);
            voucher.setDiscountType("FIXED");
            voucher.setDiscountValue(new BigDecimal("100000"));
            voucher.setMinOrderValue(BigDecimal.ZERO);
            voucher.setQuantity(5);
            voucher.setStartDate(LocalDateTime.now().minusDays(1));
            voucher.setEndDate(LocalDateTime.now().plusDays(5));
            voucher.setActive(true);
            voucher = voucherRepository.save(voucher);

            cartService.addToCart(cartService.getOrCreateCart(u), p, v, 2);
            Address a = new Address();
            a.setFullName("Khach W4E");
            a.setPhone("0901234567");
            a.setAddressLine("1 Le Loi");
            a.setWard("P1");
            a.setDistrict("Q1");
            a.setCity("HCM");
            a.setUser(u);
            a = addressRepository.save(a);

            long ordersBefore = orderRepository.count();
            long paymentsBefore = paymentRepository.count();
            String username = u.getUsername();
            String addressId = a.getId().toString();
            String voucherCode = voucher.getCode();
            // [DEMO-4F-A] Hai lần bấm của cùng một form: cùng session, cùng token snapshot, cùng mức giảm đã xem trước
            org.springframework.mock.web.MockHttpSession session = new org.springframework.mock.web.MockHttpSession();
            Object token = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/checkout")
                            .session(session).with(user(username).roles("USER")))
                    .andReturn().getModelAndView().getModel().get("checkoutToken");
            assertNotNull(token);

            List<MvcResult> results = runConcurrently(2, () -> mockMvc.perform(post("/checkout/place")
                    .session(session)
                    .with(csrf()).with(user(username).roles("USER"))
                    .param("addressId", addressId)
                    .param("paymentMethod", "COD")
                    .param("checkoutToken", token.toString())
                    .param("expectedDiscount", "100000")
                    .param("voucherCode", voucherCode)).andReturn());

            int toOtp = 0, toCheckout = 0;
            for (MvcResult r : results) {
                int status = r.getResponse().getStatus();
                assertNotEquals(500, status, "Vòng " + round + ": request trùng không được trả 500");
                assertEquals(302, status, "Vòng " + round);
                String url = r.getResponse().getRedirectedUrl();
                if (url != null && url.startsWith("/otp/verify?orderId=")) {
                    toOtp++;
                } else if ("/checkout".equals(url)) {
                    toCheckout++;
                    Object err = r.getFlashMap().get("error");
                    assertNotNull(err, "Request bị từ chối phải có thông báo");
                    // [DEMO-4F-A] Request trùng có thể bị chặn ở 3 lớp tùy thời điểm so với request thắng:
                    // dưới khóa giỏ (giỏ đã trống), kiểm tra sớm snapshot (món đã rời giỏ), hoặc token đã tiêu thụ.
                    String e = err.toString();
                    assertTrue(e.contains("Giỏ hàng trống") || e.contains("Đã bị xóa khỏi giỏ")
                            || e.contains("đã được sử dụng"), e);
                } else {
                    fail("Vòng " + round + ": redirect không mong đợi " + url);
                }
            }
            assertEquals(1, toOtp, "Vòng " + round + ": đúng 1 đơn được tạo");
            assertEquals(1, toCheckout, "Vòng " + round + ": request trùng được chuyển về /checkout");
            assertEquals(ordersBefore + 1, orderRepository.count(), "Vòng " + round + ": không có đơn thứ hai");
            assertEquals(paymentsBefore + 1, paymentRepository.count(), "Vòng " + round + ": không tạo Payment hai lần");
            assertEquals(2, variantRepository.findById(v.getId()).orElseThrow().getReservedStock(),
                    "Vòng " + round + ": giữ kho đúng một lần");
            assertEquals(4, voucherRepository.findById(voucher.getId()).orElseThrow().getQuantity(),
                    "Vòng " + round + ": trừ voucher đúng một lần");
        }
    }

    @Test
    void frameworkClientErrorsReturnTheirOwn4xxInsteadOf500() throws Exception {
        // Sai Content-Type trên API giá nhập -> 415 JSON
        mockMvc.perform(put("/admin/products/1/import-price").with(csrf()).with(user("a").roles("ADMIN"))
                        .contentType(MediaType.TEXT_PLAIN).content("15000000"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415))
                .andExpect(jsonPath("$.message", containsString("application/json")));

        // Sai method -> 405 kèm header Allow
        mockMvc.perform(post("/admin/products/1/import-price").with(csrf()).with(user("a").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", containsString("PUT")))
                .andExpect(jsonPath("$.status").value(405));

        // Trang HTML thường: sai method -> trang lỗi 405 (không phải 500)
        mockMvc.perform(put("/checkout/place").with(csrf()).with(user("a").roles("USER")))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(view().name("error"))
                .andExpect(model().attribute("statusCode", 405));
    }

    private List<MvcResult> runConcurrently(int threads, Callable<MvcResult> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(10, TimeUnit.SECONDS);
                return task.call();
            }));
        }
        try {
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            List<MvcResult> out = new ArrayList<>();
            for (Future<MvcResult> f : futures) out.add(f.get(60, TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }
}
