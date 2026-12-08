package com.laptopstore.laptopstore.Service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/** [DEMO-5A-E, D-9] Mốc hết giữ hàng, chính xác tới nano giây, và giới hạn cấu hình. */
class PaymentReconciliationHoldTest {

    private static final LocalDateTime DEADLINE = LocalDateTime.of(2026, 12, 31, 23, 50);

    @ParameterizedTest
    @CsvSource({"2027-01-01T00:04:59.999999999,false", "2027-01-01T00:05:00,true", "2027-01-01T00:05:00.000000001,true", "2026-12-31T23:50:00,false"})
    void dung_moc_15_phut_sau_han_thanh_toan_qua_nam_moi(LocalDateTime now, boolean expired) {
        assertEquals(expired, PaymentReconciliation.holdExpired(DEADLINE, 15, now));
    }

    @Test
    void hold_0_la_het_giu_ngay_tai_han_thanh_toan() {
        assertFalse(PaymentReconciliation.holdExpired(DEADLINE, 0, DEADLINE.minusNanos(1)));
        assertTrue(PaymentReconciliation.holdExpired(DEADLINE, 0, DEADLINE));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 1441, Integer.MAX_VALUE, Integer.MIN_VALUE})
    void cau_hinh_vo_ly_thi_khong_khoi_dong(int minutes) {
        assertThrows(IllegalArgumentException.class, () -> new OrderService().setReconciliationHoldMinutes(minutes));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 15, 1440})
    void cau_hinh_hop_le(int minutes) {
        assertDoesNotThrow(() -> new OrderService().setReconciliationHoldMinutes(minutes));
    }
}
