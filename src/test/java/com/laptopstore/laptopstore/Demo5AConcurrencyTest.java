package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Service.OrderPlacementService;
import com.laptopstore.laptopstore.Service.PromotionUsageService;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/**
 * [DEMO-5A] Đồng thời. Điểm dừng nằm ngay TRƯỚC câu UPDATE ghi lượt (trong giao dịch, sau khi mọi request đã tính giá và
 * qua mọi đối chiếu) – đồng bộ bằng CyclicBarrier/CountDownLatch hoặc bằng trạng thái chờ khóa thật của DB, không dùng sleep
 * để "hy vọng" trùng thời điểm.
 */
class Demo5AConcurrencyTest extends Demo5ASupport {

    @MockitoSpyBean private PromotionUsageService usageSpyBean;
    @Autowired private OrderPlacementService placement;
    @Autowired private JdbcTemplate jdbc;

    private ExecutorService pool;

    @BeforeEach
    void startPool() {
        pool = Executors.newFixedThreadPool(10);
    }

    @AfterEach
    void stopPool() {
        pool.shutdownNow();
    }

    /** Spy thật bên trong proxy giao dịch (đặt stub qua proxy sẽ đòi có giao dịch). */
    private PromotionUsageService spy() {
        return AopTestUtils.getUltimateTargetObject(usageSpyBean);
    }

    private void beforeClaim(Callable<Void> action) {
        doAnswer(inv -> {
            action.call();
            return inv.callRealMethod();
        }).when(spy()).claim(any());
    }

