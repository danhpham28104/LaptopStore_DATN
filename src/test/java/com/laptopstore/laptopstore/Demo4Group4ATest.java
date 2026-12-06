package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.AdminOrderWorkflowService;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.ProductService;
import com.laptopstore.laptopstore.Service.ReturnRequestService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * GD2 DEMO-4A – Kiểm thử tích hợp (H2) cho vòng đời đơn hàng, đồng bộ Order/Payment/ReturnRequest/StockLog,
 * quyền truy cập và hiển thị sản phẩm ẩn.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo4Group4ATest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OrderService orderService;
    @Autowired private ReturnRequestService returnRequestService;
    @Autowired private AdminOrderWorkflowService workflowService;
    @Autowired private ProductService productService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private ReturnRequestRepository returnRequestRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private StockLogRepository stockLogRepository;
    @Autowired private OrderItemRepository orderItemRepository;
    @Autowired private OrderStatusHistoryRepository historyRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private String suffix;
    private Role roleUser;
    private Brand brand;
    private User buyer;
    private User stranger;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));
        brand = new Brand();
        brand.setName("BRAND_4A_" + suffix);
        brand.setActive(true);
        brand = brandRepository.save(brand);
        buyer = createUser("buyer_4a_" + suffix);
        stranger = createUser("stranger_4a_" + suffix);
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

    private Product createProduct(String code, long price, int stock, boolean active) {
        Product p = new Product();
        p.setProductCode(code + "_" + suffix);
        p.setName("Laptop4A " + code + " " + suffix);
        p.setModel("MOD4A-" + code + "-" + suffix);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(0);
        p.setStock(stock);
        p.setReservedStock(0);
        p.setActive(active);
        p.setBrand(brand);
        return productRepository.save(p);
    }

    private ProductVariant createVariant(Product p, int stock) {
        ProductVariant v = new ProductVariant(p, "Black", "512GB", stock);
        v.setReservedStock(0);
        return variantRepository.save(v);
    }

    private Order placeCod(Product p, ProductVariant v, int qty, String voucher) {
        Order o = orderService.createOrderInstant(buyer, p, v, qty, "Buyer", "Addr", "0901234567", PaymentMethod.COD, voucher);
        return markOtpVerified(o.getId());
    }

    private Order markOtpVerified(Long orderId) {
        Order o = orderRepository.findById(orderId).orElseThrow();
        o.setOtpVerified(true);
        return orderRepository.save(o);
    }

    private Order reload(Long id) {
        return orderRepository.findById(id).orElseThrow();
    }

    private ProductVariant reloadV(ProductVariant v) {
        return variantRepository.findById(v.getId()).orElseThrow();
    }

    private Order deliver(Long orderId) {
        workflowService.changeStatus(orderId, OrderStatus.DA_XAC_NHAN, "Admin", null);
        workflowService.changeStatus(orderId, OrderStatus.CHUAN_BI_HANG, "Admin", null);
        workflowService.changeStatus(orderId, OrderStatus.DANG_GIAO_HANG, "Admin", null);
        return workflowService.changeStatus(orderId, OrderStatus.DA_GIAO_HANG, "Admin", null);
    }

    private Voucher createVoucher(int qty) {
        Voucher v = new Voucher();
        v.setCode("V4A_" + suffix);
        v.setDiscountType("FIXED");
        v.setDiscountValue(new BigDecimal("1000000"));
        v.setMinOrderValue(BigDecimal.ZERO);
        v.setQuantity(qty);
        v.setStartDate(LocalDateTime.now().minusDays(1));
        v.setEndDate(LocalDateTime.now().plusDays(5));
        v.setActive(true);
        return voucherRepository.save(v);
    }

    // ───────────────────────── 1. State machine ─────────────────────────

    @Test
    void cancelledOrderCannotBeConfirmedOrShippedAndStockStaysConsistent() {
        Product p = createProduct("CXL", 20_000_000, 5, true);
        ProductVariant v = createVariant(p, 5);
        Order o = placeCod(p, v, 2, null);
        assertEquals(2, reloadV(v).getReservedStock());

        orderService.cancelOrder(o.getId());
        assertEquals(0, reloadV(v).getReservedStock(), "Hủy đơn chưa trừ kho -> giải phóng reserved");
        assertEquals(5, reloadV(v).getStock());
        assertEquals(PaymentStatus.FAILED, reload(o.getId()).getPayment().getStatus(),
                "COD chưa thu tiền bị hủy -> payment FAILED (không còn PENDING treo)");

        // Hủy lặp lại (refresh/double click): bị từ chối rõ ràng, không giải phóng kho 2 lần
        assertThrows(IllegalStateException.class, () -> orderService.cancelOrder(o.getId()));
        assertEquals(0, reloadV(v).getReservedStock());

        for (OrderStatus target : List.of(OrderStatus.DA_XAC_NHAN, OrderStatus.DANG_GIAO_HANG, OrderStatus.DA_GIAO_HANG)) {
            assertThrows(RuntimeException.class, () -> workflowService.changeStatus(o.getId(), target, "Admin", null),
                    "Đơn đã hủy không được chuyển sang " + target);
        }
        assertEquals(OrderStatus.DA_HUY, reload(o.getId()).getOrderStatus());
        assertEquals(5, reloadV(v).getStock(), "Không được trừ kho cho đơn đã hủy");
    }

    @Test
    void cancelAfterConfirmRestoresPhysicalStockExactlyOnce() {
        Product p = createProduct("CXL2", 15_000_000, 4, true);
        ProductVariant v = createVariant(p, 4);
        Order o = placeCod(p, v, 1, null);
        workflowService.changeStatus(o.getId(), OrderStatus.DA_XAC_NHAN, "Admin", null);
        assertEquals(3, reloadV(v).getStock());
        assertTrue(reload(o.getId()).isInventoryDeducted());

        workflowService.changeStatus(o.getId(), OrderStatus.DA_HUY, "Admin", "Khách đổi ý");
        assertEquals(4, reloadV(v).getStock(), "Hủy sau xác nhận -> hoàn kho vật lý");
        assertEquals(0, reloadV(v).getReservedStock());
        assertFalse(reload(o.getId()).isInventoryDeducted());

        assertThrows(IllegalStateException.class, () -> orderService.cancelOrder(o.getId())); // lặp lại
        assertEquals(4, reloadV(v).getStock(), "Không hoàn kho 2 lần");
    }

    @Test
    void adminCannotSetReturnRequestedOrConfirmWithoutOtp() {
        Product p = createProduct("OTP", 10_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order raw = orderService.createOrderInstant(buyer, p, v, 1, "B", "Addr", "0901234567", PaymentMethod.COD, null);

        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> workflowService.changeStatus(raw.getId(), OrderStatus.DA_XAC_NHAN, "Admin", null));
        assertTrue(ex.getMessage().contains("OTP"));
        assertEquals(3, reloadV(v).getStock());

        markOtpVerified(raw.getId());
        deliver(raw.getId());
        assertThrows(IllegalStateException.class,
                () -> workflowService.changeStatus(raw.getId(), OrderStatus.YEU_CAU_HOAN_TRA, "Admin", null),
                "Admin không được tự đặt 'Yêu cầu hoàn trả'");
        assertEquals(OrderStatus.DA_GIAO_HANG, reload(raw.getId()).getOrderStatus());
    }

    @Test
    void onlineUnpaidOrderCannotSkipPaymentAndCancelMarksPaymentFailed() {
        Product p = createProduct("SEPAY", 12_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order o = orderService.createOrderInstant(buyer, p, v, 1, "B", "Addr", "0901234567", PaymentMethod.SEPAY, null);
        markOtpVerified(o.getId());
        assertEquals(OrderStatus.CHO_THANH_TOAN, reload(o.getId()).getOrderStatus());

        assertThrows(RuntimeException.class,
                () -> workflowService.changeStatus(o.getId(), OrderStatus.CHO_XAC_NHAN, "Admin", null),
                "Đơn online chưa thanh toán không được chuyển sang Chờ xác nhận");

        orderService.cancelOrderByCustomer(o.getId(), buyer.getUsername());
        Order after = reload(o.getId());
        assertEquals(OrderStatus.DA_HUY, after.getOrderStatus());
        assertEquals(PaymentStatus.FAILED, after.getPayment().getStatus());
        assertEquals(0, reloadV(v).getReservedStock());
    }

    @Test
    void cancellingPaidOnlineOrderMarksRefundPendingNotFailed() {
        Product p = createProduct("PAID", 12_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order o = orderService.createOrderInstant(buyer, p, v, 1, "B", "Addr", "0901234567", PaymentMethod.SEPAY, null);
        markOtpVerified(o.getId());
        orderService.confirmQrPayment(o.getId(), "Admin");
        Order paid = reload(o.getId());
        assertEquals(OrderStatus.CHO_XAC_NHAN, paid.getOrderStatus());
        assertTrue(paid.getPayment().getStatus().isPaid());

        workflowService.changeStatus(o.getId(), OrderStatus.DA_HUY, "Admin", "Hết hàng");
        assertEquals(PaymentStatus.REFUND_PENDING, reload(o.getId()).getPayment().getStatus(),
                "Đã thu tiền rồi hủy -> chờ hoàn tiền, không được đánh dấu FAILED");
    }

    @Test
    void codDeliveredMarksPaymentPaidOnce() {
        Product p = createProduct("CODPAY", 9_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order o = placeCod(p, v, 1, null);
        deliver(o.getId());
        assertEquals(PaymentStatus.PAID, reload(o.getId()).getPayment().getStatus());
        workflowService.changeStatus(o.getId(), OrderStatus.HOAN_THANH, "Admin", null);
        assertEquals(PaymentStatus.PAID, reload(o.getId()).getPayment().getStatus());
        assertEquals(2, reloadV(v).getStock(), "Chỉ trừ kho 1 lần");
    }

    // ───────────────────────── 2. Voucher refund on cancel ─────────────────────────

    @Test
    void voucherQuantityRefundedExactlyOnceWhenOrderCancelled() {
        Product p = createProduct("VCH", 20_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Voucher vc = createVoucher(5);
        Order o = placeCod(p, v, 1, vc.getCode());
        assertEquals(4, voucherRepository.findById(vc.getId()).orElseThrow().getQuantity());
        assertEquals(0, new BigDecimal("19000000").compareTo(reload(o.getId()).getTotalAmount()));

        orderService.cancelOrderByCustomer(o.getId(), buyer.getUsername());
        orderService.cancelOrderByCustomer(o.getId(), buyer.getUsername()); // idempotent phía khách
        assertThrows(IllegalStateException.class, () -> orderService.cancelOrder(o.getId()));
        assertEquals(5, voucherRepository.findById(vc.getId()).orElseThrow().getQuantity(),
                "Hoàn đúng 1 lượt voucher dù hủy lặp");
        assertTrue(reload(o.getId()).isVoucherRefunded());
    }

    // ───────────────────────── 3. Customer cancel permission ─────────────────────────

    @Test
    void customerCanOnlyCancelOwnPendingOrder() throws Exception {
        Product p = createProduct("OWN", 10_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order o = placeCod(p, v, 1, null);

        assertThrows(SecurityException.class, () -> orderService.cancelOrderByCustomer(o.getId(), stranger.getUsername()));
        mockMvc.perform(post("/orders/cancel/" + o.getId())
                        .with(user(stranger.getUsername()).roles("USER")).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/orders?error=unauthorized"));
        assertEquals(OrderStatus.CHO_XAC_NHAN, reload(o.getId()).getOrderStatus());

        workflowService.changeStatus(o.getId(), OrderStatus.DA_XAC_NHAN, "Admin", null);
        mockMvc.perform(post("/orders/cancel/" + o.getId())
                        .with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("/orders/" + o.getId() + "?cancelError=")));
        assertEquals(OrderStatus.DA_XAC_NHAN, reload(o.getId()).getOrderStatus(),
                "Khách không được tự hủy đơn đã được cửa hàng xác nhận");
    }

    // ───────────────────────── 4. Return request flow ─────────────────────────

    @Test
    void returnRequestCreateApproveRefundKeepsAllEntitiesInSync() {
        Product p = createProduct("RET", 20_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order o = placeCod(p, v, 1, null);
        deliver(o.getId());
        assertEquals(2, reloadV(v).getStock());

        ReturnRequest req = returnRequestService.createReturnRequest(o.getId(), buyer.getId(), "Màn hình lỗi điểm chết");
        assertNotNull(req.getId());
        assertEquals(ReturnStatus.PENDING, req.getStatus());
        assertEquals(OrderStatus.YEU_CAU_HOAN_TRA, reload(o.getId()).getOrderStatus());
        assertTrue(returnRequestRepository.findByOrder_Id(o.getId()).isPresent());

        // Gửi lặp (refresh/double click) -> trả về đúng yêu cầu cũ, không tạo bản ghi mới
        ReturnRequest again = returnRequestService.createReturnRequest(o.getId(), buyer.getId(), "Lặp lại");
        assertEquals(req.getId(), again.getId());

        // Admin duyệt qua màn hình đơn hàng (DA_HOAN_TRA) -> đồng bộ ReturnRequest APPROVED, hoàn kho 1 lần
        workflowService.changeStatus(o.getId(), OrderStatus.DA_HOAN_TRA, "Admin", "OK");
        assertEquals(ReturnStatus.APPROVED, returnRequestRepository.findById(req.getId()).orElseThrow().getStatus());
        assertEquals(OrderStatus.DA_HOAN_TRA, reload(o.getId()).getOrderStatus());
        assertEquals(3, reloadV(v).getStock(), "Hoàn kho khi duyệt trả hàng");
        assertEquals(PaymentStatus.REFUND_PENDING, reload(o.getId()).getPayment().getStatus());
        assertTrue(stockLogRepository.findAll().stream().anyMatch(l -> l.getOrder() != null
                        && o.getId().equals(l.getOrder().getId()) && l.getType() == StockLogType.CANCEL_RESTORE),
                "Hoàn kho trả hàng ghi StockLog CANCEL_RESTORE (không tính là nhập kho)");

        // Duyệt lặp không hoàn kho lần 2
        assertThrows(IllegalStateException.class, () -> returnRequestService.approveReturnRequest(req.getId(), "x", "Admin"));
        assertEquals(3, reloadV(v).getStock());

        // Hoàn tiền
        returnRequestService.markRefunded(req.getId(), "Đã chuyển khoản", "Admin");
        assertEquals(ReturnStatus.COMPLETED, returnRequestRepository.findById(req.getId()).orElseThrow().getStatus());
        assertEquals(OrderStatus.DA_HOAN_TIEN, reload(o.getId()).getOrderStatus());
        assertEquals(PaymentStatus.REFUNDED, reload(o.getId()).getPayment().getStatus());
        returnRequestService.markRefunded(req.getId(), "lặp", "Admin"); // idempotent
        assertEquals(3, reloadV(v).getStock());
    }

    @Test
    void rejectReturnRestoresPreviousStatusWithoutTouchingStockOrPayment() {
        Product p = createProduct("REJ", 20_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order o = placeCod(p, v, 1, null);
        deliver(o.getId());
        workflowService.changeStatus(o.getId(), OrderStatus.HOAN_THANH, "Admin", null);

        ReturnRequest req = returnRequestService.createReturnRequest(o.getId(), buyer.getId(), "Không thích");
        returnRequestService.rejectReturnRequest(req.getId(), "Hết hạn bảo hành đổi trả", "Admin");

        assertEquals(ReturnStatus.REJECTED, returnRequestRepository.findById(req.getId()).orElseThrow().getStatus());
        assertEquals(OrderStatus.HOAN_THANH, reload(o.getId()).getOrderStatus(),
                "Từ chối -> đơn quay về đúng trạng thái trước đó (HOAN_THANH), không nhảy trạng thái trái phép");
        assertEquals(2, reloadV(v).getStock());
        assertEquals(PaymentStatus.PAID, reload(o.getId()).getPayment().getStatus());

        // Đã có yêu cầu (REJECTED) -> không cho gửi lại
        assertThrows(IllegalStateException.class,
                () -> returnRequestService.createReturnRequest(o.getId(), buyer.getId(), "Gửi lại"));
        assertThrows(IllegalStateException.class,
                () -> returnRequestService.rejectReturnRequest(req.getId(), "lặp", "Admin"));
    }

    @Test
    void returnRequestRejectedForWrongOwnerWrongStatusOrBlankReason() throws Exception {
        Product p = createProduct("RETX", 20_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order o = placeCod(p, v, 1, null);

        assertThrows(IllegalStateException.class,
                () -> returnRequestService.createReturnRequest(o.getId(), buyer.getId(), "Chưa giao"));
        deliver(o.getId());
        assertThrows(SecurityException.class,
                () -> returnRequestService.createReturnRequest(o.getId(), stranger.getId(), "Không phải đơn của tôi"));
        assertThrows(IllegalArgumentException.class,
                () -> returnRequestService.createReturnRequest(o.getId(), buyer.getId(), "   "));

        mockMvc.perform(post("/api/orders/" + o.getId() + "/return-request")
                        .with(user(stranger.getUsername()).roles("USER")).with(csrf())
                        .contentType("application/json").content("{\"reason\":\"x\"}"))
                .andExpect(status().isForbidden());
        assertTrue(returnRequestRepository.findByOrder_Id(o.getId()).isEmpty());
        assertEquals(OrderStatus.DA_GIAO_HANG, reload(o.getId()).getOrderStatus());
    }

    @Test
    void customerReturnEndpointCreatesReturnRequestVisibleToAdmin() throws Exception {
        Product p = createProduct("RETWEB", 20_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order o = placeCod(p, v, 1, null);
        deliver(o.getId());

        mockMvc.perform(post("/orders/return/" + o.getId()).param("reason", "Pin chai")
                        .with(user(buyer.getUsername()).roles("USER")).with(csrf()))
                .andExpect(status().is3xxRedirection());
        ReturnRequest req = returnRequestRepository.findByOrder_Id(o.getId()).orElseThrow();
        assertEquals("Pin chai", req.getReason());
        assertEquals(OrderStatus.YEU_CAU_HOAN_TRA, reload(o.getId()).getOrderStatus());

        mockMvc.perform(post("/admin/returns/" + req.getId() + "/approve")
                        .with(user("cust_try").roles("USER")).with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/admin/returns/" + req.getId() + "/approve")
                        .with(user("sale_4a").roles("SALE")).with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertEquals(ReturnStatus.APPROVED, returnRequestRepository.findById(req.getId()).orElseThrow().getStatus());
        assertEquals(OrderStatus.DA_HOAN_TRA, reload(o.getId()).getOrderStatus());
    }

    @Test
    void concurrentApproveRestoresStockOnlyOnce() throws Exception {
        Product p = createProduct("CONC", 20_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order o = placeCod(p, v, 1, null);
        deliver(o.getId());
        ReturnRequest req = returnRequestService.createReturnRequest(o.getId(), buyer.getId(), "Lỗi");

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger fail = new AtomicInteger();
        for (int i = 0; i < 2; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    returnRequestService.approveReturnRequest(req.getId(), "dup", "Admin");
                    ok.incrementAndGet();
                } catch (Exception e) {
                    fail.incrementAndGet();
                }
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        assertEquals(1, ok.get(), "Chỉ 1 lần duyệt thành công");
        assertEquals(3, reloadV(v).getStock(), "Hoàn kho đúng 1 lần dù duyệt đồng thời");
    }

    // ───────────────────────── 5. Admin delete & quantity edit ─────────────────────────

    @Test
    void adminDeleteOnlyAllowedForSafeCancelledOrders() {
        Product p = createProduct("DEL", 10_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order active = placeCod(p, v, 1, null);
        assertThrows(IllegalStateException.class, () -> orderService.deleteOrderSafely(active.getId()));
        assertTrue(orderRepository.findById(active.getId()).isPresent());

        orderService.cancelOrder(active.getId());
        long logsBefore = stockLogRepository.count();
        orderService.deleteOrderSafely(active.getId());
        assertTrue(orderRepository.findById(active.getId()).isEmpty());
        assertTrue(historyRepository.findByOrderIdOrderByCreatedAtAsc(active.getId()).isEmpty());
        assertEquals(logsBefore, stockLogRepository.count(), "Nhật ký kho được giữ lại để kiểm toán");
        assertEquals(0, reloadV(v).getReservedStock());
    }

    @Test
    void editingItemQuantityAdjustsReservationAndRespectsAvailability() {
        Product p = createProduct("QTY", 10_000_000, 3, true);
        ProductVariant v = createVariant(p, 3);
        Order o = placeCod(p, v, 1, null);
        Long itemId = orderItemRepository.findByOrder_Id(o.getId()).get(0).getId();

        orderService.updateOrderItemQuantity(o.getId(), itemId, 3);
        assertEquals(3, reloadV(v).getReservedStock());
        assertEquals(0, new BigDecimal("30000000").compareTo(reload(o.getId()).getTotalAmount()));
        assertEquals(0, new BigDecimal("30000000").compareTo(reload(o.getId()).getPayment().getAmount()));

        assertThrows(IllegalStateException.class, () -> orderService.updateOrderItemQuantity(o.getId(), itemId, 4),
                "Không được tăng vượt tồn khả dụng");
        orderService.updateOrderItemQuantity(o.getId(), itemId, 1);
        assertEquals(1, reloadV(v).getReservedStock());

        workflowService.changeStatus(o.getId(), OrderStatus.DA_XAC_NHAN, "Admin", null);
        assertThrows(IllegalStateException.class, () -> orderService.updateOrderItemQuantity(o.getId(), itemId, 2),
                "Đơn đã xác nhận (đã trừ kho) không được sửa số lượng");
    }

    // ───────────────────────── 6. Hidden products (active=false) ─────────────────────────

    @Test
    void hiddenProductNotShownOnStorefrontButStillManagedByAdmin() throws Exception {
        Product hidden = createProduct("HIDDEN", 30_000_000, 5, false);
        Product visible = createProduct("SHOWN", 30_000_000, 5, true);

        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(hidden.getName()))));
        mockMvc.perform(get("/product").param("q", "Laptop4A"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(hidden.getName()))))
                .andExpect(content().string(containsString(visible.getName())));
        mockMvc.perform(get("/api/products/suggest").param("q", "Laptop4A HIDDEN " + suffix))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(hidden.getName()))));
        mockMvc.perform(get("/product/" + hidden.getId()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/product/detail/" + hidden.getId()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/products/" + hidden.getId()))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/product/" + visible.getId()))
                .andExpect(status().isOk());

        assertTrue(productService.getVisibleProducts().stream().noneMatch(x -> x.getId().equals(hidden.getId())));
        assertTrue(productService.advancedSearch("Laptop4A", null, null, null, null, null, null, null, null)
                .stream().noneMatch(x -> x.getId().equals(hidden.getId())));

        // Admin vẫn thấy & quản lý sản phẩm ẩn
        assertTrue(productService.getAllProducts().stream().anyMatch(x -> x.getId().equals(hidden.getId())));
        assertTrue(productService.getProductById(hidden.getId()).isPresent());
        mockMvc.perform(get("/admin/products/search").param("q", hidden.getName())
                        .with(user("wh_4a").roles("WAREHOUSE")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(hidden.getName())));
    }
}
