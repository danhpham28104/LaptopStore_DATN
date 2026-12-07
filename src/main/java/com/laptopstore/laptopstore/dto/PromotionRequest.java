package com.laptopstore.laptopstore.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * [DEMO-5A] Nội dung Admin gửi khi tạo/sửa chương trình. Trạng thái, số lượt đã dùng và người tạo KHÔNG nhận từ client.
 *
 * @param startAt giờ Việt Nam, không kèm múi giờ (ví dụ {@code 2026-12-20T08:00:00})
 * @param version bắt buộc khi sửa: version đã đọc, để không ghi đè thay đổi của Admin khác
 */
public record PromotionRequest(String name, String description, String discountType, BigDecimal discountValue,
                               LocalDateTime startAt, LocalDateTime endAt, Integer priority, Integer usageLimit,
                               List<Target> targets, Long version) {

    public record Target(String type, Long id) {}
}
