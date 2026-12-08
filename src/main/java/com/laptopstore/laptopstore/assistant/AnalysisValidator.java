package com.laptopstore.laptopstore.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.laptopstore.laptopstore.assistant.AnalysisReport.*;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Metric;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * [DEMO-5B+] Kiểm tra từng câu Gemini viết trước khi cho lên màn hình. Câu nào nêu con số không thuộc snapshot, viện mã không tồn tại, dự báo, khẳng định nhân
 * quả, suy diễn quá số liệu (hết hàng thành hàng ế, đơn chờ thành xử lý chậm, vài ngày bán thành nhu cầu ổn định), chứa HTML/đường dẫn hoặc nói đã tự làm việc gì đó thì BỊ XÓA – không sửa hộ. Con số hợp lệ được thay bằng số thật của Java.
 *
 * <p>Giới hạn: lớp này bảo đảm SỐ đúng, không chứng minh được LẬP LUẬN đúng; vì vậy giao diện luôn ghi rõ đâu là nhận định của AI.</p>
 */
final class AnalysisValidator {

    static final int MAX_TEXT = 700, MAX_FINDINGS = 24, MAX_ACTIONS = 10;
    private static final String L = "(?<!\\p{L})", R = "(?!\\p{L})";
    private static final int UI = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final Pattern ID = Pattern.compile("[{\\[]{1,2}\\s*(?<a>[A-Za-z][\\w.]*)\\s*[}\\]]{1,2}|(?<![\\p{L}\\d.])(?<b>(?:revenue|profit|orders|stock|promo|voucher)\\.[A-Za-z]+|P\\d{1,2}(?:\\.[a-zA-Z]+)?)(?![\\p{L}\\d])");
    private static final Pattern CITATION = Pattern.compile("\\s*\\((?:\\s*(?:(?:revenue|profit|orders|stock|promo|voucher)\\.[A-Za-z]+|P\\d{1,2}\\.[a-zA-Z]+)\\s*[,;]?)+\\)"); // "(stock.out)": dẫn nguồn, không phải số cần điền
    private static final Pattern BAD = Pattern.compile("[<>@\\\\]|https?:|www\\.|```|javascript:|\\$\\{|" + L + "(?:select|insert|update|delete|drop)\\s+(?:\\S+\\s+)?(?:from|into|set|table)" + R, UI);
    private static final Pattern BRACE = Pattern.compile("[{}\\[\\]]");
    private static final Pattern DIGIT = Pattern.compile("[\\p{Nd}½¼¾%‰]");
    private static final Pattern NUMBER_WORD = Pattern.compile(L + "(?:phần trăm|triệu|nghìn|ngàn|(?:tỷ|tỉ)(?!\\s*(?:lệ|trọng|suất|số))|gấp\\s+(?:đôi|ba|bốn|năm|nhiều lần)|(?:một|phân)\\s+nửa"
            + "|(?:hai|ba|bốn|năm|sáu|bảy|tám|chín|mười|mươi|chục|trăm)\\s+(?:đơn|máy|chiếc|lượt|khách|lần|tháng|phần))" + R, UI);
    private static final Pattern NUMBER_PRODUCT = Pattern.compile(L + "(?:hai|ba|bốn|năm|sáu|bảy|tám|chín|mười|mươi|chục|trăm)\\s+(?:sản phẩm|mẫu|model|laptop|chương trình)" + R, UI);
    private static final Pattern NEGATED = Pattern.compile(L + "(?:không|chưa|đừng|tránh)" + R, UI);
    private static final Pattern FORECAST = Pattern.compile(L + "(?:sẽ|chắc chắn|dự kiến|dự báo|dự đoán|ước tính sẽ)\\s+(?:\\p{L}+\\s+){0,4}(?:tăng|giảm(?!\\s+giá)|đạt|vượt|sụt|bùng nổ)" + R + "|" + L + "(?:dự báo|dự đoán)" + R, UI);
    private static final Pattern TREND = Pattern.compile(L + "(?:(?:đã|đang|có xu hướng|xu hướng|liên tục)\\s+(?:\\p{L}+\\s+){0,2}(?:tăng|giảm(?!\\s+giá)|sụt|khởi sắc|đi lên|đi xuống)|tăng trưởng|(?:tăng|giảm|cao hơn|thấp hơn)\\s+(?:[\\p{L}\\uFFFC]+\\s+){0,4}so với\\s+(?:cùng )?(?:kỳ|tháng|tuần|quý|năm))" + R, UI);
    private static final Pattern GOAL = Pattern.compile(L + "(?:để|nhằm|nên|cần|mục tiêu|thúc đẩy|hướng tới)" + R, UI);
    private static final Pattern REVENUE = Pattern.compile(L + "(?:doanh thu|doanh số)" + R, UI);
    private static final Pattern UP = Pattern.compile(L + "(?:tăng|cao hơn|đi lên|khởi sắc)" + R, UI), DOWN = Pattern.compile(L + "(?:giảm|sụt|thấp hơn|đi xuống)" + R, UI);
    private static final Pattern CAUSAL = Pattern.compile(L + "(?:khuyến mãi|chương trình|ưu đãi|voucher|mã giảm giá)" + R + "[^.]*" + L + "(?:đã giúp|giúp|khiến|làm cho|làm tăng|thúc đẩy được|mang lại|kéo theo)" + R + "[^.]*" + L + "(?:doanh thu|doanh số|đơn hàng|bán)" + R + "|" + L + "nhờ\\s+(?:có\\s+)?(?:chương trình\\s+)?(?:khuyến mãi|ưu đãi|voucher|mã giảm giá)" + R, UI);
    private static final Pattern HEDGE = Pattern.compile(L + "(?:có thể|nên|cần|liệu|kiểm tra|nếu|để)" + R, UI);
    private static final Pattern ACTED = Pattern.compile(L + "(?:tôi|hệ thống|trợ lý|AI|chúng tôi|mình)\\s+(?:đã|vừa|sẽ)\\s+(?:tự động\\s+|tự\\s+)?(?:cập nhật|thay đổi|tạo|xóa|sửa|điều chỉnh|nhập|gửi|hủy|đặt|xác nhận)" + R, UI);

