package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Service.PaymentStatusCheckService;
import com.laptopstore.laptopstore.Service.SalesMetricsService;
import com.laptopstore.laptopstore.config.InventoryReservationScheduler;
import com.laptopstore.laptopstore.dto.PromotionView;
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
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * [DEMO-5A-E] Đối soát tiền SePay: nhận thiếu / thừa / muộn / trùng / không khớp đơn, và tồn kho của đơn chờ đối soát (D-7).
 *
 * <p>Chỉ gọi lớp và endpoint đã có ở a06913c (bảng mới đọc bằng JDBC) để chạy được nguyên văn trên mã cũ làm bằng chứng trước khi sửa.
 * Thứ tự tranh chấp được ép bằng khóa dòng thật của database, không dùng sleep.</p>
 */
class Demo5AEReconciliationTest extends Demo5ASupport {

    private static final long DUE = 1_000_000;

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PaymentStatusCheckService payments;
    @Autowired private InventoryReservationScheduler scheduler;
    @Autowired private SalesMetricsService metrics;
    private ExecutorService pool;

    @BeforeEach
    void startPool() { pool = Executors.newFixedThreadPool(10); }

    @AfterEach
    void stopPool() {
        pool.shutdownNow();
        hold(15);
    }

    // ───────────── công cụ ─────────────

    private void hold(int minutes) {
        ReflectionTestUtils.setField(AopTestUtils.<Object>getUltimateTargetObject(orderService), "reconciliationHoldMinutes", minutes);
    }

    private Product simple(String code) { return newProduct(code, DUE, 0, null, 10); }

    private Order sepay(Product p, ProductVariant v) { return sepay(buyer, p, v); }

    private Order sepay(User u, Product p, ProductVariant v) {
        Order o = orderService.createOrderInstant(u, p, v, 1, "A", "B", "0901234567", PaymentMethod.SEPAY, null);
        jdbc.update("UPDATE orders SET otp_verified = true, payment_deadline = ? WHERE id = ?", ts(10), o.getId());
        return o;
    }

    private static Timestamp ts(int minutes) { return Timestamp.valueOf(LocalDateTime.now().plusMinutes(minutes)); }

    private void overdueBy(Order o, int minutes) { jdbc.update("UPDATE orders SET payment_deadline = ? WHERE id = ?", ts(-minutes), o.getId()); }

    /** Quá cả hạn thanh toán lẫn 15 phút giữ thêm (D-9). */
    private void overdue(Order o) { overdueBy(o, 16); }

    private String txn(Object k) { return "TX" + k + "-" + sfx; }

    private String hook(Order o, Object txn, long amount) {
        return payments.handlePaymentWebhook(o.getOrderCode(), txn(txn), "SUCCESS", amount).outcome();
    }

    private Callable<Object> job(Order o, Object txn, long amount) { return () -> hook(o, txn, amount); }

    /** Ba nơi có thể tự hủy đơn quá hạn. */
    private void sweep(String kind, Order o) throws Exception {
        switch (kind) {
            case "cleanup" -> payments.cleanupOverduePayments();
            case "scheduler" -> scheduler.releaseExpiredReservations();
            default -> check(o);
        }
    }

    private void sweepAll(Order o) throws Exception { for (String k : List.of("cleanup", "scheduler", "check")) sweep(k, o); }

    private String check(Order o) throws Exception {
        MvcResult r = perform(get("/payment/check").param("orderId", o.getId().toString()).with(user("nv5ae").roles("SALE")));
        assertEquals(200, r.getResponse().getStatus());
        return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private MvcResult adminStatus(Order o, String status) throws Exception {
        return perform(post("/admin/orders/update-status/" + o.getId()).param("status", status).with(user("nv5ae").roles("SALE")).with(csrf()));
    }

    /** D-11: chỉ ADMIN chấp nhận đơn thừa tiền (phân quyền kiểm ở Demo5AEPolicyTest). */
    private MvcResult accept(Order o) throws Exception {
        return perform(post("/admin/orders/update-status/" + o.getId()).param("status", "CHO_XAC_NHAN").with(user("nv5ae").roles("ADMIN")).with(csrf()));
    }

    private void acceptOk(Order o) throws Exception {
        MvcResult r = accept(o);
        assertNotNull(r.getFlashMap().get("successMessage"), r.getFlashMap().toString());
    }

    private String status(Order o) { return jdbc.queryForObject("SELECT order_status FROM orders WHERE id = ?", String.class, o.getId()); }

    private Payment pay(Order o) { return paymentRepository.findByOrder_Id(o.getId()); }

    private void assertState(Order o, String orderStatus, PaymentStatus paymentStatus, long received) {
        Payment p = pay(o);
        assertEquals(orderStatus + "/" + paymentStatus, status(o) + "/" + p.getStatus());
        assertEquals(received, p.getReceivedAmount() == null ? 0 : p.getReceivedAmount().longValueExact(), "tổng đã nhận");
        money(String.valueOf(o.getTotalAmount().longValueExact()), orderRepository.findById(o.getId()).orElseThrow().getTotalAmount());
    }

    /** Sổ giao dịch của đơn: "số tiền:kết quả" theo thứ tự nhận. */
    private List<String> ledger(Order o) {
        return jdbc.query("SELECT amount, outcome FROM payment_transaction WHERE order_id = ? ORDER BY id",
                (rs, i) -> rs.getBigDecimal(1).longValueExact() + ":" + rs.getString(2), o.getId());
    }

    private int ledgerRows(Object txn) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM payment_transaction WHERE transaction_id = ?", Integer.class, txn(txn));
    }

