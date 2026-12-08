package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Service.PaymentService;
import com.laptopstore.laptopstore.Service.PaymentStatusCheckService;
import com.laptopstore.laptopstore.config.InventoryReservationScheduler;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * [DEMO-5A-E] Ba chính sách đã chốt: D-9 (giữ hàng 15 + 15 phút), D-10 (nhiều lần chuyển cộng vừa đủ), D-11 (chỉ ADMIN chấp nhận đơn thừa
 * tiền). Chạy bằng cấu hình thật (hold-minutes=15), không đặt lại trong test. Chỉ gọi lớp có từ 84b4343 để chạy được trên mã cũ.
 */
class Demo5AEPolicyTest extends Demo5ASupport {

    private static final long DUE = 1_000_000;

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PaymentStatusCheckService payments;
    @Autowired private PaymentService paymentService;
    @Autowired private InventoryReservationScheduler scheduler;

    @AfterEach
    void reset() {
        SecurityContextHolder.clearContext();
        ReflectionTestUtils.setField(AopTestUtils.<Object>getUltimateTargetObject(paymentService), "demoPaymentEnabled", false);
    }

    // ───────────── công cụ ─────────────

    private Product simple(String code) { return newProduct(code, DUE, 0, null, 10); }

    private Order sepay(Product p) {
        Order o = orderService.createOrderInstant(buyer, p, null, 1, "A", "B", "0901234567", PaymentMethod.SEPAY, null);
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", o.getId());
        return o;
    }

    /** Đặt hạn thanh toán = bây giờ + số giây (âm = đã quá hạn). */
    private void deadline(Order o, long seconds) {
        jdbc.update("UPDATE orders SET payment_deadline = ? WHERE id = ?", Timestamp.valueOf(LocalDateTime.now().plusSeconds(seconds)), o.getId());
    }

    private String hook(Order o, Object k, long amount) {
        return payments.handlePaymentWebhook(o.getOrderCode(), "PL" + k + "-" + sfx, "SUCCESS", amount).outcome();
    }

    private void sweep() {
        payments.cleanupOverduePayments();
        scheduler.releaseExpiredReservations();
    }

    private MockHttpServletRequestBuilder status(Order o, String s) {
        return post("/admin/orders/update-status/" + o.getId()).param("status", s);
    }

    private MvcResult accept(Order o, String role) throws Exception {
        return perform(status(o, "CHO_XAC_NHAN").with(user("nv-" + role).roles(role)).with(csrf()));
    }

    private Payment pay(Order o) { return paymentRepository.findByOrder_Id(o.getId()); }

    private void assertState(Order o, String expected, long received) {
        Payment p = pay(o);
        assertEquals(expected, jdbc.queryForObject("SELECT order_status FROM orders WHERE id = ?", String.class, o.getId()) + "/" + p.getStatus());
        assertEquals(received, p.getReceivedAmount() == null ? 0 : p.getReceivedAmount().longValueExact(), "tổng đã nhận");
        assertEquals(0, o.getTotalAmount().compareTo(orderRepository.findById(o.getId()).orElseThrow().getTotalAmount()), "tiền đơn không đổi");
    }

    private void assertStock(Product p, int stock, int reserved) {
        Map<String, Object> row = jdbc.queryForMap("SELECT stock, reserved_stock FROM product WHERE id = ?", p.getId());
        assertEquals(stock + "/" + reserved, row.get("stock") + "/" + row.get("reserved_stock"));
    }

