package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.OrderItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface OrderItemRepository extends JpaRepository<OrderItem, Long> {
    List<OrderItem> findByOrder_Id(Long orderId);

    @Query("SELECT SUM(oi.quantity) FROM OrderItem oi WHERE oi.product.id = :productId AND oi.order.orderStatus IN (com.laptopstore.laptopstore.enums.OrderStatus.DA_XAC_NHAN, com.laptopstore.laptopstore.enums.OrderStatus.CHUAN_BI_HANG, com.laptopstore.laptopstore.enums.OrderStatus.DANG_GIAO_HANG, com.laptopstore.laptopstore.enums.OrderStatus.DA_GIAO_HANG, com.laptopstore.laptopstore.enums.OrderStatus.HOAN_THANH)")
    Optional<Long> sumSoldQuantityByProductId(@Param("productId") Long productId);

    @Query("""
        SELECT COUNT(oi) > 0 FROM OrderItem oi 
        WHERE oi.order.user.id = :userId 
          AND oi.product.id = :productId 
          AND oi.order.orderStatus IN (com.laptopstore.laptopstore.enums.OrderStatus.DA_GIAO_HANG, com.laptopstore.laptopstore.enums.OrderStatus.HOAN_THANH)
    """)
    boolean existsByUserIdAndProductIdAndDeliveredOrder(@Param("userId") Long userId, @Param("productId") Long productId);

    @Query("""
        SELECT oi FROM OrderItem oi 
        WHERE oi.order.user.id = :userId 
          AND oi.id = :orderItemId 
          AND oi.order.orderStatus IN (com.laptopstore.laptopstore.enums.OrderStatus.DA_GIAO_HANG, com.laptopstore.laptopstore.enums.OrderStatus.HOAN_THANH)
    """)
    Optional<OrderItem> findDeliveredOrderItem(@Param("userId") Long userId, @Param("orderItemId") Long orderItemId);

    @Query("""
        SELECT oi FROM OrderItem oi
        WHERE oi.order.user.id = :userId
          AND oi.product.id = :productId
          AND oi.order.orderStatus IN (com.laptopstore.laptopstore.enums.OrderStatus.DA_GIAO_HANG, com.laptopstore.laptopstore.enums.OrderStatus.HOAN_THANH)
        ORDER BY oi.order.createdAt DESC, oi.id DESC
    """)
    List<OrderItem> findDeliveredOrderItemsByUserIdAndProductId(@Param("userId") Long userId, @Param("productId") Long productId);

    /** Tổng số sản phẩm đã bán trong khoảng ngày (chỉ tính đơn thành công) */
    @Query("""
        SELECT COALESCE(SUM(oi.quantity), 0)
        FROM OrderItem oi
        WHERE oi.order.createdAt >= :start AND oi.order.createdAt <= :end
          AND oi.order.orderStatus IN :statuses
    """)
    Long sumTotalItemsSold(
            @Param("start") java.time.LocalDateTime start,
            @Param("end") java.time.LocalDateTime end,
            @Param("statuses") List<com.laptopstore.laptopstore.enums.OrderStatus> statuses);

    /** Doanh thu và số lượng bán theo Danh Mục (Category) */
    @Query("""
        SELECT c.name, COALESCE(SUM(oi.lineTotal), 0), COALESCE(SUM(oi.quantity), 0), COUNT(DISTINCT oi.order.id)
        FROM OrderItem oi
        JOIN oi.product p
        JOIN p.category c
        WHERE oi.order.createdAt >= :start AND oi.order.createdAt <= :end
          AND oi.order.orderStatus IN :statuses
        GROUP BY c.id, c.name
        ORDER BY SUM(oi.lineTotal) DESC
    """)
    List<Object[]> findCategorySalesStats(
            @Param("start") java.time.LocalDateTime start,
            @Param("end") java.time.LocalDateTime end,
            @Param("statuses") List<com.laptopstore.laptopstore.enums.OrderStatus> statuses);

    /** Doanh thu và số lượng bán theo Thương Hiệu (Brand) */
    @Query("""
        SELECT b.name, COALESCE(SUM(oi.lineTotal), 0), COALESCE(SUM(oi.quantity), 0), COUNT(DISTINCT oi.order.id)
        FROM OrderItem oi
        JOIN oi.product p
        JOIN p.brand b
        WHERE oi.order.createdAt >= :start AND oi.order.createdAt <= :end
          AND oi.order.orderStatus IN :statuses
        GROUP BY b.id, b.name
        ORDER BY SUM(oi.lineTotal) DESC
    """)
    List<Object[]> findBrandSalesStats(
            @Param("start") java.time.LocalDateTime start,
            @Param("end") java.time.LocalDateTime end,
            @Param("statuses") List<com.laptopstore.laptopstore.enums.OrderStatus> statuses);

    /**
     * [DEMO-4B] Toàn bộ dòng hàng của các đơn TẠO trong kỳ (mọi trạng thái) kèm đơn, thanh toán, sản phẩm, biến thể.
     * Mọi chỉ số doanh thu/lợi nhuận/bán hàng được tính từ tập này trong SalesMetricsService để thống nhất định nghĩa.
     */
    @Query("""
        SELECT oi FROM OrderItem oi
        JOIN FETCH oi.order o
        LEFT JOIN FETCH o.payment
        LEFT JOIN FETCH oi.product p
        LEFT JOIN FETCH p.brand
        LEFT JOIN FETCH p.category
        LEFT JOIN FETCH oi.variant
        WHERE o.createdAt >= :start AND o.createdAt <= :end
        ORDER BY o.createdAt ASC, o.id ASC, oi.id ASC
    """)
    List<OrderItem> findItemsForAnalytics(@Param("start") java.time.LocalDateTime start,
                                          @Param("end") java.time.LocalDateTime end);

    /**
     * [DEMO-4C] Số lượng bán THỰC theo từng sản phẩm trong cửa sổ thời gian (chỉ đơn tính doanh thu).
     * Trả về [productId, SUM(quantity)].
     */
    @Query("""
        SELECT oi.product.id, COALESCE(SUM(oi.quantity), 0)
        FROM OrderItem oi
        WHERE oi.order.createdAt >= :start AND oi.order.createdAt <= :end
          AND oi.order.orderStatus IN :statuses
        GROUP BY oi.product.id
    """)
    List<Object[]> sumUnitsSoldByProduct(@Param("start") java.time.LocalDateTime start,
                                         @Param("end") java.time.LocalDateTime end,
                                         @Param("statuses") List<com.laptopstore.laptopstore.enums.OrderStatus> statuses);

    /** [DEMO-4C] Thời điểm đơn tính doanh thu sớm nhất (để biết đã đủ lịch sử bán hàng cho KPI tồn kho hay chưa). */
    @Query("""
        SELECT MIN(oi.order.createdAt) FROM OrderItem oi
        WHERE oi.order.orderStatus IN :statuses
    """)
    java.time.LocalDateTime findEarliestSaleAt(@Param("statuses") List<com.laptopstore.laptopstore.enums.OrderStatus> statuses);

    /**
     * [DEMO-4E-C] Số dòng hàng (thuộc đơn tính doanh thu) của một sản phẩm đã / chưa chốt giá vốn.
     * Dùng để cho Admin biết đổi giá nhập ảnh hưởng tới đâu: dòng đã chốt KHÔNG đổi; dòng chưa chốt sẽ tính ESTIMATED.
     */
    @Query("""
        SELECT COUNT(oi) FROM OrderItem oi
        WHERE oi.product.id = :productId AND oi.order.orderStatus IN :statuses AND oi.unitCost IS NOT NULL
    """)
    long countRevenueItemsWithLockedCost(@Param("productId") Long productId,
                                         @Param("statuses") List<com.laptopstore.laptopstore.enums.OrderStatus> statuses);

    @Query("""
        SELECT COUNT(oi) FROM OrderItem oi
        WHERE oi.product.id = :productId AND oi.order.orderStatus IN :statuses AND oi.unitCost IS NULL
    """)
    long countRevenueItemsWithoutLockedCost(@Param("productId") Long productId,
                                            @Param("statuses") List<com.laptopstore.laptopstore.enums.OrderStatus> statuses);
}
