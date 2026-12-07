package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.PromotionCampaign;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface PromotionCampaignRepository extends JpaRepository<PromotionCampaign, Long> {

    /** Các chương trình đang ảnh hưởng giá tại {@code now}. */
    @Query("""
            SELECT DISTINCT c FROM PromotionCampaign c LEFT JOIN FETCH c.targets
            WHERE c.status = com.laptopstore.laptopstore.enums.PromotionStatus.ACTIVE
              AND c.startAt <= :now AND c.endAt > :now
              AND (c.usageLimit IS NULL OR c.usedCount < c.usageLimit)
            """)
    List<PromotionCampaign> findRunning(@Param("now") LocalDateTime now);

    @Query("SELECT DISTINCT c FROM PromotionCampaign c LEFT JOIN FETCH c.targets")
    List<PromotionCampaign> findAllWithTargets();

    @Query("SELECT c FROM PromotionCampaign c LEFT JOIN FETCH c.targets WHERE c.id = :id")
    Optional<PromotionCampaign> findWithTargets(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM PromotionCampaign c WHERE c.id = :id")
    Optional<PromotionCampaign> findByIdForUpdate(@Param("id") Long id);

    /**
     * Ghi nhận một lượt dùng, nguyên tử. Trả 0 nếu TẠI THỜI ĐIỂM NÀY chương trình đã bị sửa (version khác), tạm dừng,
     * ngoài thời gian hoặc hết lượt. UPDATE luôn đọc bản đã commit mới nhất và giữ khóa dòng tới hết giao dịch, nên
     * đúng cả khi các lệnh SELECT trước đó trong giao dịch đọc từ ảnh chụp cũ (InnoDB REPEATABLE READ).
     */
    @Modifying
    @Query("""
            UPDATE PromotionCampaign c SET c.usedCount = c.usedCount + 1
            WHERE c.id = :id AND c.version = :version
              AND c.status = com.laptopstore.laptopstore.enums.PromotionStatus.ACTIVE
              AND c.startAt <= :now AND c.endAt > :now
              AND (c.usageLimit IS NULL OR c.usedCount < c.usageLimit)
            """)
    int claimUse(@Param("id") Long id, @Param("version") long version, @Param("now") LocalDateTime now);
}
