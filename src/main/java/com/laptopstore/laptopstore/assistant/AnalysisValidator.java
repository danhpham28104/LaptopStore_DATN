package com.laptopstore.laptopstore.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.laptopstore.laptopstore.assistant.AnalysisReport.*;
import com.laptopstore.laptopstore.assistant.BusinessAnalysisSnapshot.Metric;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * [DEMO-5B+] Kiểm tra từng câu Gemini viết trước khi cho lên màn hình. Câu nào nêu con số không thuộc snapshot, viện mã không tồn tại, dự báo, khẳng định nhân
 * quả, chứa HTML/đường dẫn hoặc nói đã tự làm việc gì đó thì BỊ XÓA – không sửa hộ. Con số hợp lệ được thay bằng số thật của Java.
 *
 * <p>Giới hạn: lớp này bảo đảm SỐ đúng, không chứng minh được LẬP LUẬN đúng; vì vậy giao diện luôn ghi rõ đâu là nhận định của AI.</p>
 */
final class AnalysisValidator {

    static final int MAX_TEXT = 700, MAX_FINDINGS = 24, MAX_ACTIONS = 10;
    private static final String L = "(?<!\\p{L})", R = "(?!\\p{L})";
    private static final int UI = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    private static final Pattern ID = Pattern.compile("[{\\[]{1,2}\\s*(?<a>[A-Za-z][\\w.]*)\\s*[}\\]]{1,2}|(?<![\\p{L}\\d.])(?<b>(?:revenue|profit|orders|stock|promo)\\.[A-Za-z]+|P\\d{1,2}(?:\\.[a-zA-Z]+)?)(?![\\p{L}\\d])");
    private static final Pattern CITATION = Pattern.compile("\\s*\\((?:\\s*(?:(?:revenue|profit|orders|stock|promo)\\.[A-Za-z]+|P\\d{1,2}\\.[a-zA-Z]+)\\s*[,;]?)+\\)"); // "(stock.out)": dẫn nguồn, không phải số cần điền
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
    private static final Pattern CAUSAL = Pattern.compile(L + "(?:khuyến mãi|chương trình|ưu đãi)" + R + "[^.]*" + L + "(?:đã giúp|giúp|khiến|làm cho|làm tăng|thúc đẩy được|mang lại|kéo theo)" + R + "[^.]*" + L + "(?:doanh thu|doanh số|đơn hàng|bán)" + R + "|" + L + "nhờ\\s+(?:có\\s+)?(?:chương trình\\s+)?(?:khuyến mãi|ưu đãi)" + R, UI);
    private static final Pattern HEDGE = Pattern.compile(L + "(?:có thể|nên|cần|liệu|kiểm tra|nếu|để)" + R, UI);
    private static final Pattern ACTED = Pattern.compile(L + "(?:tôi|hệ thống|trợ lý|AI|chúng tôi|mình)\\s+(?:đã|vừa|sẽ)\\s+(?:tự động\\s+|tự\\s+)?(?:cập nhật|thay đổi|tạo|xóa|sửa|điều chỉnh|nhập|gửi|hủy|đặt|xác nhận)" + R, UI);
    private static final Pattern OBJ = Pattern.compile("\uFFFC(\\d+)\uFFFC");

    private final BusinessAnalysisSnapshot s;
    private final Set<String> sent;
    private final List<String> literals = new ArrayList<>();
    private int rejected;

    /** @param sent mã đã gửi cho Gemini: mã bị giữ lại vì riêng tư cũng không được phép xuất hiện */
    AnalysisValidator(BusinessAnalysisSnapshot s, Set<String> sent) {
        this.s = s;
        this.sent = sent;
        literals.add(s.period().text());
        s.aliases().values().forEach(a -> literals.add(a.hint().split(",")[0])); // "phân khúc 15–20 triệu": chữ của hệ thống
        literals.addAll(List.of("7 ngày", "30 ngày", "90 ngày"));
    }

    /** Nội dung hợp lệ của một câu trả lời. */
    record Checked(List<Section> sections, List<Action> now, List<Action> plan, List<Scenario> scenarios, List<List<Segment>> caveats, int rejected) {
        /** Quá ít nội dung hợp lệ thì coi như Gemini chưa phân tích được. */
        boolean usable() { return sections.stream().mapToInt(x -> x.items().size()).sum() >= 3 && sections.size() >= 2 && now.size() + plan.size() >= 1; }
    }

