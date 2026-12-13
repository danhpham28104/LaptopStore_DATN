package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.UserVoucherRepository;
import com.laptopstore.laptopstore.Service.VoucherService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.VoucherVisibility;
import com.laptopstore.laptopstore.support.Demo5CSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * [DEMO-5C-1A] Kiểm thử tự động chọn voucher tối ưu từ 2 nguồn (Đã sở hữu + Voucher công khai),
 * cô lập quyền sở hữu PRIVATE / CLAIM_REQUIRED, giữ lựa chọn thủ công, cạnh tranh lượt dùng và Mua ngay/Giỏ hàng.
 */
class Demo5C1ASmartVoucherTest extends Demo5CSupport {

    @Autowired private UserVoucherRepository userVoucherRepository;
    @Autowired private ObjectMapper mapper;

    private final Map<Long, Boolean> savedActiveFlags = new HashMap<>();
    private final List<Long> createdVoucherIds = new ArrayList<>();

    @BeforeEach
    void isolateVouchers() {
        savedActiveFlags.clear();
        createdVoucherIds.clear();
        for (Voucher v : voucherRepository.findAll()) {
            savedActiveFlags.put(v.getId(), v.getActive());
            if (Boolean.TRUE.equals(v.getActive())) {
                v.setActive(false);
                voucherRepository.save(v);
            }
        }
    }

    @AfterEach
    void restoreVouchers() {
        tx.executeWithoutResult(status -> {
            for (Long id : createdVoucherIds) {
                userVoucherRepository.deleteByVoucher_Id(id);
                voucherRepository.findById(id).ifPresent(v -> {
                    v.setActive(false);
                    voucherRepository.save(v);
                });
            }
            for (Map.Entry<Long, Boolean> e : savedActiveFlags.entrySet()) {
                voucherRepository.findById(e.getKey()).ifPresent(v -> {
                    v.setActive(e.getValue());
                    voucherRepository.save(v);
                });
            }
        });
    }

    private Voucher createVoucher(
            String code, String type, long value, Long maxDiscount,
            Long minOrder, int qty, VoucherVisibility visibility,
            LocalDateTime start, LocalDateTime end, Long brandId, Integer perUserLimit
    ) {
        Voucher v = new Voucher();
        v.setCode(code + "_" + sfx);
        v.setDiscountType(type);
        v.setDiscountValue(BigDecimal.valueOf(value));
        v.setMaxDiscountAmount(maxDiscount == null ? null : BigDecimal.valueOf(maxDiscount));
        v.setMinOrderValue(minOrder == null ? null : BigDecimal.valueOf(minOrder));
        v.setQuantity(qty);
        v.setActive(true);
        v.setVisibility(visibility == null ? null : visibility.name());
        v.setStartDate(start);
        v.setEndDate(end);
        v.setApplicableBrandId(brandId);
        v.setUsageLimitPerUser(perUserLimit);
        v = voucherRepository.save(v);
        createdVoucherIds.add(v.getId());
        return v;
    }

    private void assignOwned(User u, Voucher v) {
        userVoucherRepository.save(new UserVoucher(u, v));
    }

