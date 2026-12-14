package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.Voucher;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface VoucherRepository extends JpaRepository<Voucher, Long> {
    Optional<Voucher> findByCode(String code);
    boolean existsByCode(String code);

    @Query("""
    SELECT v FROM Voucher v
    WHERE v.active = true
      AND v.quantity > 0
""")
    List<Voucher> findAllAvailable();

    @Query("""
    SELECT v FROM Voucher v
    WHERE v.active = true
      AND v.quantity > 0
      AND (v.startDate IS NULL OR v.startDate <= :now)
      AND (v.endDate IS NULL OR v.endDate >= :now)
""")
    List<Voucher> findAllAvailableNow(@Param("now") LocalDateTime now);

    /** [DEMO-5C-1A] Chỉ lấy voucher công khai dùng ngay (NULL ở dữ liệu cũ được coi là PUBLIC). */
    @Query("""
    SELECT v FROM Voucher v
    WHERE v.active = true
      AND v.quantity > 0
      AND (v.visibility IS NULL OR UPPER(v.visibility) = 'PUBLIC')
      AND (v.startDate IS NULL OR v.startDate <= :now)
      AND (v.endDate IS NULL OR v.endDate >= :now)
""")
    List<Voucher> findAllPublicNow(@Param("now") LocalDateTime now);

    /** Danh mục voucher không riêng tư (PUBLIC/NULL và CLAIM_REQUIRED) cho trang Voucher khách hàng. Tuyệt đối không truy vấn PRIVATE. */
    @Query("""
    SELECT v FROM Voucher v
    WHERE v.visibility IS NULL
       OR UPPER(v.visibility) = 'PUBLIC'
       OR UPPER(v.visibility) = 'CLAIM_REQUIRED'
    ORDER BY v.active DESC, v.endDate ASC, v.id DESC
""")
    List<Voucher> findAllNonPrivateCatalog();

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Voucher v SET v.quantity = v.quantity - 1 WHERE v.id = :id AND v.quantity > 0")
    int decrementQuantityIfAvailable(@Param("id") Long id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Voucher v SET v.quantity = v.quantity + 1 WHERE v.id = :id")
    int incrementQuantity(@Param("id") Long id);
}