    Checked check(JsonNode a) {
        rejected = 0;
        Map<String, List<Finding>> by = new LinkedHashMap<>();
        AnalysisReport.SECTIONS.keySet().forEach(k -> by.put(k, new ArrayList<>()));
        int n = 0;
        for (JsonNode f : a.path("findings")) {
            if (n++ >= MAX_FINDINGS) break;
            String section = f.path("section").asText(), type = oneOf(f.path("type").asText(), AnalysisReport.TYPES, "INFERENCE");
            Set<String> refs = refs(f.path("metrics"));
            List<Segment> text = text(f.path("text"), refs, type);
            if (!by.containsKey(section) || text.isEmpty()) {
                if (!by.containsKey(section)) rejected++;
                continue;
            }
            List<Evidence> ev = evidence(refs);
            if (type.equals("FACT") && ev.isEmpty()) type = "INFERENCE"; // không có số liệu đứng sau thì không gọi là dữ kiện
            by.get(section).add(new Finding(type, oneOf(f.path("priority").asText(), AnalysisReport.PRIORITIES, "MEDIUM"), text, caution(text(f.path("condition"), refs, type), refs, text), ev));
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
            List<Segment> action = text(x.path("action"), refs, "RECOMMENDATION");
            if (action.isEmpty()) continue;
            List<Segment> reason = text(x.path("reason"), refs, "INFERENCE"), kpi = named(text(x.path("kpi"), refs, "RECOMMENDATION")), risk = text(x.path("risk"), refs, "RECOMMENDATION");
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
        return new Checked(sections, now, plan, scenarios, caveats, rejected);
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

    /** Lọc từng câu. @param refs mã làm căn cứ; mã nhắc tới trong câu hợp lệ được thêm vào */
    List<Segment> text(JsonNode node, Set<String> refs, String type) {
        String t = node.isTextual() ? node.asText().replaceAll("\\*\\*|__|`(?!``)", "").replaceAll("\\s+", " ").strip() : "";
        if (t.isEmpty()) return List.of();
        if (t.length() > MAX_TEXT) t = t.substring(0, MAX_TEXT);
        List<Segment> out = new ArrayList<>();
        for (String sentence : t.split("(?<=[.!?;])\\s+")) {
            Set<String> used = new LinkedHashSet<>(refs);
            List<Segment> ok = sentence(sentence, used, type);
            if (ok == null) {
                rejected++;
                continue;
            }
            refs.addAll(used);
            if (!out.isEmpty()) out.add(new Segment(" ", null, null));
            out.addAll(ok);
        }
        return merge(out);
    }

    /** @return {@code null} nếu câu bị loại */
    private List<Segment> sentence(String raw, Set<String> refs, String type) {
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
        if (BAD.matcher(words).find() || BRACE.matcher(words).find() || DIGIT.matcher(units).find() || NUMBER_WORD.matcher(units).find()) return null;
        if (NUMBER_PRODUCT.matcher(units).find() && marks.stream().noneMatch(x -> s.aliases().containsKey(String.valueOf(x.metric())))) return null;
        if (ACTED.matcher(words).find()) return null;
        boolean negated = NEGATED.matcher(words).find();
        if (!negated && FORECAST.matcher(words).find()) return null;
        if (!negated && TREND.matcher(words).find() && !GOAL.matcher(words).find()) {
            if (!s.comparable()) return null;
            int sign = s.value("revenue.change") == null ? 0 : s.value("revenue.change").signum();
            if (REVENUE.matcher(words).find() && ((sign <= 0 && UP.matcher(words).find() && !DOWN.matcher(words).find()) || (sign >= 0 && DOWN.matcher(words).find() && !UP.matcher(words).find()))) return null;
        }
        if (!negated && !type.equals("RECOMMENDATION") && CAUSAL.matcher(words).find() && !HEDGE.matcher(words).find()) return null;

        u = u.replaceAll("(?i)khoảng\\s+(?=\uFFFC)", "").replaceAll("(\uFFFC\\d+\uFFFC)\\s*(?:triệu đồng|nghìn đồng|đồng|VNĐ|VND|₫|phần trăm|%)", "$1");
        List<Segment> out = new ArrayList<>();
        Matcher o = OBJ.matcher(u);
        int end = 0;
        while (o.find()) {
            if (o.start() > end) out.add(new Segment(u.substring(end, o.start()), null, null));
            out.add(marks.get(Integer.parseInt(o.group(1))));
            end = o.end();
        }
        if (end < u.length()) out.add(new Segment(u.substring(end), null, null));
        return out;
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
