package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.PromotionUsage;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;

@Repository
public interface PromotionUsageRepository extends JpaRepository<PromotionUsage, Long> {

    Page<PromotionUsage> findByCampaignIdOrderByIdDesc(Long campaignId, Pageable pageable);

    List<PromotionUsage> findByOrderId(Long orderId);

    long countByCampaignId(Long campaignId);

    @Query("SELECT COALESCE(SUM(u.units), 0) FROM PromotionUsage u WHERE u.campaignId = :id")
    long sumUnits(@Param("id") Long campaignId);

    @Query("SELECT COALESCE(SUM(u.discountAmount), 0) FROM PromotionUsage u WHERE u.campaignId = :id")
    BigDecimal sumDiscount(@Param("id") Long campaignId);
}
