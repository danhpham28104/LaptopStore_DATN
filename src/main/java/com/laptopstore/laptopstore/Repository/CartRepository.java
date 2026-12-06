package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.Cart;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface CartRepository extends JpaRepository<Cart, Long> {
    Optional<Cart> findByUser_Id(Long userId);
    boolean existsByUser_Id(Long userId);
    Optional<Cart> findByUser_Username(String username);

    /**
     * [DEMO-4E-A] Khóa giỏ hàng của user (SELECT ... FOR UPDATE) khi đặt hàng từ giỏ.
     * Hai request "Đặt hàng" gửi trùng (double-click, F5) sẽ chạy tuần tự: request sau chỉ thấy giỏ đã trống
     * nên không thể tạo đơn thứ hai, giữ kho hay trừ voucher lần hai.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM Cart c WHERE c.user.id = :userId")
    Optional<Cart> findByUserIdForUpdate(@Param("userId") Long userId);
}
