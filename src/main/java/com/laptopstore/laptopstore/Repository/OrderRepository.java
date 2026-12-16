package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.enums.OrderStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface OrderRepository extends JpaRepository<Order, Long> {
    List<Order> findByUser_Id(Long userId);

    /**
     * [DEMO-4A] Khóa bi quan bản ghi đơn hàng (SELECT ... FOR UPDATE) để mọi thao tác chuyển trạng thái,
     * giữ/trừ/hoàn kho, đổi trả được tuần tự hóa: hai Admin bấm cùng lúc hoặc webhook + Admin không thể
     * cùng thấy inventoryDeducted=false rồi trừ kho hai lần.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") Long id);

    Optional<Order> findByOrderCode(String orderCode);

    Optional<Order> findByOrderCodeIgnoreCase(String orderCode);

    /** [DEMO-5B+] Số đơn ở một trạng thái đã đặt từ trước thời điểm cho trước (tuổi đơn, chỉ đọc). */
    long countByOrderStatusAndCreatedAtBefore(OrderStatus status, LocalDateTime before);

    /** [DEMO-5B+] Số đơn quá hạn thanh toán (chỉ đọc). */
    long countByOrderStatusAndPaymentDeadlineBefore(OrderStatus status, LocalDateTime now);

    /** [DEMO-5A hardening] Chỉ lấy id (không nạp thực thể) để khóa đơn trước khi đọc trạng thái. */
    @Query("SELECT o.id FROM Order o WHERE o.orderCode = :code")
    Optional<Long> findIdByOrderCode(@Param("code") String code);

    /** [DEMO-5A-E] Bỏ qua đơn chờ đối soát đã nhả hàng: không còn việc gì cho bộ quét, chỉ chờ nhân viên. */
    @Query("""
        SELECT o.id FROM Order o LEFT JOIN o.payment p
        WHERE o.orderStatus = :status AND o.paymentDeadline < :now
          AND (o.inventoryReserved = true OR p IS NULL OR p.receivedAmount IS NULL OR p.receivedAmount <= 0)
        ORDER BY o.id
    """)
    List<Long> findOverdueOrderIds(@Param("status") OrderStatus status, @Param("now") LocalDateTime now);

    /**
     * [DEMO-4E-A] Toàn bộ mã đơn đã dùng có tiền tố cho trước (ví dụ {@code DH20261207-}).
     * Chỉ dùng khi sinh mã ngẫu nhiên trùng liên tiếp (ngày rất đông đơn) để quét chỗ trống.
     */
    @Query("SELECT o.orderCode FROM Order o WHERE o.orderCode LIKE CONCAT(:prefix, '%')")
    List<String> findOrderCodesByPrefix(@Param("prefix") String prefix);

    List<Order> findByUser_IdOrderByCreatedAtDesc(Long userId);

    // Lấy chi tiết 1 đơn: kèm items + product để render Thymeleaf không bị lazy
    @Query("""
      select o from Order o
      left join fetch o.orderItems oi
      left join fetch oi.product
      where o.id = :id
    """)
    Optional<Order> findDetail(@Param("id") Long id);

    /** @deprecated [DEMO-4B] Không lọc trạng thái (cộng cả đơn hủy/chờ) – dùng sumRevenueByDateRange với RevenuePolicy. */
    @Deprecated
    @Query("SELECT SUM(o.totalAmount) FROM Order o WHERE DATE(o.createdAt) = :date")
    Optional<BigDecimal> sumRevenueByDate(@Param("date") LocalDate date);

    @Query("SELECT COUNT(o) FROM Order o WHERE DATE(o.createdAt) = :date")
    int countOrdersByDate(@Param("date") LocalDate date);


    // 5 đơn gần nhất
    @Query("SELECT o FROM Order o ORDER BY o.createdAt DESC LIMIT :limit")
    List<Order> findRecentOrders(@Param("limit") int limit);

    @Query("SELECT o FROM Order o WHERE o.createdAt >= :start AND o.createdAt <= :end ORDER BY o.createdAt DESC")
    List<Order> findOrdersByDateRange(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Query("SELECT SUM(o.totalAmount) FROM Order o WHERE o.createdAt >= :start AND o.createdAt <= :end AND o.orderStatus IN :statuses")
    Optional<BigDecimal> sumRevenueByDateRange(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end, @Param("statuses") List<OrderStatus> statuses);

    @Query("SELECT COUNT(o) FROM Order o WHERE o.createdAt >= :start AND o.createdAt <= :end")
    long countOrdersByDateRange(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    @Query("SELECT COUNT(o) FROM Order o WHERE o.createdAt >= :start AND o.createdAt <= :end AND o.orderStatus IN :statuses")
    long countOrdersByDateRangeAndStatuses(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end, @Param("statuses") List<OrderStatus> statuses);

    /** Tìm đơn hàng PENDING_PAYMENT đã quá hạn thanh toán */
    List<Order> findByOrderStatusAndPaymentDeadlineBefore(OrderStatus orderStatus, LocalDateTime deadline);

    /** Tổng tiền giảm giá (discount) trong khoảng ngày */
    @Query("SELECT COALESCE(SUM(o.discount), 0) FROM Order o WHERE o.createdAt >= :start AND o.createdAt <= :end AND o.orderStatus IN :statuses")
    BigDecimal sumDiscountByDateRange(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end, @Param("statuses") List<OrderStatus> statuses);

    @Query("SELECT COUNT(o) FROM Order o WHERE o.voucher.id = :voucherId AND o.user.id = :userId AND o.orderStatus NOT IN (com.laptopstore.laptopstore.enums.OrderStatus.DA_HUY, com.laptopstore.laptopstore.enums.OrderStatus.DA_HOAN_TRA, com.laptopstore.laptopstore.enums.OrderStatus.DA_HOAN_TIEN)")
    long countVoucherUsageByUser(@Param("voucherId") Long voucherId, @Param("userId") Long userId);

    List<Order> findByUser_UsernameOrderByCreatedAtDesc(String username);

    List<Order> findByUser_UsernameAndOrderStatusOrderByCreatedAtDesc(String username, OrderStatus status);

    List<Order> findByUser_UsernameAndOrderStatusInOrderByCreatedAtDesc(String username, List<OrderStatus> statuses);

    @Query("SELECT o FROM Order o WHERE o.user.username = :username " +
           "AND (:status IS NULL OR o.orderStatus = :status) " +
           "ORDER BY o.createdAt DESC")
    List<Order> findByUsernameAndStatus(
        @Param("username") String username, 
        @Param("status") OrderStatus status);

    List<Order> findByOrderStatusOrderByIdDesc(OrderStatus orderStatus);

    @Query("SELECT COUNT(o) FROM Order o WHERE o.orderStatus = com.laptopstore.laptopstore.enums.OrderStatus.CHO_THANH_TOAN AND o.createdAt < :cutoff")
    long countStalePendingOrders(@Param("cutoff") LocalDateTime cutoff);

    @Query("SELECT COUNT(o) FROM Order o WHERE o.createdAt >= :since")
    long countOrdersSince(@Param("since") LocalDateTime since);

    @Query("SELECT COUNT(o) FROM Order o WHERE o.orderStatus = com.laptopstore.laptopstore.enums.OrderStatus.DA_HUY AND o.createdAt >= :since")
    long countCancelledOrdersSince(@Param("since") LocalDateTime since);

    /** Phân bổ đơn hàng theo trạng thái trong khoảng ngày */
    @Query("""
        SELECT o.orderStatus, COUNT(o)
        FROM Order o
        WHERE o.createdAt >= :start AND o.createdAt <= :end
        GROUP BY o.orderStatus
    """)
    List<Object[]> countOrdersGroupedByStatus(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end);
    @Query("""
        SELECT DISTINCT o FROM Order o
        LEFT JOIN o.user u
        LEFT JOIN o.orderItems oi
        LEFT JOIN oi.product p
        WHERE (:q IS NULL OR :q = ''
          OR CAST(o.id AS string) LIKE CONCAT('%', :q, '%')
          OR (o.orderCode IS NOT NULL AND LOWER(o.orderCode) LIKE LOWER(CONCAT('%', :q, '%')))
          OR (o.receiverName IS NOT NULL AND LOWER(o.receiverName) LIKE LOWER(CONCAT('%', :q, '%')))
          OR (o.receiverPhone IS NOT NULL AND LOWER(o.receiverPhone) LIKE LOWER(CONCAT('%', :q, '%')))
          OR (u.username IS NOT NULL AND LOWER(u.username) LIKE LOWER(CONCAT('%', :q, '%')))
          OR (u.fullName IS NOT NULL AND LOWER(u.fullName) LIKE LOWER(CONCAT('%', :q, '%')))
          OR (p.name IS NOT NULL AND LOWER(p.name) LIKE LOWER(CONCAT('%', :q, '%')))
          OR (p.productCode IS NOT NULL AND LOWER(p.productCode) LIKE LOWER(CONCAT('%', :q, '%'))))
        ORDER BY o.createdAt DESC
    """)
    List<Order> searchOrdersByKeyword(@Param("q") String q);
}

