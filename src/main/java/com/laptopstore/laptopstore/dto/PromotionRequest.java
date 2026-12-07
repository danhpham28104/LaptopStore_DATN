package com.laptopstore.laptopstore.dto;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * [DEMO-5A] Nội dung Admin gửi khi tạo/sửa chương trình. Trạng thái, số lượt đã dùng và người tạo KHÔNG nhận từ client.
 *
 * <p>[hardening R7] Kiểu dữ liệu được đọc NGHIÊM NGẶT: thứ gì không rõ nghĩa thì từ chối (400), không tự đoán. Mặc định Jackson nhận
 * {@code 2026-12-20T01:00:00Z} (UTC) như 1 giờ sáng Việt Nam – lệch 7 tiếng – và {@code 1.9} lượt thành 1 lượt.</p>
 *
 * @param startAt giờ Việt Nam, KHÔNG kèm múi giờ (ví dụ {@code 2026-12-20T08:00:00} hoặc {@code 2026-12-20T08:00})
 * @param version bắt buộc khi sửa: version đã đọc, để không ghi đè thay đổi của Admin khác
 */
public record PromotionRequest(String name, String description, String discountType, BigDecimal discountValue,
                               @JsonDeserialize(using = LocalTime.class) LocalDateTime startAt,
                               @JsonDeserialize(using = LocalTime.class) LocalDateTime endAt,
                               @JsonDeserialize(using = WholeInt.class) Integer priority,
                               @JsonDeserialize(using = WholeInt.class) Integer usageLimit,
                               List<Target> targets,
                               @JsonDeserialize(using = WholeLong.class) Long version) {

    public record Target(String type, @JsonDeserialize(using = WholeLong.class) Long id) {}

    /** Chỉ nhận chuỗi giờ địa phương ISO; chuỗi rỗng = không gửi. */
    static class LocalTime extends JsonDeserializer<LocalDateTime> {
        @Override
        public LocalDateTime deserialize(JsonParser p, DeserializationContext ctx) throws IOException {
            if (p.currentToken() != JsonToken.VALUE_STRING) {
                return (LocalDateTime) ctx.handleUnexpectedToken(LocalDateTime.class, p);
            }
            String text = p.getText().trim();
            if (text.isEmpty()) return null;
            try {
                return LocalDateTime.parse(text, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            } catch (DateTimeParseException e) {
                throw ctx.weirdStringException(text, LocalDateTime.class, "cần giờ Việt Nam không kèm múi giờ");
            }
        }
    }

    /** Số nguyên, hoặc chuỗi chỉ gồm chữ số (ô nhập của form); chuỗi rỗng = không gửi. Số lẻ, true/false → từ chối. */
    private static Long whole(JsonParser p, DeserializationContext ctx, Class<?> type) throws IOException {
        if (p.currentToken() == JsonToken.VALUE_NUMBER_INT) return p.getLongValue();
        if (p.currentToken() == JsonToken.VALUE_STRING) {
            String text = p.getText().trim();
            if (text.isEmpty()) return null;
            if (text.matches("-?\\d{1,18}")) return Long.valueOf(text);
            throw ctx.weirdStringException(text, type, "cần số nguyên");
        }
        return (Long) ctx.handleUnexpectedToken(type, p);
    }

    static class WholeLong extends JsonDeserializer<Long> {
        @Override
        public Long deserialize(JsonParser p, DeserializationContext ctx) throws IOException {
            return whole(p, ctx, Long.class);
        }
    }

    static class WholeInt extends JsonDeserializer<Integer> {
        @Override
        public Integer deserialize(JsonParser p, DeserializationContext ctx) throws IOException {
            Long v = whole(p, ctx, Integer.class);
            if (v != null && v != v.intValue()) throw ctx.weirdNumberException(v, Integer.class, "số quá lớn");
            return v == null ? null : v.intValue();
        }
    }
}
