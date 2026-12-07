package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.dto.SalesSummaryDto;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/** [DEMO-5A] Khuyến mãi trong giỏ, Checkout, Mua ngay, voucher, hoàn tiền và báo cáo – qua HTTP thật (Security, CSRF, OSIV). */
class Demo5ACheckoutPromotionTest extends Demo5ASupport {

    @Autowired private ReturnRequestService returnRequestService;
    @Autowired private SalesMetricsService salesMetrics;
    @Autowired private OrderPlacementService placement;

    private JsonNode voucherPreview(User u, Voucher v, Product p) throws Exception {
        var req = get("/api/voucher/check").with(user(u.getUsername()).roles("USER")).param("code", v.getCode());
        if (p != null) req = req.param("productId", p.getId().toString());
        return new ObjectMapper().readTree(mockMvc.perform(req).andReturn().getResponse().getContentAsString());
    }

    // ───────────── giá ─────────────

    @Test
    void k01_cartCheckoutUsesPromotionPriceAndRecordsHowItWasFormed() throws Exception {
        laptop.setSalePercent(5);
        productRepository.save(laptop);
        PromotionView v = running("PERCENT", "10", 100, productTarget(laptop));
        addToCart(buyer, laptop, laptopVariant, 2);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Order o = orderOf(perform(placeCart(s, buyer, address, token)));

        money("36000000", o.getTotalAmount());
        OrderItem i = onlyItem(o);
        money("18000000", i.getPrice());
        money("20000000", i.getListUnitPrice());
        money("19000000", i.getRegularUnitPrice());
        assertEquals(v.id(), i.getPromotionId());
        assertNull(i.getUnitCost(), "Giá vốn vẫn chỉ chốt khi xuất kho");
        money("36000000", paymentRepository.findAll().stream().filter(p -> p.getOrder().getId().equals(o.getId())).findFirst().orElseThrow().getAmount());
        assertEquals(1, used(v), "Một đơn = một lượt dù mua 2 máy");
        PromotionUsage u = usageRepository.findByOrderId(o.getId()).get(0);
        assertEquals(2, u.getUnits());
        money("2000000", u.getDiscountAmount());
    }