    private int histories(Order o) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id = ?", Integer.class, o.getId());
    }

    private int ledger(Order o) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM payment_transaction WHERE order_id = ?", Integer.class, o.getId());
    }

    /** Giữ khóa đơn, cho hai việc xếp hàng thật, rồi thả. Kỳ vọng phải đúng cho mọi thứ tự phục vụ. */
    private void race(Order o, Callable<Object> a, Callable<Object> b) throws Exception {
        boolean h2 = "H2".equals(jdbc.execute((Connection c) -> c.getMetaData().getDatabaseProductName()));
        String blocked = h2 ? "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL"
                : "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_state = 'LOCK WAIT'";
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Object>> fs = new ArrayList<>();
            tx.executeWithoutResult(s -> {
                jdbc.queryForList("SELECT id FROM orders WHERE id = ? FOR UPDATE", o.getId());
                for (Callable<Object> job : List.of(a, b)) {
                    fs.add(pool.submit(job));
                    if (!h2) LockSupport.parkNanos(150_000_000); // InnoDB lưu đệm innodb_trx 0,1 giây
                    long end = System.nanoTime() + 10_000_000_000L;
                    while (jdbc.queryForObject(blocked, Integer.class) < fs.size()) {
                        if (System.nanoTime() > end) throw new AssertionError("Kịch bản không được dựng đúng");
                        LockSupport.parkNanos(h2 ? 20_000_000 : 150_000_000);
                    }
                }
            });
            for (Future<Object> f : fs) f.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
    }

    // ═════════════ D-9. Giữ hàng 15 + 15 phút ═════════════

    @Test
    void p01_cau_hinh_that_la_15_phut_va_doi_duoc_bang_bien_moi_truong() throws Exception {
        String main = Files.readString(Path.of("src/main/resources/application.properties"));
        assertTrue(main.contains("\napp.payment.reconciliation.hold-minutes=${RECONCILIATION_HOLD_MINUTES:15}"), "D-9");
        assertTrue(main.contains("\norder.payment-deadline-minutes=15"));
        assertEquals(15, ReflectionTestUtils.getField(AopTestUtils.<Object>getUltimateTargetObject(orderService), "reconciliationHoldMinutes"));
    }

    @Test
    void p02_tong_thoi_gian_giu_la_30_phut_tu_luc_tao_don_qua_database() {
        LocalDateTime before = LocalDateTime.now();
        Order o = sepay(simple("P02"));
        Order db = orderRepository.findById(o.getId()).orElseThrow();
        Duration toDeadline = Duration.between(before, db.getPaymentDeadline()), toHold = Duration.between(before, orderService.reconciliationHoldUntil(db));
        assertTrue(Math.abs(toDeadline.toSeconds() - 15 * 60) <= 5, "hạn thanh toán: " + toDeadline);
        assertTrue(Math.abs(toHold.toSeconds() - 30 * 60) <= 5, "hết giữ hàng: " + toHold);
    }

    @Test
    void p03_han_thanh_toan_theo_cau_hinh_khong_ghi_cung() {
        Object target = AopTestUtils.<Object>getUltimateTargetObject(orderService);
        ReflectionTestUtils.setField(target, "paymentDeadlineMinutes", 40);
        try {
            Order o = sepay(simple("P03"));
            assertEquals(40, Math.round(Duration.between(LocalDateTime.now(), o.getPaymentDeadline()).toSeconds() / 60.0));
        } finally {
            ReflectionTestUtils.setField(target, "paymentDeadlineMinutes", 15);
        }
    }

    /** offset = số giây kể từ hạn thanh toán. 900 = đúng 15 phút giữ thêm (mốc bằng nhau: xem PaymentReconciliationHoldTest). */
    @ParameterizedTest
    @CsvSource({"-30,0,CHO_THANH_TOAN/PENDING,1", "5,0,DA_HUY/FAILED,0", "890,0,DA_HUY/FAILED,0",
            "-30,400000,CHO_THANH_TOAN/PENDING,1", "5,400000,CHO_THANH_TOAN/PENDING,1", "870,400000,CHO_THANH_TOAN/PENDING,1",
            "905,400000,CHO_THANH_TOAN/PENDING,0", "870,1500000,CHO_THANH_TOAN/PENDING,1", "905,1500000,CHO_THANH_TOAN/PENDING,0"})
    void p04_cac_moc_truoc_va_sau_thoi_han(long offset, long received, String expected, int reserved) {
        Product p = simple("P04");
        Order o = sepay(p);
        if (received > 0) hook(o, 1, received);
        deadline(o, -offset);
        for (int i = 0; i < 2; i++) sweep();
        assertState(o, expected, received);
        assertStock(p, 10, reserved);
        assertEquals(received > 0 ? 1 : 0, ledger(o));
    }

    @Test
    void p05_nha_dung_mot_lan_va_khong_dung_hang_giu_cua_don_khac() {
        Product p = simple("P05");
        Order other = sepay(p), o = sepay(p);
        hook(o, 1, 400_000);
        deadline(o, -901);
        for (int i = 0; i < 4; i++) sweep();
        assertStock(p, 10, 1);
        assertState(other, "CHO_THANH_TOAN/PENDING", 0);
        String note = pay(o).getReconciliationNote();
        assertEquals(note.indexOf("Đã nhả hàng giữ"), note.lastIndexOf("Đã nhả hàng giữ"));
        assertTrue(note.contains("PL1-" + sfx), "bằng chứng giao dịch còn nguyên");
        assertEquals("PAID", hook(o, 2, 600_000));
        assertStock(p, 10, 2);
        assertState(o, "CHO_XAC_NHAN/PAID", DUE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void p06_het_gio_giu_va_khach_chuyen_bu_cung_luc(boolean hookFirst) throws Exception {
        Product p = simple("P06");
        Order o = sepay(p);
        hook(o, 1, 400_000);
        deadline(o, -901);
        Callable<Object> h = () -> hook(o, 2, 600_000), s = () -> orderService.cancelIfPaymentOverdue(o.getId());
        if (hookFirst) race(o, h, s); else race(o, s, h);
        assertState(o, "CHO_XAC_NHAN/PAID", DUE);
        assertStock(p, 10, 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void p07_het_gio_giu_va_nhan_vien_huy_cung_luc_chi_nha_mot_lan(boolean cancelFirst) throws Exception {
        Product p = simple("P07");
        sepay(p); // đơn khác đang giữ 1
        Order o = sepay(p);
        hook(o, 1, 400_000);
        deadline(o, -901);
        Callable<Object> c = () -> perform(status(o, "DA_HUY").with(user("nv").roles("SALE")).with(csrf()));
        Callable<Object> s = () -> orderService.cancelIfPaymentOverdue(o.getId());
        if (cancelFirst) race(o, c, s); else race(o, s, c);
        assertState(o, "DA_HUY/REFUND_PENDING", 400_000);
        assertStock(p, 10, 1);
    }

    // ═════════════ D-10. Nhiều lần chuyển ═════════════

    @Test
    void q01_chi_PAID_khi_TONG_vua_du_mot_lan_chuyen_du_sau_khi_da_co_tien_le_la_thua() throws Exception {
        Product p = simple("Q01");
        Order o = sepay(p);
        assertEquals("UNDERPAID", hook(o, 1, 400_000));
        assertEquals("OVERPAID", hook(o, 2, DUE), "tổng 1,4 triệu > 1 triệu: chỉ ADMIN được chấp nhận (D-11)");
        assertState(o, "CHO_THANH_TOAN/PENDING", 1_400_000);
        assertEquals(403, accept(o, "SALE").getResponse().getStatus());
        accept(o, "ADMIN");
        assertState(o, "CHO_XAC_NHAN/PAID", 1_400_000);
    }

    @Test
    void q02_nhieu_giao_dich_xen_ke_gui_lai() {
        Product p = simple("Q02");
        Order o = sepay(p);
        assertEquals("UNDERPAID", hook(o, 1, 250_000));
        assertEquals("DUPLICATE", hook(o, 1, 750_000));
        assertEquals("UNDERPAID", hook(o, 2, 250_000));
        assertEquals("DUPLICATE", hook(o, 2, 250_000));
        assertEquals("DUPLICATE", hook(o, 1, 250_000));
        assertEquals("PAID", hook(o, 3, 500_000));
        assertEquals("DUPLICATE", hook(o, 3, 500_000));
        assertState(o, "CHO_XAC_NHAN/PAID", DUE);
        assertEquals(3, ledger(o));
        assertStock(p, 10, 1);
    }

    @Test
    void q03_cong_vua_du_khong_hoi_sinh_don_huy_va_khong_doi_COD() {
        Product p = simple("Q03");
        Order cancelled = sepay(p);
        hook(cancelled, "a", 400_000);
        orderService.cancelOrder(cancelled.getId());
        assertEquals("LATE_AFTER_CANCEL", hook(cancelled, "b", 600_000));
        assertState(cancelled, "DA_HUY/REFUND_PENDING", DUE);

        Order cod = orderService.createOrderInstant(buyer, p, null, 1, "A", "B", "0901234567", PaymentMethod.COD, null);
        PaymentStatus before = pay(cod).getStatus();
        assertEquals("INVALID_ORDER_STATE", hook(cod, "c", 400_000));
        assertEquals("INVALID_ORDER_STATE", hook(cod, "d", 600_000));
        assertState(cod, "CHO_XAC_NHAN/" + before, DUE);
        assertEquals(PaymentMethod.COD, pay(cod).getMethod());
    }

    @Test
    void q04_khong_tin_so_tien_do_client_tu_khai() throws Exception {
        Order o = sepay(simple("Q04"));
        String body = "{\"id\":\"CL-" + sfx + "\",\"orderCode\":\"" + o.getOrderCode() + "\",\"amount\":1000000}";
        for (String role : List.of("USER", "SALE", "ADMIN")) {
            assertEquals(401, perform(post("/payment/webhook/sepay").contentType(MediaType.APPLICATION_JSON).content(body)
                    .with(user(buyer.getUsername()).roles(role))).getResponse().getStatus());
        }
        perform(get("/payment/check").param("orderId", o.getId().toString()).param("amount", "1000000").param("receivedAmount", "1000000")
                .param("status", "PAID").with(user(buyer.getUsername()).roles("USER")));
        perform(status(o, "CHO_XAC_NHAN").param("receivedAmount", "1000000").param("amount", "1000000").with(user("a").roles("ADMIN")).with(csrf()));
        assertState(o, "CHO_THANH_TOAN/PENDING", 0);
        assertEquals(0, ledger(o));
    }

    // ═════════════ D-11. Chỉ ADMIN chấp nhận đơn thừa tiền ═════════════

    private Order overpaid(String code) {
        Order o = sepay(simple(code));
        assertEquals("OVERPAID", hook(o, code, 1_500_000));
        return o;
    }

    @Test
    void s01_SALE_goi_thang_POST_bi_403_va_khong_gi_thay_doi() throws Exception {
        Order o = overpaid("S01");
        Payment before = pay(o);
        int h = histories(o);
        assertEquals(403, accept(o, "SALE").getResponse().getStatus());
        assertState(o, "CHO_THANH_TOAN/PENDING", 1_500_000);
        assertEquals(before.getReconciliationNote(), pay(o).getReconciliationNote());
        assertEquals(h, histories(o));
    }

    @Test
    void s02_SALE_dung_cap_nhat_hang_loat_cung_bi_chan_con_ADMIN_thi_duoc() throws Exception {
        Order o = overpaid("S02");
        MockHttpServletRequestBuilder sale = post("/admin/orders/bulk-status").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ids\":[" + o.getId() + "],\"status\":\"CHO_XAC_NHAN\"}").with(user("s").roles("SALE")).with(csrf());
        String out = perform(sale).getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(out.contains("\"updated\":0") && out.contains("ADMIN"), out);
        assertState(o, "CHO_THANH_TOAN/PENDING", 1_500_000);
        out = perform(sale.with(user("a").roles("ADMIN"))).getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(out.contains("\"updated\":1"), out);
        assertState(o, "CHO_XAC_NHAN/PAID", 1_500_000);
    }

    @Test
    void s03_ADMIN_chap_nhan_giu_du_bang_chung_va_khong_nhan_la_da_hoan() throws Exception {
        Order o = overpaid("S03");
        LocalDateTime t0 = LocalDateTime.now().minusSeconds(2);
        accept(o, "ADMIN");
        assertState(o, "CHO_XAC_NHAN/PAID", 1_500_000);
        assertEquals(1, ledger(o));
        Map<String, Object> h = jdbc.queryForMap("SELECT updated_by, note FROM order_status_history WHERE order_id = ? AND status = 'CHO_XAC_NHAN'", o.getId());
        assertEquals("Admin: nv-ADMIN", h.get("updated_by"));
        assertTrue(String.valueOf(h.get("note")).contains("thừa 500.000") && String.valueOf(h.get("note")).contains("CẦN HOÀN"), String.valueOf(h.get("note")));
        LocalDateTime at = jdbc.queryForObject("SELECT created_at FROM order_status_history WHERE order_id = ? AND status = 'CHO_XAC_NHAN'", Timestamp.class, o.getId()).toLocalDateTime();
        assertTrue(!at.isBefore(t0) && !at.isAfter(LocalDateTime.now().plusSeconds(2)), "thời gian thao tác: " + at);
        String view = perform(get("/admin/api/reconciliation/orders/" + o.getId()).with(user("s").roles("SALE"))).getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(view.contains("\"state\":\"SETTLED_WITH_EXCESS\"") && view.contains("\"needsStaff\":true") && view.contains("\"amountToRefund\":500000"), view);
    }

    @Test
    void s04_vai_tro_khac_khach_vang_lai_va_thieu_CSRF() throws Exception {
        Order o = overpaid("S04");
        for (String role : List.of("WAREHOUSE", "USER")) assertEquals(403, accept(o, role).getResponse().getStatus(), role);
        MvcResult anonymous = perform(status(o, "CHO_XAC_NHAN").with(csrf()));
        assertTrue(anonymous.getResponse().getStatus() == 302 && anonymous.getResponse().getRedirectedUrl().contains("/login"));
        assertEquals(403, perform(status(o, "CHO_XAC_NHAN").with(user("a").roles("ADMIN"))).getResponse().getStatus(), "thiếu CSRF");
        assertEquals(403, perform(post("/admin/orders/bulk-status").contentType(MediaType.APPLICATION_JSON)
                .content("{\"ids\":[" + o.getId() + "],\"status\":\"CHO_XAC_NHAN\"}").with(user("w").roles("WAREHOUSE")).with(csrf())).getResponse().getStatus());
        assertState(o, "CHO_THANH_TOAN/PENDING", 1_500_000);
    }

    @Test
    void s05_SALE_van_duoc_chap_nhan_don_vua_du_tien_va_duoc_huy_don() throws Exception {
        Product p = simple("S05");
        Order o = sepay(p);
        hook(o, 1, 400_000);
        deadline(o, -901);
        sweep();
        jdbc.update("UPDATE product SET stock = 0 WHERE id = ?", p.getId());
        assertEquals("OUT_OF_STOCK", hook(o, 2, 600_000));
        jdbc.update("UPDATE product SET stock = 1 WHERE id = ?", p.getId());
        assertNotNull(accept(o, "SALE").getFlashMap().get("successMessage"));
        assertState(o, "CHO_XAC_NHAN/PAID", DUE);

        Order over = overpaid("S05b");
        perform(status(over, "DA_HUY").with(user("s").roles("SALE")).with(csrf()));
        assertState(over, "DA_HUY/REFUND_PENDING", 1_500_000);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void s06_SALE_chap_nhan_dung_luc_tien_thua_den(boolean acceptFirst) throws Exception {
        Product p = simple("S06");
        Order o = sepay(p);
        hook(o, 1, 400_000);
        jdbc.update("UPDATE payment SET received_amount = ? WHERE order_id = ?", DUE, o.getId()); // đủ tiền, đang chờ nhân viên
        Callable<Object> a = () -> accept(o, "SALE"), h = () -> hook(o, 2, 200_000);
        if (acceptFirst) race(o, a, h); else race(o, h, a);
        String st = jdbc.queryForObject("SELECT order_status FROM orders WHERE id = ?", String.class, o.getId());
        assertState(o, st.equals("CHO_XAC_NHAN") ? "CHO_XAC_NHAN/PAID" : "CHO_THANH_TOAN/PENDING", 1_200_000);
        String outcome = jdbc.queryForObject("SELECT outcome FROM payment_transaction WHERE transaction_id = ?", String.class, "PL2-" + sfx);
        assertEquals(st.equals("CHO_XAC_NHAN") ? "EXTRA_AFTER_PAID" : "OVERPAID", outcome, "SALE chỉ thành công nếu chấp nhận TRƯỚC khi tiền thừa đến");
        assertStock(p, 10, 1);
    }

    @ParameterizedTest
    @CsvSource({"SALE,SUCCESS", "SALE,FAIL", "ADMIN,SUCCESS", "USER,SUCCESS", "USER,FAIL"})
    void s07_nut_mo_phong_demo_khong_phai_duong_vong(String role, String outcome) throws Exception {
        ReflectionTestUtils.setField(AopTestUtils.<Object>getUltimateTargetObject(paymentService), "demoPaymentEnabled", true);
        Order o = overpaid("S07");
        MvcResult r = perform(post("/payment/demo/simulate").param("orderId", o.getId().toString()).param("outcome", outcome)
                .with(user(role.equals("USER") ? buyer.getUsername() : "nv").roles(role)).with(csrf()));
        assertTrue(String.valueOf(r.getFlashMap().get("errorMessage")).contains("đối soát"), r.getFlashMap().toString());
        assertState(o, "CHO_THANH_TOAN/PENDING", 1_500_000);
        assertEquals(1, ledger(o));
    }

    /** Chốt chặn nằm ở service: mọi đường gọi sau này đều bị chặn, kể cả khi không có người dùng nào đăng nhập. */
    @ParameterizedTest
    @ValueSource(strings = {"", "ROLE_SALE", "ROLE_WAREHOUSE", "ROLE_USER", "ADMIN", "ROLE_ADMINISTRATOR"})
    void s08_chot_chan_o_service(String authority) {
        Order o = overpaid("S08");
        if (!authority.isEmpty()) SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", "x", authority));
        assertThrows(AccessDeniedException.class, () -> orderService.updateOrderStatus(o.getId(), OrderStatus.CHO_XAC_NHAN, "Admin: gia-mao", null));
        assertState(o, "CHO_THANH_TOAN/PENDING", 1_500_000);
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("x", "x", "ROLE_ADMIN"));
        orderService.updateOrderStatus(o.getId(), OrderStatus.CHO_XAC_NHAN, "Admin: x", null);
        assertState(o, "CHO_XAC_NHAN/PAID", 1_500_000);
    }

    @Test
    void s09_giao_dien_va_API_hien_dung_quyen() throws Exception {
        Order o = overpaid("S09");
        String option = "value=\"CHO_XAC_NHAN\"", detail = "/admin/orders/" + o.getId();
        assertEquals(1, count(html(detail, "ADMIN"), option));
        assertEquals(0, count(html(detail, "SALE"), option));
        String api = "/admin/api/reconciliation/orders/" + o.getId();
        assertTrue(html(api, "ADMIN").contains("\"code\":\"ACCEPT\",\"label\":\"Chấp nhận thanh toán\",\"targetStatus\":\"CHO_XAC_NHAN\",\"enabled\":true"));
        String sale = html(api, "SALE");
        assertTrue(sale.contains("\"enabled\":false,\"blockedReason\":\"Chỉ ADMIN"), sale);
        assertTrue(sale.contains("\"transactions\":[{"), "SALE vẫn xem được giao dịch");
    }

    @Test
    void s10_SALE_khong_sua_duoc_tien_de_ne_chot_chan() throws Exception {
        Order o = overpaid("S10");
        Long item = onlyItem(o).getId();
        perform(post("/admin/orders/" + o.getId() + "/items/" + item + "/quantity").param("quantity", "2").with(user("s").roles("SALE")).with(csrf()));
        perform(post("/admin/orders/" + o.getId() + "/note").param("adminNote", "x").param("receivedAmount", "1000000").param("payment.receivedAmount", "1000000")
                .param("totalAmount", "1500000").with(user("s").roles("SALE")).with(csrf()));
        perform(post("/admin/orders/" + o.getId() + "/shipping").param("receiverName", "A").param("receiverPhone", "0901234567").param("shippingAddress", "B")
                .param("payment.receivedAmount", "1000000").with(user("s").roles("SALE")).with(csrf()));
        assertState(o, "CHO_THANH_TOAN/PENDING", 1_500_000);
        assertEquals(403, accept(o, "SALE").getResponse().getStatus());
    }

    private String html(String path, String role) throws Exception {
        MvcResult r = perform(get(path).with(user("x").roles(role)));
        assertEquals(200, r.getResponse().getStatus(), path);
        return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static int count(String s, String part) { return (s.length() - s.replace(part, "").length()) / part.length(); }
}