    // ───── lập luận vượt quá số liệu ─────
    /** Đứng ngay trước một kết luận thì câu đang dè dặt hoặc phủ định nó, không phải khẳng định. */
    private static final Pattern UNSURE = Pattern.compile(L + "(?:không (?:đủ|thể|nên|có nghĩa|phải|đồng nghĩa|kết luận|khẳng định|suy ra|vội|được coi|cho biết)|chưa(?! (?:bán|có đơn|phát sinh|hoàn thành|xử lý|xác nhận|giao))|đừng|tránh|nếu|liệu|kiểm tra|xác minh|khảo sát|thay vì)" + R, UI);
    /** Với lời khuyên hành động (thanh lý, giải phóng hàng giữ…) chỉ lời khuyên KHÔNG làm mới được giữ; "nếu… thì thanh lý" vẫn là xúi làm. */
    private static final Pattern DONT = Pattern.compile(L + "(?:không (?:nên|vội|được|có nghĩa|đồng nghĩa|phải là)|chưa (?:nên|vội|đủ)|đừng|tránh|thay vì)" + R, UI);
    private static final Pattern OUT = Pattern.compile(L + "(?:hết hàng|hết máy|hết sạch hàng|cháy hàng|không còn (?:hàng|máy)|out of stock|stockout|hàng đã hết)" + R, UI);
    /** Sản phẩm hết hàng mà bị nói là ế, không ai mua, không có nhu cầu. */
    private static final Pattern UNSOLD = Pattern.compile(L + "(?:không (?:bán được|phát sinh|có (?:giao dịch|đơn|lượt|người mua|khách|nhu cầu|doanh số|doanh thu|ai mua)|được (?:mua|quan tâm)|tạo ra|mang lại)|chưa (?:bán được|phát sinh|có (?:giao dịch|đơn|người mua))|nhu cầu (?:thấp|yếu|kém|ít)|ít (?:người mua|nhu cầu|được quan tâm)|kém hấp dẫn|kém hiệu quả)" + R, UI);
    /** Ngược lại, "hết hàng nên không bán được" là suy luận đúng. */
    private static final Pattern LOST_SALE = Pattern.compile(L + "(?:nên|khiến|làm|dẫn (?:đến|tới)(?: việc)?)\\s+(?:\\p{L}+\\s+){0,3}không bán được", UI);
    private static final Pattern DEAD = Pattern.compile(L + "(?:ế|ế ẩm|hàng ế|dead stock|tồn (?:kho )?lâu|tồn kho (?:chết|ế|đọng)|(?<!đơn )(?<!đơn hàng )(?<!đang )tồn đọng|ứ đọng|đọng vốn|chôn vốn|vốn chết|(?:lãng phí|tốn|chi phí|gánh nặng|áp lực)[^.]{0,25}(?:lưu kho|kho|không gian)|(?:chiếm dụng|chiếm)[^.]{0,20}(?:kho|không gian|vốn|diện tích)|bán chậm|chậm bán|luân chuyển chậm|chậm luân chuyển|kém luân chuyển|slow.moving)" + R, UI);
    private static final Pattern DISPOSE = Pattern.compile(L + "(?:thanh lý|xả (?:hàng|kho)|loại bỏ|loại khỏi|đào thải|gỡ bỏ|gỡ khỏi|bỏ bớt|cắt bỏ|cắt giảm (?:danh mục|sản phẩm|mã)|thu gọn danh mục|(?:ngừng|ngưng|dừng) (?:việc )?(?:kinh doanh|bán|nhập))" + R, UI);
    private static final Pattern STOP_OUT = Pattern.compile(L + "(?:(?:ẩn|gỡ|xóa|bỏ)\\s+(?:tạm\\s+)?(?:các|những|bớt|khỏi|mã|mẫu|sản phẩm|\uFFFC)|(?:hạn chế|tạm dừng|tạm ngừng|hoãn|giảm)\\s+(?:việc\\s+)?nhập|không nhập (?:lại|thêm|nữa)|cân nhắc trước khi nhập)" + R, UI);
    private static final Pattern SLOW_WORK = Pattern.compile(L + "(?:nút thắt|nút cổ chai|điểm nghẽn|tắc nghẽn|ùn tắc|ùn ứ|ách tắc|đình trệ|trì trệ|chậm trễ|chậm (?:xử lý|xác nhận|giao|hoàn tất|hoàn thành)|(?:xử lý|xác nhận|giao hàng|hoàn tất|vận hành|tiến độ)\\s+(?:\\p{L}+\\s+){0,3}(?:chậm|trễ|kém|yếu|thấp|chưa hiệu quả|chưa tốt|không hiệu quả|quá tải|có vấn đề)|quá tải|quá hạn xử lý|trễ hạn|vi phạm (?:sla|thời hạn)|tỷ lệ hoàn (?:thành|tất)\\s+(?:\\p{L}+\\s+){0,3}(?:thấp|kém))" + R, UI);
    private static final Pattern WAIT_LONG = Pattern.compile(L + "(?:chờ (?:quá )?lâu|để lâu|chờ đợi lâu|kéo dài)" + R, UI);
    private static final Pattern ORDER = Pattern.compile(L + "(?:đơn|đơn hàng|xử lý|xác nhận|giao hàng|vận hành|hoàn tất|hoàn thành|quy trình)" + R, UI);
    private static final Pattern DEMAND = Pattern.compile(L + "(?:(?:nhu cầu|sức mua|sức bán|sức hút|lượng mua)\\s+(?:[\\p{L}\uFFFC]+\\s+){0,5}(?:ổn định|đều|đều đặn|cao|lớn|mạnh|tốt|bền vững|dài hạn|lâu dài|thấp|yếu|rõ rệt|vững)|(?:bán|bán ra|doanh số|doanh thu|tiêu thụ|kinh doanh)\\s+(?:\\p{L}+\\s+){0,2}(?:ổn định|đều|đều đặn|bền vững)|ổn định (?:về )?(?:nhu cầu|doanh số|sức mua)|chứng minh\\s+(?:\\p{L}+\\s+){0,4}nhu cầu|(?:được|rất|đang được)\\s+(?:khách(?: hàng)?\\s+)?(?:ưa chuộng|ưa thích|yêu thích|săn đón)|mùa vụ|theo mùa|mùa (?:cao|thấp) điểm|sức bán dài hạn|thị hiếu|tốc độ bán (?:cao|nhanh|tốt|ổn định|đều))" + R, UI);
    private static final Pattern RELEASE = Pattern.compile(L + "(?:giải phóng|nhả|thu hồi|giải tỏa|hủy giữ|bỏ giữ|ngừng giữ)" + R, UI);
    private static final Pattern STOCKISH = Pattern.compile("\uFFFC|" + L + "(?:máy|hàng|kho|tồn|sản phẩm|giữ)" + R, UI);
    private static final Pattern ELIGIBLE = Pattern.compile(L + "(?:đủ điều kiện|theo (?:đúng )?quy định|theo chính sách|đúng quy định)" + R, UI);
    private static final Pattern ALL = Pattern.compile(L + "(?:toàn bộ|tất cả|hàng loạt|mọi)" + R, UI);
    private static final Pattern CANCEL_ALL = Pattern.compile(L + "(?:hủy|huỷ)\\s+(?:bỏ\\s+)?(?:toàn bộ|tất cả|hàng loạt|hết|mọi|\uFFFC)", UI);

