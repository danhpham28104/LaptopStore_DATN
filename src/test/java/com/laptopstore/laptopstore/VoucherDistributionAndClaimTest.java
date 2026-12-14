package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.UserVoucherRepository;
import com.laptopstore.laptopstore.Service.VoucherWalletService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.VoucherVisibility;
import com.laptopstore.laptopstore.support.Demo5CSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Kiểm thử xuyên suốt giao diện/API Admin phát voucher vào ví, khách nhận voucher CLAIM_REQUIRED,
 * bảo vệ phân quyền & CSRF, chống lộ PRIVATE, nhận đồng thời, và tích hợp Smart Voucher + Checkout COD/OTP/Idempotency/Hủy đơn.
 */
class VoucherDistributionAndClaimTest extends Demo5CSupport {

    @Autowired private UserVoucherRepository userVoucherRepository;
    @Autowired private VoucherWalletService walletService;
    @Autowired private ObjectMapper mapper;

    private final Map<Long, Boolean> savedActiveFlags = new HashMap<>();
    private final List<Long> createdVoucherIds = new ArrayList<>();
    private User otherBuyer;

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
        otherBuyer = newUser("other_buyer");
        newAddress(otherBuyer);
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
            String prefix, String type, long value, Long maxDiscount,
            Long minOrder, int qty, VoucherVisibility visibility,
            LocalDateTime start, LocalDateTime end, boolean active, Integer perUserLimit
    ) {
        Voucher v = new Voucher();
        v.setCode(prefix + "_" + sfx);
        v.setDescription("Ưu đãi " + prefix);
        v.setDiscountType(type);
        v.setDiscountValue(BigDecimal.valueOf(value));
        v.setMaxDiscountAmount(maxDiscount == null ? null : BigDecimal.valueOf(maxDiscount));
        v.setMinOrderValue(minOrder == null ? null : BigDecimal.valueOf(minOrder));
        v.setQuantity(qty);
        v.setActive(active);
        v.setVisibility(visibility == null ? null : visibility.name());
        v.setStartDate(start);
        v.setEndDate(end);
        v.setUsageLimitPerUser(perUserLimit);
        v = voucherRepository.save(v);
        createdVoucherIds.add(v.getId());
        return v;
    }

    // ───────────────────────── A: Admin phát PRIVATE cho A; B không thấy & không dùng được ─────────────────────────

    @Test
    @DisplayName("A. Admin phát PRIVATE cho tài khoản A -> A thấy trong ví & dùng được tại Checkout; B không thấy, không nhận, không dùng được")
    void a_adminDistributesPrivate_onlyOwnerCanSeeAndUse() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        Voucher priv = createVoucher("PRIV2M", "AMOUNT", 2_000_000, null, 5_000_000L, 10,
                VoucherVisibility.PRIVATE, now.minusDays(1), now.plusDays(7), true, 2);
        long usageBefore = voucherUsageRepository.countByVoucher_Id(priv.getId());

        // Admin phát mã PRIVATE cho buyer (A), kèm thử gửi 1 ID không tồn tại để kiểm tra đếm thất bại
        String payload = mapper.writeValueAsString(Map.of("userIds", List.of(buyer.getId(), 999_999_999L)));
        MvcResult distRes = mockMvc.perform(post("/admin/api/vouchers/" + priv.getId() + "/distribute")
                        .with(user("admin_dist").roles("ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.newlyAssignedCount").value(1))
                .andExpect(jsonPath("$.alreadyOwnedCount").value(0))
                .andExpect(jsonPath("$.failedCount").value(1))
                .andReturn();
        JsonNode distJson = mapper.readTree(distRes.getResponse().getContentAsString());
        assertEquals(1, distJson.path("recipients").size());
        assertEquals(buyer.getUsername(), distJson.path("recipients").get(0).path("username").asText());
        assertFalse(distJson.path("recipients").get(0).path("assignedAt").asText().isBlank());

        // Bất biến: phát vào ví KHÔNG giảm voucher.quantity và KHÔNG ghi voucher_usage
        assertEquals(10, voucherRepository.findById(priv.getId()).orElseThrow().getQuantity());
        assertEquals(usageBefore, voucherUsageRepository.countByVoucher_Id(priv.getId()));
        assertEquals(1, userVoucherRepository.countByVoucher_Id(priv.getId()));

        // A thấy mã PRIVATE trong /vouchers và /vouchers/api/center
        mockMvc.perform(get("/vouchers").with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(priv.getCode())));

        // A thấy và tự chọn được tại Checkout (Cart)
        addToCart(buyer, laptop, laptopVariant, 1);
        mockMvc.perform(get("/api/voucher/options").with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeOption.code").value(priv.getCode()))
                .andExpect(jsonPath("$.activeOption.source").value("OWNED"))
                .andExpect(jsonPath("$.activeOption.sourceLabel").value("Đã sở hữu"))
                .andExpect(jsonPath("$.activeOption.actualDiscount").value(2_000_000));

        // B (otherBuyer) và khách ẩn danh KHÔNG thấy mã PRIVATE trên /vouchers, kể cả khi tìm trực tiếp ?q=code
        mockMvc.perform(get("/vouchers").with(user(otherBuyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(priv.getCode()))));
        mockMvc.perform(get("/vouchers/api/center").param("q", priv.getCode()).with(user(otherBuyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myVouchers").isEmpty())
                .andExpect(jsonPath("$.claimableVouchers").isEmpty())
                .andExpect(jsonPath("$.publicVouchers").isEmpty());
        mockMvc.perform(get("/vouchers"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(priv.getCode()))));
        mockMvc.perform(get("/vouchers/api/center").param("q", priv.getCode()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.myVouchers").isEmpty())
                .andExpect(jsonPath("$.claimableVouchers").isEmpty())
                .andExpect(jsonPath("$.publicVouchers").isEmpty());

        // B cố gọi POST /vouchers/{id}/claim cho mã PRIVATE -> 404 cùng thông điệp chung như ID không tồn tại
        MvcResult claimPriv = mockMvc.perform(post("/vouchers/" + priv.getId() + "/claim")
                        .with(user(otherBuyer.getUsername()).roles("USER"))
                        .with(csrf()))
                .andExpect(status().isNotFound())
                .andReturn();
        MvcResult claimMissing = mockMvc.perform(post("/vouchers/999999999/claim")
                        .with(user(otherBuyer.getUsername()).roles("USER"))
                        .with(csrf()))
                .andExpect(status().isNotFound())
                .andReturn();
        assertEquals(
                mapper.readTree(claimMissing.getResponse().getContentAsString()).path("message").asText(),
                mapper.readTree(claimPriv.getResponse().getContentAsString()).path("message").asText(),
                "Không được lộ sự tồn tại của mã PRIVATE qua thông điệp lỗi"
        );

        // B không thấy trong Checkout và bị chặn khi nhập mã thủ công
        addToCart(otherBuyer, laptop, laptopVariant, 1);
        mockMvc.perform(get("/api/voucher/options").with(user(otherBuyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(priv.getCode()))));
        mockMvc.perform(get("/api/voucher/check").param("code", priv.getCode())
                        .with(user(otherBuyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false));
    }

    // ───────────────────────── B: CLAIM_REQUIRED chưa nhận -> không dùng -> Nhận mã -> Checkout xét ─────────────────────────

    @Test
    @DisplayName("B. CLAIM_REQUIRED chưa nhận không dùng được; bấm Nhận mã tạo đúng 1 user_voucher; bỏ qua userId giả mạo từ client")
    void b_claimRequiredFlow_andIdentityBinding() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        Voucher claimable = createVoucher("CLAIM15", "PERCENT", 15, 2_500_000L, 5_000_000L, 20,
                VoucherVisibility.CLAIM_REQUIRED, now.minusDays(1), now.plusDays(7), true, 1);
        addToCart(buyer, laptop, laptopVariant, 1);

        // Chưa đăng nhập: /vouchers hiển thị nút Đăng nhập để nhận; gọi POST /claim -> 401
        mockMvc.perform(get("/vouchers"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(claimable.getCode())))
                .andExpect(content().string(containsString("Đăng nhập để nhận mã")));
        mockMvc.perform(post("/vouchers/" + claimable.getId() + "/claim").with(csrf()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.claimed").value(false));

        // Chưa nhận: không có trong Checkout & nhập tay bị từ chối
        mockMvc.perform(get("/api/voucher/options").with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString(claimable.getCode()))));
        mockMvc.perform(get("/api/voucher/check").param("code", claimable.getCode())
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false));

        // Bấm Nhận mã (thử gửi kèm tham số userId giả mạo trỏ sang otherBuyer -> Backend PHẢI bỏ qua và gán cho buyer)
        mockMvc.perform(post("/vouchers/" + claimable.getId() + "/claim")
                        .param("userId", String.valueOf(otherBuyer.getId()))
                        .with(user(buyer.getUsername()).roles("USER"))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.claimed").value(true))
                .andExpect(jsonPath("$.newlyClaimed").value(true))
                .andExpect(jsonPath("$.status").value("CLAIMED"));

        assertTrue(userVoucherRepository.existsByUser_IdAndVoucher_Id(buyer.getId(), claimable.getId()));
        assertFalse(userVoucherRepository.existsByUser_IdAndVoucher_Id(otherBuyer.getId(), claimable.getId()));
        assertEquals(1, userVoucherRepository.countByVoucher_Id(claimable.getId()));
        assertEquals(20, voucherRepository.findById(claimable.getId()).orElseThrow().getQuantity());
        assertEquals(0, voucherUsageRepository.countByVoucher_Id(claimable.getId()));

        // Sau khi nhận: F5 /vouchers hiển thị "Đã nhận" và nằm trong "Voucher của tôi"
        mockMvc.perform(get("/vouchers").with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Đã nhận")));

        // Checkout tự chọn đúng mã CLAIM_REQUIRED vừa nhận (15% của 20M = 3M -> trần 2.500.000)
        mockMvc.perform(get("/api/voucher/options").with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectionMode").value("AUTO"))
                .andExpect(jsonPath("$.activeOption.code").value(claimable.getCode()))
                .andExpect(jsonPath("$.activeOption.source").value("OWNED"))
                .andExpect(jsonPath("$.activeOption.actualDiscount").value(2_500_000));
    }

    // ───────────────────────── C: Nhận lại & Nhận/Phát đồng thời không trùng ─────────────────────────

    @Test
    @DisplayName("C. Nhận lại, nhận đồng thời 2 luồng và phát đồng thời -> duy nhất 1 user_voucher, không trừ quantity")
    void c_repeatAndConcurrentClaimAndDistribute_noDuplicates() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        Voucher claimable = createVoucher("CONC_CLAIM", "AMOUNT", 1_000_000, null, 5_000_000L, 15,
                VoucherVisibility.CLAIM_REQUIRED, now.minusDays(1), now.plusDays(7), true, null);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Callable<VoucherWalletService.ClaimResult> task = () -> {
            ready.countDown();
            assertTrue(start.await(5, TimeUnit.SECONDS));
            return walletService.claimVoucher(buyer, claimable.getId());
        };
        Future<VoucherWalletService.ClaimResult> f1 = pool.submit(task);
        Future<VoucherWalletService.ClaimResult> f2 = pool.submit(task);
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        VoucherWalletService.ClaimResult r1 = f1.get(10, TimeUnit.SECONDS);
        VoucherWalletService.ClaimResult r2 = f2.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertTrue(r1.ok() && r1.claimed());
        assertTrue(r2.ok() && r2.claimed());
        long newlyCount = (r1.newlyClaimed() ? 1 : 0) + (r2.newlyClaimed() ? 1 : 0);
        assertEquals(1, newlyCount, "Đúng 1 luồng tạo mới, luồng còn lại phải trả ALREADY_CLAIMED");
        assertEquals(1, userVoucherRepository.countByVoucher_Id(claimable.getId()));
        assertEquals(15, voucherRepository.findById(claimable.getId()).orElseThrow().getQuantity());

        // Gọi nhận lại lần 3 qua HTTP -> nhất quán ALREADY_CLAIMED
        mockMvc.perform(post("/vouchers/" + claimable.getId() + "/claim")
                        .with(user(buyer.getUsername()).roles("USER"))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ALREADY_CLAIMED"))
                .andExpect(jsonPath("$.newlyClaimed").value(false));

        // Admin phát lại cho cùng tài khoản buyer -> alreadyOwnedCount = 1, newlyAssignedCount = 0
        mockMvc.perform(post("/admin/api/vouchers/" + claimable.getId() + "/distribute")
                        .with(user("admin_dist").roles("ADMIN"))
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("userIds", List.of(buyer.getId(), buyer.getId())))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.newlyAssignedCount").value(0))
                .andExpect(jsonPath("$.alreadyOwnedCount").value(1));
        assertEquals(1, userVoucherRepository.countByVoucher_Id(claimable.getId()));
        assertEquals(15, voucherRepository.findById(claimable.getId()).orElseThrow().getQuantity());
    }

    // ───────────────────────── D: AUTO tối ưu, khử trùng PUBLIC+OWNED, MANUAL/NONE giữ qua F5 (Cart & Buy Now) ─────────────────────────

    @Test
    @DisplayName("D. AUTO chọn mã tiết kiệm nhất; PUBLIC trùng ví hiện 1 lần ưu tiên Đã sở hữu; MANUAL/NONE không bị ghi đè khi nhận thêm mã")
    void d_autoOptimal_dedup_andManualNonePersistAcrossClaimOnCartAndBuyNow() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        Voucher pub1m = createVoucher("PUB1M", "AMOUNT", 1_000_000, null, 5_000_000L, 10,
                VoucherVisibility.PUBLIC, now.minusDays(1), now.plusDays(7), true, null);
        Voucher claim3m = createVoucher("CLAIM3M", "AMOUNT", 3_000_000, null, 5_000_000L, 10,
                VoucherVisibility.CLAIM_REQUIRED, now.minusDays(1), now.plusDays(7), true, null);
        Voucher priv4m = createVoucher("PRIV4M", "AMOUNT", 4_000_000, null, 5_000_000L, 10,
                VoucherVisibility.PRIVATE, now.minusDays(1), now.plusDays(7), true, null);

        // Admin phát thêm pub1m vào ví -> cùng voucher vừa PUBLIC vừa OWNED phải hiện 1 lần, ưu tiên "Đã sở hữu"
        walletService.distributeVoucher(pub1m.getId(), List.of(buyer.getId()));
        addToCart(buyer, laptop, laptopVariant, 1);

        MockHttpSession cartSession = new MockHttpSession();
        MvcResult opt1 = mockMvc.perform(get("/api/voucher/options")
                        .session(cartSession)
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectionMode").value("AUTO"))
                .andExpect(jsonPath("$.activeOption.code").value(pub1m.getCode()))
                .andExpect(jsonPath("$.activeOption.source").value("OWNED"))
                .andExpect(jsonPath("$.activeOption.sourceLabel").value("Đã sở hữu"))
                .andReturn();
        assertEquals(1, mapper.readTree(opt1.getResponse().getContentAsString()).path("options").size());

        // Khách chủ động chọn MANUAL = pub1m trên Cart -> sau đó nhận thêm CLAIM3M (tiết kiệm hơn!) -> F5 KHÔNG ghi đè MANUAL
        mockMvc.perform(post("/api/voucher/preference")
                        .session(cartSession)
                        .with(user(buyer.getUsername()).roles("USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("mode", "MANUAL", "code", pub1m.getCode()))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true));

        walletService.claimVoucher(buyer, claim3m.getId());
        mockMvc.perform(get("/api/voucher/options")
                        .session(cartSession)
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectionMode").value("MANUAL"))
                .andExpect(jsonPath("$.activeOption.code").value(pub1m.getCode()))
                .andExpect(jsonPath("$.bestOption.code").value(claim3m.getCode()));

        // Chuyển sang NONE trên Cart -> Admin phát thêm PRIV4M (tốt nhất!) -> F5 vẫn giữ NONE
        mockMvc.perform(post("/api/voucher/preference")
                        .session(cartSession)
                        .with(user(buyer.getUsername()).roles("USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of("mode", "NONE"))))
                .andExpect(status().isOk());
        walletService.distributeVoucher(priv4m.getId(), List.of(buyer.getId()));
        mockMvc.perform(get("/api/voucher/options")
                        .session(cartSession)
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectionMode").value("NONE"))
                .andExpect(jsonPath("$.bestOption.code").value(priv4m.getCode()));

        // Trên Buy Now (ngữ cảnh độc lập, AUTO): tự chọn PRIV4M (4.000.000 ₫); đổi sang CLAIM3M giữ qua F5
        MockHttpSession buyNowSession = new MockHttpSession();
        mockMvc.perform(get("/api/voucher/options")
                        .param("productId", String.valueOf(laptop.getId()))
                        .param("variantId", String.valueOf(laptopVariant.getId()))
                        .param("quantity", "1")
                        .session(buyNowSession)
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectionMode").value("AUTO"))
                .andExpect(jsonPath("$.activeOption.code").value(priv4m.getCode()))
                .andExpect(jsonPath("$.activeOption.actualDiscount").value(4_000_000));

        mockMvc.perform(post("/api/voucher/preference")
                        .session(buyNowSession)
                        .with(user(buyer.getUsername()).roles("USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(Map.of(
                                "mode", "MANUAL", "code", claim3m.getCode(),
                                "productId", laptop.getId(), "variantId", laptopVariant.getId(), "quantity", 1))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/voucher/options")
                        .param("productId", String.valueOf(laptop.getId()))
                        .param("variantId", String.valueOf(laptopVariant.getId()))
                        .param("quantity", "1")
                        .session(buyNowSession)
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectionMode").value("MANUAL"))
                .andExpect(jsonPath("$.activeOption.code").value(claim3m.getCode()));
    }

    // ───────────────────────── E: Voucher hết hạn / hết lượt / vô hiệu bị chặn lúc nhận & lúc đặt đơn ─────────────────────────

    @Test
    @DisplayName("E. Voucher hết hạn, hết lượt hoặc bị vô hiệu bị từ chối khi nhận, khi Admin phát và trước lúc đặt đơn")
    void e_expiredDisabledOutOfStock_rejectedAtClaimDistributeAndCheckout() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        Voucher expired = createVoucher("EXP_CL", "AMOUNT", 1_000_000, null, 0L, 5,
                VoucherVisibility.CLAIM_REQUIRED, now.minusDays(5), now.minusMinutes(1), true, null);
        Voucher inactive = createVoucher("OFF_CL", "AMOUNT", 1_000_000, null, 0L, 5,
                VoucherVisibility.CLAIM_REQUIRED, now.minusDays(1), now.plusDays(5), false, null);
        Voucher outOfStock = createVoucher("ZERO_CL", "AMOUNT", 1_000_000, null, 0L, 0,
                VoucherVisibility.CLAIM_REQUIRED, now.minusDays(1), now.plusDays(5), true, null);

        // Chặn nhận ở backend (400)
        for (Voucher bad : List.of(expired, inactive, outOfStock)) {
            mockMvc.perform(post("/vouchers/" + bad.getId() + "/claim")
                            .with(user(buyer.getUsername()).roles("USER"))
                            .with(csrf()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.claimed").value(false));
            assertEquals(0, userVoucherRepository.countByVoucher_Id(bad.getId()));

            // Chặn Admin phát mã không hợp lệ (400)
            mockMvc.perform(post("/admin/api/vouchers/" + bad.getId() + "/distribute")
                            .with(user("admin_dist").roles("ADMIN"))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(Map.of("userIds", List.of(buyer.getId())))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.ok").value(false));
        }

        // Trang /vouchers vẫn hiển thị trạng thái rõ ràng bằng tiếng Việt
        mockMvc.perform(get("/vouchers").with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Đã hết hạn")))
                .andExpect(content().string(containsString("Ngừng áp dụng")))
                .andExpect(content().string(containsString("Đã hết lượt")));

        // Kịch bản: khách đã nhận thành công, nhưng ngay trước khi đặt đơn mã bị vô hiệu -> đặt đơn bị chặn
        Voucher revoked = createVoucher("REVOKE_CL", "AMOUNT", 1_500_000, null, 5_000_000L, 5,
                VoucherVisibility.CLAIM_REQUIRED, now.minusDays(1), now.plusDays(5), true, null);
        assertTrue(walletService.claimVoucher(buyer, revoked.getId()).claimed());
        revoked.setActive(false);
        voucherRepository.save(revoked);

        assertThrows(IllegalStateException.class, () -> orderService.createOrderInstant(
                buyer, laptop, laptopVariant, 1, "A", "B", "0901234567",
                com.laptopstore.laptopstore.enums.PaymentMethod.COD, revoked.getCode()));
    }

    // ───────────────────────── F: Đặt COD + OTP cục bộ + Idempotency + Hủy hoàn kho & hoàn lượt ─────────────────────────

    @Test
    @DisplayName("F. Đặt đơn COD với mã CLAIM_REQUIRED đã nhận -> snapshot + 1 lượt dùng; lặp idempotencyKey không nhân đôi; hủy hoàn kho & lượt")
    void f_codOrderLifecycle_idempotencyAndCancelRefund() throws Exception {
        localOtp(true, "127.0.0.1");
        LocalDateTime now = LocalDateTime.now();
        Voucher claimed = createVoucher("LIFE_CL", "AMOUNT", 2_000_000, null, 5_000_000L, 5,
                VoucherVisibility.CLAIM_REQUIRED, now.minusDays(1), now.plusDays(5), true, 2);

        mockMvc.perform(post("/vouchers/" + claimed.getId() + "/claim")
                        .with(user(buyer.getUsername()).roles("USER"))
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.claimed").value(true));

        int stockBefore = productRepository.findById(laptop.getId()).orElseThrow().getStock();
        int reservedBefore = productRepository.findById(laptop.getId()).orElseThrow().getReservedStock();

        // Gửi 2 lần POST /checkout/place với CÙNG idempotencyKey
        String idemKey = UUID.randomUUID().toString();
        MockHttpSession session = new MockHttpSession();
        MvcResult r1 = mockMvc.perform(post("/checkout/place")
                        .session(session)
                        .with(user(buyer.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("productId", String.valueOf(laptop.getId()))
                        .param("variantId", String.valueOf(laptopVariant.getId()))
                        .param("quantity", "1")
                        .param("expectedUnitPrice", "20000000")
                        .param("expectedDiscount", "2000000")
                        .param("voucherCode", claimed.getCode())
                        .param("addressId", String.valueOf(address.getId()))
                        .param("paymentMethod", "COD")
                        .param("idempotencyKey", idemKey))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        MvcResult r2 = mockMvc.perform(post("/checkout/place")
                        .session(session)
                        .with(user(buyer.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("productId", String.valueOf(laptop.getId()))
                        .param("variantId", String.valueOf(laptopVariant.getId()))
                        .param("quantity", "1")
                        .param("expectedUnitPrice", "20000000")
                        .param("expectedDiscount", "2000000")
                        .param("voucherCode", claimed.getCode())
                        .param("addressId", String.valueOf(address.getId()))
                        .param("paymentMethod", "COD")
                        .param("idempotencyKey", idemKey))
                .andExpect(status().is3xxRedirection())
                .andReturn();

        String loc1 = r1.getResponse().getRedirectedUrl();
        String loc2 = r2.getResponse().getRedirectedUrl();
        assertNotNull(loc1);
        assertEquals(loc1, loc2, "Lặp cùng idempotencyKey phải trả về đúng một đơn duy nhất");
        Long orderId = Long.valueOf(loc1.replaceAll(".*orderId=(\\d+).*", "$1"));

        // Kiểm tra snapshot giảm giá, giữ kho, trừ đúng 1 lượt voucher và ghi đúng 1 voucher_usage
        Order created = orderRepository.findById(orderId).orElseThrow();
        assertEquals(0, new BigDecimal("2000000").compareTo(created.getDiscount()));
        assertEquals(0, new BigDecimal("18000000").compareTo(created.getTotalAmount()));
        assertEquals(4, voucherRepository.findById(claimed.getId()).orElseThrow().getQuantity());
        assertEquals(1, voucherUsageRepository.countByVoucher_Id(claimed.getId()));
        assertEquals(reservedBefore + 1, productRepository.findById(laptop.getId()).orElseThrow().getReservedStock());

        // Xác thực OTP cục bộ D-12
        MvcResult otpSend = mockMvc.perform(post("/otp/send")
                        .session(session)
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("orderId", String.valueOf(orderId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.localOtpMode").value(true))
                .andReturn();
        String otpCode = mapper.readTree(otpSend.getResponse().getContentAsString()).path("localOtpCode").asText();
        assertFalse(otpCode.isBlank());

        mockMvc.perform(post("/otp/verify")
                        .session(session)
                        .with(user(buyer.getUsername()).roles("USER"))
                        .param("orderId", String.valueOf(orderId))
                        .param("code", otpCode))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
        assertTrue(Boolean.TRUE.equals(orderRepository.findById(orderId).orElseThrow().getOtpVerified()));

        // Hủy đơn trước khi Admin xác nhận -> giải phóng giữ kho & hoàn lượt voucher đúng 1 lần
        orderService.cancelOrder(orderId);
        Order cancelled = orderRepository.findById(orderId).orElseThrow();
        assertEquals(OrderStatus.DA_HUY, cancelled.getOrderStatus());
        assertTrue(cancelled.isVoucherRefunded());
        assertEquals(stockBefore, productRepository.findById(laptop.getId()).orElseThrow().getStock());
        assertEquals(reservedBefore, productRepository.findById(laptop.getId()).orElseThrow().getReservedStock());
        assertEquals(5, voucherRepository.findById(claimed.getId()).orElseThrow().getQuantity());
        assertEquals(0, voucherUsageRepository.countByVoucher_Id(claimed.getId()));
        assertEquals(1, userVoucherRepository.countByVoucher_Id(claimed.getId()), "Hủy đơn không xóa quyền sở hữu trong ví");
    }

    // ───────────────────────── G: Chặn USER / SALE / WAREHOUSE / Ẩn danh & Chặn thiếu CSRF ─────────────────────────

    @Test
    @DisplayName("G. USER, SALE, WAREHOUSE và ẩn danh bị chặn khi gọi trực tiếp API phát mã; thiếu CSRF bị 403")
    void g_rbacAndCsrfEnforcementOnDistributionAndClaim() throws Exception {
        LocalDateTime now = LocalDateTime.now();
        Voucher priv = createVoucher("RBAC_P", "AMOUNT", 1_000_000, null, 0L, 5,
                VoucherVisibility.PRIVATE, now.minusDays(1), now.plusDays(5), true, null);
        Voucher claimable = createVoucher("RBAC_C", "AMOUNT", 1_000_000, null, 0L, 5,
                VoucherVisibility.CLAIM_REQUIRED, now.minusDays(1), now.plusDays(5), true, null);
        String body = mapper.writeValueAsString(Map.of("userIds", List.of(buyer.getId())));

        for (String role : List.of("USER", "SALE", "WAREHOUSE")) {
            mockMvc.perform(get("/admin/api/vouchers/recipients").with(user("u_" + role).roles(role)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/admin/api/vouchers/" + priv.getId() + "/recipients").with(user("u_" + role).roles(role)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/admin/api/vouchers/" + priv.getId() + "/distribute")
                            .with(user("u_" + role).roles(role))
                            .with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isForbidden());
        }

        // Ẩn danh bị chuyển hướng đăng nhập (302)
        mockMvc.perform(get("/admin/api/vouchers/recipients"))
                .andExpect(status().is3xxRedirection());
        mockMvc.perform(post("/admin/api/vouchers/" + priv.getId() + "/distribute")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().is3xxRedirection());

        // Thiếu CSRF token -> 403 trên cả Admin distribute lẫn Customer claim
        mockMvc.perform(post("/admin/api/vouchers/" + priv.getId() + "/distribute")
                        .with(user("admin_dist").roles("ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/vouchers/" + claimable.getId() + "/claim")
                        .with(user(buyer.getUsername()).roles("USER")))
                .andExpect(status().isForbidden());

        assertEquals(0, userVoucherRepository.countByVoucher_Id(priv.getId()));
        assertEquals(0, userVoucherRepository.countByVoucher_Id(claimable.getId()));
    }
}
