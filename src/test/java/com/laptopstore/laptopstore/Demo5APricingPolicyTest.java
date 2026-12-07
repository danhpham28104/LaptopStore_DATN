package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Service.PricingPolicy;
import com.laptopstore.laptopstore.Service.PricingPolicy.Campaign;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.enums.PromotionDiscountType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

import static com.laptopstore.laptopstore.enums.PromotionDiscountType.FIXED_AMOUNT;
import static com.laptopstore.laptopstore.enums.PromotionDiscountType.PERCENT;
import static org.junit.jupiter.api.Assertions.*;

/** [DEMO-5A] Chính sách giá – thuần hàm, không Spring, không DB. */
class Demo5APricingPolicyTest {

    private static final BigDecimal LIST = new BigDecimal("20000000");
    private static final long PRODUCT = 1L, CATEGORY = 9L;

    private static Campaign product(long id, PromotionDiscountType t, String value, int priority) {
        return new Campaign(id, 0, "KM" + id, null, t, new BigDecimal(value), priority, LocalDateTime.MAX, Set.of(PRODUCT), Set.of());
    }

    private static Campaign category(long id, PromotionDiscountType t, String value, int priority) {
        return new Campaign(id, 0, "KM" + id, null, t, new BigDecimal(value), priority, LocalDateTime.MAX, Set.of(), Set.of(CATEGORY));
    }

    private static PriceQuote quote(String regular, Campaign... cs) {
        return PricingPolicy.quote(PRODUCT, CATEGORY, LIST, new BigDecimal(regular), List.of(cs));
    }

    private static void money(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "kỳ vọng " + expected + ", thực tế " + actual);
    }

    @Test
    void p01_noCampaignKeepsRegularPrice() {
        PriceQuote q = quote("19000000");
        money("19000000", q.effectivePrice());
        assertNull(q.promotion());
        assertEquals(PriceQuote.Source.SALE, q.source());
        money("1000000", q.savings());
        money("0", q.promotionDiscount());
    }

    @Test
    void p02_percentIsComputedFromListPriceAndNeverStackedOnSale() {
        // Ví dụ trong đề bài: 20tr, giảm sẵn 5% (19tr), campaign 10% (18tr) -> 18tr, KHÔNG phải 17,1tr
        PriceQuote q = quote("19000000", product(1, PERCENT, "10", 0));
        money("18000000", q.effectivePrice());
        money("1000000", q.promotionDiscount());
        money("2000000", q.savings());
        assertEquals(10, q.savingsPercent());
        assertEquals(PriceQuote.Source.PROMOTION, q.source());
    }

    @Test
    void p03_fixedAmount() {
        money("19500000", quote("20000000", product(1, FIXED_AMOUNT, "500000", 0)).effectivePrice());
    }

    @Test
    void p04_campaignWorseOrEqualToRegularIsIgnored() {
        assertNull(quote("16000000", product(1, PERCENT, "10", 0)).promotion(), "Giá khuyến mãi cao hơn giá thường");
        assertNull(quote("18000000", product(1, PERCENT, "10", 0)).promotion(), "Bằng giá thường cũng không tính là khuyến mãi");
        money("16000000", quote("16000000", product(1, PERCENT, "10", 0)).effectivePrice());
    }

    @Test
    void p05_categoryAndProductCampaignLowestPriceWinsRegardlessOfPriority() {
        PriceQuote q = quote("20000000", product(1, PERCENT, "5", 1000), category(2, PERCENT, "12", 0));
        assertEquals(2L, q.promotion().campaignId());
        money("17600000", q.effectivePrice());
    }

    @Test
    void p06_tieBreaksByPriorityThenLowestIdForEveryInputOrder() {
        List<Campaign> cs = new ArrayList<>(List.of(
                product(7, PERCENT, "10", 5), category(3, FIXED_AMOUNT, "2000000", 1), product(8, PERCENT, "10", 9),
                category(5, PERCENT, "10", 9)));
        for (int i = 0; i < 24; i++) {                      // mọi thứ tự trả về từ DB phải cho cùng kết quả
            Collections.shuffle(cs, new Random(i));
            PriceQuote q = PricingPolicy.quote(PRODUCT, CATEGORY, LIST, LIST, cs);
            assertEquals(5L, q.promotion().campaignId(), "priority cao nhất (9) trước, rồi id nhỏ nhất (5 < 8) – không phải id 3");
        }
    }

    @Test
    void p07_outOfScopeCampaignIsIgnored() {
        Campaign other = new Campaign(1L, 0, "x", null, PERCENT, BigDecimal.TEN, 0, LocalDateTime.MAX, Set.of(99L), Set.of(98L));
        assertNull(quote("20000000", other).promotion());
        assertNull(PricingPolicy.quote(PRODUCT, null, LIST, LIST, List.of(category(1, PERCENT, "10", 0))).promotion(),
                "Sản phẩm không có danh mục");
        assertNull(PricingPolicy.quote(CATEGORY, PRODUCT, LIST, LIST, List.of(product(1, PERCENT, "10", 0))).promotion(),
                "id danh mục trùng id sản phẩm không được nhầm phạm vi");
    }

    @ParameterizedTest
    @CsvSource({
            "PERCENT,      90,       20000000, 2000000",   // đúng trần
            "PERCENT,      90.01,    20000000, ",          // vượt trần
            "FIXED_AMOUNT, 18000000, 20000000, 2000000",
            "FIXED_AMOUNT, 18000001, 20000000, ",
            "FIXED_AMOUNT, 500000,   300000,   ",          // giảm 500k cho chuột 300k: không áp dụng, không âm
            "FIXED_AMOUNT, 300000,   300000,   ",          // giá 0
            "PERCENT,      33.33,    999999,   666699",    // 666699.3333 -> 666699
            "PERCENT,      50,       999999,   500000",    // 499999.5 -> 500000 (HALF_UP)
            "PERCENT,      10,       1,        1"
    })
    void p08_boundsAndRounding(PromotionDiscountType type, String value, String list, String expected) {
        PricingPolicy.Evaluation e = PricingPolicy.evaluate(type, new BigDecimal(value), new BigDecimal(list), new BigDecimal(list));
        if (expected == null) {
            assertEquals(PricingPolicy.Outcome.EXCEEDS_MAX_DISCOUNT, e.outcome());
            assertNull(e.price());
        } else {
            money(expected, e.price());
            assertEquals(0, e.price().scale(), "VND không có phần lẻ");
        }
    }

    @Test
    void p09_ineligibleCampaignDoesNotHideEligibleOne() {
        PriceQuote q = quote("20000000", product(1, FIXED_AMOUNT, "19999999", 99), product(2, PERCENT, "10", 0));
        assertEquals(2L, q.promotion().campaignId());
    }

    @Test
    void p10_regularPriceFormulaOfProductIsUnchanged() {
        Product p = new Product();
        p.setPrice(new BigDecimal("999999"));
        p.setSalePercent(5);
        money("949999.05", p.getFinalPrice());     // hành vi DEMO-1..4F: giữ nguyên, kể cả phần lẻ
    }

    @Test
    void p11_savingsPercentNeverOverstates() {
        PriceQuote q = new PriceQuote(1L, new BigDecimal("100000"), new BigDecimal("100000"), new BigDecimal("90001"),
                new PriceQuote.Applied(1L, 0, "x", null, LocalDateTime.MAX));
        assertEquals(9, q.savingsPercent());
    }
}