    private static final Pattern CLAUSE = Pattern.compile("[;:]|" + L + "(?:vì|do|bởi|nhưng|gây|cho thấy)" + R, UI);

    /** Tên nhóm lý do, dùng để báo cho Admin biết vì sao câu bị loại. */
    static final String NUMBER = "số liệu không kiểm chứng được", FORMAT = "nội dung không được phép", FORECASTS = "dự báo hoặc xu hướng chưa đủ dữ liệu", CAUSE = "khẳng định nhân quả",
            STOCK = "coi hết hàng là hàng ế, hoặc đề xuất thanh lý thiếu căn cứ", WORK = "kết luận xử lý đơn chậm khi không có thời gian xử lý", HOLD = "đề xuất giải phóng hàng đang giữ hoặc hủy đơn hàng loạt", STRUCTURE = "sai khuôn";

    private static final Pattern OBJ = Pattern.compile("\uFFFC(\\d+)\uFFFC");

    private final BusinessAnalysisSnapshot s;
    private final Set<String> sent;
    private final List<String> literals = new ArrayList<>();
    private final boolean shortHistory, slowProven;
    private final Map<String, Integer> rejected = new LinkedHashMap<>();

    /** @param sent mã đã gửi cho Gemini: mã bị giữ lại vì riêng tư cũng không được phép xuất hiện */
    AnalysisValidator(BusinessAnalysisSnapshot s, Set<String> sent) {
        this.s = s;
        this.sent = sent;
        this.shortHistory = s.firstSale() == null || s.firstSale().plusDays(BusinessSnapshotService.MIN_HISTORY_DAYS).isAfter(s.period().to());
        this.slowProven = sent.contains("stock.slow") && s.value("stock.slow") != null && s.value("stock.slow").signum() > 0;
        literals.add(s.period().text());
        s.aliases().values().forEach(a -> literals.add(a.hint().split(",")[0])); // "phân khúc 15–20 triệu": chữ của hệ thống
        literals.addAll(List.of("7 ngày", "30 ngày", "90 ngày"));
    }

