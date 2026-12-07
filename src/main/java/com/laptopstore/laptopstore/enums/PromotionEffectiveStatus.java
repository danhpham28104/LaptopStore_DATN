package com.laptopstore.laptopstore.enums;

/** [DEMO-5A] Trạng thái thực tế tại một thời điểm. Chỉ {@link #ACTIVE} mới ảnh hưởng tới giá bán. */
public enum PromotionEffectiveStatus {
    DRAFT, SCHEDULED, ACTIVE, PAUSED, EXPIRED, EXHAUSTED
}