    private static void await(CyclicBarrier b) {
        try {
            b.await(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Không đủ request tới điểm dừng", e);
        }
    }

    @Test
    void c01_limitedCampaignIsNeverOversoldWhenAllRequestsReachTheClaimTogether() throws Exception {
        int buyers = 8, limit = 3;
        List<Product> ps = new ArrayList<>();
        for (int i = 0; i < buyers; i++) ps.add(newProduct("C" + i, 10_000_000, 0, category, 5));   // khác sản phẩm: không bị khóa sản phẩm xếp hàng
        PromotionView km = running("PERCENT", "10", limit, categoryTarget(category));
        List<User> us = new ArrayList<>();
        List<Address> as = new ArrayList<>();
        List<BuyNowPage> pages = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            us.add(newUser("c"));
            as.add(newAddress(us.get(i)));
            pages.add(openBuyNow(us.get(i), ps.get(i), null));
            money("9000000", new BigDecimal(pages.get(i).unitPrice()));
        }
        CyclicBarrier all = new CyclicBarrier(buyers);
        beforeClaim(() -> { await(all); return null; });
        Counts before = counts();
        List<Future<MvcResult>> fs = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            int n = i;
            fs.add(pool.submit(() -> perform(placeBuyNow(us.get(n), as.get(n), ps.get(n), null, pages.get(n)))));
        }
        int ok = 0;
        for (Future<MvcResult> f : fs) {
            MvcResult r = f.get(60, TimeUnit.SECONDS);
            if (placed(r)) {
                ok++;
                money("9000000", onlyItem(orderOf(r)).getPrice());
            } else {
                assertTrue(String.valueOf(r.getFlashMap().get("error")).contains("hết lượt"), r.getFlashMap().toString());
            }
        }
        assertEquals(limit, ok);
        assertEquals(limit, used(km));
        assertEquals(limit, usageRepository.countByCampaignId(km.id()));
        Counts after = counts();
        assertEquals(before.orders() + limit, after.orders());
        assertEquals(before.payments() + limit, after.payments());
        assertEquals(before.stockLogs() + limit, after.stockLogs());
        assertEquals(limit, ps.stream().mapToInt(p -> productRepository.findById(p.getId()).orElseThrow().getReservedStock()).sum(),
                "Request bị từ chối phải hoàn lại giữ kho");
    }

    @Test
    void c02_campaignPausedAfterPriceWasComputedInsideTheTransactionIsStillRejected() throws Exception {
        PromotionView km = running("PERCENT", "10", null, productTarget(laptop));
        Voucher v = newVoucher("FIXED", 100_000, null, 3);
        addToCart(buyer, laptop, laptopVariant, 1);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Counts before = counts();
        beforeClaim(() -> pool.submit(() -> { promotions.pause(km.id(), "admin"); return (Void) null; }).get(20, TimeUnit.SECONDS));
        assertRejected(perform(placeCart(s, buyer, address, token).param("voucherCode", v.getCode()).param("expectedDiscount", "100000")), before);
        assertEquals(0, used(km));
        assertEquals(0, reserved(laptopVariant));
        assertEquals(3, voucherRepository.findById(v.getId()).orElseThrow().getQuantity());
        assertEquals(1, cartItemRepository.findByCart_Id(cartRepository.findByUser_Id(buyer.getId()).orElseThrow().getId()).size(), "Giỏ còn nguyên");
    }

    @Test
    void c03_campaignEditedAndReactivatedInsideTheWindowIsRejectedByVersion() throws Exception {
        PromotionView km = running("PERCENT", "10", null, productTarget(laptop));
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        Counts before = counts();
        beforeClaim(() -> pool.submit(() -> {
            PromotionView p = promotions.pause(km.id(), "admin");
            promotions.update(km.id(), request("PERCENT", "5", null, 0, p.version(), productTarget(laptop)), "admin");
            promotions.activate(km.id(), "admin");                       // vẫn ACTIVE, nhưng mức giảm đã khác
            return (Void) null;
        }).get(20, TimeUnit.SECONDS));
        assertRejected(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)), before);
        assertEquals(0, used(km));
    }

    @Test
    void c04_sameBuyNowFormSubmittedConcurrentlyCreatesOneOrderAndOneUse() throws Exception {
        PromotionView km = running("PERCENT", "10", 10, productTarget(laptop));
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        int n = 5;
        CyclicBarrier go = new CyclicBarrier(n);
        List<Future<MvcResult>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) fs.add(pool.submit(() -> { await(go); return perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)); }));
        Set<Long> orders = new HashSet<>();
        for (Future<MvcResult> f : fs) {
            MvcResult r = f.get(60, TimeUnit.SECONDS);
            if (placed(r)) orders.add(orderOf(r).getId());                // "đang được xử lý" cũng hợp lệ
        }
        assertEquals(1, orders.size());
        assertEquals(1, used(km));
        assertEquals(1, reserved(laptopVariant));
        assertEquals(1, usageRepository.countByCampaignId(km.id()));
    }

    @Test
    void c05_cartDoubleSubmitCreatesOneOrderAndOneUse() throws Exception {
        PromotionView km = running("PERCENT", "10", 10, productTarget(laptop));
        addToCart(buyer, laptop, laptopVariant, 1);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        CyclicBarrier go = new CyclicBarrier(2);
        List<Future<MvcResult>> fs = new ArrayList<>();
        for (int i = 0; i < 2; i++) fs.add(pool.submit(() -> { await(go); return perform(placeCart(s, buyer, address, token)); }));
        int ok = 0;
        for (Future<MvcResult> f : fs) if (placed(f.get(60, TimeUnit.SECONDS))) ok++;
        assertEquals(1, ok);
        assertEquals(1, used(km));
        assertEquals(1, reserved(laptopVariant));
    }

    /** Nhiều khách, cùng sản phẩm, trộn giỏ và Mua ngay: không mất lượt, không mất giữ kho, không deadlock. */
    @Test
    void c06_manyBuyersOfTheSameProductLoseNoUpdates() throws Exception {
        PromotionView km = running("PERCENT", "10", null, productTarget(laptop));
        int n = 8;
        List<Callable<MvcResult>> jobs = new ArrayList<>();
        CyclicBarrier go = new CyclicBarrier(n);
        for (int i = 0; i < n; i++) {
            User u = newUser("m");
            Address a = newAddress(u);
            if (i % 2 == 0) {
                BuyNowPage page = openBuyNow(u, laptop, laptopVariant);
                jobs.add(() -> { await(go); return perform(placeBuyNow(u, a, laptop, laptopVariant, page)); });
            } else {
                addToCart(u, laptop, laptopVariant, 1);
                MockHttpSession s = new MockHttpSession();
                String token = openCheckout(s, u);
                jobs.add(() -> { await(go); return perform(placeCart(s, u, a, token)); });
            }
        }
        Set<String> codes = new HashSet<>();
        for (Future<MvcResult> f : pool.invokeAll(jobs)) codes.add(orderOf(f.get(60, TimeUnit.SECONDS)).getOrderCode());
        assertEquals(n, codes.size());
        assertEquals(n, used(km));
        assertEquals(n, usageRepository.countByCampaignId(km.id()));
        assertEquals(n, reserved(laptopVariant));
    }

    /**
     * Lỗi có sẵn ở 513baf6 (tái hiện: giữ kho 1 thay vì 2): hai khách đặt từ GIỎ cùng một sản phẩm KHÔNG có biến thể.
     * Cả hai request được ép cùng chờ khóa dòng sản phẩm rồi mới được thả.
     */
    @Test
    void c07_cartReservationsOfPlainProductAreNotLostWhenBothWaitForTheProductLock() throws Exception {
        Product plain = newProduct("PLAIN", 1_000_000, 0, null, 10);
        List<User> us = List.of(newUser("p"), newUser("p"));
        us.forEach(u -> addToCart(u, plain, null, 1));
        List<Future<Order>> fs = new ArrayList<>();
        tx.executeWithoutResult(st -> {
            jdbc.queryForList("SELECT id FROM product WHERE id = ? FOR UPDATE", plain.getId());
            for (User u : us) fs.add(pool.submit(() -> placement.placeFromCart(u, "A", "B", "0901234567", PaymentMethod.COD, null)));
            waitUntilBlocked(2);
        });
        for (Future<Order> f : fs) f.get(30, TimeUnit.SECONDS);
        assertEquals(2, productRepository.findById(plain.getId()).orElseThrow().getReservedStock());
    }

    /** Chờ tới khi đúng {@code n} phiên DB khác đang bị chặn bởi khóa (đọc từ chính DB). */
    private void waitUntilBlocked(int n) {
        String product = Objects.requireNonNull(jdbc.execute((java.sql.Connection c) -> c.getMetaData().getDatabaseProductName()));
        String sql = product.equals("H2")
                ? "SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID IS NOT NULL"
                : "SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_state = 'LOCK WAIT'";
        java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(150)); // InnoDB lưu đệm innodb_trx 0,1 giây: đọc ngay có thể thấy phiên bị chặn của test TRƯỚC và tưởng kịch bản đã dựng xong
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        Integer blocked = 0;
        while (System.nanoTime() < deadline) {
            blocked = jdbc.queryForObject(sql, Integer.class);
            if (blocked != null && blocked >= n) return;
            // InnoDB chỉ làm mới innodb_trx khi lần đọc trước cách > 0,1 giây -> thăm dò thưa hơn mức đó
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(150));
        }
        throw new IllegalStateException("Chỉ " + blocked + " phiên bị chặn sau 15 giây");
    }

    @Test
    void c08_pauseWaitsForTheInFlightOrderAndKeepsItsUse() throws Exception {
        PromotionView km = running("PERCENT", "10", 10, productTarget(laptop));
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        CountDownLatch claimed = new CountDownLatch(1), release = new CountDownLatch(1);
        doAnswer(inv -> {
            inv.callRealMethod();                                        // đã ghi lượt, CHƯA commit
            claimed.countDown();
            assertTrue(release.await(20, TimeUnit.SECONDS));
            return null;
        }).when(spy()).claim(any());
        Future<MvcResult> order = pool.submit(() -> perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)));
        assertTrue(claimed.await(20, TimeUnit.SECONDS));
        Future<PromotionView> pause = pool.submit(() -> promotions.pause(km.id(), "admin"));
        tx.executeWithoutResult(s -> waitUntilBlocked(1));
        assertFalse(pause.isDone(), "Admin phải chờ đơn đang đặt dở");
        release.countDown();
        money("18000000", orderOf(order.get(30, TimeUnit.SECONDS)).getTotalAmount());
        assertEquals(1, pause.get(30, TimeUnit.SECONDS).usedCount());
        assertEquals(1, used(km));
    }

    @Test
    void c09_rollbackAfterClaimReleasesTheLastSlotForTheNextBuyer() throws Exception {
        PromotionView km = running("PERCENT", "10", 1, productTarget(laptop));
        BuyNowPage p1 = openBuyNow(buyer, laptop, laptopVariant);
        User other = newUser("n");
        Address oa = newAddress(other);
        BuyNowPage p2 = openBuyNow(other, laptop, laptopVariant);
        AtomicInteger calls = new AtomicInteger();
        doAnswer(inv -> {
            inv.callRealMethod();
            if (calls.incrementAndGet() == 1) throw new IllegalStateException("lỗi giả lập sau khi đã ghi lượt");
            return null;
        }).when(spy()).claim(any());
        Counts before = counts();
        assertRejected(perform(placeBuyNow(buyer, address, laptop, laptopVariant, p1)), before);
        assertEquals(0, used(km));
        money("18000000", orderOf(perform(placeBuyNow(other, oa, laptop, laptopVariant, p2))).getTotalAmount());
        assertEquals(1, used(km));
        Mockito.verify(spy(), Mockito.times(2)).claim(any());
    }
}