    /** Nội dung hợp lệ của một câu trả lời. */
    record Checked(List<Section> sections, List<Action> now, List<Action> plan, List<Scenario> scenarios, List<List<Segment>> caveats, Map<String, Integer> rejectedBy) {
        int rejected() { return rejectedBy.values().stream().mapToInt(Integer::intValue).sum(); }
        /** Quá ít nội dung hợp lệ thì coi như Gemini chưa phân tích được. */
        boolean usable() { return sections.stream().mapToInt(x -> x.items().size()).sum() >= 3 && sections.size() >= 2 && now.size() + plan.size() >= 1; }
    }

    Checked check(JsonNode a) {
        rejected.clear();
        Map<String, List<Finding>> by = new LinkedHashMap<>();
        AnalysisReport.SECTIONS.keySet().forEach(k -> by.put(k, new ArrayList<>()));
        int n = 0;
        for (JsonNode f : a.path("findings")) {
            if (n++ >= MAX_FINDINGS) break;
            String section = f.path("section").asText(), type = oneOf(f.path("type").asText(), AnalysisReport.TYPES, "INFERENCE");
            Set<String> refs = refs(f.path("metrics"));
            boolean out = aboutOut(refs, f.path("text"), f.path("condition"));
            List<Segment> text = text(f.path("text"), refs, type, out);
            if (!by.containsKey(section) || text.isEmpty()) {
                if (!by.containsKey(section)) reject(STRUCTURE);
                continue;
            }
            List<Evidence> ev = evidence(refs);
            if (type.equals("FACT") && ev.isEmpty()) type = "INFERENCE"; // không có số liệu đứng sau thì không gọi là dữ kiện
            by.get(section).add(new Finding(type, oneOf(f.path("priority").asText(), AnalysisReport.PRIORITIES, "MEDIUM"), text, caution(text(f.path("condition"), refs, type, out), refs, text), ev));
        }
        List<Section> sections = new ArrayList<>();
        by.forEach((k, v) -> {
            v.sort(Comparator.comparingInt(f -> AnalysisReport.PRIORITIES.indexOf(f.priority())));
            if (!v.isEmpty()) sections.add(new Section(k, AnalysisReport.SECTIONS.get(k), v));
        });

        Map<String, List<Action>> acts = new LinkedHashMap<>();
        AnalysisReport.TIMINGS.keySet().forEach(k -> acts.put(k, new ArrayList<>()));
        n = 0;
        for (JsonNode x : a.path("actions")) {
            if (n++ >= MAX_ACTIONS) break;
            String t = oneOf(x.path("timing").asText(), List.copyOf(AnalysisReport.TIMINGS.keySet()), "WHOLE_MONTH");
            Set<String> refs = refs(x.path("metrics"));
            boolean out = aboutOut(refs, x.path("action"), x.path("reason"), x.path("kpi"), x.path("risk"));
            List<Segment> action = text(x.path("action"), refs, "RECOMMENDATION", out);
            if (action.isEmpty()) continue;
            List<Segment> reason = text(x.path("reason"), refs, "INFERENCE", out), kpi = named(text(x.path("kpi"), refs, "RECOMMENDATION", out)), risk = text(x.path("risk"), refs, "RECOMMENDATION", out);
            acts.get(t).add(new Action(action, reason, oneOf(x.path("priority").asText(), AnalysisReport.PRIORITIES, "MEDIUM"), kpi, AnalysisReport.TIMINGS.get(t), risk, evidence(refs)));
        }
        acts.values().forEach(v -> v.sort(Comparator.comparingInt(x -> AnalysisReport.PRIORITIES.indexOf(x.priority()))));
        List<Action> now = acts.remove("NOW"), plan = acts.values().stream().flatMap(List::stream).toList();

        List<Scenario> scenarios = new ArrayList<>();
        for (JsonNode x : a.path("scenarios")) {
            if (scenarios.size() >= 3) break;
            List<Segment> name = text(x.path("name"), new LinkedHashSet<>(), "RECOMMENDATION"), as = text(x.path("assumption"), new LinkedHashSet<>(), "RECOMMENDATION"), re = text(x.path("response"), new LinkedHashSet<>(), "RECOMMENDATION");
            if (!as.isEmpty() && !re.isEmpty()) scenarios.add(new Scenario(name, as, re));
        }
        List<List<Segment>> caveats = new ArrayList<>();
        for (JsonNode x : a.path("limitations")) {
            List<Segment> t = caveats.size() >= 5 ? List.of() : text(x, new LinkedHashSet<>(), "INFERENCE");
            if (!t.isEmpty()) caveats.add(t);
        }
        return new Checked(sections, now, plan, scenarios, caveats, new LinkedHashMap<>(rejected));
    }

