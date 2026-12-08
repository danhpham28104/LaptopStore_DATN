package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.config.InventoryReservationScheduler;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.*;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * [DEMO-5A hardening] R2, R3, R5, R9, R10 – chuyển trạng thái đơn, thanh toán và tồn kho khi có tranh chấp.
 *
 * <p>Mọi thứ tự xen kẽ được ÉP bằng khóa dòng thật của database: giữ khóa, chờ đến khi database báo đúng số phiên đang bị
 * chặn, rồi thả. Không dùng sleep để "hy vọng" trùng thời điểm. Chạy được cả trên H2 lẫn MySQL.</p>
 */
class Demo5AHardeningConcurrencyTest extends Demo5ASupport {

    @MockitoSpyBean private PromotionUsageService usageSpy;
    @MockitoSpyBean private PricingService pricingSpy;
    @MockitoSpyBean private OtpService otpSpy;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PaymentStatusCheckService payments;
    @Autowired private InventoryReservationScheduler scheduler;
    @Autowired private OrderPlacementService placement;
    private ExecutorService pool;

    @BeforeEach
    void startPool() { pool = Executors.newFixedThreadPool(10); }

    @AfterEach
    void stopPool() { pool.shutdownNow(); }

    // ───────────── công cụ ─────────────

    private boolean h2() {
        return "H2".equals(jdbc.execute((Connection c) -> c.getMetaData().getDatabaseProductName()));
    }

