package com.laptopstore.laptopstore.assistant;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Alias;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Metric;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.regex.Pattern;

/**
 * [DEMO-5B+] Cửa DUY NHẤT để số liệu rời khỏi hệ thống. Chỉ cho qua những mã số nằm trong danh sách trắng, làm thô tiền tới triệu đồng, bỏ con số suy ra được
 * đơn lẻ (dưới {@value #MIN_GROUP} đơn), thay tên sản phẩm bằng bí danh. Cuối cùng quét lại toàn bộ nội dung; thấy dấu hiệu nhạy cảm là CHẶN.
 */
@Component
public class BusinessAnalysisPrivacyFilter {

    static final int MIN_GROUP = 3;
    /** Mã được phép gửi. Thêm chỉ số mới vào snapshot mà không thêm vào đây thì nó KHÔNG được gửi. */
    private static final Pattern ALLOWED = Pattern.compile("revenue\\.(current|orders|items|average|pending|previous|change)|profit\\.(gross|margin|coverage)|"
            + "orders\\.(total|completed|cancelled|cancelRate|waiting|waiting24h|paymentOverdue|reconciliation)|stock\\.(active|physical|reserved|available|out|low|idle|slow)|voucher\\.(active|remaining|used)|promo\\.(active|endingSoon|uses)|P\\d{1,2}\\.(sold|revenue|available)");
    private static final Pattern FORBIDDEN = Pattern.compile("[\\w.+-]+@[\\w-]+\\.\\w+|(?<!\\d)(?:\\+?84|0)\\d{8,10}(?!\\d)|(?<!\\d)\\d{9,}(?!\\d)|\\bDH\\d{6,}|\\$2[aby]\\$|AIza[\\w-]{10,}|\\b(?:otp|password|mật khẩu|secret|token)\\b", Pattern.CASE_INSENSITIVE);

    /** Nội dung chứa dấu hiệu nhạy cảm: không được gửi. */
    public static class BlockedException extends RuntimeException { BlockedException() { super("Nội dung có dấu hiệu chứa thông tin nhạy cảm nên không được gửi cho Gemini."); } }

    /** @param value đúng chữ sẽ gửi đi; {@code when} thời kỳ của con số */
    public record Line(String id, String group, String label, String value, String when) {}

    /**
     * @param json     nguyên văn khối dữ liệu sẽ gửi cho Gemini
     * @param lines    cùng nội dung, để Admin xem trước khi đồng ý
     * @param withheld những gì bị giữ lại và lý do
     * @param ids      các mã Gemini được phép nhắc tới
     */
    public record Outbound(String json, List<Line> lines, List<String> withheld, Set<String> ids) {}

    private final ObjectMapper mapper = new ObjectMapper();

    public Outbound prepare(BusinessAnalysisSnapshot s, String mode, String question) {
        List<Line> lines = new ArrayList<>();
        List<Map<String, String>> metrics = new ArrayList<>();
        Set<String> ids = new LinkedHashSet<>();
        int small = 0;
        lines.add(new Line("period", "Phạm vi", "Kỳ phân tích", s.period().text(), ""));
        lines.add(new Line("comparable", "Phạm vi", "So sánh được với kỳ trước", s.comparable() ? "Có" : "Không", ""));
        lines.add(new Line("costExact", "Phạm vi", "Số liệu lợi nhuận đầy đủ", s.costExact() ? "Có" : "Không", ""));
        for (Metric m : s.metrics().values()) {
            if (!ALLOWED.matcher(m.id()).matches()) continue;
            if (m.basis() != null && m.basis() < MIN_GROUP) {
                small++;
                continue;
            }
            String a = m.id().contains(".") ? m.id().substring(0, m.id().indexOf('.')) : "";
            Alias alias = s.aliases().get(a);
            String label = alias == null ? m.label() : m.label().replace(alias.name(), a); // không để lộ tên thật trong nhãn
            String value = outside(m);
            ids.add(m.id());
            lines.add(new Line(m.id(), m.group(), label, value, m.when()));
            metrics.add(Map.of("id", m.id(), "label", label, "value", value, "when", m.when()));
        }
        List<Map<String, String>> items = new ArrayList<>();
        for (Alias a : s.aliases().values()) {
            ids.add(a.id());
            items.add(Map.of("id", a.id(), "mô tả", a.hint()));
            lines.add(new Line(a.id(), "Sản phẩm (bí danh)", a.id(), a.hint(), ""));
        }
        s.limits().forEach(x -> lines.add(new Line("limit", "Giới hạn dữ liệu", "Ghi chú", x, "")));
        String q = question == null || question.isBlank() ? null : GeminiIntentClient.mask(question.strip());
        if (q != null) lines.add(new Line("question", "Câu hỏi của bạn", "Câu hỏi", q, ""));
        if (lines.stream().anyMatch(x -> x.label() == null || x.label().isBlank() || x.value() == null || x.value().isBlank())) throw new BlockedException(); // có dòng Admin không đọc được thì không được gửi

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("mode", mode);
        body.put("period", s.period().text());
        body.put("comparableWithPreviousPeriod", s.comparable());
        body.put("profitDataComplete", s.costExact());
        body.put("metrics", metrics);
        body.put("products", items);
        body.put("dataLimits", s.limits());
        if (q != null) body.put("adminQuestion", q);

        List<String> withheld = new ArrayList<>(List.of("Tên, email, số điện thoại, địa chỉ của khách", "Mã đơn, mã giao dịch, tài khoản ngân hàng, OTP", "Giá nhập từng sản phẩm, từng đơn",
                "Tên sản phẩm và chương trình khuyến mãi (thay bằng bí danh P1, P2…)", "Số tiền chính xác (làm tròn tới triệu đồng)"));
        if (small > 0) withheld.add(small + " con số tính từ dưới " + MIN_GROUP + " đơn (có thể suy ra một đơn cụ thể)");
        try {
            String json = mapper.writeValueAsString(body);
            for (Alias a : s.aliases().values()) if (a.name() != null && a.name().length() >= 4 && json.contains(a.name()) && (q == null || !q.contains(a.name()))) throw new BlockedException();
            if (FORBIDDEN.matcher(json).find()) throw new BlockedException();
            return new Outbound(json, lines, withheld, ids);
        } catch (JsonProcessingException e) {
            throw new BlockedException();
        }
    }

    private static String outside(Metric m) {
        if (!m.money()) return m.display();
        BigDecimal t = m.value().divide(BigDecimal.valueOf(1_000_000), 0, RoundingMode.HALF_UP);
        return t.signum() == 0 && m.value().signum() != 0 ? "dưới 1 triệu đồng" : "khoảng " + AssistantDataService.num(t.longValue()) + " triệu đồng";
    }
}