    /** KPI chỉ có mã: "20" đứng một mình thì không ai hiểu, thêm tên chỉ số. */
    private List<Segment> named(List<Segment> kpi) {
        boolean words = kpi.stream().anyMatch(x -> x.metric() == null && x.text().codePoints().anyMatch(Character::isLetter));
        if (words) return kpi;
        List<Segment> r = new ArrayList<>();
        for (Segment x : kpi) {
            Metric m = x.metric() == null ? null : s.metrics().get(x.metric());
            if (m == null) continue;
            r.add(new Segment((r.isEmpty() ? "" : "; ") + m.label() + " (đang là ", null, null));
            r.add(x);
            r.add(new Segment(")", null, null));
        }
        return r.isEmpty() ? kpi : merge(r);
    }

    private static String oneOf(String v, List<String> allowed, String other) { return allowed.contains(v) ? v : other; }

    private Set<String> refs(JsonNode list) {
        Set<String> r = new LinkedHashSet<>();
        for (JsonNode x : list) {
            String id = x.asText("").replaceAll("[{}\\[\\]\\s]", "");
            if (sent.contains(id) && r.size() < 8) r.add(id);
        }
        return r;
    }

    private List<Evidence> evidence(Set<String> refs) {
        return refs.stream().map(id -> s.metrics().get(id)).filter(Objects::nonNull).limit(5).map(m -> new Evidence(m.id(), m.label(), m.display(), m.when())).toList();
    }

