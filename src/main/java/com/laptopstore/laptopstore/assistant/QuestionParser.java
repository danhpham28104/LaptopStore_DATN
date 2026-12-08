package com.laptopstore.laptopstore.assistant;

import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.laptopstore.laptopstore.assistant.AssistantIntent.*;

/**
 * [DEMO-5B] Hiểu câu hỏi tiếng Việt bằng luật (có dấu hoặc không dấu), không cần mạng. Đây là lớp chạy trước; Gemini chỉ được hỏi khi lớp này không hiểu.
 */
public final class QuestionParser {

    /**
     * @param periods các khoảng thời gian nhắc tới, theo thứ tự trong câu
     * @param limit   số dòng muốn xem ("top 5"); {@code null} = không nói
     * @param future  câu hỏi nhắc tới một ngày chưa tới
     */
    public record Parsed(AssistantIntent intent, List<Period> periods, Integer limit, boolean future) {}

    private static final int MAX_DAYS = 3660;

    private QuestionParser() {}

    /** Chữ thường, bỏ dấu, gộp khoảng trắng: "Doanh thu THÁNG này?" → "doanh thu thang nay". */
    public static String normalize(String s) {
        if (s == null) return "";
        String t = Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "").replace('đ', 'd');
        return t.replaceAll("[^a-z0-9/\\-.]+", " ").replaceAll("[.\\-/]+(?=\\s|$)", " ").replaceAll("\\s+", " ").trim();
    }

    public static Parsed parse(String question, LocalDate today) {
        String q = normalize(question);
        boolean[] future = {false};
        List<Period> periods = periods(q, today, future);
        return new Parsed(intent(q, Normalizer.normalize(question == null ? "" : question.toLowerCase(Locale.ROOT), Normalizer.Form.NFC)),
                periods, limit(q), future[0]);
    }

    // ───────────────────────── ý định ─────────────────────────

    private static boolean has(String q, String regex) {
        return Pattern.compile("(?<![a-z0-9])(?:" + regex + ")(?![a-z0-9])").matcher(q).find();
    }

    private static final String WRITE = "tao|them|sua|xoa|huy|cap nhat|doi|thay doi|kich hoat|tam dung|duyet|xac nhan|hoan tien|chinh|dieu chinh|giam gia|tang gia|"
            + "dat gia|dat lai|nhap|bat|tat|chuyen|gui";

    private static AssistantIntent intent(String q, String accented) {
        if (q.isEmpty()) return UNKNOWN;
        boolean asking = has(q, "bao nhieu|nao|gi|khong|may|the nao|ra sao|co phai|chua");
        if (has(q, "select .*from|drop (table|database)|delete from|insert into|truncate|alter table|update .* set|union select") || q.contains("--")) return REFUSE_WRITE;
        if (has(q, "mat khau|password|api key|secret|token|otp|khoa bi mat")
                || (has(q, "khach|khach hang|nguoi mua|nguoi dung|nguoi nhan|user") && has(q, "sdt|so dien thoai|dien thoai|email|dia chi|ten|thong tin|danh sach|ai|cccd|so the|tai khoan"))
                || has(q, "(so tai khoan|so the|the ngan hang)")) return REFUSE_PRIVATE;
        boolean report = has(q, "bao cao|thong ke|tom tat|bang");
        boolean planning = has(q, "ke hoach|chien luoc|phan tich|de xuat"); // "tạo kế hoạch tháng tới" là xin ý kiến, không phải sửa dữ liệu
        if (!report && (has(q, "(giup|ho) (toi|minh|em|anh|chi|shop|cua hang)? ?(" + WRITE + ")")
                || (!asking && !planning && Pattern.compile("^(hay |vui long |lam on |giup toi |giup minh |ban hay |toi muon |cho toi )?(" + WRITE + ")(?![a-z0-9])").matcher(q).find()))) return REFUSE_WRITE;
        // Voucher xét trước mọi từ chung chung ("còn", "bao nhiêu", "kinh doanh", "giảm giá"): câu nào nhắc voucher thì trả lời về voucher
        if (voucher(q, accented) && !has(q, "du bao|du doan") && !has(q, "phan tich (?:tong the |toan bo )?(?:tinh hinh )?kinh doanh")) {
            return has(q, "nen|co can|can (?:them|tao|phat hanh|co)|tao them|phat hanh them|lam them|chien luoc|ke hoach|de xuat|goi y|tu van|loi khuyen|phan tich|danh gia|nang cao|cai thien|thuc day|day manh|kich cau|kich thich|"
                    + "co loi|loi ich|giup (?:tang|ban|kinh doanh)|tang (?:doanh thu|doanh so|khach|don)") ? VOUCHER_STRATEGY : VOUCHERS;
        }
        if (!has(q, "du bao|du doan") || planning) {
            if (has(q, "chien luoc|ke hoach|muc tieu") || (has(q, "thang sau|thang toi|tuan sau|tuan toi|quy sau|quy toi|sap toi|thoi gian toi") && has(q, "de xuat|goi y|nen|lam gi|phan tich|can lam"))) return STRATEGY;
            if (has(q, "phan tich|nhan xet|danh gia|diem yeu|diem manh|co hoi|cai thien|toi uu|swot|nguyen nhan|tai sao|vi sao|lam sao de|lam the nao de|lam cach nao")) return ANALYSIS;
        }
        if (has(q, "du bao|du doan|thang sau|tuan sau|nam sau|quy sau|ngay mai|tuong lai")) return REFUSE_FORECAST;

        if (has(q, "uu tien|nen lam gi|can lam gi|nen kiem tra|van de|dang chu y|dang lo|canh bao|rui ro|goi y|de xuat|can xu ly|loi khuyen|tu van")) return PRIORITIES;
        if (has(q, "tom tat|tong quan|tong ket|hoat dong kinh doanh|lam an|kinh doanh") || has(q, "bao cao (chung|tong|kinh doanh|ngay|tuan|thang)")
                || (has(q, "tinh hinh") && !has(q, "ton kho|kho|don|don hang|khuyen mai|doanh thu|loi nhuan"))) return BUSINESS_SUMMARY;
        if (has(q, "doi soat|chuyen thieu|chuyen thua|thieu tien|thua tien|cho hoan tien|can hoan tien")) return RECONCILIATION;
        if (has(q, "khuyen mai|chuong trinh|chien dich|campaign|uu dai")) {
            return has(q, "hieu qua|su dung|dung nhieu|nhieu nhat|hieu suat|luot|doanh thu") ? PROMOTION_USAGE : PROMOTIONS;
        }
        if (has(q, "giam gia|dang sale|sale")) return ON_SALE;
        if (has(q, "so sanh|so voi|tang hay giam|giam hay tang|tang truong|tang bao nhieu|giam bao nhieu")) return REVENUE_COMPARE;
        if (has(q, "loi nhuan|lai gop|bien loi nhuan|gia von|tien lai") || Pattern.compile("(?<!\\p{L})(lãi|lời)(?!\\p{L})").matcher(accented).find()) return PROFIT;
        if (has(q, "ban cham|ton dong|e hang|e am|ban it|khong ban duoc|ban kem|it ban")) return SLOW_MOVERS;
        boolean countsOther = has(q, "don|don hang|luot"); // "còn bao nhiêu đơn chờ?" không hỏi về kho
        if (has(q, "sap het|het hang|ton kho|ton|nhap them|nhap hang|can nhap|nen nhap|con hang|trong kho|kho hang|can bo sung") || (!countsOther && has(q, "con bao nhieu|con may|con lai"))) return STOCK;
        if (has(q, "ban chay|top|ban nhieu|ban duoc nhieu|da ban|so luong ban|mua nhieu|hot nhat|chay nhat|ban ra")
                || (has(q, "ban duoc") && !has(q, "bao nhieu tien|doanh thu"))) return TOP_PRODUCTS;
        if (has(q, "don hang|don|cho xac nhan|cho thanh toan|bi huy|da huy|dang giao|don huy")) return ORDERS;
        if (has(q, "doanh thu|doanh so|thu duoc|thu ve|bao nhieu tien|tien ban hang|revenue")) return REVENUE;
        if (has(q, "xin chao|chao|hello|hi|ban la ai|lam duoc gi|giup gi|giup duoc gi|huong dan|tro giup|help")) return HELP;
        return UNKNOWN;
    }

    /** "mã giảm giá" là voucher, nhưng "sản phẩm nào mà giảm giá" thì không. */
    private static boolean voucher(String q, String accented) {
        return has(q, "voucher|vouchers|vocher|voucer|vourcher|coupon|coupons|phieu giam gia|phieu mua hang|ma uu dai|ma khuyen mai|ma voucher") || (has(q, "ma giam gia|ma giam") && !accented.contains("mà giảm"));
    }

    private static Integer limit(String q) {
        Matcher m = Pattern.compile("(?<![a-z0-9])(?:top|(?:hien thi|xem|liet ke))\\s*(\\d{1,3})(?![0-9/])|(?<![a-z0-9/])(\\d{1,2}) (?:laptop|san pham|mau|model|may)(?![a-z])").matcher(q);
        if (m.find()) return Math.max(1, Math.min(50, Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2))));
        return has(q, "tung model|tung san pham|tung laptop|tat ca|toan bo san pham|day du") ? 50 : null;
    }

    // ───────────────────────── thời gian ─────────────────────────

    /** Vị trí trong câu → khoảng thời gian. */
    private static List<Period> periods(String q, LocalDate today, boolean[] future) {
        TreeMap<Integer, Period> found = new TreeMap<>();
        StringBuilder rest = new StringBuilder(q); // phần đã hiểu được xóa đi để không hiểu hai lần

        each(rest, "(?:tu )?(?:ngay )?(\\d{1,2})[/-](\\d{1,2})(?:[/-](\\d{4}))? (?:den|toi|-|cho den) (?:ngay )?(\\d{1,2})[/-](\\d{1,2})(?:[/-](\\d{4}))?", m -> {
            Integer y2 = num(m, 6), y1 = num(m, 3) != null ? num(m, 3) : y2;
            LocalDate b = date(num(m, 4), num(m, 5), y2, today), a = date(num(m, 1), num(m, 2), y1, today);
            return a == null || b == null ? null : clamp(a.isAfter(b) ? b : a, a.isAfter(b) ? a : b, Period.Kind.CUSTOM, "Khoảng đã chọn", today, future);
        }, found);
        each(rest, "thang (\\d{1,2})(?:(?: nam |/| )(\\d{4}))?(?![0-9/])", m -> {
            int mo = num(m, 1);
            if (mo < 1 || mo > 12) return null;
            Integer y = num(m, 2);
            LocalDate f = LocalDate.of(y != null ? y : mo > today.getMonthValue() ? today.getYear() - 1 : today.getYear(), mo, 1);
            return inFuture(f, today, future) ? null : Period.month(f, today);
        }, found);
        each(rest, "(?:ngay )?(\\d{1,2})[/-](\\d{1,2})(?:[/-](\\d{4}))?", m -> {
            LocalDate d = date(num(m, 1), num(m, 2), num(m, 3), today);
            return d == null || inFuture(d, today, future) ? null : Period.day(d, "Ngày đã chọn");
        }, found);
        each(rest, "quy (\\d)(?:(?: nam |/| )(\\d{4}))?", m -> {
            int k = num(m, 1);
            if (k < 1 || k > 4) return null;
            LocalDate f = LocalDate.of(num(m, 2) != null ? num(m, 2) : today.getYear(), (k - 1) * 3 + 1, 1);
            return quarter(f, "Quý " + k + "/" + f.getYear(), today, future);
        }, found);
        each(rest, "nam (\\d{4})", m -> year(num(m, 1), today, future), found);
        each(rest, "(\\d{1,4}) ngay", m -> Period.lastDays(today, Math.max(1, Math.min(MAX_DAYS, num(m, 1)))), found);
        each(rest, "(\\d{1,2}) tuan", m -> Period.lastDays(today, Math.max(1, num(m, 1)) * 7), found);
        each(rest, "(\\d{1,2}) thang", m -> {
            int k = Math.max(1, num(m, 1));
            return new Period(today.minusMonths(k).plusDays(1), today, Period.Kind.DAYS, k + " tháng gần nhất");
        }, found);
        each(rest, "hom nay|ngay nay|bua nay", m -> Period.day(today, "Hôm nay"), found);
        each(rest, "hom qua", m -> Period.day(today.minusDays(1), "Hôm qua"), found);
        each(rest, "hom kia", m -> Period.day(today.minusDays(2), "Hôm kia"), found);
        each(rest, "tuan nay", m -> Period.week(today, today, "Tuần này"), found);
        each(rest, "tuan (?:truoc|qua|vua roi|roi)", m -> Period.week(today.minusWeeks(1), today, "Tuần trước"), found);
        each(rest, "thang nay|trong thang|dau thang den nay", m -> Period.month(today, today), found);
        each(rest, "thang (?:truoc|qua|vua roi|roi|vua qua)", m -> Period.month(today.minusMonths(1), today), found);
        LocalDate q0 = LocalDate.of(today.getYear(), (today.getMonthValue() - 1) / 3 * 3 + 1, 1);
        each(rest, "quy nay", m -> quarter(q0, "Quý này", today, future), found);
        each(rest, "quy (?:truoc|qua|vua roi)", m -> quarter(q0.minusMonths(3), "Quý trước", today, future), found);
        each(rest, "nam nay|tu dau nam", m -> year(today.getYear(), today, future), found);
        each(rest, "nam (?:ngoai|truoc|qua)", m -> year(today.getYear() - 1, today, future), found);
        each(rest, "tu truoc den nay|tu truoc toi nay|tu dau den nay|toan bo thoi gian|moi thoi diem|tong cong|tu khi mo cua",
                m -> new Period(today.minusDays(MAX_DAYS - 1L), today, Period.Kind.ALL, "Từ trước đến nay"), found);
        return new ArrayList<>(found.values());
    }

    private interface Reader { Period read(Matcher m); }

    private static void each(StringBuilder rest, String regex, Reader reader, TreeMap<Integer, Period> found) {
        Matcher m = Pattern.compile("(?<![a-z0-9/])(?:" + regex + ")(?![a-z0-9/])").matcher(rest.toString());
        while (m.find()) {
            Period p = reader.read(m);
            if (p != null) found.put(m.start(), p);
            for (int i = m.start(); i < m.end(); i++) rest.setCharAt(i, '_');
        }
    }

    private static Integer num(Matcher m, int g) { return m.group(g) == null ? null : Integer.valueOf(m.group(g)); }

    /** Không nói năm: ngày gần nhất đã qua. */
    private static LocalDate date(int d, int mo, Integer y, LocalDate today) {
        try {
            LocalDate r = LocalDate.of(y != null ? y : today.getYear(), mo, d);
            return y == null && r.isAfter(today) ? r.minusYears(1) : r;
        } catch (DateTimeException invalid) {
            return null;
        }
    }

    private static boolean inFuture(LocalDate from, LocalDate today, boolean[] future) {
        if (!from.isAfter(today)) return false;
        future[0] = true;
        return true;
    }

    private static Period clamp(LocalDate a, LocalDate b, Period.Kind k, String label, LocalDate today, boolean[] future) {
        if (inFuture(a, today, future)) return null;
        LocalDate floor = today.minusDays(MAX_DAYS - 1L);
        return new Period(a.isBefore(floor) && !b.isBefore(floor) ? floor : a, b.isAfter(today) ? today : b, k, label);
    }

    private static Period quarter(LocalDate f, String label, LocalDate today, boolean[] future) {
        return clamp(f, f.plusMonths(3).minusDays(1), Period.Kind.QUARTER, label, today, future);
    }

    private static Period year(int y, LocalDate today, boolean[] future) {
        if (y < 2000 || y > 2999) return null;
        return clamp(LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31), Period.Kind.YEAR, y == today.getYear() ? "Năm nay" : "Năm " + y, today, future);
    }
}
