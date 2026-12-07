package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Service.PricingService;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.StockLogType;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/** [DEMO-5A hardening] R4 – gửi lại Mua ngay; R6 – lưu form sửa sản phẩm. */
class Demo5AHardeningWebTest extends Demo5ASupport {

    @MockitoSpyBean private PricingService pricingSpy;
    @Autowired private JdbcTemplate jdbc;

    // ───────────── R4 – gửi lại cùng khóa phải trả lại đơn cũ, bất kể thế giới bên ngoài đã đổi ─────────────

    private interface Change { void apply() throws Exception; }

    /** Đặt một đơn, làm {@code change}, gửi lại đúng form đó: phải nhận lại CHÍNH đơn cũ và không ghi thêm gì. */
    private void replayAfter(BuyNowPage page, MockHttpServletRequestBuilder form, Change change) throws Exception {
        Order first = orderOf(perform(form));
        change.apply();
        Counts before = counts();
        Map<String, Object> stock = jdbc.queryForMap("SELECT stock, reserved_stock FROM product WHERE id = ?", laptop.getId());
        MvcResult again = perform(form);
        assertEquals("/otp/verify?orderId=" + first.getId(), again.getResponse().getRedirectedUrl(), again.getFlashMap().toString());
        assertEquals(true, again.getFlashMap().get("orderReplayed"));
        assertEquals(before, counts(), "không được có tác dụng phụ lần hai");
        assertEquals(stock, jdbc.queryForMap("SELECT stock, reserved_stock FROM product WHERE id = ?", laptop.getId()));
        assertEquals(1, orderRepository.findByUser_Id(buyer.getId()).size());
    }

    private void replayAfter(Change change) throws Exception {
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        replayAfter(page, placeBuyNow(buyer, address, laptop, laptopVariant, page), change);
    }

    @Test
    void r01_gui_lai_sau_khi_chinh_don_do_dung_luot_khuyen_mai_cuoi() throws Exception {
        PromotionView km = running("PERCENT", "10", 1, productTarget(laptop));
        replayAfter(() -> assertEquals(1, used(km)));
        assertEquals(1, used(km));
    }

    @Test
    void r02_gui_lai_sau_khi_tam_dung_hoac_het_han_khuyen_mai() throws Exception {
        PromotionView km = running("PERCENT", "10", null, productTarget(laptop));
        replayAfter(() -> promotions.pause(km.id(), "a"));
        buyer = newUser("r02");
        address = newAddress(buyer);
        running("PERCENT", "15", null, productTarget(laptop));
        replayAfter(() -> shiftClock(java.time.Duration.ofDays(3)));
    }

    @Test
    void r03_gui_lai_sau_khi_gia_san_pham_doi() throws Exception {
        replayAfter(() -> jdbc.update("UPDATE product SET price = 99000000 WHERE id = ?", laptop.getId()));
    }

