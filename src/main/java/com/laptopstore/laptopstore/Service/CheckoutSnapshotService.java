package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.dto.CheckoutSnapshot;
import com.laptopstore.laptopstore.entity.Cart;
import com.laptopstore.laptopstore.entity.User;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.util.WebUtils;

import java.io.Serial;
import java.io.Serializable;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * [DEMO-4F-A] Lưu và tra cứu {@link CheckoutSnapshot} trong HttpSession.
 *
 * <ul>
 *   <li>Token là UUID ngẫu nhiên do server sinh; nội dung snapshot chỉ nằm ở server.</li>
 *   <li>Snapshot gắn với userId: session bị dùng lại sau khi đổi tài khoản (Spring Security giữ thuộc tính session khi
 *       đổi session id) cũng không dùng được snapshot của người khác.</li>
 *   <li>Hết hạn sau {@code checkout.snapshot.ttl-minutes} (mặc định 30 phút); tối đa {@value #MAX_PER_SESSION} snapshot
 *       mỗi session (nhiều tab Checkout), snapshot cũ nhất bị loại.</li>
 *   <li>Chỉ được tiêu thụ ({@link #consume}) sau khi tạo đơn thành công → gửi lại form cũ (Back/bfcache) bị từ chối.</li>
 * </ul>
 * Snapshot <b>không</b> phải cơ chế khóa: so khớp cuối cùng diễn ra trong giao dịch, dưới khóa giỏ
 * ({@code OrderService.createOrderFromCart}).
 */
@Service
public class CheckoutSnapshotService {

    static final String SESSION_ATTR = CheckoutSnapshotService.class.getName() + ".SNAPSHOTS";
    static final int MAX_PER_SESSION = 10;

    private final Duration ttl;
    private volatile Clock clock = Clock.systemUTC();

    private final PricingService pricingService;

    public CheckoutSnapshotService(@Value("${checkout.snapshot.ttl-minutes:30}") long ttlMinutes, PricingService pricingService) {
        this.ttl = Duration.ofMinutes(Math.max(1, ttlMinutes));
        this.pricingService = pricingService;
    }

    /** [DEMO-5A] Nội dung giỏ với giá bán hiệu lực lúc này. */
    public List<CheckoutSnapshot.Line> currentLines(Cart cart) {
        if (cart == null || cart.getItems() == null) return List.of();
        return CheckoutSnapshot.linesOf(cart.getItems(),
                pricingService.quoteAll(cart.getItems().stream().map(i -> i.getProduct()).toList()));
    }

    /** Map an toàn khi nhiều request cùng session; Serializable để session có thể được lưu/khôi phục. */
    static final class Store extends ConcurrentHashMap<String, CheckoutSnapshot> implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    public CheckoutSnapshot create(HttpSession session, User user, Cart cart) {
        CheckoutSnapshot snap = new CheckoutSnapshot(UUID.randomUUID().toString(), user.getId(),
                cart != null ? cart.getId() : null,
                currentLines(cart),
                clock.instant());
        Store store = store(session);
        prune(store);
        store.put(snap.getToken(), snap);
        while (store.size() > MAX_PER_SESSION) {
            store.values().stream().min(Comparator.comparing(CheckoutSnapshot::getCreatedAt))
                    .ifPresent(oldest -> store.remove(oldest.getToken()));
        }
        return snap;
    }

    /**
     * Lấy snapshot hợp lệ của đúng user; không có / hết hạn / của người khác → {@link CheckoutSnapshotInvalidException}.
     */
    public CheckoutSnapshot require(HttpSession session, String token, User user) {
        if (token == null || token.isBlank() || session == null) {
            throw new CheckoutSnapshotInvalidException(
                    "Không tìm thấy nội dung đơn hàng bạn đã xác nhận. Vui lòng kiểm tra lại giỏ hàng và đặt hàng lại.");
        }
        Store store = store(session);
        CheckoutSnapshot snap = store.get(token.trim());
        if (snap == null) {
            throw new CheckoutSnapshotInvalidException(
                    "Phiên thanh toán đã hết hạn hoặc đã được sử dụng. Vui lòng kiểm tra lại giỏ hàng và đặt hàng lại.");
        }
        if (!snap.getUserId().equals(user.getId())) {
            throw new CheckoutSnapshotInvalidException(
                    "Phiên thanh toán không thuộc tài khoản hiện tại. Vui lòng tải lại trang thanh toán.");
        }
        if (isExpired(snap)) {
            store.remove(snap.getToken());
            throw new CheckoutSnapshotInvalidException(
                    "Phiên thanh toán đã hết hạn. Vui lòng kiểm tra lại giỏ hàng và đặt hàng lại.");
        }
        return snap;
    }

    /** Gọi sau khi tạo đơn thành công: token không dùng lại được. */
    public void consume(HttpSession session, String token) {
        if (session == null || token == null) return;
        try {
            store(session).remove(token.trim());
        } catch (IllegalStateException invalidated) {
            // session đã bị hủy – không còn gì để dọn
        }
    }

    private boolean isExpired(CheckoutSnapshot s) {
        return s.getCreatedAt().plus(ttl).isBefore(clock.instant());
    }

    private void prune(Store store) {
        store.values().removeIf(this::isExpired);
    }

    private Store store(HttpSession session) {
        Object existing = session.getAttribute(SESSION_ATTR);
        if (existing instanceof Store s) return s;
        synchronized (WebUtils.getSessionMutex(session)) {
            existing = session.getAttribute(SESSION_ATTR);
            if (existing instanceof Store s) return s;
            Store created = new Store();
            session.setAttribute(SESSION_ATTR, created);
            return created;
        }
    }

    /** Chỉ dùng trong test: điều khiển thời gian để kiểm tra hết hạn. */
    public void setClockForTest(Clock clock) {
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    Instant now() {
        return clock.instant();
    }

    /** Snapshot không có / hết hạn / không thuộc user. Là IllegalStateException để controller chuyển hướng kèm thông báo. */
    public static class CheckoutSnapshotInvalidException extends IllegalStateException {
        public CheckoutSnapshotInvalidException(String message) {
            super(message);
        }
    }

    /** Giỏ/giá/giảm giá dưới khóa khác nội dung khách đã xác nhận. */
    public static class CheckoutSnapshotMismatchException extends IllegalStateException {
        private final List<String> differences;

        public CheckoutSnapshotMismatchException(List<String> differences) {
            super("Nội dung đơn hàng đã thay đổi so với lúc bạn xác nhận: " + String.join("; ", differences)
                    + ". Vui lòng kiểm tra lại và đặt hàng lại.");
            this.differences = List.copyOf(differences);
        }

        public List<String> getDifferences() {
            return differences;
        }
    }
}
