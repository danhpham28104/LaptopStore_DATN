package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.CheckoutIdempotency;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/** [DEMO-4F-B] Truy vấn khóa chống trùng Mua ngay (luôn theo cặp user + khóa). */
@Repository
public interface CheckoutIdempotencyRepository extends JpaRepository<CheckoutIdempotency, Long> {

    Optional<CheckoutIdempotency> findByUserIdAndIdemKey(Long userId, String idemKey);

    long countByUserIdAndIdemKey(Long userId, String idemKey);
}
