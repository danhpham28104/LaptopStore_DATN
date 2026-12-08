package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

/**
 * [DEMO-5A-E] Trạng thái ĐỐI SOÁT, suy ra từ dữ liệu có sẵn – không lưu, không thêm giá trị vào {@link PaymentStatus}.
 *
 * <p>Vì sao suy ra: ba câu hỏi "đơn đang ở đâu" ({@link OrderStatus}), "giao dịch đã xong chưa" ({@link PaymentStatus}) và "tiền nhận có
 * khớp không" (lớp này) là độc lập. Cột {@code payment.status} trên MySQL là kiểu ENUM do Hibernate tạo, thêm giá trị mới sẽ phải đổi schema
 * và mọi nơi đang rẽ nhánh theo PaymentStatus.</p>
 */
public final class PaymentReconciliation {

    public enum State {
        NOT_RECEIVED("Chưa nhận tiền", false),
        UNDERPAID("Chờ đối soát – nhận thiếu", true),
        OVERPAID("Chờ đối soát – nhận thừa", true),
        NEEDS_REVIEW("Chờ đối soát – cần nhân viên kiểm tra", true),
        SETTLED("Đã thanh toán đủ", false),
        SETTLED_WITH_EXCESS("Đã thanh toán, còn tiền thừa cần hoàn", true),
        REFUND_PENDING("Chờ hoàn tiền", true),
        REFUNDED("Đã hoàn tiền", false);

        private final String label;
        private final boolean needsStaff;

        State(String label, boolean needsStaff) {
            this.label = label;
            this.needsStaff = needsStaff;
        }

        public String label() { return label; }
        public boolean needsStaff() { return needsStaff; }
    }

    private PaymentReconciliation() {}

    /** Số tiền đơn phải trả (VND không có số lẻ). Luôn là Order.totalAmount đã chốt, không bao giờ theo số khách chuyển. */
    public static BigDecimal due(Order o) {
        return o.getTotalAmount() == null ? BigDecimal.ZERO : o.getTotalAmount().setScale(0, RoundingMode.DOWN);
    }

    public static BigDecimal received(Payment p) {
        return p == null || p.getReceivedAmount() == null ? BigDecimal.ZERO : p.getReceivedAmount();
    }

    /** Đơn đang chờ thanh toán mà đã có tiền vào nhưng chưa khớp: không tự hủy, chờ nhân viên (D-7). */
    public static boolean awaiting(Order o) {
        Payment p = o.getPayment();
        return o.getOrderStatus() == OrderStatus.CHO_THANH_TOAN && p != null && p.hasReceivedMoney()
                && (p.getStatus() == null || !p.getStatus().isPaid());
    }

    /** [D-9] Hàng của đơn chờ đối soát được giữ tới hạn thanh toán + {@code holdMinutes}. Đúng mốc này là hết giữ. */
    public static LocalDateTime holdUntil(LocalDateTime deadline, int holdMinutes) {
        return deadline.plusMinutes(holdMinutes);
    }

    public static boolean holdExpired(LocalDateTime deadline, int holdMinutes, LocalDateTime now) {
        return !now.isBefore(holdUntil(deadline, holdMinutes));
    }

    public static State stateOf(Order o) {
        Payment p = o.getPayment();
        if (p == null) return State.NOT_RECEIVED;
        PaymentStatus st = p.getStatus();
        BigDecimal received = received(p);
        int cmp = received.compareTo(due(o));
        if (st == PaymentStatus.REFUND_PENDING) return State.REFUND_PENDING;
        boolean cod = p.getMethod() == PaymentMethod.COD;
        // Đã khép lại mà tiền ghi nhận không khớp (tiền đến sau khi hoàn; vừa thu COD vừa có chuyển khoản; đơn cũ chưa có received_amount
        // rồi nhận thêm): không được coi là xong, kẻo khoản đó biến mất khỏi danh sách
        boolean odd = received.signum() > 0 && (cod || cmp != 0);
        if (st == PaymentStatus.REFUNDED) return odd ? State.NEEDS_REVIEW : State.REFUNDED;
        if (st != null && st.isPaid()) {
            return !odd ? State.SETTLED : !cod && cmp > 0 ? State.SETTLED_WITH_EXCESS : State.NEEDS_REVIEW;
        }
        if (received.signum() <= 0) return State.NOT_RECEIVED;
        if (cod || o.getOrderStatus() != OrderStatus.CHO_THANH_TOAN || cmp == 0) return State.NEEDS_REVIEW;
        return cmp < 0 ? State.UNDERPAID : State.OVERPAID;
    }
}
