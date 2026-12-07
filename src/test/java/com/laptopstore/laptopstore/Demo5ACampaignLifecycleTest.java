package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Service.PromotionCampaignService.ErrorCode;
import com.laptopstore.laptopstore.Service.PromotionCampaignService.PromotionException;
import com.laptopstore.laptopstore.dto.PromotionRequest;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.PromotionCampaign;
import com.laptopstore.laptopstore.enums.PromotionEffectiveStatus;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** [DEMO-5A] Vòng đời chương trình và ảnh hưởng của nó tới giá. */
class Demo5ACampaignLifecycleTest extends Demo5ASupport {

    private static ErrorCode codeOf(Runnable r) {
        return assertThrows(PromotionException.class, r::run).getCode();
    }

    @Test
    void l01_draftDoesNotAffectPriceUntilActivated() {
        PromotionView d = promotions.create(request("PERCENT", "10", null, 0, null, productTarget(laptop)), "admin");
        assertEquals(PromotionEffectiveStatus.DRAFT, d.effectiveStatus());
        money("20000000", priceOf(laptop));
        PromotionView a = promotions.activate(d.id(), "admin");
        assertEquals(PromotionEffectiveStatus.ACTIVE, a.effectiveStatus());
        money("18000000", priceOf(laptop));
    }

    @Test
    void l02_pauseStopsAndResumeRestarts() {
        PromotionView v = running("PERCENT", "10", null, categoryTarget(category));
        money("18000000", priceOf(laptop));
        assertEquals(PromotionEffectiveStatus.PAUSED, promotions.pause(v.id(), "a").effectiveStatus());
        money("20000000", priceOf(laptop));
        promotions.activate(v.id(), "a");
        money("18000000", priceOf(laptop));
    }

    @Test
    void l03_windowIsStartInclusiveEndExclusive() {
        PromotionView v = running("PERCENT", "10", null, productTarget(laptop));
        PromotionCampaign c = campaign(v.id());
        LocalDateTime start = c.getStartAt(), end = c.getEndAt();
        assertEquals(PromotionEffectiveStatus.SCHEDULED, c.effectiveStatus(start.minusNanos(1000)));
        assertEquals(PromotionEffectiveStatus.ACTIVE, c.effectiveStatus(start));
        assertEquals(PromotionEffectiveStatus.ACTIVE, c.effectiveStatus(end.minusNanos(1000)));
        assertEquals(PromotionEffectiveStatus.EXPIRED, c.effectiveStatus(end));
        // Truy vấn DB phải cùng quy ước với effectiveStatus
        for (LocalDateTime t : List.of(start.minusNanos(1000), start, end.minusNanos(1000), end)) {
            boolean inDb = campaignRepository.findRunning(t).stream().anyMatch(x -> x.getId().equals(v.id()));
            assertEquals(c.effectiveStatus(t) == PromotionEffectiveStatus.ACTIVE, inDb, "tại " + t);
        }
    }

    @Test
    void l04_notStartedAndExpiredDoNotApply() {
        running("PERCENT", "10", null, productTarget(laptop));
        shiftClock(Duration.ofHours(-2));
        money("20000000", priceOf(laptop));
        shiftClock(Duration.ofDays(3));
        money("20000000", priceOf(laptop));
    }