    private VoucherService.CheckoutVoucherSummary checkoutSummary(MockHttpSession session, User u) throws Exception {
        MvcResult r = mockMvc.perform(get("/checkout").session(session).with(user(u.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn();
        return (VoucherService.CheckoutVoucherSummary) r.getModelAndView().getModel().get("voucherSummary");
    }

    private VoucherService.CheckoutVoucherSummary buyNowSummary(MockHttpSession session, User u, Product p, ProductVariant v) throws Exception {
        var req = get("/checkout/buy-now").session(session).with(user(u.getUsername()).roles("USER"))
                .param("productId", p.getId().toString());
        if (v != null) req = req.param("variantId", v.getId().toString());
        MvcResult r = mockMvc.perform(req).andExpect(status().isOk()).andReturn();
        return (VoucherService.CheckoutVoucherSummary) r.getModelAndView().getModel().get("voucherSummary");
    }

    // ────────────────── 1. Nguồn ứng viên & tự chọn tối ưu ──────────────────

    @Test
    @DisplayName("Không có voucher -> Checkout hoạt động bình thường, không tự điền mã")
    void s01_noVouchers_leavesCheckoutClean() throws Exception {
        addToCart(buyer, laptop, laptopVariant, 1);
        MockHttpSession session = new MockHttpSession();

        VoucherService.CheckoutVoucherSummary summary = checkoutSummary(session, buyer);
        assertNull(summary.activeOption());
        assertEquals("EMPTY", summary.selectionMode());
        assertTrue(summary.options().isEmpty());
        money("20000000", summary.subtotal());

        String html = mockMvc.perform(get("/checkout").session(session).with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(html.contains("20.000.000 ₫"));
    }

    @Test
    @DisplayName("Chỉ có voucher đã sở hữu -> Tự chọn với nhãn Đã sở hữu")
    void s02_ownedOnly_autoSelected() throws Exception {
        Voucher owned = createVoucher("OWNED1M", "AMOUNT", 1_000_000, null, null, 5,
                VoucherVisibility.PRIVATE, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        assignOwned(buyer, owned);
        addToCart(buyer, laptop, laptopVariant, 1);

        VoucherService.CheckoutVoucherSummary summary = checkoutSummary(new MockHttpSession(), buyer);
        assertNotNull(summary.activeOption());
        assertEquals(owned.getCode(), summary.activeOption().code());
        assertEquals(VoucherService.VoucherSource.OWNED, summary.activeOption().source());
        assertEquals("Đã sở hữu", summary.activeOption().sourceLabel());
        assertTrue(summary.activeOption().autoSelected());
        assertEquals("AUTO", summary.selectionMode());
        money("1000000", summary.activeOption().actualDiscount());
        money("19000000", summary.activeOption().finalTotal());
    }

    @Test
    @DisplayName("Chỉ có voucher công khai -> Tự chọn với nhãn Voucher công khai")
    void s03_publicOnly_autoSelected() throws Exception {
        Voucher pub = createVoucher("PUB500K", "AMOUNT", 500_000, null, null, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        addToCart(buyer, laptop, laptopVariant, 1);

        VoucherService.CheckoutVoucherSummary summary = checkoutSummary(new MockHttpSession(), buyer);
        assertNotNull(summary.activeOption());
        assertEquals(pub.getCode(), summary.activeOption().code());
        assertEquals(VoucherService.VoucherSource.PUBLIC, summary.activeOption().source());
        assertEquals("Voucher công khai", summary.activeOption().sourceLabel());
        assertTrue(summary.activeOption().autoSelected());
        money("500000", summary.activeOption().actualDiscount());
    }

    @Test
    @DisplayName("Có cả hai nguồn: voucher công khai tiết kiệm hơn -> chọn công khai & xếp đầu")
    void s04_bothSources_publicSavesMore_picksPublic() throws Exception {
        Voucher owned = createVoucher("OWNED1M", "AMOUNT", 1_000_000, null, null, 5,
                VoucherVisibility.PRIVATE, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        assignOwned(buyer, owned);
        Voucher pub = createVoucher("PUB15PCT", "PERCENT", 15, 2_500_000L, null, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        addToCart(buyer, laptop, laptopVariant, 1); // 20tr -> 15% = 3tr, trần 2.5tr > owned 1tr

        VoucherService.CheckoutVoucherSummary summary = checkoutSummary(new MockHttpSession(), buyer);
        assertNotNull(summary.activeOption());
        assertEquals(pub.getCode(), summary.activeOption().code());
        assertEquals(VoucherService.VoucherSource.PUBLIC, summary.activeOption().source());
        money("2500000", summary.activeOption().actualDiscount());
        assertEquals(2, summary.options().size());
        assertEquals(pub.getCode(), summary.options().get(0).code());
        assertEquals(owned.getCode(), summary.options().get(1).code());
    }

    @Test
    @DisplayName("Có cả hai nguồn: voucher sở hữu tiết kiệm hơn -> chọn sở hữu & xếp đầu")
    void s05_bothSources_ownedSavesMore_picksOwned() throws Exception {
        Voucher owned = createVoucher("OWNED3M", "AMOUNT", 3_000_000, null, null, 5,
                VoucherVisibility.PRIVATE, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        assignOwned(buyer, owned);
        Voucher pub = createVoucher("PUB5PCT", "PERCENT", 5, null, null, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        addToCart(buyer, laptop, laptopVariant, 1); // 5% = 1tr < owned 3tr

        VoucherService.CheckoutVoucherSummary summary = checkoutSummary(new MockHttpSession(), buyer);
        assertNotNull(summary.activeOption());
        assertEquals(owned.getCode(), summary.activeOption().code());
        assertEquals(VoucherService.VoucherSource.OWNED, summary.activeOption().source());
        money("3000000", summary.activeOption().actualDiscount());
    }

    @Test
    @DisplayName("Voucher trùng ở cả hai nguồn -> khử trùng lặp, chỉ hiện 1 lần và ưu tiên nhãn Đã sở hữu")
    void s06_duplicateInBothSources_dedupedAndLabeledOwned() throws Exception {
        Voucher shared = createVoucher("SHARED", "AMOUNT", 1_200_000, null, null, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        assignOwned(buyer, shared);
        addToCart(buyer, laptop, laptopVariant, 1);

        VoucherService.CheckoutVoucherSummary summary = checkoutSummary(new MockHttpSession(), buyer);
        assertEquals(1, summary.options().size());
        assertEquals(shared.getCode(), summary.options().get(0).code());
        assertEquals(VoucherService.VoucherSource.OWNED, summary.options().get(0).source());
        assertEquals("Đã sở hữu", summary.options().get(0).sourceLabel());
    }

    // ────────────────── 2. Tie-breaker, tính tiền thực tế & điều kiện ──────────────────

    @Test
    @DisplayName("Hòa tiền tiết kiệm: ưu tiên hết hạn sớm hơn; cùng hạn -> mã tăng dần ổn định")
    void s07_tieBreaker_earlierExpiryThenCode() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        Voucher later = createVoucher("AAA_LATER", "AMOUNT", 1_000_000, null, null, 5,
                VoucherVisibility.PUBLIC, now.minusDays(1), now.plusDays(10), null, null);
        Voucher soonerB = createVoucher("BBB_SOON", "AMOUNT", 1_000_000, null, null, 5,
                VoucherVisibility.PUBLIC, now.minusDays(1), now.plusDays(2), null, null);
        Voucher soonerA = createVoucher("AAA_SOON", "AMOUNT", 1_000_000, null, null, 5,
                VoucherVisibility.PUBLIC, now.minusDays(1), now.plusDays(2), null, null);
        addToCart(buyer, laptop, laptopVariant, 1);

        VoucherService.CheckoutVoucherSummary summary = checkoutSummary(new MockHttpSession(), buyer);
        assertNotNull(summary.activeOption());
        assertEquals(soonerA.getCode(), summary.activeOption().code(),
                "Cùng tiết kiệm 1tr, hết hạn sớm hơn (2 ngày) thắng 10 ngày; cùng hạn 2 ngày thì AAA_SOON < BBB_SOON");
        assertEquals(List.of(soonerA.getCode(), soonerB.getCode(), later.getCode()),
                summary.options().stream().map(VoucherService.VoucherOption::code).toList());
    }

    @Test
    @DisplayName("So sánh theo tiền giảm thực tế sau giá KM DEMO-5A, trần maxDiscountAmount, không vượt tổng tiền")
    void s08_actualDiscountAfterPromotionAndCapAndBrandAndConditions() throws Exception {
        // Promotion giảm laptop từ 20tr xuống 16tr (DEMO-5A)
        running("PERCENT", "20", null, productTarget(laptop));
        // 50% nhưng trần 1.5tr trên 16tr -> giảm thực tế 1.5tr (kém hơn 2tr cố định)
        Voucher pctCapped = createVoucher("PCT50_CAP", "PERCENT", 50, 1_500_000L, null, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        Voucher fixed2m = createVoucher("FIX2M", "AMOUNT", 2_000_000, null, null, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        // Không đủ minOrderValue (25tr > 16tr)
        Voucher highMin = createVoucher("HIGHMIN", "AMOUNT", 5_000_000, null, 25_000_000L, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        // Sai thương hiệu
        Brand otherBrand = new Brand();
        otherBrand.setName("OTHER_" + sfx);
        otherBrand.setActive(true);
        otherBrand = brandRepository.save(otherBrand);
        Voucher wrongBrand = createVoucher("WRONGBRAND", "AMOUNT", 4_000_000, null, null, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), otherBrand.getId(), null);
        // Các voucher sở hữu bị vô hiệu/hết hạn/hết lượt/hết lượt cá nhân
        Voucher expired = createVoucher("EXPIRED", "AMOUNT", 4_000_000, null, null, 5,
                VoucherVisibility.PRIVATE, LocalDateTime.now().minusDays(5), LocalDateTime.now().minusHours(1), null, null);
        Voucher inactive = createVoucher("INACTIVE", "AMOUNT", 4_000_000, null, null, 5,
                VoucherVisibility.PRIVATE, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        inactive.setActive(false);
        voucherRepository.save(inactive);
        Voucher outOfQty = createVoucher("NOQTY", "AMOUNT", 4_000_000, null, null, 0,
                VoucherVisibility.PRIVATE, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        Voucher limitOne = createVoucher("LIMIT1", "AMOUNT", 4_000_000, null, null, 5,
                VoucherVisibility.PRIVATE, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, 1);
        assignOwned(buyer, expired);
        assignOwned(buyer, inactive);
        assignOwned(buyer, outOfQty);
        assignOwned(buyer, limitOne);

        // Tạo 1 đơn đã dùng limitOne
        Order prev = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1,
                "Khach", "1 Le Loi", "0901234567", com.laptopstore.laptopstore.enums.PaymentMethod.COD, limitOne.getCode());
        assertNotNull(prev.getId());

        addToCart(buyer, laptop, laptopVariant, 1);
        VoucherService.CheckoutVoucherSummary summary = checkoutSummary(new MockHttpSession(), buyer);
        money("16000000", summary.subtotal());
        assertNotNull(summary.activeOption());
        assertEquals(fixed2m.getCode(), summary.activeOption().code());
        money("2000000", summary.activeOption().actualDiscount());
        money("14000000", summary.activeOption().finalTotal());

        // Kiểm tra các mã không hợp lệ đều hiện lý do rõ ràng
        Map<String, VoucherService.VoucherOption> byCode = new HashMap<>();
        summary.options().forEach(o -> byCode.put(o.code(), o));
        assertTrue(byCode.get(pctCapped.getCode()).applicable());
        assertFalse(byCode.get(highMin.getCode()).applicable());
        assertTrue(byCode.get(highMin.getCode()).reason().contains("tối thiểu"));
        assertFalse(byCode.get(wrongBrand.getCode()).applicable());
        assertTrue(byCode.get(wrongBrand.getCode()).reason().contains("thương hiệu"));
        assertFalse(byCode.get(expired.getCode()).applicable());
        assertTrue(byCode.get(expired.getCode()).reason().contains("hết hạn"));
        assertFalse(byCode.get(inactive.getCode()).applicable());
        assertFalse(byCode.get(outOfQty.getCode()).applicable());
        assertFalse(byCode.get(limitOne.getCode()).applicable());
        assertTrue(byCode.get(limitOne.getCode()).reason().contains("hết số lượt"));
    }

    // ────────────────── 3. Bảo mật PRIVATE & CLAIM_REQUIRED ──────────────────

    @Test
    @DisplayName("PRIVATE của tài khoản khác và CLAIM_REQUIRED chưa nhận KHÔNG lộ, KHÔNG tự nhận, KHÔNG dùng được")
    void s09_privateOfOtherAndUnclaimedRequired_isolatedEverywhere() throws Exception {
        User other = newUser("other");
        Voucher otherPrivate = createVoucher("OTHERPRIV", "AMOUNT", 5_000_000, null, null, 5,
                VoucherVisibility.PRIVATE, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        assignOwned(other, otherPrivate);

        Voucher claimReq = createVoucher("CLAIMME", "AMOUNT", 3_000_000, null, null, 5,
                VoucherVisibility.CLAIM_REQUIRED, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);

        addToCart(buyer, laptop, laptopVariant, 1);
        MockHttpSession session = new MockHttpSession();

        // 1. Checkout & /api/voucher/options & Header không lộ cả 2 mã
        VoucherService.CheckoutVoucherSummary summary = checkoutSummary(session, buyer);
        assertNull(summary.activeOption());
        assertTrue(summary.options().isEmpty());
        assertFalse(userVoucherRepository.existsByUser_IdAndVoucher_Id(buyer.getId(), claimReq.getId()),
                "Mở Checkout KHÔNG được tự nhận voucher CLAIM_REQUIRED");

        String homeHtml = mockMvc.perform(get("/").with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(homeHtml.contains(otherPrivate.getCode()));
        assertFalse(homeHtml.contains(claimReq.getCode()));

        String optionsJson = mockMvc.perform(get("/api/voucher/options").session(session).with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(optionsJson.contains(otherPrivate.getCode()));
        assertFalse(optionsJson.contains(claimReq.getCode()));

        // 2. Nhập tay trên /api/voucher/check bị từ chối
        JsonNode checkPriv = mapper.readTree(mockMvc.perform(get("/api/voucher/check")
                        .param("code", otherPrivate.getCode()).with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertFalse(checkPriv.get("valid").asBoolean());

        JsonNode checkClaim = mapper.readTree(mockMvc.perform(get("/api/voucher/check")
                        .param("code", claimReq.getCode()).with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertFalse(checkClaim.get("valid").asBoolean());

        // 3. Gửi trực tiếp POST /checkout/place bị Backend từ chối & rollback
        String token = openCheckout(session, buyer);
        Counts before = counts();
        assertRejected(perform(placeCart(session, buyer, address, token)
                .param("voucherCode", otherPrivate.getCode()).param("expectedDiscount", "5000000")), before);
        assertRejected(perform(placeCart(session, buyer, address, token)
                .param("voucherCode", claimReq.getCode()).param("expectedDiscount", "3000000")), before);

        // 4. Khi user thực sự có CLAIM_REQUIRED trong user_voucher -> xuất hiện là Đã sở hữu và dùng được
        assignOwned(buyer, claimReq);
        VoucherService.CheckoutVoucherSummary afterClaim = checkoutSummary(session, buyer);
        assertNotNull(afterClaim.activeOption());
        assertEquals(claimReq.getCode(), afterClaim.activeOption().code());
        assertEquals(VoucherService.VoucherSource.OWNED, afterClaim.activeOption().source());
    }

    // ────────────────── 4. Giữ lựa chọn thủ công & thay đổi giỏ hàng ──────────────────

    @Test
    @DisplayName("Chọn mã khác / Không dùng voucher giữ nguyên khi reload Checkout; không rò sang user hoặc đơn khác")
    void s10_manualPreferenceAndNonePersistedAndScoped() throws Exception {
        Voucher best = createVoucher("BEST2M", "AMOUNT", 2_000_000, null, null, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        Voucher weaker = createVoucher("WEAK500K", "AMOUNT", 500_000, null, null, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        addToCart(buyer, laptop, laptopVariant, 1);

        MockHttpSession session = new MockHttpSession();
        // Lần đầu tự chọn BEST2M
        assertEquals(best.getCode(), checkoutSummary(session, buyer).activeOption().code());

        // Chọn thủ công WEAK500K
        mockMvc.perform(post("/api/voucher/preference").session(session).with(csrf())
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("mode", "MANUAL").param("code", weaker.getCode()))
                .andExpect(status().isOk());

        // Reload /checkout -> vẫn giữ WEAK500K, không bị ghi đè bởi BEST2M
        VoucherService.CheckoutVoucherSummary reloadedManual = checkoutSummary(session, buyer);
        assertEquals("MANUAL", reloadedManual.selectionMode());
        assertEquals(weaker.getCode(), reloadedManual.activeOption().code());

        // Ở luồng Mua ngay cùng session (ngữ cảnh đơn khác) -> vẫn tự chọn BEST2M
        assertEquals("AUTO", buyNowSummary(session, buyer, laptop, laptopVariant).selectionMode());
        assertEquals(best.getCode(), buyNowSummary(session, buyer, laptop, laptopVariant).activeOption().code());

        // Chọn Không dùng voucher
        mockMvc.perform(post("/api/voucher/preference").session(session).with(csrf())
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("mode", "NONE"))
                .andExpect(status().isOk());

        VoucherService.CheckoutVoucherSummary reloadedNone = checkoutSummary(session, buyer);
        assertEquals("NONE", reloadedNone.selectionMode());
        assertNull(reloadedNone.activeOption());

        // Đặt đơn không voucher -> xóa preference -> mở giỏ mới tự chọn lại BEST2M
        String token = openCheckout(session, buyer);
        Order placed = orderOf(perform(placeCart(session, buyer, address, token)));
        assertNull(placed.getVoucher());
        money("0", placed.getDiscount());

        addToCart(buyer, laptop, laptopVariant, 1);
        VoucherService.CheckoutVoucherSummary nextOrder = checkoutSummary(session, buyer);
        assertEquals("AUTO", nextOrder.selectionMode());
        assertEquals(best.getCode(), nextOrder.activeOption().code());
    }

    @Test
    @DisplayName("Giỏ hàng / giá thay đổi sau khi chọn mã: tính lại hoặc cảnh báo nếu mã cũ không còn hợp lệ")
    void s11_cartOrPriceChangedAfterManualSelection_warnsAndRecalculatesOrBlocks() throws Exception {
        Voucher min35m = createVoucher("MIN35M", "AMOUNT", 3_000_000, null, 35_000_000L, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        addToCart(buyer, laptop, laptopVariant, 2); // 40tr >= 35tr
        MockHttpSession session = new MockHttpSession();

        // Chọn thủ công MIN35M khi giỏ 40tr
        mockMvc.perform(post("/api/voucher/preference").session(session).with(csrf())
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("mode", "MANUAL").param("code", min35m.getCode()))
                .andExpect(status().isOk());

        // Giảm số lượng trong giỏ xuống 1 (20tr < 35tr) -> mã cũ hết điều kiện, cảnh báo và KHÔNG tự chọn mã khác
        Long itemId = tx.execute(st -> {
            Cart cart = cartService.getOrCreateCart(buyer);
            CartItem ci = cart.getItems().get(0);
            ci.setQuantity(1);
            ci.recalc();
            cartItemRepository.save(ci);
            return ci.getId();
        });

        VoucherService.CheckoutVoucherSummary afterDrop = checkoutSummary(session, buyer);
        assertNull(afterDrop.activeOption());
        assertNotNull(afterDrop.warningMessage());
        assertTrue(afterDrop.warningMessage().contains(min35m.getCode()));

        // Trường hợp 2: Chọn mã 10% không trần (đang giảm 2tr trên 20tr) rồi tăng giỏ lên 2 máy (40tr -> giảm 4tr)
        Voucher pct10 = createVoucher("PCT10", "PERCENT", 10, null, null, 5,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        mockMvc.perform(post("/api/voucher/preference").session(session).with(csrf())
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("mode", "MANUAL").param("code", pct10.getCode()))
                .andExpect(status().isOk());
        String oldToken = openCheckout(session, buyer);

        tx.executeWithoutResult(st -> {
            CartItem ci = cartItemRepository.findById(itemId).orElseThrow();
            ci.setQuantity(2);
            ci.recalc();
            cartItemRepository.save(ci);
        });

        VoucherService.CheckoutVoucherSummary afterIncrease = checkoutSummary(session, buyer);
        assertNotNull(afterIncrease.activeOption());
        assertEquals(pct10.getCode(), afterIncrease.activeOption().code());
        money("4000000", afterIncrease.activeOption().actualDiscount());
        assertNotNull(afterIncrease.warningMessage());
        assertTrue(afterIncrease.warningMessage().contains("4.000.000 ₫"));

        // Gửi theo snapshot/mức giảm cũ (2.000.000) -> Backend chặn theo DEMO-4F
        Counts before = counts();
        assertRejected(perform(placeCart(session, buyer, address, oldToken)
                .param("voucherCode", pct10.getCode()).param("expectedDiscount", "2000000")), before);
    }

    // ────────────────── 5. Cạnh tranh, Idempotency, Buy Now & Anonymous ──────────────────

    @Test
    @DisplayName("Cạnh tranh: 2 khách cùng đặt voucher còn đúng 1 lượt -> 1 đơn thành công, 1 đơn bị từ chối")
    void s12_concurrency_twoUsersCompeteForLastVoucherUse() throws Exception {
        Voucher lastOne = createVoucher("LAST1", "AMOUNT", 1_000_000, null, null, 1,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);

        User buyer2 = newUser("buyer2");
        Address addr2 = newAddress(buyer2);
        addToCart(buyer, laptop, laptopVariant, 1);
        addToCart(buyer2, laptop, laptopVariant, 1);

        MockHttpSession s1 = new MockHttpSession();
        MockHttpSession s2 = new MockHttpSession();
        String t1 = openCheckout(s1, buyer);
        String t2 = openCheckout(s2, buyer2);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> f1 = pool.submit(() -> {
                ready.countDown();
                go.await(10, TimeUnit.SECONDS);
                return mockMvc.perform(placeCart(s1, buyer, address, t1)
                        .param("voucherCode", lastOne.getCode()).param("expectedDiscount", "1000000")).andReturn();
            });
            Future<MvcResult> f2 = pool.submit(() -> {
                ready.countDown();
                go.await(10, TimeUnit.SECONDS);
                return mockMvc.perform(placeCart(s2, buyer2, addr2, t2)
                        .param("voucherCode", lastOne.getCode()).param("expectedDiscount", "1000000")).andReturn();
            });
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();

            MvcResult r1 = f1.get(30, TimeUnit.SECONDS);
            MvcResult r2 = f2.get(30, TimeUnit.SECONDS);
            boolean p1 = placed(r1);
            boolean p2 = placed(r2);
            assertTrue(p1 ^ p2, "Đúng 1 khách đặt thành công và 1 khách bị từ chối");
            assertEquals(0, voucherRepository.findById(lastOne.getId()).orElseThrow().getQuantity());
            assertEquals(1, voucherUsageRepository.findByVoucher_Id(lastOne.getId()).size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("Mua ngay + voucher tự chọn + gửi lại yêu cầu (idempotency replay) chỉ trừ 1 lượt voucher")
    void s13_buyNowAndIdempotencyReplay_andAnonymousBehavior() throws Exception {
        Voucher pub = createVoucher("BUYNOW2M", "AMOUNT", 2_000_000, null, null, 3,
                VoucherVisibility.PUBLIC, LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), null, null);
        Product noVar = newProduct("NV5C1A", 24_990_000, 0, category, 5);

        MockHttpSession session = new MockHttpSession();
        MvcResult pageRes = mockMvc.perform(get("/checkout/buy-now").session(session)
                        .param("productId", noVar.getId().toString())
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andReturn();

        VoucherService.CheckoutVoucherSummary summary =
                (VoucherService.CheckoutVoucherSummary) pageRes.getModelAndView().getModel().get("voucherSummary");
        assertNotNull(summary.activeOption());
        assertEquals(pub.getCode(), summary.activeOption().code());
        String html = pageRes.getResponse().getContentAsString();
        assertTrue(html.contains(pub.getCode()));
        assertTrue(html.contains("2.000.000 ₫"));
        assertTrue(html.contains("22.990.000 ₫"));

        String key = pageRes.getModelAndView().getModel().get("idempotencyKey").toString();
        String unitPrice = ((BigDecimal) pageRes.getModelAndView().getModel().get("expectedUnitPrice")).toPlainString();

        Order o1 = orderOf(perform(post("/checkout/place").session(session).with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                .param("productId", noVar.getId().toString()).param("quantity", "1").param("addressId", address.getId().toString())
                .param("paymentMethod", "COD").param("expectedUnitPrice", unitPrice).param("idempotencyKey", key)
                .param("voucherCode", pub.getCode()).param("expectedDiscount", "2000000")));
        Order o2 = orderOf(perform(post("/checkout/place").session(session).with(csrf()).with(user(buyer.getUsername()).roles("USER"))
                .param("productId", noVar.getId().toString()).param("quantity", "1").param("addressId", address.getId().toString())
                .param("paymentMethod", "COD").param("expectedUnitPrice", unitPrice).param("idempotencyKey", key)
                .param("voucherCode", pub.getCode()).param("expectedDiscount", "2000000")));

        assertEquals(o1.getId(), o2.getId());
        assertEquals(2, voucherRepository.findById(pub.getId()).orElseThrow().getQuantity());

        // Khách chưa đăng nhập bị chuyển hướng /login ở Checkout và 401 ở /api/voucher/*
        mockMvc.perform(get("/checkout")).andExpect(status().is3xxRedirection());
        mockMvc.perform(get("/api/voucher/options")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/voucher/preference").with(csrf()).param("mode", "NONE"))
                .andExpect(status().isUnauthorized());
    }
}
