package com.laptopstore.laptopstore.assistant;

import com.fasterxml.jackson.annotation.JsonRawValue;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.util.WebUtils;

import java.io.ObjectInputStream;
import java.io.Serializable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * [DEMO-5B+] Hội thoại của MỘT Admin trong MỘT phiên đăng nhập, nằm trong {@link HttpSession}: đăng xuất hoặc hết phiên là mất. Không ghi database.
 *
 * <p>Mỗi mục là JSON đã đóng băng lúc tạo – mở lại trang chỉ đọc ra, không tính lại số liệu, không gọi Gemini. Không có khóa, vé xem trước hay khối dữ liệu gửi đi.
 * Nội dung là {@code transient}: dù máy chủ có lưu phiên ra đĩa khi khởi động lại (DevTools), báo cáo cũng không bị ghi theo.</p>
 */
public final class ChatHistory implements Serializable {

    public static final int MAX_ENTRIES = 100, MAX_CHARS = 500_000;
    private static final String KEY = ChatHistory.class.getName();
    private static final int MAX_PENDING_TEXT = AssistantService.MAX_QUESTION;

    public enum Kind { USER, ANSWER, PREVIEW, REPORT, NOTICE }

    /** @param data JSON của đúng nội dung đã hiển thị */
    public record Entry(Kind kind, String at, @JsonRawValue String data) {}

    /** Việc đang chạy dở: Admin rời trang rồi quay lại vẫn thấy đang xử lý. */
    public record Pending(String question, String label, String since) {}

    /** @param trimmed đã bỏ bớt tin cũ vì chạm giới hạn */
    public record View(List<Entry> entries, List<Pending> pending, boolean trimmed) {}

    /** Một lượt xử lý. Hội thoại bị xóa giữa chừng thì kết quả của lượt đó không được ghi lại. */
    public static final class Turn {
        private final long epoch;
        private final Pending pending;

        private Turn(long epoch, Pending pending) {
            this.epoch = epoch;
            this.pending = pending;
        }

        public String since() { return pending.since(); }
    }

    private final String owner;
    private transient List<Entry> entries;
    private transient List<Turn> running;
    private transient AssistantAnswer previewReport;
    private transient long epoch;
    private transient boolean trimmed;

    ChatHistory(String owner) {
        this.owner = owner;
        reset();
    }

    /** Hội thoại của phiên hiện tại. Phiên đổi sang tài khoản khác (đăng nhập đè, không đăng xuất) thì bắt đầu lại từ đầu. */
    public static ChatHistory of(HttpServletRequest request, String user) {
        HttpSession session = request.getSession();
        synchronized (WebUtils.getSessionMutex(session)) {
            if (session.getAttribute(KEY) instanceof ChatHistory h && h.owner.equals(user)) return h;
            ChatHistory h = new ChatHistory(user);
            session.setAttribute(KEY, h);
            return h;
        }
    }

    public synchronized Turn begin(String question, String label) {
        String q = question == null ? null : question.strip();
        Turn t = new Turn(epoch, new Pending(q == null || q.length() <= MAX_PENDING_TEXT ? q : q.substring(0, MAX_PENDING_TEXT), label, Instant.now().toString()));
        running.add(t);
        return t;
    }

    public synchronized void end(Turn t) { running.remove(t); }

    /** @return {@code false} nếu hội thoại đã bị xóa trong lúc chờ */
    public synchronized boolean add(Turn t, Entry... added) {
        if (t.epoch != epoch) return false;
        for (Entry e : added) entries.add(e);
        long chars = entries.stream().mapToLong(e -> e.data().length()).sum();
        while (entries.size() > MAX_ENTRIES || (chars > MAX_CHARS && entries.size() > 1)) {
            chars -= entries.remove(0).data().length();
            trimmed = true;
        }
        while (trimmed && entries.size() > 1 && entries.get(0).kind() != Kind.USER) entries.remove(0); // không để câu trả lời mồ côi ở đầu
        return true;
    }

    /** Thay bản xem trước đang đứng cuối (đổi kỳ phân tích); không có thì thêm mới. */
    public synchronized void addPreview(Turn t, Entry preview, AssistantAnswer report, boolean replace) {
        if (t.epoch != epoch) return;
        previewReport = report;
        if (replace && !entries.isEmpty() && entries.get(entries.size() - 1).kind() == Kind.PREVIEW) entries.remove(entries.size() - 1);
        add(t, preview);
    }

    /** Ghi lại quyết định của Admin vào bản xem trước gần nhất. */
    public synchronized void decidePreview(Turn t, String state) {
        if (t.epoch != epoch) return;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry e = entries.get(i);
            if (e.kind() != Kind.PREVIEW) continue;
            entries.set(i, new Entry(e.kind(), e.at(), e.data().replace("\"state\":\"WAITING\"", "\"state\":\"" + state + "\"")));
            return;
        }
    }

    /** Báo cáo Java đi kèm bản xem trước gần nhất; {@code null} nếu chưa xem trước hoặc đã xóa hội thoại. */
    public synchronized AssistantAnswer previewReport() { return previewReport; }

    public synchronized View view() { return new View(List.copyOf(entries), running.stream().filter(t -> t.epoch == epoch).map(t -> t.pending).toList(), trimmed); }

    public synchronized void clear() {
        long next = epoch + 1;
        reset();
        epoch = next;
    }

    private void reset() {
        entries = new ArrayList<>();
        running = new ArrayList<>();
        previewReport = null;
        trimmed = false;
        epoch = 0;
    }

    private void readObject(ObjectInputStream in) throws java.io.IOException, ClassNotFoundException {
        in.defaultReadObject();
        reset();
    }
}
