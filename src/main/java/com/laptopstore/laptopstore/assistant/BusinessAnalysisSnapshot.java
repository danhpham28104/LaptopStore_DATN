package com.laptopstore.laptopstore.assistant;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * [DEMO-5B+] Ảnh chụp số liệu kinh doanh do Java tính, làm căn cứ cho Gemini phân tích. Mỗi con số có một mã; Gemini chỉ được nhắc tới MÃ, Java điền số.
 *
 * @param comparable kỳ trước có đủ dữ liệu để so sánh (cửa hàng đã bán hàng từ trước kỳ đó)
 * @param costExact  mọi máy bán ra đều có giá vốn chốt lúc bán
 * @param aliases    bí danh → tên thật của sản phẩm/chương trình. Tên thật KHÔNG gửi ra ngoài
 * @param limits     giới hạn của dữ liệu, do Java phát hiện
 */
public record BusinessAnalysisSnapshot(Period period, Period previous, boolean comparable, boolean costExact, LocalDate firstSale,
                                       Map<String, Metric> metrics, Map<String, Alias> aliases, List<String> limits) {

    /**
     * @param group  nhóm hiển thị
     * @param basis  số đơn tạo nên con số này; {@code null} = không suy ra được đơn lẻ nào (tồn kho, số đếm)
     * @param when   thời kỳ của con số
     */
    public record Metric(String id, String group, String label, BigDecimal value, String unit, String display, Long basis, String when) {
        boolean money() { return "VND".equals(unit); }
    }

    /** @param hint mô tả chung chung, được phép gửi (phân khúc giá, tình trạng kho) */
    public record Alias(String id, String name, String hint) {}

    BigDecimal value(String id) { return metrics.containsKey(id) ? metrics.get(id).value() : null; }

    static Map<String, Metric> index(List<Metric> list) {
        Map<String, Metric> m = new LinkedHashMap<>();
        list.forEach(x -> m.put(x.id(), x));
        return m;
    }
}
