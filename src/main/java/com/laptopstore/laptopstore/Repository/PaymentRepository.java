package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, Long> {
    Payment findByOrder_Id(Long orderId);

    /**
     * Tìm payment theo order ID (Optional)
     */
    Optional<Payment> findByOrderId(Long orderId);

    /**
     * Tìm tất cả payment chưa hoàn tất (để check)
     */
    List<Payment> findByStatus(PaymentStatus status);

    /**
     * Tìm tất cả payment chờ trong khoảng thời gian
     */
    @Query("""
        SELECT p FROM Payment p 
        WHERE p.status = :status 
        AND p.createdAt BETWEEN :startTime AND :endTime
    """)
    List<Payment> findPendingPaymentsBetween(
        @Param("status") PaymentStatus status,
        @Param("startTime") LocalDateTime startTime,
        @Param("endTime") LocalDateTime endTime
    );

    /**
     * Tìm payment hết hạn thanh toán
     */
    @Query("""
        SELECT p FROM Payment p 
        WHERE p.status = 'PENDING'
        AND p.order.paymentDeadline < :now
    """)
    List<Payment> findOverduePayments(@Param("now") LocalDateTime now);

    /**
     * Tìm theo transaction ID
     */
    Optional<Payment> findByTransactionId(String transactionId);

    /**
     * Kiểm tra transaction ID đã tồn tại chưa (Idempotency check)
     */
    boolean existsByTransactionId(String transactionId);

    /** [DEMO-5A-E] Đơn có tiền cần nhân viên xem (bỏ qua đơn đã thanh toán khớp – số lượng tăng mãi). */
    @Query("""
        SELECT p FROM Payment p JOIN FETCH p.order o
        WHERE p.status = com.laptopstore.laptopstore.enums.PaymentStatus.REFUND_PENDING
           OR (p.receivedAmount > 0 AND (p.status NOT IN (com.laptopstore.laptopstore.enums.PaymentStatus.PAID,
                    com.laptopstore.laptopstore.enums.PaymentStatus.SUCCESS, com.laptopstore.laptopstore.enums.PaymentStatus.REFUNDED)
               OR p.receivedAmount <> o.totalAmount OR p.method = com.laptopstore.laptopstore.enums.PaymentMethod.COD))
        ORDER BY p.id DESC
    """)
    List<Payment> findNeedingReconciliation();
}
