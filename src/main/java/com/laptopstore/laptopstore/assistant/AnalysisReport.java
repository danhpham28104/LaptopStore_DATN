package com.laptopstore.laptopstore.assistant;

import com.laptopstore.laptopstore.assistant.AssistantAnswer.PeriodView;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * [DEMO-5B+] Kết quả phân tích đã qua kiểm tra. Chữ do Gemini viết, mọi con số do Java điền (đoạn có {@code metric != null}).
 *
 * @param status   {@code DONE} | {@code GEMINI_OFF} | {@code GEMINI_FAILED}. Chỉ {@code DONE} mới có nội dung của Gemini
 * @param rejected số câu của Gemini bị loại vì nêu số không kiểm chứng được, dự báo, hoặc sai quy định
 * @param rejectedBy lý do loại → số câu
 * @param limits   giới hạn dữ liệu do Java phát hiện
 * @param caveats  giới hạn do Gemini tự nêu
 */
public record AnalysisReport(String status, String message, boolean retryable, String mode, String modeLabel, PeriodView period, String model, LocalDateTime asOf,
                             List<Section> sections, List<Action> now, List<Action> plan, List<Scenario> scenarios, List<String> limits, List<List<Segment>> caveats, int rejected, Map<String, Integer> rejectedBy, String dashboard) {

    /** @param metric mã số liệu; {@code null} = chữ của Gemini */
    public record Segment(String text, String metric, String hint) {}
    public record Evidence(String id, String label, String value, String when) {}
    public record Section(String key, String title, List<Finding> items) {}
    public record Finding(String type, String priority, List<Segment> text, List<Segment> condition, List<Evidence> evidence) {}
    public record Action(List<Segment> action, List<Segment> reason, String priority, List<Segment> kpi, String timing, List<Segment> risk, List<Evidence> evidence) {}
    public record Scenario(List<Segment> name, List<Segment> assumption, List<Segment> response) {}

    static final List<String> TYPES = List.of("FACT", "INFERENCE", "RECOMMENDATION"), PRIORITIES = List.of("HIGH", "MEDIUM", "LOW");
    static final Map<String, String> SECTIONS = new LinkedHashMap<>(), TIMINGS = new LinkedHashMap<>();

    static {
        SECTIONS.put("EXECUTIVE_SUMMARY", "Tóm tắt điều hành");
        SECTIONS.put("REVENUE_PROFIT", "Doanh thu và lợi nhuận");
        SECTIONS.put("PRODUCTS", "Hiệu quả sản phẩm");
        SECTIONS.put("INVENTORY", "Tồn kho");
        SECTIONS.put("RISKS", "Rủi ro vận hành");
        SECTIONS.put("OPPORTUNITIES", "Cơ hội");
        SECTIONS.put("STRATEGY", "Hướng đi tháng tới");
        TIMINGS.put("NOW", "Làm ngay");
        TIMINGS.put("WEEK_1", "Tuần 1");
        TIMINGS.put("WEEK_2", "Tuần 2");
        TIMINGS.put("WEEK_3", "Tuần 3");
        TIMINGS.put("WEEK_4", "Tuần 4");
        TIMINGS.put("WHOLE_MONTH", "Cả tháng");
    }
}