    private void waitBlocked(int n) {
        String sql = h2() ? "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL"
                : "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_state = 'LOCK WAIT'";
        if (!h2()) LockSupport.parkNanos(150_000_000); // InnoDB lưu đệm innodb_trx 0,1 giây: đọc ngay có thể thấy phiên bị chặn của test TRƯỚC và tưởng kịch bản đã dựng xong
        long end = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < end) {
            if (jdbc.queryForObject(sql, Integer.class) >= n) return;
            LockSupport.parkNanos(h2() ? 20_000_000 : 150_000_000);
        }
        throw new AssertionError("Không có đủ " + n + " phiên bị chặn – kịch bản không được dựng đúng");
    }

    /**
     * Giữ khóa dòng, khởi động lần lượt từng việc và chờ nó bị chặn thật trước khi khởi động việc sau, rồi thả khóa.
     * Mọi việc đã đọc xong trạng thái CŨ trước khi việc nào được chạy tiếp – đúng điều kiện gây lỗi. H2 không hứa ai chờ trước
     * được trước, nên kỳ vọng phải đúng cho cả hai thứ tự; MySQL phục vụ theo thứ tự chờ.
     */
    @SafeVarargs
    private <T> List<T> queueBehindLock(String table, Long id, Callable<? extends T>... jobs) throws Exception {
        List<Future<T>> fs = new ArrayList<>();
        tx.executeWithoutResult(s -> {
            jdbc.queryForList("SELECT id FROM " + table + " WHERE id = ? FOR UPDATE", id);
            for (int i = 0; i < jobs.length; i++) {
                Callable<? extends T> job = jobs[i];
                fs.add(pool.submit(job::call));
                waitBlocked(i + 1);
            }
        });
        List<T> out = new ArrayList<>();
        for (Future<T> f : fs) out.add(f.get(60, TimeUnit.SECONDS));
        return out;
    }

    private Order cod(User u, Product p, ProductVariant v) {
        Order o = orderService.createOrderInstant(u, p, v, 1, "A", "B", "0901234567", PaymentMethod.COD, null);
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", o.getId());
        return o;
    }

    private Order sepay(Product p, boolean overdue) {
        Order o = orderService.createOrderInstant(buyer, p, null, 1, "A", "B", "0901234567", PaymentMethod.SEPAY, null);
        jdbc.update("UPDATE orders SET otp_verified = true, payment_deadline = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now().plusMinutes(overdue ? -16 : 10)), o.getId());
        return o;
    }

    private Callable<MvcResult> admin(Order o, String status) {
        return () -> perform(post("/admin/orders/update-status/" + o.getId()).param("status", status)
                .with(user("adm").roles("ADMIN")).with(csrf()));
    }

    private Callable<MvcResult> customerCancel(Order o) {
        return () -> perform(post("/orders/cancel/" + o.getId()).with(user(buyer.getUsername()).roles("USER")).with(csrf()));
    }

    private Callable<Object> webhook(Order o, String txn, long amount) {
        return () -> payments.handlePaymentWebhook(o.getOrderCode(), txn, "SUCCESS", amount).outcome();
    }

    private Callable<Object> cleanup() {
        return () -> { payments.cleanupOverduePayments(); return "cleanup"; };
    }

    private Product simple(String code) { return newProduct(code, 1_000_000, 0, null, 10); }

    private String txn(Order o, String kind) { return kind + "-" + o.getId() + "-" + sfx; }

    private void assertStock(Product p, ProductVariant v, int stock, int reserved) {
        Map<String, Object> row = jdbc.queryForMap("SELECT stock, reserved_stock FROM product WHERE id = ?", p.getId());
        assertEquals(stock + "/" + reserved, row.get("stock") + "/" + row.get("reserved_stock"), "product stock/reserved");
        if (v != null) {
            row = jdbc.queryForMap("SELECT stock, reserved_stock FROM product_variant WHERE id = ?", v.getId());
            assertEquals(stock + "/" + reserved, row.get("stock") + "/" + row.get("reserved_stock"), "variant stock/reserved");
        }
    }

    private String status(Order o) { return orderRepository.findById(o.getId()).orElseThrow().getOrderStatus().name(); }

    private Payment pay(Order o) { return paymentRepository.findByOrder_Id(o.getId()); }

    private int logs(Order o, StockLogType t) {
        return (int) tx.execute(s -> stockLogRepository.findByOrder_Id(o.getId()).stream().filter(l -> l.getType() == t).count()).longValue();
    }

    private List<String> history(Order o) {
        return jdbc.queryForList("SELECT status FROM order_status_history WHERE order_id = ? ORDER BY id", String.class, o.getId());
    }

    private static void no500(List<MvcResult> rs) {
        for (MvcResult r : rs) assertTrue(r.getResponse().getStatus() < 500, "HTTP " + r.getResponse().getStatus());
    }

    // ───────────── R2 – chuyển trạng thái ─────────────

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void h01_hai_lan_xac_nhan_chi_tru_kho_mot_lan(boolean withVariant) throws Exception {
        Product p = simple("H01");
        ProductVariant v = withVariant ? newVariant(p, 10) : null;
        Order o = cod(buyer, p, v);
        cod(newUser("x"), p, v);
        no500(queueBehindLock("orders", o.getId(), admin(o, "DA_XAC_NHAN"), admin(o, "DA_XAC_NHAN")));
        assertEquals("DA_XAC_NHAN", status(o));
        assertStock(p, v, 9, 1);
        assertEquals(1, logs(o, StockLogType.EXPORT_ORDER));
        assertEquals(1, Collections.frequency(history(o), "DA_XAC_NHAN"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void h02_hai_lan_huy_chi_hoan_kho_mot_lan(boolean withVariant) throws Exception {
        Product p = simple("H02");
        ProductVariant v = withVariant ? newVariant(p, 10) : null;
        Order o = cod(buyer, p, v);
        admin(o, "DA_XAC_NHAN").call();
        assertStock(p, v, 9, 0);
        no500(queueBehindLock("orders", o.getId(), admin(o, "DA_HUY"), admin(o, "DA_HUY")));
        assertEquals("DA_HUY", status(o));
        assertStock(p, v, 10, 0);
        assertEquals(1, logs(o, StockLogType.CANCEL_RESTORE));
        assertEquals(1, Collections.frequency(history(o), "DA_HUY"));
    }

    @Test
    void h03_hai_lan_huy_don_chua_xac_nhan_khong_an_vao_hang_giu_cua_don_khac() throws Exception {
        Product p = simple("H03");
        Order o = cod(buyer, p, null);
        cod(newUser("x"), p, null);
        no500(queueBehindLock("orders", o.getId(), customerCancel(o), admin(o, "DA_HUY")));
        assertEquals("DA_HUY", status(o));
        assertStock(p, null, 10, 1);
        assertEquals(1, logs(o, StockLogType.CANCEL_RESTORE));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void h04_khach_huy_va_admin_xac_nhan_chi_mot_ben_thang(boolean cancelFirst) throws Exception {
        Product p = simple("H04");
        Order o = cod(buyer, p, null);
        cod(newUser("y"), p, null);
        List<MvcResult> rs = cancelFirst ? queueBehindLock("orders", o.getId(), customerCancel(o), admin(o, "DA_XAC_NHAN"))
                : queueBehindLock("orders", o.getId(), admin(o, "DA_XAC_NHAN"), customerCancel(o));
        no500(rs);
        MvcResult cancel = rs.get(cancelFirst ? 0 : 1), confirm = rs.get(cancelFirst ? 1 : 0);
        if (status(o).equals("DA_HUY")) {
            assertStock(p, null, 10, 1);
            assertNotNull(confirm.getFlashMap().get("errorMessage"), "admin phải được báo là không xác nhận được");
            assertNull(confirm.getFlashMap().get("successMessage"));
            assertTrue(cancel.getResponse().getRedirectedUrl().contains("cancelSuccess"));
        } else {
            assertEquals("DA_XAC_NHAN", status(o));
            assertStock(p, null, 9, 1);
            assertNotNull(confirm.getFlashMap().get("successMessage"));
            assertTrue(cancel.getResponse().getRedirectedUrl().contains("cancelError"), cancel.getResponse().getRedirectedUrl());
        }
        assertFalse(history(o).contains("DA_HUY") && history(o).contains("DA_XAC_NHAN"), history(o).toString());
    }

    @Test
    void h05_xac_thuc_OTP_den_muon_khong_hoi_sinh_don_da_huy() throws Exception {
        Product p = simple("H05");
        Order o = cod(buyer, p, null);
        jdbc.update("UPDATE orders SET otp_verified = false WHERE id = ?", o.getId());
        doReturn(true).when((OtpService) AopTestUtils.getUltimateTargetObject(otpSpy)).verifyOtpForOrder(any(), any(), any());
        List<MvcResult> rs = queueBehindLock("orders", o.getId(), admin(o, "DA_HUY"), () -> perform(post("/otp/verify")
                .param("code", "123456").param("orderId", o.getId().toString()).with(user(buyer.getUsername()).roles("USER")).with(csrf())));
        no500(rs);
        assertEquals("DA_HUY", status(o));
        assertStock(p, null, 10, 0);
        if (!orderRepository.findById(o.getId()).orElseThrow().getOtpVerified()) {
            assertEquals(400, rs.get(1).getResponse().getStatus(), "khách phải được báo đơn đã hủy");
        }
    }

    @Test
    void h06_luu_ghi_chu_hoac_dia_chi_khong_ghi_de_trang_thai_don() throws Exception {
        for (String path : List.of("note", "shipping")) {
            Product p = simple("H06" + path);
            Order o = cod(buyer, p, null);
            no500(queueBehindLock("orders", o.getId(), admin(o, "DA_XAC_NHAN"), () -> perform(post("/admin/orders/" + o.getId() + "/" + path)
                    .param("adminNote", "ghi chu").param("receiverName", "N").param("receiverPhone", "0901234567").param("shippingAddress", "D")
                    .with(user("adm").roles("ADMIN")).with(csrf()))));
            assertEquals("DA_XAC_NHAN", status(o), path);
            assertTrue(orderRepository.findById(o.getId()).orElseThrow().isInventoryDeducted(), path);
            assertStock(p, null, 9, 0);
        }
    }

    // ───────────── R3 – thanh toán ─────────────

    /** Tiền về và hủy quá hạn chạy đua: ai thắng cũng được, nhưng kết quả phải nhất quán và tiền luôn có dấu vết. */
    @ParameterizedTest
    @CsvSource({"cleanup,true", "cleanup,false", "scheduler,true", "scheduler,false", "check,true", "check,false"})
    void h10_tien_ve_va_huy_qua_han_chay_dua(String who, boolean webhookFirst) throws Exception {
        Product p = simple("H10");
        Order o = sepay(p, true);
        Callable<Object> sweeper = sweeper(who, o), hook = webhook(o, txn(o, "T"), 1_000_000);
        Object outcome = webhookFirst ? queueBehindLock("orders", o.getId(), hook, sweeper).get(0)
                : queueBehindLock("orders", o.getId(), sweeper, hook).get(1);
        if (outcome.equals("PAID")) assertPaid(o, p); else { assertEquals("LATE_AFTER_CANCEL", outcome); assertLate(o, p); }
    }

    @ParameterizedTest
    @CsvSource({"cleanup,true", "cleanup,false", "scheduler,true", "scheduler,false", "check,true", "check,false"})
    void h11_tien_ve_va_huy_qua_han_tuan_tu(String who, boolean webhookFirst) throws Exception {
        Product p = simple("H11");
        Order o = sepay(p, true);
        if (webhookFirst) {
            assertEquals("PAID", webhook(o, txn(o, "T"), 1_000_000).call());
            sweeper(who, o).call();
            assertPaid(o, p);
        } else {
            sweeper(who, o).call();
            assertEquals("LATE_AFTER_CANCEL", webhook(o, txn(o, "T"), 1_000_000).call());
            assertLate(o, p);
        }
        // cổng gửi lại đúng giao dịch đó: không cộng tiền hai lần
        assertEquals("DUPLICATE", webhook(o, txn(o, "T"), 1_000_000).call());
        money("1000000", pay(o).getReceivedAmount());
    }

    private Callable<Object> sweeper(String who, Order o) {
        return switch (who) {
            case "cleanup" -> cleanup();
            case "scheduler" -> () -> { scheduler.releaseExpiredReservations(); return "s"; };
            default -> () -> perform(get("/payment/check").param("orderId", o.getId().toString()).with(user(buyer.getUsername()).roles("USER")));
        };
    }

    private void assertPaid(Order o, Product p) {
        assertEquals("CHO_XAC_NHAN", status(o));
        assertEquals(PaymentStatus.PAID, pay(o).getStatus());
        money("1000000", pay(o).getReceivedAmount());
        assertEquals(txn(o, "T"), pay(o).getTransactionId());
        assertStock(p, null, 10, 1);
    }

    private void assertLate(Order o, Product p) {
        assertEquals("DA_HUY", status(o));
        assertStock(p, null, 10, 0);
        assertEquals(PaymentStatus.REFUND_PENDING, pay(o).getStatus(), "tiền đã nhận không được mang trạng thái FAILED");
        money("1000000", pay(o).getReceivedAmount());
        assertTrue(pay(o).getReconciliationNote().contains(txn(o, "T")), pay(o).getReconciliationNote());
        assertThrows(IllegalStateException.class, () -> orderService.deleteOrderSafely(o.getId()), "không được xóa đơn có tiền");
    }

    @Test
    void h12_cung_giao_dich_gui_dong_thoi_chi_ghi_nhan_mot_lan() throws Exception {
        Product p = simple("H12");
        Order o = sepay(p, false);
        List<Object> rs = queueBehindLock("orders", o.getId(), webhook(o, txn(o, "T"), 1_000_000), webhook(o, txn(o, "T"), 1_000_000));
        assertEquals(Set.of("PAID", "DUPLICATE"), new HashSet<>(rs));
        money("1000000", pay(o).getReceivedAmount());
        assertEquals(1, Collections.frequency(history(o), "CHO_XAC_NHAN"));
        assertStock(p, null, 10, 1);
    }

    @Test
    void h13_tien_thieu_khong_mat_dau_vet_khi_qua_han() throws Exception {
        Product p = simple("H13");
        Order o = sepay(p, true);
        assertEquals("UNDERPAID", webhook(o, txn(o, "U"), 400_000).call());
        payments.cleanupOverduePayments();
        scheduler.releaseExpiredReservations();
        // [DEMO-5A-E] Chính sách D-7 người dùng đã chọn: đã nhận tiền thì KHÔNG tự hủy (trước đó: DA_HUY / REFUND_PENDING)
        assertEquals("CHO_THANH_TOAN", status(o));
        assertEquals(PaymentStatus.PENDING, pay(o).getStatus());
        money("400000", pay(o).getReceivedAmount());
        assertTrue(pay(o).getReconciliationNote().contains(txn(o, "U")), pay(o).getReconciliationNote());
        assertStock(p, null, 10, 0);
        assertThrows(IllegalStateException.class, () -> orderService.deleteOrderSafely(o.getId()));
    }

    @Test
    void h14_giao_dich_thu_hai_va_huy_sau_khi_tra_tien_van_giu_moi_dau_vet() throws Exception {
        Product p = simple("H14");
        Order o = sepay(p, false);
        assertEquals("PAID", webhook(o, txn(o, "T1"), 1_000_000).call());
        assertEquals("ALREADY_PAID", webhook(o, txn(o, "T2"), 1_000_000).call());
        assertEquals("DUPLICATE", webhook(o, txn(o, "T2"), 1_000_000).call());
        admin(o, "DA_HUY").call();
        Payment pm = pay(o);
        assertEquals(PaymentStatus.REFUND_PENDING, pm.getStatus());
        money("2000000", pm.getReceivedAmount());
        assertTrue(pm.getReconciliationNote().contains(txn(o, "T1")) && pm.getReconciliationNote().contains(txn(o, "T2")), pm.getReconciliationNote());
        assertTrue(pm.getReconciliationNote().length() <= 500);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void h15_webhook_va_khach_huy_dong_thoi(boolean cancelFirst) throws Exception {
        Product p = simple("H15");
        Order o = sepay(p, false);
        Callable<Object> cancel = () -> customerCancel(o).call();
        if (cancelFirst) queueBehindLock("orders", o.getId(), cancel, webhook(o, txn(o, "T"), 1_000_000));
        else queueBehindLock("orders", o.getId(), webhook(o, txn(o, "T"), 1_000_000), cancel);
        // Cả hai thứ tự đều kết thúc: đơn hủy (khách được hủy khi Chờ xác nhận), tiền đã nhận chờ hoàn, kho nhả đúng một lần
        assertEquals("DA_HUY", status(o));
        assertEquals(PaymentStatus.REFUND_PENDING, pay(o).getStatus());
        money("1000000", pay(o).getReceivedAmount());
        assertStock(p, null, 10, 0);
    }

    @Test
    void h16_webhook_api_sepay_dung_chung_quy_tac() throws Exception {
        Product p = simple("H16");
        Order exact = sepay(p, false), under = sepay(p, false), late = sepay(p, false);
        orderService.cancelOrder(late.getId());
        assertEquals("OK", sepayApi(exact, "A", 1_000_000));
        assertEquals("CHO_XAC_NHAN", status(exact));
        assertEquals(PaymentStatus.PAID, pay(exact).getStatus());
        money("1000000", pay(exact).getReceivedAmount());
        assertEquals("Already processed", sepayApi(exact, "A", 1_000_000));
        assertEquals("INVALID_AMOUNT", sepayApi(under, "B", 300_000));
        money("300000", pay(under).getReceivedAmount());
        assertEquals("CHO_THANH_TOAN", status(under));
        sepayApi(late, "C", 1_000_000);
        assertEquals("DA_HUY", status(late));
        assertEquals(PaymentStatus.REFUND_PENDING, pay(late).getStatus());
        money("1000000", pay(late).getReceivedAmount());
        assertStock(p, null, 10, 2);
    }

    private String sepayApi(Order o, String kind, long amount) throws Exception {
        String body = "{\"id\":\"" + txn(o, kind) + "\",\"description\":\"CK " + o.getOrderCode() + "\",\"trans_amount\":\"" + amount + "\"}";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-webhook-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        MvcResult r = perform(post("/api/sepay/webhook").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-SePay-Signature", HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)))));
        assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString());
        return r.getResponse().getContentAsString().replace("\"", "");
    }

    @Test
    void h17_webhook_FAILED_khong_huy_don_COD_hay_xoa_tien_da_nhan() throws Exception {
        Product p = simple("H17");
        Order c = cod(buyer, p, null);
        payments.handlePaymentWebhook(c.getOrderCode(), txn(c, "F"), "FAILED", 0);
        assertEquals("CHO_XAC_NHAN", status(c), "đơn COD không phụ thuộc cổng thanh toán");
        Order o = sepay(p, false);
        assertEquals("UNDERPAID", webhook(o, txn(o, "U"), 400_000).call());
        payments.handlePaymentWebhook(o.getOrderCode(), txn(o, "F"), "FAILED", 0);
        assertEquals("CHO_THANH_TOAN", status(o)); // [DEMO-5A-E] D-7: đã có tiền thì không tự hủy (trước đó: REFUND_PENDING)
        assertEquals(PaymentStatus.PENDING, pay(o).getStatus());
        money("400000", pay(o).getReceivedAmount());
        assertTrue(pay(o).getReconciliationNote().contains(txn(o, "U")), pay(o).getReconciliationNote());
    }

    @Test
    void h18_huy_qua_han_chi_dung_cho_don_dang_cho_thanh_toan_va_that_su_qua_han() {
        Product p = simple("H18");
        Order notYet = sepay(p, false), gone = sepay(p, true), cod = cod(buyer, p, null);
        jdbc.update("UPDATE orders SET payment_deadline = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now().minusDays(1)), cod.getId());
        orderService.cancelOrder(gone.getId());
        for (Order o : List.of(notYet, gone, cod)) {
            String before = status(o);
            assertFalse(orderService.cancelIfPaymentOverdue(o.getId()));
            assertEquals(before, status(o));
            assertNull(pay(o).getReconciliationNote());
        }
        assertStock(p, null, 10, 2);
    }

    @Test
    void h19_cong_bao_that_bai_roi_bao_thanh_cong_cung_ma_thi_tien_van_duoc_ghi_nhan() throws Exception {
        Product p = simple("H19");
        Order o = sepay(p, false);
        payments.handlePaymentWebhook(o.getOrderCode(), txn(o, "T"), "FAILED", 0);
        assertEquals("LATE_AFTER_CANCEL", webhook(o, txn(o, "T"), 1_000_000).call());
        assertLate(o, p);
    }

    // ───────────── R5 – tồn kho giữa các đơn khác nhau ─────────────

    @ParameterizedTest
    @CsvSource({"DA_XAC_NHAN,false,9,1", "DA_XAC_NHAN,true,9,1", "DA_HUY,false,10,1", "DA_HUY,true,10,1"})
    void h20_dat_hang_dang_do_va_admin_xu_ly_don_khac(String target, boolean withVariant, int stock, int reserved) throws Exception {
        Product p = simple("H20");
        ProductVariant v = withVariant ? newVariant(p, 10) : null;
        Order o = cod(buyer, p, v);
        User u = newUser("d");
        Address a = newAddress(u);
        BuyNowPage page = openBuyNow(u, p, v);
        CountDownLatch holding = new CountDownLatch(1), go = new CountDownLatch(1);
        doAnswer(i -> { Object r = i.callRealMethod(); holding.countDown(); go.await(8, TimeUnit.SECONDS); return r; })
                .when((PromotionUsageService) AopTestUtils.getUltimateTargetObject(usageSpy)).claim(any());
        Future<MvcResult> checkout = pool.submit(() -> perform(placeBuyNow(u, a, p, v, page)));
        assertTrue(holding.await(10, TimeUnit.SECONDS));
        Future<MvcResult> adm = pool.submit(admin(o, target));
        waitBlocked(1);
        go.countDown();
        assertTrue(placed(checkout.get(60, TimeUnit.SECONDS)));
        assertNotNull(adm.get(60, TimeUnit.SECONDS).getFlashMap().get("successMessage"));
        assertStock(p, v, stock, reserved);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void h21_hai_don_khac_nhau_xac_nhan_dong_thoi(boolean withVariant) throws Exception {
        Product p = simple("H21");
        ProductVariant v = withVariant ? newVariant(p, 10) : null;
        Order o1 = cod(buyer, p, v), o2 = cod(newUser("e"), p, v);
        queueBehindLock("product", p.getId(), admin(o1, "DA_XAC_NHAN"), admin(o2, "DA_XAC_NHAN"));
        assertStock(p, v, 8, 0);
        queueBehindLock("product", p.getId(), admin(o1, "DA_HUY"), admin(o2, "DA_HUY"));
        assertStock(p, v, 10, 0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void h22_nhap_kho_thu_cong_va_xac_nhan_don_dong_thoi(boolean withVariant) throws Exception {
        Product p = simple("H22");
        ProductVariant v = withVariant ? newVariant(p, 10) : null;
        Order o = cod(buyer, p, v);
        Callable<MvcResult> imp = () -> {
            MockHttpServletRequestBuilder r = post("/admin/stock/import").param("productId", p.getId().toString()).param("type", "IMPORT")
                    .param("quantity", "5").with(user("adm").roles("ADMIN")).with(csrf());
            return perform(v == null ? r : r.param("variantId", v.getId().toString()));
        };
        no500(queueBehindLock("product", p.getId(), admin(o, "DA_XAC_NHAN"), imp));
        assertStock(p, v, 14, 0);
    }

    @Test
    void h23_ghi_thong_tin_san_pham_khong_ghi_de_ton_kho() throws Exception {
        Product p = simple("H23");
        ProductVariant v = newVariant(p, 10);
        Order o = cod(buyer, p, v);
        tx.executeWithoutResult(s -> {
            Product stale = productRepository.findById(p.getId()).orElseThrow();          // như ReviewService, toggleActive…
            ProductVariant staleVariant = variantRepository.findById(v.getId()).orElseThrow();
            try { pool.submit(admin(o, "DA_XAC_NHAN")).get(30, TimeUnit.SECONDS); } catch (Exception e) { throw new IllegalStateException(e); }
            stale.setAverageRating(4.5);
            stale.setReviewCount(7);
            productRepository.save(stale);
            staleVariant.setImage("/x.png");
            variantRepository.save(staleVariant);
        });
        assertStock(p, v, 9, 0);
        assertEquals(7, productRepository.findById(p.getId()).orElseThrow().getReviewCount());
    }

    // ───────────── R9 – deadlock / R10 – mức cô lập ─────────────

    @ParameterizedTest
    @ValueSource(strings = {"buy-now", "cart"})
    void h30_dat_hang_va_xac_nhan_cung_bien_the_khong_deadlock(String kind) throws Exception {
        Order o = cod(buyer, laptop, laptopVariant);
        User u = newUser("g");
        Address a = newAddress(u);
        Callable<MvcResult> checkout;
        if (kind.equals("cart")) {
            addToCart(u, laptop, laptopVariant, 1);
            MockHttpSession s = new MockHttpSession();
            String t = openCheckout(s, u);
            checkout = () -> perform(placeCart(s, u, a, t));
        } else {
            BuyNowPage page = openBuyNow(u, laptop, laptopVariant);
            checkout = () -> perform(placeBuyNow(u, a, laptop, laptopVariant, page));
        }
        CountDownLatch holding = new CountDownLatch(1), go = new CountDownLatch(1);
        doAnswer(i -> { // dừng checkout khi ĐÃ khóa sản phẩm và CHƯA khóa biến thể
            if (Arrays.stream(Thread.currentThread().getStackTrace()).anyMatch(e -> e.getMethodName().startsWith("createOrder"))) {
                holding.countDown();
                go.await(8, TimeUnit.SECONDS);
            }
            return i.callRealMethod();
        }).when(pricingSpy).quoteAll(any());
        Future<MvcResult> c = pool.submit(checkout);
        assertTrue(holding.await(10, TimeUnit.SECONDS));
        Future<MvcResult> d = pool.submit(admin(o, "DA_XAC_NHAN"));
        waitBlocked(1);
        go.countDown();
        assertTrue(placed(c.get(60, TimeUnit.SECONDS)));
        assertNotNull(d.get(60, TimeUnit.SECONDS).getFlashMap().get("successMessage"), d.get().getFlashMap().toString());
        assertStock(laptop, laptopVariant, 49, 1);
    }

    @Test
    void h40_muc_co_lap_la_READ_COMMITTED() throws Exception {
        int level = jdbc.execute((Connection c) -> c.getTransactionIsolation());
        assertEquals(Connection.TRANSACTION_READ_COMMITTED, level);
        // cấu hình thật (src/main) cũng phải đặt, không chỉ cấu hình test
        Properties main = new Properties();
        try (var in = new java.io.FileInputStream("src/main/resources/application.properties")) { main.load(in); }
        assertEquals("TRANSACTION_READ_COMMITTED", main.getProperty("spring.datasource.hikari.transaction-isolation"));
    }

    @Test
    void h41_tong_giu_hang_dung_khi_hai_bien_the_dat_dong_thoi() throws Exception {
        ProductVariant v2 = variantRepository.save(new ProductVariant(laptop, "White", "1TB", 50));
        User u1 = newUser("l"), u2 = newUser("l");
        addToCart(u1, laptop, laptopVariant, 1);
        addToCart(u2, laptop, v2, 1);
        queueBehindLock("product", laptop.getId(),
                () -> placement.placeFromCart(u1, "A", "B", "0901234567", PaymentMethod.COD, null),
                () -> placement.placeFromCart(u2, "A", "B", "0901234567", PaymentMethod.COD, null));
        assertEquals(1, reserved(laptopVariant));
        assertEquals(1, reserved(v2));
        assertEquals(2, productRepository.findById(laptop.getId()).orElseThrow().getReservedStock());
    }

    /** Tab khác xóa một món trong lúc checkout đang chờ khóa sản phẩm (MySQL trước đây: HTTP 500). */
    @Test
    void h42_mon_trong_gio_bi_xoa_khi_dang_cho_khoa() throws Exception {
        Product p = simple("H42");
        addToCart(buyer, p, null, 1);
        addToCart(buyer, laptop, laptopVariant, 1);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Long item = jdbc.queryForObject("SELECT i.id FROM cartitem i JOIN cart c ON c.id = i.cart_id WHERE c.user_id = ? AND i.product_id = ?",
                Long.class, buyer.getId(), p.getId());
        Counts before = counts();
        Future<MvcResult>[] f = new Future[1];
        tx.executeWithoutResult(st -> {
            jdbc.queryForList("SELECT id FROM product WHERE id = ? FOR UPDATE", Math.min(p.getId(), laptop.getId()));
            f[0] = pool.submit(() -> perform(placeCart(s, buyer, address, token)));
            waitBlocked(1);
            try { pool.submit(() -> jdbc.update("DELETE FROM cartitem WHERE id = ?", item)).get(5, TimeUnit.SECONDS); } catch (Exception e) { throw new IllegalStateException(e); }
        });
        assertRejected(f[0].get(60, TimeUnit.SECONDS), before);
    }

    @Test
    void h43_thu_lai_co_gioi_han_va_chi_khi_thu_lai_co_ich() {
        Order done = new Order();
        java.util.function.BiFunction<Integer, Integer, int[]> run = (errorCode, failures) -> {
            int[] calls = {0};
            try {
                placement.executeWithOrderCodeRetry(code -> {
                    if (calls[0]++ < failures) throw new org.springframework.dao.CannotAcquireLockException("x", new java.sql.SQLException("x", "40001", errorCode));
                    return done;
                }, () -> "DH20000101-0001");
                return new int[]{calls[0], 1};
            } catch (org.springframework.dao.ConcurrencyFailureException e) {
                return new int[]{calls[0], 0};
            }
        };
        assertArrayEquals(new int[]{3, 1}, run.apply(1213, 2), "deadlock MySQL: thử lại tới khi được");
        assertArrayEquals(new int[]{3, 0}, run.apply(1213, 99), "tối đa 3 lần");
        assertArrayEquals(new int[]{2, 1}, run.apply(40001, 1), "deadlock H2");
        assertArrayEquals(new int[]{1, 0}, run.apply(1205, 1), "hết giờ chờ khóa MySQL: không bắt khách chờ thêm");
        assertArrayEquals(new int[]{1, 0}, run.apply(50200, 1), "hết giờ chờ khóa H2");
    }

    // ───────────── đối soát tổng thể ─────────────

    /** Nhiều khách/nhân viên thao tác lẫn lộn: cuối cùng tồn kho phải khớp từng đơn và khớp nhật ký kho. */
    @Test
    void h50_doi_soat_ton_kho_don_hang_va_nhat_ky_sau_tranh_chap_hon_loan() throws Exception {
        Product single = newProduct("H50A", 1_000_000, 0, null, 100), multi = newProduct("H50B", 1_000_000, 0, null, 0);
        ProductVariant va = newVariant(multi, 100), vb = variantRepository.save(new ProductVariant(multi, "White", "1TB", 100));
        jdbc.update("UPDATE product SET stock = 200 WHERE id = ?", multi.getId());
        List<Order> orders = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            Product p = i % 3 == 0 ? single : multi;
            orders.add(cod(newUser("h50"), p, p == single ? null : i % 2 == 0 ? va : vb));
        }
        Random rnd = new Random(20261207);
        List<Callable<Object>> jobs = new ArrayList<>();
        for (Order o : orders) {
            for (int k = 0; k < 3; k++) {
                String st = rnd.nextInt(3) == 0 ? "DA_HUY" : "DA_XAC_NHAN";
                jobs.add(() -> admin(o, st).call());
            }
        }
        List<Order> extra = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < 8; i++) {
            User u = newUser("h50n");
            Product p = i % 2 == 0 ? single : multi;
            ProductVariant v = p == single ? null : i % 4 == 1 ? va : vb;
            jobs.add(() -> extra.add(orderService.createOrderInstant(u, p, v, 1, "A", "B", "0901234567", PaymentMethod.COD, null)));
        }
        Collections.shuffle(jobs, rnd);
        for (Future<Object> f : pool.invokeAll(jobs, 120, TimeUnit.SECONDS)) {
            try {
                Object r = f.get();
                if (r instanceof MvcResult m) assertTrue(m.getResponse().getStatus() < 500);
            } catch (ExecutionException busy) {
                // checkout gọi thẳng service có thể bị hết giờ chờ khóa: được phép thất bại, miễn là rollback sạch
                assertInstanceOf(org.springframework.dao.ConcurrencyFailureException.class, busy.getCause(), busy.toString());
            }
        }
        for (Object[] target : new Object[][]{{single, null, 100}, {multi, va, 100}, {multi, vb, 100}}) {
            Product p = (Product) target[0];
            ProductVariant v = (ProductVariant) target[1];
            String where = " FROM orders o JOIN orderitem i ON i.order_id = o.id WHERE i.product_id = " + p.getId()
                    + (v == null ? "" : " AND i.variant_id = " + v.getId());
            int deducted = jdbc.queryForObject("SELECT COALESCE(SUM(i.quantity),0)" + where + " AND o.inventory_deducted = true", Integer.class);
            int held = jdbc.queryForObject("SELECT COALESCE(SUM(i.quantity),0)" + where + " AND o.inventory_reserved = true", Integer.class);
            Map<String, Object> row = v == null ? jdbc.queryForMap("SELECT stock, reserved_stock FROM product WHERE id = ?", p.getId())
                    : jdbc.queryForMap("SELECT stock, reserved_stock FROM product_variant WHERE id = ?", v.getId());
            assertEquals(((int) target[2] - deducted) + "/" + held, row.get("stock") + "/" + row.get("reserved_stock"), p.getName());
            int logged = jdbc.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM stock_log WHERE product_id = ?"
                    + (v == null ? "" : " AND variant_id = " + v.getId()), Integer.class, p.getId());
            assertEquals(-deducted, logged, "nhật ký kho khớp lượng đã trừ");
        }
        Map<String, Object> sum = jdbc.queryForMap("SELECT SUM(stock) s, SUM(reserved_stock) r FROM product_variant WHERE product_id = ?", multi.getId());
        Map<String, Object> agg = jdbc.queryForMap("SELECT stock s, reserved_stock r FROM product WHERE id = ?", multi.getId());
        assertEquals(sum.get("s") + "/" + sum.get("r"), agg.get("s") + "/" + agg.get("r"), "tổng sản phẩm = tổng biến thể");
        for (Order o : orders) {
            assertTrue(logs(o, StockLogType.EXPORT_ORDER) <= 1 && logs(o, StockLogType.CANCEL_RESTORE) <= 1, o.getOrderCode());
        }
    }
}