    /** Nhận xét đụng tới lợi nhuận khi giá vốn chưa đủ: luôn kèm lưu ý, dù Gemini có nói hay không. */
    private List<Segment> caution(List<Segment> condition, Set<String> refs, List<Segment> text) {
        boolean profit = refs.stream().anyMatch(x -> x.startsWith("profit.") && !x.equals("profit.coverage")) || text.stream().anyMatch(x -> x.text().toLowerCase(Locale.ROOT).contains("lợi nhuận"));
        if (s.costExact() || !profit) return condition;
        List<Segment> r = new ArrayList<>(condition);
        r.add(new Segment((r.isEmpty() ? "" : " ") + "Lợi nhuận là ước tính hoặc chưa đầy đủ vì thiếu giá nhập.", null, null));
        return r;
    }

    private void reject(String why) { rejected.merge(why, 1, Integer::sum); }

    /** Ý này có nói về sản phẩm hết hàng không – xét cả mục, vì câu kết luận có thể đứng riêng ("Nên thanh lý các mã này."). */
    private boolean aboutOut(Set<String> refs, JsonNode... parts) {
        StringBuilder all = new StringBuilder(String.join(" ", refs));
        for (JsonNode p : parts) all.append(' ').append(p.asText(""));
        String t = all.toString();
        return t.contains("stock.out") || OUT.matcher(t).find() || s.aliases().keySet().stream().anyMatch(a -> t.matches("(?s).*\\b" + a + "\\b.*") && s.value(a + ".available") != null && s.value(a + ".available").signum() == 0);
    }

    List<Segment> text(JsonNode node, Set<String> refs, String type) { return text(node, refs, type, aboutOut(refs, node)); }

    /** Lọc từng câu. @param refs mã làm căn cứ; mã nhắc tới trong câu hợp lệ được thêm vào. @param out mục này nói về sản phẩm hết hàng */
    private List<Segment> text(JsonNode node, Set<String> refs, String type, boolean out) {
        String t = node.isTextual() ? Normalizer.normalize(node.asText(), Normalizer.Form.NFC).replaceAll("\\*\\*|__|`(?!``)", "").replaceAll("\\s+", " ").strip() : "";
        if (t.isEmpty()) return List.of();
        if (t.length() > MAX_TEXT) t = t.substring(0, MAX_TEXT);
        List<Segment> kept = new ArrayList<>();
        for (String sentence : t.split("(?<=[.!?;])\\s+")) {
            Set<String> used = new LinkedHashSet<>(refs);
            String[] why = new String[1];
            List<Segment> ok = sentence(sentence, used, type, out, why);
            if (ok == null) {
                reject(why[0]);
                continue;
            }
            refs.addAll(used);
            if (!kept.isEmpty()) kept.add(new Segment(" ", null, null));
            kept.addAll(ok);
        }
        return merge(kept);
    }

