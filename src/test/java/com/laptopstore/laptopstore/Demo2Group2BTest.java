package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Bộ kiểm thử tích hợp trên H2 cho GD2 DEMO-2 Nhóm 2B:
 * Voucher dùng chung Preview & OrderService, kiểm tra đầy đủ điều kiện, đồng thời & hoàn lượt khi hủy đơn.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo2Group2BTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private CartService cartService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String suffix;
    private Role roleUser;
    private Brand brandAsus;
    private Brand brandDell;
    private Product laptopAsus;
    private ProductVariant varAsus;
    private Product laptopDell;
    private ProductVariant varDell;
    private User buyer1;
    private User buyer2;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));

        brandAsus = createBrand("ASUS_2B_" + suffix);
        brandDell = createBrand("DELL_2B_" + suffix);

        laptopAsus = createProduct("ASUS2B", brandAsus, new BigDecimal("20000000"), 10);
        varAsus = variantRepository.save(new ProductVariant(laptopAsus, "Black", "512GB", 10));

        laptopDell = createProduct("DELL2B", brandDell, new BigDecimal("10000000"), 10);
        varDell = variantRepository.save(new ProductVariant(laptopDell, "Silver", "512GB", 10));

        buyer1 = createUser("buyer1_2b_" + suffix, "v1_" + suffix + "@test.local");
        buyer2 = createUser("buyer2_2b_" + suffix, "v2_" + suffix + "@test.local");
    }

    private Brand createBrand(String name) {
        Brand b = new Brand();
        b.setName(name);
        b.setActive(true);
        return brandRepository.save(b);
    }

    private Product createProduct(String code, Brand b, BigDecimal price, int stock) {
        Product p = new Product();
        p.setProductCode(code + "_" + suffix);
        p.setName("Laptop " + code);
        p.setModel("MOD-" + code + "-" + suffix);
        p.setPrice(price);
        p.setSalePercent(0);
        p.setStock(stock);
        p.setReservedStock(0);
        p.setActive(true);
        p.setBrand(b);
        return productRepository.save(p);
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

    private Voucher createVoucher(String code, String type, BigDecimal value, BigDecimal maxDiscount,
                                  BigDecimal minOrder, int qty, Integer limitPerUser, Long brandId,
                                  LocalDateTime start, LocalDateTime end) {
        Voucher v = new Voucher();
        v.setCode(code + "_" + suffix);
        v.setDiscountType(type);
        v.setDiscountValue(value);
        v.setMaxDiscountAmount(maxDiscount);
        v.setMinOrderValue(minOrder);
        v.setQuantity(qty);
        v.setUsageLimitPerUser(limitPerUser);
        v.setApplicableBrandId(brandId);
        v.setStartDate(start);
        v.setEndDate(end);
        v.setActive(true);
        return voucherRepository.save(v);
    }

    @Test
    void previewAndOrderMatchWithMaxDiscountCapAndIgnoreClientSubtotal() throws Exception {
        // 50% giảm trên máy 20tr = 10tr, nhưng trần tối đa là 1.5tr -> Preview & Order đều giảm đúng 1.5tr
        Voucher capped = createVoucher("CAP50", "PERCENT", new BigDecimal("50"), new BigDecimal("1500000"),
                new BigDecimal("5000000"), 5, null, null,
                LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(1));

        // Client cố truyền subtotal giả = 999999999 -> backend phải bỏ qua và tự tính 20.000.000
        mockMvc.perform(get("/api/voucher/check")
                        .with(user(buyer1.getUsername()).roles("USER"))
                        .param("code", capped.getCode())
                        .param("productId", laptopAsus.getId().toString())
                        .param("quantity", "1")
                        .param("subtotal", "999999999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.subtotal").value(20000000))
                .andExpect(jsonPath("$.discount").value(1500000))
                .andExpect(jsonPath("$.finalTotal").value(18500000));

        Order order = orderService.createOrderInstant(buyer1, laptopAsus, varAsus, 1,
                "B1", "Addr", "0901234567", PaymentMethod.COD, capped.getCode());
        assertEquals(0, new BigDecimal("1500000").compareTo(order.getDiscount()));
        assertEquals(0, new BigDecimal("18500000").compareTo(order.getTotalAmount()));
    }

    @Test
    void expiredOutOfStockWrongBrandAndMinOrderVouchersRejectedWithClearReasons() throws Exception {
        // 1. Hết hạn
        Voucher expired = createVoucher("EXP", "AMOUNT", new BigDecimal("500000"), null,
                null, 5, null, null,
                LocalDateTime.now().minusDays(5), LocalDateTime.now().minusMinutes(5));
        mockMvc.perform(get("/api/voucher/check")
                        .with(user(buyer1.getUsername()).roles("USER"))
                        .param("code", expired.getCode())
                        .param("productId", laptopAsus.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.message", containsString("hết hạn")));
        assertThrows(IllegalStateException.class, () ->
                orderService.createOrderInstant(buyer1, laptopAsus, varAsus, 1, "B1", "A", "0901234567", PaymentMethod.COD, expired.getCode()));

        // 2. Hết lượt
        Voucher depleted = createVoucher("ZERO", "AMOUNT", new BigDecimal("500000"), null,
                null, 0, null, null,
                LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(1));
        mockMvc.perform(get("/api/voucher/check")
                        .with(user(buyer1.getUsername()).roles("USER"))
                        .param("code", depleted.getCode())
                        .param("productId", laptopAsus.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.message", containsString("hết lượt")));
        assertThrows(IllegalStateException.class, () ->
                orderService.createOrderInstant(buyer1, laptopAsus, varAsus, 1, "B1", "A", "0901234567", PaymentMethod.COD, depleted.getCode()));

        // 3. Sai thương hiệu (chỉ dành cho ASUS, nhưng mua Dell)
        Voucher asusOnly = createVoucher("ASUSONLY", "AMOUNT", new BigDecimal("1000000"), null,
                null, 5, null, brandAsus.getId(),
                LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(1));
        mockMvc.perform(get("/api/voucher/check")
                        .with(user(buyer1.getUsername()).roles("USER"))
                        .param("code", asusOnly.getCode())
                        .param("productId", laptopDell.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.message", containsString("thương hiệu")));
        assertThrows(IllegalStateException.class, () ->
                orderService.createOrderInstant(buyer1, laptopDell, varDell, 1, "B1", "A", "0901234567", PaymentMethod.COD, asusOnly.getCode()));

        // 4. Không đủ giá trị tối thiểu (yêu cầu 15tr, máy Dell chỉ 10tr)
        Voucher highMin = createVoucher("MIN15", "AMOUNT", new BigDecimal("1000000"), null,
                new BigDecimal("15000000"), 5, null, null,
                LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(1));
        mockMvc.perform(get("/api/voucher/check")
                        .with(user(buyer1.getUsername()).roles("USER"))
                        .param("code", highMin.getCode())
                        .param("productId", laptopDell.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.message", containsString("tối thiểu")));
        assertThrows(IllegalStateException.class, () ->
                orderService.createOrderInstant(buyer1, laptopDell, varDell, 1, "B1", "A", "0901234567", PaymentMethod.COD, highMin.getCode()));
    }

    @Test
    void concurrentOrdersWithLastVoucherOnlyOneSucceedsAndCancelRefundsVoucher() throws Exception {
        Voucher lastVoucher = createVoucher("LASTV", "AMOUNT", new BigDecimal("1000000"), null,
                null, 1, 1, null,
                LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(1));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);
        Order[] createdOrders = new Order[2];

        Callable<Void> t1 = () -> {
            ready.countDown();
            start.await(5, TimeUnit.SECONDS);
            try {
                createdOrders[0] = orderService.createOrderInstant(buyer1, laptopAsus, varAsus, 1,
                        "B1", "A1", "0901111111", PaymentMethod.COD, lastVoucher.getCode());
                successCount.incrementAndGet();
            } catch (Exception e) {
                failCount.incrementAndGet();
            }
            return null;
        };
        Callable<Void> t2 = () -> {
            ready.countDown();
            start.await(5, TimeUnit.SECONDS);
            try {
                createdOrders[1] = orderService.createOrderInstant(buyer2, laptopDell, varDell, 1,
                        "B2", "A2", "0902222222", PaymentMethod.COD, lastVoucher.getCode());
                successCount.incrementAndGet();
            } catch (Exception e) {
                failCount.incrementAndGet();
            }
            return null;
        };

        Future<Void> f1 = pool.submit(t1);
        Future<Void> f2 = pool.submit(t2);
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        f1.get(15, TimeUnit.SECONDS);
        f2.get(15, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(1, successCount.get(), "Chỉ đúng 1 đơn được dùng lượt voucher cuối cùng");
        assertEquals(1, failCount.get(), "Đơn còn lại phải bị từ chối vì hết lượt voucher");
        assertEquals(0, voucherRepository.findById(lastVoucher.getId()).orElseThrow().getQuantity());

        // Hủy đơn thành công -> hoàn lại đúng 1 lượt voucher
        Order winner = createdOrders[0] != null ? createdOrders[0] : createdOrders[1];
        orderService.cancelOrder(winner.getId());
        assertEquals(1, voucherRepository.findById(lastVoucher.getId()).orElseThrow().getQuantity(),
                "Hủy đơn phải hoàn lại 1 lượt sử dụng voucher");
    }
}