    @Test
    void r04_gui_lai_sau_khi_voucher_het_han_hoac_het_luot() throws Exception {
        Voucher v = newVoucher("FIXED", 1_000_000, null, 1);
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        replayAfter(page, placeBuyNow(buyer, address, laptop, laptopVariant, page).param("voucherCode", v.getCode()).param("expectedDiscount", "1000000"),
                () -> jdbc.update("UPDATE voucher SET active = false, end_date = ? WHERE id = ?",
                        java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusDays(1)), v.getId()));
        assertEquals(0, voucherRepository.findById(v.getId()).orElseThrow().getQuantity());
    }

    @Test
    void r05_gui_lai_sau_khi_san_pham_bi_an_het_hang_hoac_dia_chi_bi_xoa() throws Exception {
        for (String sql : List.of("UPDATE product SET active = false WHERE id = " + laptop.getId(),
                "UPDATE product_variant SET stock = 0 WHERE id = " + laptopVariant.getId(),
                "DELETE FROM address WHERE id = {addr}")) {
            buyer = newUser("r05");
            address = newAddress(buyer);
            jdbc.update("UPDATE product SET active = true WHERE id = ?", laptop.getId());
            jdbc.update("UPDATE product_variant SET stock = 50 WHERE id = ?", laptopVariant.getId());
            replayAfter(() -> jdbc.update(sql.replace("{addr}", address.getId().toString())));
        }
    }

    @Test
    void r06_hai_ban_cung_form_chay_dua_ban_sau_gap_gia_da_doi_vi_ban_truoc() throws Exception {
        running("PERCENT", "10", 1, productTarget(laptop));
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        CountDownLatch atPriceCheck = new CountDownLatch(1), firstDone = new CountDownLatch(1);
        Thread[] slow = new Thread[1];
        doAnswer(i -> { // bản thứ hai: đã hỏi "có đơn chưa" (chưa có), đang chuẩn bị so giá
            if (Thread.currentThread() == slow[0] && atPriceCheck.getCount() > 0) {
                atPriceCheck.countDown();
                firstDone.await(10, TimeUnit.SECONDS);
            }
            return i.callRealMethod();
        }).when(pricingSpy).effectivePrice(any());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> second = pool.submit(() -> {
                slow[0] = Thread.currentThread();
                return perform(placeBuyNow(buyer, address, laptop, laptopVariant, page));
            });
            assertTrue(atPriceCheck.await(10, TimeUnit.SECONDS));
            Order first = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)));
            firstDone.countDown();
            assertEquals("/otp/verify?orderId=" + first.getId(), second.get(30, TimeUnit.SECONDS).getResponse().getRedirectedUrl());
            assertEquals(1, orderRepository.findByUser_Id(buyer.getId()).size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void r07_khoa_cu_voi_noi_dung_khac_bi_tu_choi_du_gia_co_doi() throws Exception {
        PromotionView km = running("PERCENT", "10", 1, productTarget(laptop));
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)));
        Counts before = counts();
        MvcResult r = perform(placeBuyNow(buyer, address, laptop, laptopVariant, page).param("voucherCode", "KHAC"));
        assertFalse(placed(r));
        assertTrue(r.getFlashMap().get("error").toString().contains("khác với lần gửi trước"), r.getFlashMap().toString());
        assertNull(r.getFlashMap().get("priceChangeWarning"), "phải báo đúng lý do, không mời đặt thêm với giá mới");
        assertEquals(before, counts());
        assertEquals(1, used(km));
    }

    @Test
    void r08_nguoi_khac_dung_trom_khoa_khong_nhan_duoc_don_cua_nguoi_nay() throws Exception {
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        Order mine = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)));
        User thief = newUser("thief");
        Order theirs = orderOf(perform(placeBuyNow(thief, newAddress(thief), laptop, laptopVariant, page)));
        assertNotEquals(mine.getId(), theirs.getId());
        assertEquals(thief.getId(), jdbc.queryForObject("SELECT user_id FROM orders WHERE id = ?", Long.class, theirs.getId()));
        // dùng địa chỉ của người khác + khóa của người khác: 400 như cũ, không lộ đơn
        assertEquals(400, perform(placeBuyNow(newUser("t2"), address, laptop, laptopVariant, page)).getResponse().getStatus());
    }

    // ───────────── R6 – form sửa sản phẩm ─────────────

    private MockHttpServletRequestBuilder edit(Product p, String stock, String originalStock) {
        MockHttpServletRequestBuilder r = multipart("/admin/products/edit/" + p.getId()).param("productCode", p.getProductCode())
                .param("name", p.getName()).param("modelName", p.getModel()).param("price", "1500000").param("stock", stock)
                .param("brandId", brand.getId().toString()).param("description", "mô tả mới " + stock)
                .with(user("adm").roles("ADMIN")).with(csrf());
        return originalStock == null ? r : r.param("originalStock", originalStock);
    }

    private MockHttpServletRequestBuilder editVariant(Product p, ProductVariant v, String stock, String original) {
        MockHttpServletRequestBuilder r = edit(p, "10", "10").param("variantIds", v.getId().toString()).param("variantOldColors", "Đỏ")
                .param("variantOldStorages", "2TB").param("variantOldStocks", stock).param("deleteOldVariant", "0");
        return original == null ? r : r.param("variantOriginalStocks", original);
    }

    private Order sold(Product p, ProductVariant v, boolean confirm) throws Exception {
        Order o = orderService.createOrderInstant(newUser("s"), p, v, 1, "A", "B", "0901234567", PaymentMethod.COD, null);
        jdbc.update("UPDATE orders SET otp_verified = true WHERE id = ?", o.getId());
        if (confirm) perform(post("/admin/orders/update-status/" + o.getId()).param("status", "DA_XAC_NHAN").with(user("adm").roles("ADMIN")).with(csrf()));
        return o;
    }

    private void assertStock(Product p, ProductVariant v, int stock, int reserved) {
        Map<String, Object> m = jdbc.queryForMap("SELECT stock, reserved_stock FROM product WHERE id = ?", p.getId());
        assertEquals(stock + "/" + reserved, m.get("stock") + "/" + m.get("reserved_stock"), "product");
        if (v == null) return;
        m = jdbc.queryForMap("SELECT stock, reserved_stock FROM product_variant WHERE id = ?", v.getId());
        assertEquals(stock + "/" + reserved, m.get("stock") + "/" + m.get("reserved_stock"), "variant");
    }

    private long adjustments(Product p) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM stock_log WHERE product_id = ? AND type = ?", Long.class, p.getId(), StockLogType.ADJUSTMENT.name());
    }

    private void assertMetadataSaved(Product p, MvcResult r) {
        assertNotNull(r.getFlashMap().get("successMessage"), r.getFlashMap().toString());
        Product now = productRepository.findById(p.getId()).orElseThrow();
        money("1500000", now.getPrice());
        assertTrue(now.getDescription().startsWith("mô tả mới"));
    }

    @Test
    void e01_luu_form_cu_chi_doi_thong_tin_khong_keo_ton_kho_ve_so_cu() throws Exception {
        Product p = newProduct("E01", 1_000_000, 0, null, 10);
        for (int i = 0; i < 3; i++) sold(p, null, true);
        sold(p, null, false);
        MvcResult r = perform(edit(p, "10", "10"));       // form mở lúc tồn = 10, không sửa ô tồn kho
        assertMetadataSaved(p, r);
        assertStock(p, null, 7, 1);
        assertEquals(0, adjustments(p));
    }

    @Test
    void e02_form_khong_co_so_goc_khong_duoc_doi_ton_va_phai_bao() throws Exception {
        Product p = newProduct("E02", 1_000_000, 0, null, 10);
        sold(p, null, true);
        MvcResult r = perform(edit(p, "10", null));       // trang quản trị tải từ trước khi nâng cấp
        assertMetadataSaved(p, r);
        assertStock(p, null, 9, 0);
        assertTrue(r.getFlashMap().get("warningMessage").toString().contains("KHÔNG"), r.getFlashMap().toString());
    }

    @Test
    void e03_chu_dong_sua_ton_kho_van_duoc_va_co_nhat_ky() throws Exception {
        Product p = newProduct("E03", 1_000_000, 0, null, 10);
        sold(p, null, false);
        assertMetadataSaved(p, perform(edit(p, "25", "10")));
        assertStock(p, null, 25, 1);
        assertEquals(15, jdbc.queryForObject("SELECT quantity FROM stock_log WHERE product_id = ? AND type = 'ADJUSTMENT'", Integer.class, p.getId()));
    }

    @Test
    void e04_sua_ton_kho_tren_so_da_cu_bi_tu_choi_va_bao_ro() throws Exception {
        Product p = newProduct("E04", 1_000_000, 0, null, 10);
        sold(p, null, true);
        MvcResult r = perform(edit(p, "25", "10"));
        assertMetadataSaved(p, r);
        assertStock(p, null, 9, 0);
        String w = r.getFlashMap().get("warningMessage").toString();
        assertTrue(w.contains("KHÔNG") && w.contains("9"), w);
        assertEquals(0, adjustments(p));
    }

    @Test
    void e05_bien_the_theo_cung_quy_tac_va_tong_duoc_tinh_lai() throws Exception {
        Product p = newProduct("E05", 1_000_000, 0, null, 10);
        ProductVariant v = newVariant(p, 10);
        sold(p, v, true);
        sold(p, v, false);
        assertStock(p, v, 9, 1);
        MvcResult r = perform(editVariant(p, v, "10", "10"));                 // không sửa ô tồn
        assertMetadataSaved(p, r);
        assertStock(p, v, 9, 1);
        assertEquals("Đỏ", variantRepository.findById(v.getId()).orElseThrow().getColor());
        perform(editVariant(p, v, "10", null));                                // form đời cũ
        assertStock(p, v, 9, 1);
        assertNotNull(perform(editVariant(p, v, "30", "10")).getFlashMap().get("warningMessage"));  // số gốc đã cũ
        assertStock(p, v, 9, 1);
        assertEquals(0, adjustments(p));
        perform(editVariant(p, v, "30", "9"));                                 // sửa có chủ đích trên số hiện tại
        assertStock(p, v, 30, 1);
        assertEquals(1, adjustments(p));
    }

    @Test
    void e06_san_pham_co_bien_the_khong_bi_o_ton_kho_tong_ghi_de() throws Exception {
        Product p = newProduct("E06", 1_000_000, 0, null, 10);
        ProductVariant v = newVariant(p, 10);
        sold(p, v, true);
        perform(edit(p, "500", "10"));
        assertStock(p, v, 9, 0);
    }

    @Test
    void e07_trang_quan_tri_gui_kem_so_goc() throws Exception {
        Product p = newProduct("E07", 1_000_000, 0, null, 10);
        newVariant(p, 10);
        String html = perform(get("/admin/products").param("size", "500").with(user("adm").roles("ADMIN"))).getResponse().getContentAsString();
        assertTrue(html.contains("name=\"originalStock\""));
        assertTrue(html.contains("name=\"variantOriginalStocks\""));
    }

    @Test
    void e08_xoa_mot_bien_the_va_them_bien_the_moi_trong_cung_form() throws Exception {
        Product p = newProduct("E08", 1_000_000, 0, null, 10);
        ProductVariant keep = newVariant(p, 10), drop = variantRepository.save(new ProductVariant(p, "White", "1TB", 5));
        jdbc.update("UPDATE product SET stock = 15 WHERE id = ?", p.getId());
        sold(p, keep, true);
        MvcResult r = perform(edit(p, "15", "15")
                .param("variantIds", keep.getId().toString(), drop.getId().toString()).param("variantOldColors", "Black", "White")
                .param("variantOldStorages", "512GB", "1TB").param("variantOldStocks", "10", "5").param("variantOriginalStocks", "10", "5")
                .param("deleteOldVariant", "0", "1").param("variantColors", "Xanh").param("variantStorages", "4TB").param("variantStocks", "3"));
        assertMetadataSaved(p, r);
        assertTrue(variantRepository.findById(drop.getId()).isEmpty());
        assertEquals(9, jdbc.queryForObject("SELECT stock FROM product_variant WHERE id = ?", Integer.class, keep.getId()));
        assertEquals(12, jdbc.queryForObject("SELECT stock FROM product WHERE id = ?", Integer.class, p.getId()));
    }
}