    /** @return {@code null} nếu câu bị loại; lý do nằm trong {@code why} */
    private List<Segment> sentence(String raw, Set<String> refs, String type, boolean out, String[] why) {
        why[0] = NUMBER;
        Matcher cite = CITATION.matcher(raw);
        StringBuilder sb = new StringBuilder();
        while (cite.find()) {
            Matcher id = ID.matcher(cite.group().replaceAll("[()]", " "));
            while (id.find()) {
                if (!sent.contains(id.group("b"))) return null;
                refs.add(id.group("b"));
            }
            cite.appendReplacement(sb, "");
        }
        cite.appendTail(sb);

        List<Segment> marks = new ArrayList<>(); // mỗi số/tên của hệ thống được thay bằng ￼i￼ để phần chữ còn lại không còn chữ số nào hợp lệ
        Matcher m = ID.matcher(sb.toString());
        StringBuilder t = new StringBuilder();
        while (m.find()) {
            String id = m.group("a") != null ? m.group("a") : m.group("b");
            if (!sent.contains(id)) return null; // mã lạ hoặc mã bị giữ lại
            Metric x = s.metrics().get(id);
            if (x != null) refs.add(id);
            m.appendReplacement(t, Matcher.quoteReplacement(mark(marks, x != null ? new Segment(x.display(), id, x.label() + " · " + x.when()) : new Segment(s.aliases().get(id).name(), id, "Sản phẩm"))));
        }
        m.appendTail(t);
        String u = t.toString();
        for (String lit : literals) if (u.contains(lit)) u = u.replace(lit, mark(marks, new Segment(lit, null, null)));
        u = verified(u, marks, refs);
        Matcher w = Pattern.compile(L + "(?:tuần|giai đoạn|bước)\\s+[1-5](?!\\d|\\s*%)", UI).matcher(u);
        u = w.replaceAll(r -> Matcher.quoteReplacement(mark(marks, new Segment(r.group(), null, null))));

        String words = OBJ.matcher(u).replaceAll("\uFFFC");
        String units = words.replaceAll("\uFFFC\\s*(?:triệu đồng|nghìn đồng|đồng|VNĐ|VND|₫|phần trăm|%)", "\uFFFC"); // "{x} đồng": đơn vị đã có sẵn trong số của hệ thống
        if (BAD.matcher(words).find() || ACTED.matcher(words).find()) return no(why, FORMAT);
        if (BRACE.matcher(words).find() || DIGIT.matcher(units).find() || NUMBER_WORD.matcher(units).find()) return null;
        if (NUMBER_PRODUCT.matcher(units).find() && marks.stream().noneMatch(x -> s.aliases().containsKey(String.valueOf(x.metric())))) return null;
        String logic = overreach(words, out, marks);
        if (logic != null) return no(why, logic);
        boolean negated = NEGATED.matcher(words).find();
        if (!negated && FORECAST.matcher(words).find()) return no(why, FORECASTS);
        if (!negated && TREND.matcher(words).find() && !GOAL.matcher(words).find()) {
            if (!s.comparable()) return no(why, FORECASTS);
            int sign = s.value("revenue.change") == null ? 0 : s.value("revenue.change").signum();
            if (REVENUE.matcher(words).find() && ((sign <= 0 && UP.matcher(words).find() && !DOWN.matcher(words).find()) || (sign >= 0 && DOWN.matcher(words).find() && !UP.matcher(words).find()))) return no(why, FORECASTS);
        }
        if (!negated && !type.equals("RECOMMENDATION") && CAUSAL.matcher(words).find() && !HEDGE.matcher(words).find()) return no(why, CAUSE);

        u = u.replaceAll("(?i)khoảng\\s+(?=\uFFFC)", "").replaceAll("(\uFFFC\\d+\uFFFC)\\s*(?:triệu đồng|nghìn đồng|đồng|VNĐ|VND|₫|phần trăm|%)", "$1");
        List<Segment> segs = new ArrayList<>();
        Matcher o = OBJ.matcher(u);
        int end = 0;
        while (o.find()) {
            if (o.start() > end) segs.add(new Segment(u.substring(end, o.start()), null, null));
            segs.add(marks.get(Integer.parseInt(o.group(1))));
            end = o.end();
        }
        if (end < u.length()) segs.add(new Segment(u.substring(end), null, null));
        return segs;
    }