    @Test
    void l05_timesAreVietnamTimeRegardlessOfServerZone() {
        java.util.TimeZone original = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"));
            assertEquals(LocalDateTime.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).getHour(), pricing.now().getHour());
        } finally {
            java.util.TimeZone.setDefault(original);
        }
    }

    @Test
    void l06_activeCampaignMustBePausedBeforeEditing() {
        PromotionView v = running("PERCENT", "10", null, productTarget(laptop));
        assertEquals(ErrorCode.CAMPAIGN_ACTIVE, codeOf(() ->
                promotions.update(v.id(), request("PERCENT", "20", null, 0, v.version(), productTarget(laptop)), "a")));
        money("18000000", priceOf(laptop));
        PromotionView p = promotions.pause(v.id(), "a");
        PromotionView u = promotions.update(v.id(), request("PERCENT", "20", null, 0, p.version(), productTarget(laptop)), "a");
        promotions.activate(v.id(), "a");
        assertTrue(u.version() > p.version());
        money("16000000", priceOf(laptop));
    }

    @Test
    void l07_staleVersionIsRejectedAndChangingOnlyTargetsBumpsVersion() {
        PromotionView v0 = promotions.create(request("PERCENT", "10", null, 0, null, productTarget(laptop)), "a");
        PromotionRequest r = new PromotionRequest(v0.name(), v0.description(), "PERCENT", v0.discountValue(), v0.startAt(), v0.endAt(),
                0, null, List.of(categoryTarget(category)), v0.version());
        PromotionView v1 = promotions.update(v0.id(), r, "a");
        assertTrue(v1.version() > v0.version(), "Chỉ đổi phạm vi cũng phải đổi version (đơn đang đặt dở phải xác nhận lại)");
        assertEquals(ErrorCode.STALE_VERSION, codeOf(() -> promotions.update(v0.id(), r, "b")));
        assertEquals(1, campaign(v0.id()).getTargets().size());
    }

    @Test
    void l08_activationGuards() {
        PromotionView v = promotions.create(request("PERCENT", "10", null, 0, null, productTarget(laptop)), "a");
        shiftClock(Duration.ofDays(3));
        assertEquals(ErrorCode.INVALID_STATE, codeOf(() -> promotions.activate(v.id(), "a")), "hết hạn");
        shiftClock(Duration.ZERO);
        Product gone = newProduct("GONE", 1_000_000, 0, null, 1);
        PromotionView g = promotions.create(request("PERCENT", "10", null, 0, null, productTarget(gone)), "a");
        productRepository.deleteById(gone.getId());
        assertEquals(ErrorCode.INVALID_STATE, codeOf(() -> promotions.activate(g.id(), "a")), "sản phẩm đã xóa");
        assertEquals(ErrorCode.INVALID_STATE, codeOf(() -> promotions.pause(v.id(), "a")), "nháp không tạm dừng");
        assertEquals(ErrorCode.NOT_FOUND, codeOf(() -> promotions.activate(-1L, "a")));
        assertEquals(promotions.activate(v.id(), "a").version(), promotions.activate(v.id(), "a").version(), "kích hoạt lặp = no-op");
    }

    @Test
    void l09_overlappingCampaignsCustomerGetsLowestPrice() {
        PromotionView cat = running("PERCENT", "5", null, categoryTarget(category));
        PromotionView prod = running("FIXED_AMOUNT", "3000000", null, productTarget(laptop));
        money("17000000", priceOf(laptop));
        Product sibling = newProduct("SIB", 10_000_000, 0, category, 5);
        money("9500000", priceOf(sibling));
        promotions.pause(prod.id(), "a");
        money("19000000", priceOf(laptop));
        List<PromotionView.Conflict> cs = promotions.conflicts(cat.id());
        assertEquals(1, cs.size());
        assertEquals(prod.id(), cs.get(0).campaignId());
        assertEquals(1, cs.get(0).sharedProducts());
        PromotionView.Sample s = cs.get(0).samples().get(0);
        money("19000000", s.thisPrice());
        money("17000000", s.otherPrice());
        assertEquals(prod.id(), s.winnerCampaignId());
    }

    @Test
    void l10_noConflictWhenTimesOnlyTouchOrScopesDiffer() {
        PromotionView a = promotions.create(request("PERCENT", "5", null, 0, null, productTarget(laptop)), "x");
        PromotionRequest later = new PromotionRequest("Sau " + sfx, null, "PERCENT", BigDecimal.TEN, a.endAt(), a.endAt().plusDays(1),
                0, null, List.of(productTarget(laptop)), null);
        promotions.create(later, "x");
        promotions.create(request("PERCENT", "5", null, 0, null, productTarget(newProduct("OTH", 1_000_000, 0, null, 1))), "x");
        assertTrue(promotions.conflicts(a.id()).isEmpty());
    }

    @Test
    void l11_previewExplainsWhyAProductGetsNoDiscount() {
        newProduct("MOUSE", 300_000, 0, category, 5);           // giảm 500k > 90% giá
        newProduct("SALE", 20_000_000, 50, category, 5);         // giá thường 10tr đã rẻ hơn
        PromotionView v = promotions.create(request("FIXED_AMOUNT", "500000", null, 0, null, categoryTarget(category)), "a");
        PromotionView.Preview p = promotions.preview(v.id());
        assertEquals(3, p.totalProducts());
        assertEquals(1, p.applicableProducts());
        assertEquals(List.of("APPLICABLE", "EXCEEDS_MAX_DISCOUNT", "NOT_BETTER_THAN_REGULAR"),
                p.rows().stream().map(PromotionView.Preview.Row::outcome).toList());
    }

    @Test
    void l12_exhaustedCampaignStopsAndLimitCannotDropBelowUsed() {
        PromotionView v = running("PERCENT", "10", 1, productTarget(laptop));
        tx.executeWithoutResult(s -> assertEquals(1, campaignRepository.claimUse(v.id(), campaign(v.id()).getVersion(), pricing.now())));
        money("20000000", priceOf(laptop));
        assertEquals(PromotionEffectiveStatus.EXHAUSTED, promotions.get(v.id()).effectiveStatus());
        tx.executeWithoutResult(s -> assertEquals(0, campaignRepository.claimUse(v.id(), campaign(v.id()).getVersion(), pricing.now())));
        promotions.pause(v.id(), "a");
        assertEquals(ErrorCode.INVALID_STATE, codeOf(() -> promotions.activate(v.id(), "a")));
        tx.executeWithoutResult(s -> assertEquals(0, campaignRepository.claimUse(v.id(), campaign(v.id()).getVersion(), pricing.now())));
        PromotionView p = promotions.get(v.id());
        PromotionView u = promotions.update(v.id(), request("PERCENT", "10", 5, 0, p.version(), productTarget(laptop)), "a");
        assertEquals(1, u.usedCount(), "Sửa chương trình không đặt lại số lượt");
        assertEquals(4, u.remainingUses());
    }

    @Test
    void l13_savingACampaignNeverOverwritesUsageCountedMeanwhile() {
        PromotionView v = running("PERCENT", "10", null, productTarget(laptop));
        tx.executeWithoutResult(s -> {
            PromotionCampaign stale = campaign(v.id());                 // Admin đang mở, đọc usedCount = 0
            assertEquals(1, campaignRepository.claimUse(v.id(), stale.getVersion(), pricing.now()));
            stale.setPriority(7);
            campaignRepository.saveAndFlush(stale);
        });
        assertEquals(1, used(v));
        assertEquals(7, campaign(v.id()).getPriority());
    }

    @Test
    void l14_productMovedToAnotherCategoryFollowsCurrentCategory() {
        running("PERCENT", "10", null, categoryTarget(category));
        laptop.setCategory(newCategory("NEW"));
        productRepository.save(laptop);
        money("20000000", priceOf(laptop));
    }
}
