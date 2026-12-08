package com.laptopstore.laptopstore.assistant;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * [DEMO-5B] Câu trả lời của trợ lý. Mọi con số do Java tính từ database; {@code insights} là nhận định suy ra từ các con số đó theo ngưỡng cố định.
 *
 * @param answer       văn bản thuần (giao diện hiển thị bằng textContent)
 * @param period       khoảng thời gian của số liệu; {@code null} nếu là số liệu tại thời điểm hỏi
 * @param notes        điều người đọc phải biết để không hiểu sai số (ước tính, thiếu giá vốn, có giao dịch mô phỏng…)
 * @param source       nơi tính số liệu
 * @param understoodBy ai hiểu câu hỏi: {@code RULES} | {@code GEMINI} | {@code NONE}
 * @param ai           tình trạng Gemini ở CHÍNH câu hỏi này
 */
public record AssistantAnswer(String intent, String intentLabel, String answer, PeriodView period, LocalDateTime asOf, List<Metric> metrics,
                              List<Table> tables, List<Insight> insights, List<String> notes, String source, List<Link> links,
                              String understoodBy, Ai ai, List<String> suggestions) {

    public record PeriodView(String from, String to, String label, String text) {}

    /** @param unit {@code VND} | {@code PERCENT} | {@code COUNT}; {@code display} đã định dạng kèm đơn vị */
    public record Metric(String key, String label, BigDecimal value, String unit, String display) {}

    /** @param numeric cột nào canh phải */
    public record Table(String title, List<String> columns, List<Boolean> numeric, List<List<String>> rows) {}

    /** @param level {@code danger} | {@code warning} | {@code info} | {@code success} */
    public record Insight(String level, String text) {}

    /** Trang quản trị để kiểm chứng số liệu. */
    public record Link(String label, String href) {}

    /** @param status {@code NOT_NEEDED} | {@code OFF} | {@code USED} | {@code FAILED} */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Ai(String status, String message) {}

    /** Cùng số liệu, thêm lời dẫn ở đầu. */
    public AssistantAnswer withLead(String lead) {
        return new AssistantAnswer(intent, intentLabel, lead + answer, period, asOf, metrics, tables, insights, notes, source, links, understoodBy, ai, suggestions);
    }

    AssistantAnswer with(String understoodBy, Ai ai) {
        return new AssistantAnswer(intent, intentLabel, answer, period, asOf, metrics, tables, insights, notes, source, links, understoodBy, ai, suggestions);
    }
}