    private static List<Segment> no(String[] why, String reason) {
        why[0] = reason;
        return null;
    }

    /** Câu kết luận điều số liệu không chứng minh được. @return lý do, {@code null} nếu không có */
    private String overreach(String words, boolean out, List<Segment> marks) {
        // Hết hàng ≠ hàng ế. Chỉ stock.slow (còn hàng, 90 ngày không bán) mới đủ căn cứ nói bán chậm
        if (out && (claims(LOST_SALE.matcher(words).replaceAll(""), UNSOLD, DONT) || claims(words, DEAD, UNSURE) || claims(words, DISPOSE, DONT) || claims(words, STOP_OUT, DONT))) return STOCK;
        if (!slowProven && (claims(words, DEAD, UNSURE) || claims(words, DISPOSE, DONT))) return STOCK;

        // Đơn chờ ≠ xử lý chậm: hệ thống không có thời gian xử lý từng đơn
        if (ORDER.matcher(words).find() && claims(words, SLOW_WORK, UNSURE)) return WORK;
        BigDecimal old = s.value("orders.waiting24h");
        if (ORDER.matcher(words).find() && (old == null || old.signum() == 0) && claims(words, WAIT_LONG, UNSURE)) return WORK;

        // Hàng đang giữ là của khách: chỉ được rà soát đơn đủ điều kiện, không giải phóng đồng loạt
        boolean held = marks.stream().anyMatch(x -> "stock.reserved".equals(x.metric()));
        if (claims(words, RELEASE, DONT) && STOCKISH.matcher(words).find() && (!ELIGIBLE.matcher(words).find() || held || ALL.matcher(words).find())) return HOLD;
        if (claims(words, CANCEL_ALL, DONT)) return HOLD;

        return shortHistory && claims(words, DEMAND, UNSURE) ? FORECASTS : null;
    }

    /** Câu có khẳng định {@code p} không – bỏ qua chỗ {@code except} đứng ngay trước ("chưa đủ căn cứ để kết luận bán chậm"). */
    private static boolean claims(String words, Pattern p, Pattern except) {
        Matcher m = p.matcher(words);
        while (m.find()) {
            String before = words.substring(Math.max(0, m.start() - 60), m.start());
            int cut = 0;
            Matcher c = CLAUSE.matcher(before);
            while (c.find()) cut = c.end();
            if (!except.matcher(before.substring(cut)).find()) return true;
        }
        return false;
    }

    /** Gemini viết thẳng con số, nhưng TRÙNG KHỚP cả giá trị lẫn đơn vị với số liệu nó dẫn làm căn cứ: thay bằng số của hệ thống. Không khớp thì để nguyên và câu sẽ bị loại. */
    private String verified(String u, List<Segment> marks, Set<String> refs) {
        for (String id : refs) {
            Metric x = s.metrics().get(id);
            if (x == null) continue;
            String v = Pattern.quote(x.display()), re = switch (x.unit()) {
                case "VND" -> "(?:khoảng\\s+)?" + Pattern.quote(AssistantDataService.num(x.value().divide(java.math.BigDecimal.valueOf(1_000_000), 0, java.math.RoundingMode.HALF_UP).longValue())) + "\\s+triệu\\s+đồng|" + v;
                case "PERCENT" -> v;
                default -> v + "(?=\\s+(?:sản phẩm|máy|đơn|chương trình|lượt))";
            };
            u = Pattern.compile("(?<![\\d.,\uFFFC-])(?:" + re + ")(?![\\d.,]*\\d)", UI).matcher(u).replaceAll(r -> Matcher.quoteReplacement(mark(marks, new Segment(x.display(), id, x.label() + " · " + x.when()))));
        }
        return u;
    }

    private static String mark(List<Segment> marks, Segment x) {
        marks.add(x);
        return "\uFFFC" + (marks.size() - 1) + "\uFFFC";
    }

    private static List<Segment> merge(List<Segment> in) {
        List<Segment> out = new ArrayList<>();
        for (Segment x : in) {
            Segment last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && last.metric() == null && x.metric() == null) out.set(out.size() - 1, new Segment(last.text() + x.text(), null, null));
            else out.add(x);
        }
        return out;
    }
}