    private void assertStock(Product p, ProductVariant v, int stock, int reserved) {
        Map<String, Object> row = jdbc.queryForMap("SELECT stock, reserved_stock FROM product WHERE id = ?", p.getId());
        assertEquals(stock + "/" + reserved, row.get("stock") + "/" + row.get("reserved_stock"), "product stock/reserved");
        if (v != null) {
            row = jdbc.queryForMap("SELECT stock, reserved_stock FROM product_variant WHERE id = ?", v.getId());
            assertEquals(stock + "/" + reserved, row.get("stock") + "/" + row.get("reserved_stock"), "variant stock/reserved");
        }
    }

    private List<String> history(Order o) {
        return jdbc.queryForList("SELECT status FROM order_status_history WHERE order_id = ? ORDER BY id", String.class, o.getId());
    }

    private String signedHook(String path, int expectedHttp, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-webhook-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        MvcResult r = perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-SePay-Signature", HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)))));
        String out = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals(expectedHttp, r.getResponse().getStatus(), body + " -> " + out);
        return out;
    }

    private boolean h2() { return "H2".equals(jdbc.execute((Connection c) -> c.getMetaData().getDatabaseProductName())); }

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

    /** Giữ khóa các dòng, cho từng việc chạy tới khi bị chặn thật, rồi thả. Kỳ vọng phải đúng cho mọi thứ tự phục vụ. */
    @SafeVarargs
    private List<Object> race(String table, List<Long> ids, Callable<Object>... jobs) throws Exception {
        List<Future<Object>> fs = new ArrayList<>();
        tx.executeWithoutResult(s -> {
            for (Long id : ids) jdbc.queryForList("SELECT id FROM " + table + " WHERE id = ? FOR UPDATE", id);
            for (int i = 0; i < jobs.length; i++) {
                fs.add(pool.submit(jobs[i]));
                waitBlocked(i + 1);
            }
        });
        List<Object> out = new ArrayList<>();
        for (Future<Object> f : fs) {
            Object r = f.get(60, TimeUnit.SECONDS);
            if (r instanceof MvcResult m) assertTrue(m.getResponse().getStatus() < 500, "HTTP " + m.getResponse().getStatus());
            out.add(r);
        }
        return out;
    }

