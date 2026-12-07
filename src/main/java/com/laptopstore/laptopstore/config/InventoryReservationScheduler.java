package com.laptopstore.laptopstore.config;

import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.enums.OrderStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Scheduler tự động hủy đơn hàng QR quá hạn thanh toán (> 15 phút).
 * Chạy mỗi 60 giây để quét và nhả kho tương ứng.
 */
@Component
@EnableScheduling
public class InventoryReservationScheduler {

    private static final Logger log = LoggerFactory.getLogger(InventoryReservationScheduler.class);

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderService orderService;

    /**
     * Chạy mỗi 60 giây: Tìm và hủy các đơn CHO_THANH_TOAN đã quá hạn.
     */
    @Scheduled(fixedRate = 60_000)
    public void releaseExpiredReservations() {
        LocalDateTime now = LocalDateTime.now();

        // Lấy tất cả đơn CHO_THANH_TOAN có paymentDeadline < now
        List<Long> allExpired = orderRepository.findOverdueOrderIds(OrderStatus.CHO_THANH_TOAN, now);

        if (allExpired.isEmpty()) return;

        log.info("[InventoryScheduler] Tìm thấy {} đơn QR quá hạn – đang hủy...", allExpired.size());

        for (Long orderId : allExpired) {
            try {
                // [DEMO-5A hardening] Kiểm tra lại dưới khóa: tiền vừa về thì không hủy
                if (orderService.cancelIfPaymentOverdue(orderId)) {
                    log.info("[InventoryScheduler] Đã hủy đơn #{} và nhả kho.", orderId);
                }
            } catch (Exception e) {
                log.error("[InventoryScheduler] Lỗi khi hủy đơn #{}: {}", orderId, e.getMessage());
            }
        }
    }
}