    @Test
    void k02_buyNowUsesPromotionPrice() throws Exception {
        PromotionView v = running("FIXED_AMOUNT", "500000", null, categoryTarget(category));
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        money("19500000", new BigDecimal(page.unitPrice()));
        Order o = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)));
        money("19500000", o.getTotalAmount());
        assertEquals(1, used(v));
    }

    @Test
    void k03_withoutCampaignNothingChangesAndNoUsageIsWritten() throws Exception {
        long usages = usageRepository.count();
        Order o = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, openBuyNow(buyer, laptop, laptopVariant))));
        money("20000000", o.getTotalAmount());
        OrderItem i = onlyItem(o);
        assertNull(i.getPromotionId());
        money("20000000", i.getListUnitPrice());
        assertEquals(usages, usageRepository.count());
    }

    @Test
    void k04_campaignWorseThanSaleCostsNoUse() throws Exception {
        laptop.setSalePercent(30);
        productRepository.save(laptop);
        PromotionView v = running("PERCENT", "10", 1, productTarget(laptop));
        Order o = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, openBuyNow(buyer, laptop, laptopVariant))));
        money("14000000", o.getTotalAmount());
        assertEquals(0, used(v));
    }

    @Test
    void k05_twoCampaignsInOneOrderEachCostOneUse() throws Exception {
        Product b = newProduct("B", 10_000_000, 0, null, 5), c = newProduct("C", 5_000_000, 0, category, 5);
        PromotionView cat = running("PERCENT", "10", null, categoryTarget(category)), prod = running("PERCENT", "20", null, productTarget(b));
        addToCart(buyer, laptop, laptopVariant, 1);
        addToCart(buyer, b, null, 1);
        addToCart(buyer, c, null, 1);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Order o = orderOf(perform(placeCart(s, buyer, address, token)));
        money("30500000", o.getTotalAmount());       // 18tr + 8tr + 4,5tr
        assertEquals(1, used(cat));
        assertEquals(1, used(prod));
        assertEquals(2, usageRepository.findByOrderId(o.getId()).size());
    }

    // ───────────── voucher ─────────────

    @Test
    void k06_voucherAppliesAfterPromotionAndPreviewMatchesOrder() throws Exception {
        running("PERCENT", "10", null, productTarget(laptop));
        Voucher v = newVoucher("PERCENT", 10, null, 5);
        addToCart(buyer, laptop, laptopVariant, 1);
        JsonNode preview = voucherPreview(buyer, v, null);
        money("18000000", preview.get("subtotal").decimalValue());
        money("1800000", preview.get("discount").decimalValue());
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Order o = orderOf(perform(placeCart(s, buyer, address, token).param("voucherCode", v.getCode())
                .param("expectedDiscount", preview.get("discount").asText())));
        money("16200000", o.getTotalAmount());
        money("1800000", o.getDiscount());
        assertEquals(4, voucherRepository.findById(v.getId()).orElseThrow().getQuantity());
    }

    @Test
    void k07_voucherMinimumIsCheckedAgainstPromotionPriceOnBothFlows() throws Exception {
        running("PERCENT", "10", null, productTarget(laptop));
        Voucher v = newVoucher("FIXED", 500_000, 19_000_000L, 5);
        assertFalse(voucherPreview(buyer, v, laptop).get("valid").asBoolean(), "18tr < tối thiểu 19tr");
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        Counts before = counts();
        assertRejected(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)
                .param("voucherCode", v.getCode()).param("expectedDiscount", "500000")), before);
        assertEquals(5, voucherRepository.findById(v.getId()).orElseThrow().getQuantity());
    }

    @Test
    void k08_voucherFailureRollsBackPromotionUse() throws Exception {
        PromotionView km = running("PERCENT", "10", 1, productTarget(laptop));
        Voucher v = newVoucher("FIXED", 500_000, null, 5);
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        Counts before = counts();
        // Mức giảm khách thấy (400k) khác mức thật (500k): lỗi xảy ra SAU khi đã ghi lượt khuyến mãi và trừ lượt voucher
        assertRejected(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)
                .param("voucherCode", v.getCode()).param("expectedDiscount", "400000")), before);
        assertEquals(0, used(km));
        assertEquals(5, voucherRepository.findById(v.getId()).orElseThrow().getQuantity());
        assertEquals(0, reserved(laptopVariant));
        money("18000000", priceOf(laptop));
        orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, openBuyNow(buyer, laptop, laptopVariant))));
        assertEquals(1, used(km));
    }

    // ───────────── giá đổi khi đang mua ─────────────

    @Test
    void k09_campaignPausedAfterCheckoutPageRequiresReconfirmation() throws Exception {
        PromotionView km = running("PERCENT", "10", null, productTarget(laptop));
        addToCart(buyer, laptop, laptopVariant, 1);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        promotions.pause(km.id(), "a");
        Counts before = counts();
        assertRejected(perform(placeCart(s, buyer, address, token)), before);
        assertRejected(perform(placeCart(s, buyer, address, token).param("confirmPriceChange", "true")), before);   // không lách được bằng cờ
        assertEquals(0, used(km));
        Order o = orderOf(perform(placeCart(s, buyer, address, openCheckout(s, buyer))));
        money("20000000", o.getTotalAmount());
    }

    @Test
    void k10_campaignStartedOrExpiredWhileOnPageRequiresReconfirmation() throws Exception {
        addToCart(buyer, laptop, laptopVariant, 1);
        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        running("PERCENT", "10", null, productTarget(laptop));
        Counts before = counts();
        assertRejected(perform(placeCart(s, buyer, address, token)), before);       // kể cả khi giá mới rẻ hơn
        token = openCheckout(s, buyer);
        shiftClock(Duration.ofDays(3));
        assertRejected(perform(placeCart(s, buyer, address, token)), before);
    }

    @Test
    void k11_buyNowPriceChangedRequiresReconfirmationEvenWithConfirmFlag() throws Exception {
        PromotionView km = running("PERCENT", "10", null, productTarget(laptop));
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        promotions.pause(km.id(), "a");
        Counts before = counts();
        MvcResult r = perform(placeBuyNow(buyer, address, laptop, laptopVariant, page));
        assertRejected(r, before);
        assertTrue(r.getResponse().getRedirectedUrl().startsWith("/checkout/buy-now"));
        assertRejected(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page).param("confirmPriceChange", "true")), before);
    }

    @Test
    void k12_switchingCampaignWithSamePriceDoesNotBotherTheCustomer() throws Exception {
        PromotionView a = running("PERCENT", "10", null, productTarget(laptop));
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        promotions.pause(a.id(), "x");
        PromotionView b = running("FIXED_AMOUNT", "2000000", null, productTarget(laptop));
        Order o = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)));
        assertEquals(b.id(), onlyItem(o).getPromotionId());
        assertEquals(0, used(a));
        assertEquals(1, used(b));
    }

    @Test
    void k13_clientCannotChooseItsOwnPrice() throws Exception {
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        Counts before = counts();
        for (String forged : List.of("1", "0", "19999999.99")) {
            assertRejected(perform(placeBuyNow(buyer, address, laptop, laptopVariant, new BuyNowPage(page.key(), forged))
                    .param("confirmPriceChange", "true")), before);
        }
    }

    @Test
    void k14_hiddenProductIsNotSoldEvenIfPromoted() throws Exception {
        running("PERCENT", "10", null, productTarget(laptop));
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        Product p = productRepository.findById(laptop.getId()).orElseThrow();
        p.setActive(false);
        productRepository.save(p);
        Counts before = counts();
        assertRejected(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)), before);
    }

    // ───────────── chống trùng và thử lại ─────────────

    @Test
    void k15_buyNowReplayReturnsSameOrderWithoutSecondUseEvenAfterCampaignEnds() throws Exception {
        PromotionView km = running("PERCENT", "10", null, productTarget(laptop));
        BuyNowPage page = openBuyNow(buyer, laptop, laptopVariant);
        Order first = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page)));
        Counts after = counts();
        shiftClock(java.time.Duration.ofDays(3)); // [hardening R4] trước đây test KHÔNG hề kết thúc chương trình như tên gọi
        money("20000000", priceOf(laptop));
        assertEquals(first.getId(), orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, page))).getId());
        assertEquals(after, counts());
        assertEquals(1, used(km));
    }

    @Test
    void k16_orderCodeRetryCountsOneUse() {
        PromotionView km = running("PERCENT", "10", 5, productTarget(laptop));
        Order existing = orderService.createOrderInstant(buyer, laptop, laptopVariant, 1, "A", "B", "0901234567", PaymentMethod.COD, null);
        assertEquals(1, used(km));
        java.util.Iterator<String> codes = List.of(existing.getOrderCode(), existing.getOrderCode(), freshCode(existing.getOrderCode())).iterator();
        Order o = placement.executeWithOrderCodeRetry(code -> orderService.createOrderInstant(buyer, laptop, laptopVariant, 1,
                "A", "B", "0901234567", PaymentMethod.COD, null, code), codes::next);
        assertNotEquals(existing.getId(), o.getId());
        assertEquals(2, used(km), "Hai lần trùng mã đã rollback, chỉ lần thành công tính lượt");
        assertEquals(1, usageRepository.findByOrderId(o.getId()).size());
        assertEquals(2, reserved(laptopVariant));
    }

    private String freshCode(String like) {
        for (int n = 1000; n < 10000; n++) {
            String c = like.substring(0, like.length() - 4) + n;
            if (orderRepository.findByOrderCode(c).isEmpty()) return c;
        }
        throw new IllegalStateException();
    }

    @Test
    void k17_outOfStockDoesNotConsumeUse() throws Exception {
        Product p = newProduct("ONE", 1_000_000, 0, null, 1);
        PromotionView km = running("PERCENT", "10", 5, productTarget(p));
        BuyNowPage late = openBuyNow(buyer, p, null);
        User other = newUser("o");
        orderOf(perform(placeBuyNow(other, newAddress(other), p, null, openBuyNow(other, p, null))));
        Counts before = counts();
        assertRejected(perform(placeBuyNow(buyer, address, p, null, late)), before);
        assertEquals(1, used(km));
    }

    // ───────────── lịch sử và tài chính ─────────────

    private Order placedWithPromotion(PromotionView km) throws Exception {
        Order o = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, openBuyNow(buyer, laptop, laptopVariant))));
        assertEquals(km.id(), onlyItem(o).getPromotionId());
        return o;
    }

    private void advance(Order o, OrderStatus... path) {
        for (OrderStatus s : path) orderService.updateOrderStatus(o.getId(), s, "Admin", null);
    }

    @Test
    void k18_laterCampaignChangesNeverTouchExistingOrders() throws Exception {
        PromotionView km = running("PERCENT", "10", null, productTarget(laptop));
        Order o = placedWithPromotion(km);
        PromotionView p = promotions.pause(km.id(), "a");
        promotions.update(km.id(), request("PERCENT", "50", null, 0, p.version(), productTarget(laptop)), "a");
        promotions.activate(km.id(), "a");
        Product pr = productRepository.findById(laptop.getId()).orElseThrow();
        pr.setPrice(new BigDecimal("99000000"));
        productRepository.save(pr);
        advance(o, OrderStatus.DA_XAC_NHAN);
        OrderItem i = onlyItem(o);
        money("18000000", i.getPrice());
        money("20000000", i.getListUnitPrice());
        money("12000000", i.getUnitCost());
        money("18000000", orderRepository.findById(o.getId()).orElseThrow().getTotalAmount());
    }

    @Test
    void k19_cancelAndReturnRefundTheAmountActuallyPaidAndDoNotRestoreUses() throws Exception {
        PromotionView km = running("PERCENT", "10", 10, productTarget(laptop));
        Order cancelled = placedWithPromotion(km), returned = placedWithPromotion(km);
        promotions.pause(km.id(), "a");

        advance(cancelled, OrderStatus.DA_XAC_NHAN, OrderStatus.DA_HUY);
        money("18000000", orderRepository.findById(cancelled.getId()).orElseThrow().getTotalAmount());

        advance(returned, OrderStatus.DA_XAC_NHAN, OrderStatus.CHUAN_BI_HANG, OrderStatus.DANG_GIAO_HANG, OrderStatus.DA_GIAO_HANG);
        ReturnRequest rr = returnRequestService.createReturnRequest(returned.getId(), buyer.getId(), "Lỗi màn hình");
        money("18000000", rr.getRefundAmount());
        returnRequestService.approveReturnRequest(rr.getId(), "ok");
        returnRequestService.markRefunded(rr.getId(), "ok", "Admin");
        Payment pay = paymentRepository.findAll().stream().filter(x -> x.getOrder().getId().equals(returned.getId())).findFirst().orElseThrow();
        assertEquals(PaymentStatus.REFUNDED, pay.getStatus());
        money("18000000", pay.getAmount());

        assertEquals(2, used(km), "Chính sách mặc định: hủy/hoàn KHÔNG trả lượt (DECISION REQUIRED – tài liệu 25)");
        assertEquals(50, variantRepository.findById(laptopVariant.getId()).orElseThrow().getStock());
        assertEquals(0, reserved(laptopVariant));
    }

    @Test
    void k20_deletingACancelledPromotedOrderStillWorks() throws Exception {
        PromotionView km = running("PERCENT", "10", null, productTarget(laptop));
        Order o = placedWithPromotion(km);
        advance(o, OrderStatus.DA_HUY);
        orderService.deleteOrderSafely(o.getId());
        assertTrue(orderRepository.findById(o.getId()).isEmpty());
        assertEquals(1, usageRepository.findByOrderId(o.getId()).size(), "Sổ lượt dùng được giữ lại");
    }

    @Test
    void k21_dashboardCountsPromotionOnceAndMarginStaysConsistent() throws Exception {
        LocalDate today = LocalDate.now();
        SalesSummaryDto a = salesMetrics.summarize(today, today);
        running("PERCENT", "10", null, productTarget(laptop));
        Voucher v = newVoucher("FIXED", 500_000, null, 5);
        Order o = orderOf(perform(placeBuyNow(buyer, address, laptop, laptopVariant, openBuyNow(buyer, laptop, laptopVariant))
                .param("voucherCode", v.getCode()).param("expectedDiscount", "500000")));
        advance(o, OrderStatus.DA_XAC_NHAN);
        SalesSummaryDto b = salesMetrics.summarize(today, today);

        money("18000000", b.getGrossSales().subtract(a.getGrossSales()));            // đã là giá khuyến mãi
        money("500000", b.getTotalDiscount().subtract(a.getTotalDiscount()));          // chỉ voucher, không cộng khuyến mãi lần hai
        money("17500000", b.getNetRevenue().subtract(a.getNetRevenue()));
        SalesSummaryDto.ProductSales row = b.getProducts().stream().filter(x -> laptop.getId().equals(x.getProductId())).findFirst().orElseThrow();
        money("17500000", row.getNetRevenue());
        money("12000000", row.getCogs());
        money("5500000", row.getGrossProfit());
        assertEquals("EXACT", row.getCostStatus().name());
    }

    @Test
    void k22_cartShowsPromotionPriceAndAnnouncesWhenItEnds() throws Exception {
        PromotionView km = running("PERCENT", "10", null, productTarget(laptop));
        addToCart(buyer, laptop, laptopVariant, 1);
        Cart c = cartRepository.findByUser_Id(buyer.getId()).orElseThrow();
        money("18000000", cartItemRepository.findByCart_Id(c.getId()).get(0).getUnitPriceAtAdd());
        promotions.pause(km.id(), "a");
        MvcResult r = perform(get("/cart").with(user(buyer.getUsername()).roles("USER")));
        assertEquals(200, r.getResponse().getStatus());
        assertNotNull(r.getModelAndView().getModel().get("priceChanges"));
        money("20000000", cartItemRepository.findByCart_Id(c.getId()).get(0).getUnitPriceAtAdd());
    }
}