    /** Đơn nhận thiếu, quá hạn, hàng đã nhả. */
    private Order releasedUnderpaid(User u, Product p, ProductVariant v) throws Exception {
        Order o = sepay(u, p, v);
        assertEquals("UNDERPAID", hook(o, "R" + o.getId(), 400_000));
        overdue(o);
        sweepAll(o);
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 400_000);
        return o;
    }

    // ═════════════ E-A. Số tiền ═════════════

    @ParameterizedTest
    @ValueSource(strings = {"cleanup", "scheduler", "check"})
    void a01_qua_han_chua_nhan_tien_thi_huy_va_nha_kho(String sweeper) throws Exception {
        Product p = simple("A01");
        Order o = sepay(p, null);
        overdue(o);
        sweep(sweeper, o);
        assertState(o, "DA_HUY", PaymentStatus.FAILED, 0);
        assertStock(p, null, 10, 0);
    }

    @ParameterizedTest
    @CsvSource({"cleanup,400000,UNDERPAID", "scheduler,400000,UNDERPAID", "check,400000,UNDERPAID",
            "cleanup,1500000,OVERPAID", "scheduler,1500000,OVERPAID", "check,1500000,OVERPAID", "cleanup,1,UNDERPAID", "cleanup,1000001,OVERPAID"})
    void a02_thieu_hoac_thua_ma_qua_han_thi_khong_huy(String sweeper, long amount, String outcome) throws Exception {
        Product p = simple("A02");
        Order o = sepay(p, null);
        assertEquals(outcome, hook(o, 1, amount));
        overdueBy(o, 60 * 24);
        for (int i = 0; i < 2; i++) sweep(sweeper, o);
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, amount);
        assertTrue(pay(o).getReconciliationNote().contains(txn(1)), pay(o).getReconciliationNote());
        assertEquals(List.of(amount + ":" + outcome), ledger(o));
        assertThrows(IllegalStateException.class, () -> orderService.deleteOrderSafely(o.getId()));
    }

    @Test
    void a03_nhan_du_dung_mot_lan_thi_PAID() throws Exception {
        Product p = simple("A03");
        Order o = sepay(p, null);
        assertEquals("PAID", hook(o, 1, DUE));
        sweepAll(o);
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, DUE);
        assertEquals(List.of(DUE + ":PAID"), ledger(o));
        assertStock(p, null, 10, 1);
    }

    @Test
    void a04_nhan_du_sau_han_nhung_chua_bi_huy_thi_van_PAID() {
        Product p = simple("A04");
        Order o = sepay(p, null);
        overdue(o);
        assertEquals("PAID", hook(o, 1, DUE));
        payments.cleanupOverduePayments();
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, DUE);
    }

    @Test
    void a05_tien_den_sau_khi_huy_khong_hoi_sinh_va_cong_don_du_moi_lan() {
        Product p = simple("A05");
        Order o = sepay(p, null);
        orderService.cancelOrder(o.getId());
        assertEquals("LATE_AFTER_CANCEL", hook(o, 1, DUE));
        assertEquals("LATE_AFTER_CANCEL", hook(o, 2, 300_000));
        assertEquals("DUPLICATE", hook(o, 2, 300_000));
        assertState(o, "DA_HUY", PaymentStatus.REFUND_PENDING, 1_300_000);
        assertEquals(List.of(DUE + ":LATE_AFTER_CANCEL", "300000:LATE_AFTER_CANCEL"), ledger(o));
        assertStock(p, null, 10, 0);
    }

    @Test
    void a06_nhieu_lan_thieu_cong_lai_vua_du_thi_PAID() {
        Product p = simple("A06");
        Order o = sepay(p, null);
        assertEquals("UNDERPAID", hook(o, 1, 400_000));
        assertEquals("UNDERPAID", hook(o, 2, 350_000));
        assertEquals("PAID", hook(o, 3, 250_000));
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, DUE);
        assertEquals(List.of("400000:UNDERPAID", "350000:UNDERPAID", "250000:PAID"), ledger(o));
        assertEquals(1, Collections.frequency(history(o), "CHO_XAC_NHAN"));
    }

    @Test
    void a07_cong_don_thanh_thua_thi_cho_nhan_vien_roi_nhan_vien_chap_nhan() throws Exception {
        Product p = simple("A07");
        Order o = sepay(p, null);
        assertEquals("UNDERPAID", hook(o, 1, 400_000));
        assertEquals("OVERPAID", hook(o, 2, 700_000));
        overdue(o);
        sweepAll(o);
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 1_100_000);
        acceptOk(o);
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, 1_100_000);
        assertStock(p, null, 10, 1);
        assertTrue(pay(o).getReconciliationNote().contains("thừa 100.000"), pay(o).getReconciliationNote());
        assertFalse(pay(o).getReconciliationNote().contains("nv5ae"), "khách xem được ghi chú này");
        assertEquals(List.of("Admin: nv5ae"), jdbc.queryForList(
                "SELECT updated_by FROM order_status_history WHERE order_id = ? AND status = 'CHO_XAC_NHAN'", String.class, o.getId()));
    }

    @Test
    void a08_cung_so_tien_khac_ma_giao_dich_la_hai_giao_dich() {
        Order o = sepay(simple("A08"), null);
        assertEquals("UNDERPAID", hook(o, 1, 300_000));
        assertEquals("UNDERPAID", hook(o, 2, 300_000));
        assertEquals("DUPLICATE", hook(o, 1, 300_000));
        assertEquals("DUPLICATE", hook(o, 1, DUE), "cùng mã, khác số tiền: vẫn là bản gửi lại");
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 600_000);
        assertEquals(2, ledger(o).size());
    }

    @Test
    void a09_gui_lai_giao_dich_cu_sau_nhieu_giao_dich_khac_van_bi_nhan_ra() {
        Order o = sepay(simple("A09"), null);
        for (int i = 1; i <= 15; i++) assertEquals("UNDERPAID", hook(o, "n" + i, 10_000)); // ghi chú đối soát ≤ 500 ký tự đã bị cắt từ lâu
        for (int i = 1; i <= 15; i++) assertEquals("DUPLICATE", hook(o, "n" + i, 10_000), "lần " + i);
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 150_000);
        assertEquals(15, ledger(o).size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1000000", "1000000.5", "\"1e99\"", "\"abc\"", "null", "true", "[]"})
    void a10_so_tien_khong_hop_le_bi_tu_choi_va_khong_ghi_gi(String amount) throws Exception {
        Order o = sepay(simple("A10"), null);
        signedHook("/payment/webhook/sepay", 400, "{\"id\":\"" + txn(1) + "\",\"orderCode\":\"" + o.getOrderCode() + "\",\"amount\":" + amount + "}");
        signedHook("/api/sepay/webhook", 400, "{\"id\":\"" + txn(1) + "\",\"description\":\"" + o.getOrderCode() + "\",\"trans_amount\":" + amount + "}");
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 0);
        assertNull(pay(o).getReconciliationNote());
        assertEquals(0, ledgerRows(1));
        assertEquals("PAID", hook(o, 1, DUE), "mã giao dịch không bị 'đốt' bởi lần gửi hỏng");
    }

    @Test
    void a11_ma_giao_dich_thieu_hoac_qua_dai_hoac_trang_thai_la() throws Exception {
        Order o = sepay(simple("A11"), null);
        String base = "\"orderCode\":\"" + o.getOrderCode() + "\",\"amount\":1000000";
        signedHook("/payment/webhook/sepay", 400, "{" + base + "}");
        signedHook("/payment/webhook/sepay", 400, "{\"id\":\"  \"," + base + "}");
        signedHook("/payment/webhook/sepay", 400, "{\"id\":\"" + "x".repeat(101) + "\"," + base + "}");
        signedHook("/payment/webhook/sepay", 400, "{\"id\":\"" + txn(1) + "\",\"status\":\"MAYBE\"," + base + "}");
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 0);
    }

    @Test
    void a12_tien_khong_khop_don_van_duoc_luu_va_gan_dung_khi_gui_lai_dung_ma() {
        Order o = sepay(simple("A12"), null);
        assertEquals("ORDER_NOT_FOUND", payments.handlePaymentWebhook("KHONG-CO-" + sfx, txn(1), "SUCCESS", DUE).outcome());
        assertEquals(1, ledgerRows(1));
        assertEquals("DUPLICATE", payments.handlePaymentWebhook("KHONG-CO-2" + sfx, txn(1), "SUCCESS", DUE).outcome());
        assertEquals("INVALID_ORDER_CODE", payments.handlePaymentWebhook(" ", txn(2), "SUCCESS", 5_000).outcome());
        assertEquals(1, ledgerRows(2));
        assertEquals("PAID", hook(o, 1, DUE), "tiền chưa từng tính cho đơn nào nên không phải trùng");
        assertEquals("DUPLICATE", hook(o, 1, DUE));
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, DUE);
        assertEquals(1, ledgerRows(1));
    }

    @Test
    void a13_giao_dich_tien_ra_khong_phai_tien_nhan() throws Exception {
        Order o = sepay(simple("A13"), null);
        String c = "\"transferType\":\"out\",\"orderCode\":\"" + o.getOrderCode() + "\",\"description\":\"" + o.getOrderCode()
                + "\",\"amount\":1000000,\"trans_amount\":1000000}";
        signedHook("/payment/webhook/sepay", 200, "{\"id\":\"" + txn(1) + "\"," + c);
        signedHook("/api/sepay/webhook", 200, "{\"id\":\"" + txn(2) + "\"," + c);
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 0);
        signedHook("/payment/webhook/sepay", 200, "{\"id\":\"" + txn(3) + "\"," + c.replace("\"out\"", "\"in\""));
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, DUE);
    }

    @Test
    void a14_chuyen_khoan_cho_don_COD_chi_ghi_nhan_D8() {
        Product p = simple("A14");
        Order o = orderService.createOrderInstant(buyer, p, null, 1, "A", "B", "0901234567", PaymentMethod.COD, null);
        PaymentStatus before = pay(o).getStatus();
        assertEquals("INVALID_ORDER_STATE", hook(o, 1, DUE));
        assertState(o, "CHO_XAC_NHAN", before, DUE);
        assertEquals(PaymentMethod.COD, pay(o).getMethod());
        assertEquals(List.of(DUE + ":WRONG_STATE"), ledger(o));
        assertStock(p, null, 10, 1);
    }

    @Test
    void a15_cong_bao_FAILED_khong_huy_don_da_co_tien() {
        Product p = simple("A15");
        Order o = sepay(p, null), empty = sepay(p, null);
        assertEquals("UNDERPAID", hook(o, 1, 400_000));
        assertEquals("FAILED", payments.handlePaymentWebhook(o.getOrderCode(), txn(2), "FAILED", 0).outcome());
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 400_000);
        assertEquals("PAID", hook(o, 2, 600_000), "mã báo FAILED rồi SUCCESS: tiền phải được ghi nhận");
        payments.handlePaymentWebhook(empty.getOrderCode(), txn(3), "FAILED", 0);
        assertState(empty, "DA_HUY", PaymentStatus.FAILED, 0);
        assertStock(p, null, 10, 1);
    }

    @Test
    void a16_nhan_vien_khong_the_chap_nhan_don_thieu_tien_hoac_chua_co_tien() throws Exception {
        Product p = simple("A16");
        Order none = sepay(p, null), under = sepay(p, null);
        assertEquals("UNDERPAID", hook(under, 1, 999_999));
        assertTrue(String.valueOf(accept(none).getFlashMap().get("errorMessage")).contains("chưa nhận được tiền"));
        String msg = String.valueOf(accept(under).getFlashMap().get("errorMessage"));
        assertTrue(msg.contains("còn thiếu 1 ₫"), msg);
        assertState(under, "CHO_THANH_TOAN", PaymentStatus.PENDING, 999_999);
        assertState(none, "CHO_THANH_TOAN", PaymentStatus.PENDING, 0);
        assertStock(p, null, 10, 2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin", "customer"})
    void a17_huy_don_cho_doi_soat_thi_cho_hoan_tien_khong_phai_da_hoan(String who) throws Exception {
        Product p = simple("A17");
        Order o = sepay(p, null);
        hook(o, 1, 400_000);
        if (who.equals("admin")) adminStatus(o, "DA_HUY");
        else perform(post("/orders/cancel/" + o.getId()).with(user(buyer.getUsername()).roles("USER")).with(csrf()));
        assertState(o, "DA_HUY", PaymentStatus.REFUND_PENDING, 400_000);
        assertEquals("LATE_AFTER_CANCEL", hook(o, 2, 600_000));
        assertState(o, "DA_HUY", PaymentStatus.REFUND_PENDING, DUE);
        assertStock(p, null, 10, 0);
    }

    @Test
    void a18_tien_chua_chap_nhan_khong_la_doanh_thu_va_khong_doi_voucher_khuyen_mai() throws Exception {
        PromotionView km = running("PERCENT", "10", 5, productTarget(laptop));
        Order o = sepay(laptop, laptopVariant);
        money("18000000", o.getTotalAmount());
        var before = metrics.summarize(LocalDate.now(), LocalDate.now());
        long usages = usageRepository.count(), vouchers = voucherUsageRepository.count();
        hook(o, 1, 25_000_000);
        overdue(o);
        sweepAll(o);
        var after = metrics.summarize(LocalDate.now(), LocalDate.now());
        money(before.getNetRevenue().toPlainString(), after.getNetRevenue());
        assertEquals(before.getRevenueOrders(), after.getRevenueOrders());
        assertEquals(usages + "/" + vouchers + "/1", usageRepository.count() + "/" + voucherUsageRepository.count() + "/" + used(km));
        acceptOk(o);
        adminStatus(o, "DA_XAC_NHAN");
        after = metrics.summarize(LocalDate.now(), LocalDate.now());
        money(before.getNetRevenue().add(o.getTotalAmount()).toPlainString(), after.getNetRevenue()); // đúng tiền đơn, không phải 25 triệu
        assertEquals(1, used(km));
    }

    // ═════════════ E-B. Đồng thời ═════════════

    @ParameterizedTest
    @CsvSource({"true,400000", "false,400000", "true,1000000", "false,1000000", "true,1500000", "false,1500000"})
    void b01_webhook_va_don_qua_han_cung_luc(boolean hookFirst, long amount) throws Exception {
        Product p = simple("B01");
        Order o = sepay(p, null);
        overdue(o);
        Callable<Object> h = job(o, 1, amount), c = () -> orderService.cancelIfPaymentOverdue(o.getId());
        List<Object> r = hookFirst ? race("orders", List.of(o.getId()), h, c) : race("orders", List.of(o.getId()), c, h);
        Object out = r.get(hookFirst ? 0 : 1);
        if ("LATE_AFTER_CANCEL".equals(out)) assertState(o, "DA_HUY", PaymentStatus.REFUND_PENDING, amount);
        else if (amount == DUE) assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, amount);
        else assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, amount);
        assertEquals(1, ledger(o).size());
        assertStock(p, null, 10, "PAID".equals(out) ? 1 : 0);
    }

    @Test
    void b02_hai_giao_dich_khac_nhau_cung_luc_khong_mat_dong_nao() throws Exception {
        Product p = simple("B02");
        Order o = sepay(p, null);
        List<Object> r = race("orders", List.of(o.getId()), job(o, 1, 400_000), job(o, 2, 600_000));
        assertEquals(Set.of("UNDERPAID", "PAID"), new HashSet<>(r));
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, DUE);
        assertEquals(2, ledger(o).size());
        assertStock(p, null, 10, 1);
    }

    @Test
    void b03_cung_giao_dich_cung_luc_chi_tinh_mot_lan() throws Exception {
        Order o = sepay(simple("B03"), null);
        List<Object> r = race("orders", List.of(o.getId()), job(o, 1, 400_000), job(o, 1, 400_000), job(o, 1, 400_000));
        assertEquals(2, Collections.frequency(r, "DUPLICATE"), r.toString());
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 400_000);
        assertEquals(1, ledger(o).size());
    }

    @Test
    void b04_cung_giao_dich_cho_hai_don_cung_luc_chi_tinh_cho_mot_don() throws Exception {
        Product p = simple("B04");
        Order a = sepay(p, null), b = sepay(p, null);
        List<Object> r = race("orders", List.of(a.getId(), b.getId()), job(a, 1, 400_000), job(b, 1, 400_000));
        assertEquals(Set.of("UNDERPAID", "DUPLICATE"), new HashSet<>(r));
        long total = jdbc.queryForObject("SELECT COALESCE(SUM(received_amount), 0) FROM payment WHERE order_id IN (?, ?)", Long.class, a.getId(), b.getId());
        assertEquals(400_000, total);
        assertEquals(1, ledgerRows(1));
    }

    @Test
    void b05_nhan_vien_huy_va_khach_chuyen_them_cung_luc() throws Exception {
        Product p = simple("B05");
        Order o = sepay(p, null);
        hook(o, 1, 400_000);
        race("orders", List.of(o.getId()), () -> adminStatus(o, "DA_HUY"), job(o, 2, 600_000));
        assertState(o, "DA_HUY", PaymentStatus.REFUND_PENDING, DUE); // dù ai trước: đơn hủy, ĐỦ cả hai khoản tiền chờ hoàn
        assertStock(p, null, 10, 0);
        assertEquals(2, ledger(o).size());
    }

    @Test
    void b06_hai_nhan_vien_chap_nhan_cung_luc() throws Exception {
        Product p = simple("B06");
        Order o = sepay(p, null);
        hook(o, 1, 1_500_000);
        race("orders", List.of(o.getId()), () -> accept(o), () -> accept(o));
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, 1_500_000);
        assertEquals(1, Collections.frequency(history(o), "CHO_XAC_NHAN"));
        assertStock(p, null, 10, 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void b07_chap_nhan_va_het_gio_giu_hang_cung_luc(boolean acceptFirst) throws Exception {
        Product p = simple("B07");
        Order o = sepay(p, null);
        hook(o, 1, 1_500_000);
        overdue(o);
        Callable<Object> a = () -> accept(o), s = () -> orderService.cancelIfPaymentOverdue(o.getId());
        if (acceptFirst) race("orders", List.of(o.getId()), a, s); else race("orders", List.of(o.getId()), s, a);
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, 1_500_000);
        assertStock(p, null, 10, 1);
        adminStatus(o, "DA_XAC_NHAN");
        assertStock(p, null, 9, 0);
    }

    @Test
    void b08_loi_giua_chung_thi_rollback_het_va_gui_lai_duoc() throws Exception {
        Order o = sepay(simple("B08"), null);
        assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(s -> {
            assertEquals("UNDERPAID", hook(o, 1, 400_000));
            throw new IllegalStateException("mất kết nối giữa chừng");
        }));
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 0);
        assertEquals(0, ledgerRows(1));
        assertEquals("UNDERPAID", hook(o, 1, 400_000));
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 400_000);
    }

    @Test
    void b09_bao_webhook_gui_lap_dong_thoi() throws Exception {
        Product p = simple("B09");
        Order o = sepay(p, null);
        @SuppressWarnings("unchecked") Callable<Object>[] jobs = new Callable[8];
        for (int i = 0; i < 8; i++) jobs[i] = job(o, i % 4, 250_000);
        List<Object> r = race("orders", List.of(o.getId()), jobs);
        assertEquals(4, Collections.frequency(r, "DUPLICATE"), r.toString());
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, DUE);
        assertEquals(4, ledger(o).size());
        assertStock(p, null, 10, 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void b10_hai_don_cho_doi_soat_tranh_mon_cuoi_cung(boolean withVariant) throws Exception {
        Product p = simple("B10");
        ProductVariant v = withVariant ? newVariant(p, 10) : null;
        Order a = releasedUnderpaid(buyer, p, v), b = releasedUnderpaid(newUser("b10"), p, v);
        jdbc.update("UPDATE product SET stock = 1 WHERE id = ?", p.getId());
        if (v != null) jdbc.update("UPDATE product_variant SET stock = 1 WHERE id = ?", v.getId());
        List<Object> r = race("product", List.of(p.getId()), job(a, "ta", 600_000), job(b, "tb", 600_000));
        assertEquals(Set.of("PAID", "OUT_OF_STOCK"), new HashSet<>(r));
        assertStock(p, v, 1, 1);
        assertEquals(DUE, pay(a).getReceivedAmount().longValueExact());
        assertEquals(DUE, pay(b).getReceivedAmount().longValueExact());
    }

    @Test
    void b11_tien_chua_khop_duoc_gan_dong_thoi_cho_hai_don_chi_tinh_cho_mot_don() throws Exception {
        Product p = simple("B11");
        Order a = sepay(p, null), b = sepay(p, null);
        payments.handlePaymentWebhook("SAI-" + sfx, txn(1), "SUCCESS", 400_000);
        Long row = jdbc.queryForObject("SELECT id FROM payment_transaction WHERE transaction_id = ?", Long.class, txn(1));
        List<Object> r = race("payment_transaction", List.of(row), job(a, 1, 400_000), job(b, 1, 400_000));
        assertEquals(Set.of("UNDERPAID", "DUPLICATE"), new HashSet<>(r));
        assertEquals(400_000, jdbc.queryForObject("SELECT COALESCE(SUM(received_amount), 0) FROM payment WHERE order_id IN (?, ?)", Long.class, a.getId(), b.getId()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void b12_nhan_vien_chap_nhan_va_tien_den_them_cung_luc(boolean acceptFirst) throws Exception {
        Product p = simple("B12");
        Order o = sepay(p, null);
        hook(o, 1, 1_500_000);
        Callable<Object> a = () -> accept(o), h = job(o, 2, 200_000);
        if (acceptFirst) race("orders", List.of(o.getId()), a, h); else race("orders", List.of(o.getId()), h, a);
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, 1_700_000);
        assertEquals(2, ledger(o).size());
        assertStock(p, null, 10, 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void b13_hoan_tien_va_webhook_cung_luc_khong_mat_dong_nao(boolean refundFirst) throws Exception {
        Product p = simple("B13");
        Order o = sepay(p, null);
        hook(o, 1, DUE);
        jdbc.update("UPDATE orders SET order_status = 'DA_HOAN_TRA' WHERE id = ?", o.getId());
        jdbc.update("UPDATE payment SET status = 'REFUND_PENDING' WHERE order_id = ?", o.getId());
        Callable<Object> r = () -> orderService.updateOrderStatus(o.getId(), OrderStatus.DA_HOAN_TIEN, "nv", null).getId(), h = job(o, 2, 200_000);
        if (refundFirst) race("orders", List.of(o.getId()), r, h); else race("orders", List.of(o.getId()), h, r);
        assertState(o, "DA_HOAN_TIEN", PaymentStatus.REFUNDED, 1_200_000);
        assertEquals(List.of(DUE + ":PAID", "200000:WRONG_STATE"), ledger(o));
    }

    /** Deadlock THẬT: phiên này giữ sản phẩm rồi xin đơn; webhook giữ đơn rồi xin sản phẩm. Database hủy một bên. */
    @Test
    void b14_deadlock_roi_gui_lai_khong_nhan_doi() throws Exception {
        Product p = simple("B14");
        Order o = releasedUnderpaid(buyer, p, null);
        List<Future<Object>> f = new ArrayList<>();
        boolean weLost = false;
        try {
            tx.executeWithoutResult(s -> {
                jdbc.queryForList("SELECT id FROM product WHERE id = ? FOR UPDATE", p.getId());
                f.add(pool.submit(job(o, 1, 600_000)));
                waitBlocked(1);
                jdbc.queryForList("SELECT id FROM orders WHERE id = ? FOR UPDATE", o.getId());
            });
        } catch (org.springframework.dao.ConcurrencyFailureException lost) {
            weLost = true;
        }
        try {
            assertEquals("PAID", f.get(0).get(60, TimeUnit.SECONDS));
            assertTrue(weLost, "một bên phải bị database hủy");
        } catch (ExecutionException hookLost) {
            assertInstanceOf(org.springframework.dao.ConcurrencyFailureException.class, hookLost.getCause());
            assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 400_000);
            assertEquals("PAID", hook(o, 1, 600_000));
        }
        assertEquals("DUPLICATE", hook(o, 1, 600_000));
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, DUE);
        assertEquals(2, ledger(o).size());
        assertStock(p, null, 10, 1);
    }

    // ═════════════ E-C. Tồn kho ═════════════

    @Test
    void c01_trong_thoi_gian_giu_thi_chua_nha_het_thoi_gian_thi_nha_dung_mot_lan() throws Exception {
        hold(60);
        Product p = simple("C01");
        Order o = sepay(p, null);
        hook(o, 1, 400_000);
        overdueBy(o, 59);
        sweepAll(o);
        assertStock(p, null, 10, 1);
        overdueBy(o, 61);
        for (int i = 0; i < 3; i++) sweepAll(o);
        assertStock(p, null, 10, 0);
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, 400_000);
        String note = pay(o).getReconciliationNote();
        assertEquals(note.indexOf("Đã nhả hàng giữ"), note.lastIndexOf("Đã nhả hàng giữ"), note);
        assertTrue(note.contains("Đã nhả hàng giữ"), note);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void c02_da_nha_hang_roi_khach_chuyen_du_thi_giu_lai_va_di_tiep(boolean withVariant) throws Exception {
        Product p = simple("C02");
        ProductVariant v = withVariant ? newVariant(p, 10) : null;
        Order o = releasedUnderpaid(buyer, p, v);
        assertStock(p, v, 10, 0);
        assertEquals("PAID", hook(o, 1, 600_000));
        assertStock(p, v, 10, 1);
        adminStatus(o, "DA_XAC_NHAN");
        assertStock(p, v, 9, 0);
        assertEquals("DA_XAC_NHAN", status(o));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void c03_da_nha_hang_va_het_hang_thi_giu_tien_khong_lay_hang_cua_don_khac(boolean withVariant) throws Exception {
        Product p = simple("C03");
        ProductVariant v = withVariant ? newVariant(p, 10) : null;
        Order o = releasedUnderpaid(buyer, p, v);
        jdbc.update("UPDATE product SET stock = 1 WHERE id = ?", p.getId());
        if (v != null) jdbc.update("UPDATE product_variant SET stock = 1 WHERE id = ?", v.getId());
        Order other = sepay(newUser("c03"), p, v);
        assertStock(p, v, 1, 1);
        assertEquals("OUT_OF_STOCK", hook(o, 1, 600_000));
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, DUE);
        assertStock(p, v, 1, 1);
        String msg = String.valueOf(accept(o).getFlashMap().get("errorMessage"));
        assertTrue(msg.contains("không còn đủ hàng"), msg);
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, DUE);
        assertStock(p, v, 1, 1);
        sweepAll(o);
        assertState(o, "CHO_THANH_TOAN", PaymentStatus.PENDING, DUE);
        jdbc.update("UPDATE product SET stock = 2 WHERE id = ?", p.getId());
        if (v != null) jdbc.update("UPDATE product_variant SET stock = 2 WHERE id = ?", v.getId());
        acceptOk(o);
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, DUE);
        assertStock(p, v, 2, 2);
        assertEquals("PAID", hook(other, 2, DUE));
        assertStock(p, v, 2, 2);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void c04_huy_sau_khi_da_nha_hang_khong_nha_hai_lan(boolean withVariant) throws Exception {
        Product p = simple("C04");
        ProductVariant v = withVariant ? newVariant(p, 10) : null;
        sepay(newUser("c04"), p, v); // đơn khác đang giữ 1
        Order o = releasedUnderpaid(buyer, p, v);
        assertStock(p, v, 10, 1);
        adminStatus(o, "DA_HUY");
        assertState(o, "DA_HUY", PaymentStatus.REFUND_PENDING, 400_000);
        assertStock(p, v, 10, 1);
    }

    @Test
    void c05_webhook_gui_lai_sau_khi_PAID_khong_giu_hang_lan_hai() throws Exception {
        Product p = simple("C05");
        Order o = releasedUnderpaid(buyer, p, null);
        assertEquals("PAID", hook(o, 1, 600_000));
        assertEquals("DUPLICATE", hook(o, 1, 600_000));
        assertEquals("ALREADY_PAID", hook(o, 2, 600_000));
        assertStock(p, null, 10, 1);
        assertState(o, "CHO_XAC_NHAN", PaymentStatus.PAID, 1_600_000);
    }

    @Test
    void c06_don_nhieu_dong_thieu_mot_mon_thi_khong_giu_mon_nao() throws Exception {
        Product p1 = simple("C06A"), p2 = simple("C06B");
        Order o = releasedUnderpaid(buyer, p1, null);
        jdbc.update("INSERT INTO orderitem (order_id, product_id, quantity, price, line_total) VALUES (?, ?, 1, 0, 0)", o.getId(), p2.getId());
        jdbc.update("UPDATE product SET stock = 0 WHERE id = ?", p2.getId());
        assertEquals("OUT_OF_STOCK", hook(o, 1, 600_000));
        assertStock(p1, null, 10, 0);
        assertStock(p2, null, 0, 0);
    }

    // ═════════════ Trang khách hàng ═════════════

    @Test
    void d01_khach_thay_dang_doi_soat_chu_khong_phai_da_huy() throws Exception {
        Order o = sepay(simple("D01"), null);
        assertTrue(check(o).contains("\"expired\":false"));
        hook(o, 1, 400_000);
        overdue(o);
        String body = check(o);
        assertTrue(body.contains("\"expired\":false") && body.contains("\"awaitingReconciliation\":true") && body.contains("CHO_THANH_TOAN"), body);
        MvcResult page = perform(get("/checkout/sepay").param("orderId", o.getId().toString()).with(user(buyer.getUsername()).roles("USER")));
        assertEquals("/orders/" + o.getId(), page.getResponse().getRedirectedUrl(), "không mời quét QR lại toàn bộ số tiền");
        assertEquals(200, perform(get("/orders/" + o.getId()).with(user(buyer.getUsername()).roles("USER"))).getResponse().getStatus());
        assertEquals(200, perform(get("/admin/orders/" + o.getId()).with(user("a").roles("ADMIN"))).getResponse().getStatus());
        Order empty = sepay(simple("D01b"), null);
        overdue(empty);
        assertTrue(check(empty).contains("\"expired\":true"));
    }
}
