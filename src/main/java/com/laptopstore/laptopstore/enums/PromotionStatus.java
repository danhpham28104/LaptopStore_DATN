package com.laptopstore.laptopstore.enums;

/**
 * [DEMO-5A] Trạng thái do Admin đặt. "Hết hạn", "chưa bắt đầu", "hết lượt" KHÔNG lưu mà suy ra từ thời gian/lượt dùng
 * ({@code PromotionCampaign.effectiveStatus}) – không cần tác vụ định kỳ và không thể lệch với đồng hồ.
 */
public enum PromotionStatus {
    DRAFT, ACTIVE, PAUSED
}
