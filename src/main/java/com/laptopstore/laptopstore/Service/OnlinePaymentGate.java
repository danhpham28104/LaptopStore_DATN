package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.config.DemoEnvironment;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import jakarta.annotation.PostConstruct;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * [DEMO-5C-0] Nơi DUY NHẤT quyết định khách có được chuyển khoản không, có được thấy QR không và đơn đang thiếu/thừa bao nhiêu.
 *
 * <p>Nguyên tắc: cửa hàng không tự nhận biết được tiền vào thì không được mời khách chuyển tiền; đơn đã có bất kỳ khoản tiền nào thì không hiện QR nữa
 * (QR toàn bộ số tiền sẽ làm khách trả hai lần), việc còn lại do nhân viên đối soát.</p>
 */
@Component("onlinePaymentGate")
public class OnlinePaymentGate {

    public enum Mode {
        /** Không nhận chuyển khoản: chỉ còn COD. */
        CLOSED,
        /** Trình diễn cục bộ: đi hết luồng nhưng không có QR/tài khoản nào để chuyển tiền thật. */
        DEMO,
        /** Nhận tiền thật. */
        REAL
    }

    public static class OnlinePaymentClosedException extends IllegalStateException {
        OnlinePaymentClosedException() { super(CLOSED_MESSAGE); }
    }

    /**
     * @param payable   đơn này còn được thanh toán trực tuyến ngay bây giờ
     * @param qrAllowed được hiện QR và tài khoản ngân hàng
     * @param notice    câu cần nói với khách; {@code null} nếu không có gì đặc biệt
     */
    public record View(BigDecimal total, BigDecimal received, BigDecimal missing, BigDecimal excess,
                       boolean payable, boolean qrAllowed, String notice) {
        public String totalText() { return vnd(total); }
        public String receivedText() { return vnd(received); }
        public String missingText() { return vnd(missing); }
        public String excessText() { return vnd(excess); }
    }

    public static final String CLOSED_MESSAGE = "Chuyển khoản QR đang tạm đóng. Vui lòng chọn thanh toán khi nhận hàng (COD).";
    private static final String NO_TRANSFER = "Vui lòng KHÔNG chuyển khoản", CONTACT = " Hãy liên hệ cửa hàng để được đối soát.";
    private static final Pattern SAMPLE_ACCOUNT = Pattern.compile("(?i).*(demo|test|sample|example|your).*");

    private final SepayWebhookAuthenticator authenticator;
    private final PaymentService paymentService;
    private final DemoEnvironment environment;

    /** Người vận hành xác nhận đã thử thành công với tài khoản SePay thật. Chưa có xác nhận này thì không bao giờ nhận tiền thật. */
    @Value("${payment.sepay.real-payment-verified:false}")
    private boolean realPaymentVerified;

    public OnlinePaymentGate(SepayWebhookAuthenticator authenticator, PaymentService paymentService, DemoEnvironment environment) {
        this.authenticator = authenticator;
        this.paymentService = paymentService;
        this.environment = environment;
    }

    @PostConstruct
    void announce() {
        LoggerFactory.getLogger(OnlinePaymentGate.class).info("[Payment] Chuyển khoản trực tuyến: {}", mode());
    }

    public Mode mode() {
        if (authenticator.isRealMoney()) {
            return authenticator.isOpen() && realPaymentVerified && usable(paymentService.getVaAccount()) && usable(paymentService.getBankCode())
                    ? Mode.REAL : Mode.CLOSED;
        }
        return environment.isIsolated() && (paymentService.isDemoPaymentEnabled() || authenticator.isOpen()) ? Mode.DEMO : Mode.CLOSED;
    }

    private static boolean usable(String s) {
        return s != null && !s.isBlank() && !SAMPLE_ACCOUNT.matcher(s).matches();
    }

    public static boolean isOnline(PaymentMethod m) {
        return m != null && m != PaymentMethod.COD;
    }

    /** Chốt chặn phía server: gọi trước khi tạo đơn. */
    public void requireAllowed(PaymentMethod m) {
        if (isOnline(m) && mode() == Mode.CLOSED) throw new OnlinePaymentClosedException();
    }

    public View view(Order o) {
        Payment p = o.getPayment();
        BigDecimal total = PaymentReconciliation.due(o), received = PaymentReconciliation.received(p);
        PaymentStatus st = p == null ? null : p.getStatus();
        boolean paid = st != null && st.isPaid();
        boolean waiting = o.getOrderStatus() == OrderStatus.CHO_THANH_TOAN && !paid;
        boolean online = p != null && isOnline(p.getMethod());
        BigDecimal missing = waiting ? total.subtract(received).max(BigDecimal.ZERO) : BigDecimal.ZERO;
        BigDecimal excess = waiting || paid ? received.subtract(total).max(BigDecimal.ZERO)
                : o.getOrderStatus() == OrderStatus.DA_HUY && st != PaymentStatus.REFUNDED ? received : BigDecimal.ZERO;

        boolean overdue = o.getPaymentDeadline() != null && !LocalDateTime.now().isBefore(o.getPaymentDeadline());
        boolean open = online && waiting && received.signum() == 0 && !overdue && Boolean.TRUE.equals(o.getOtpVerified())
                && (st == null || st == PaymentStatus.PENDING || st == PaymentStatus.UNPAID);
        Mode mode = mode();
        return new View(total, received, missing, excess, open && mode != Mode.CLOSED, open && mode == Mode.REAL,
                online || received.signum() > 0 ? notice(o, st, paid, waiting, overdue, mode, received, missing, excess) : null);
    }

    private static String notice(Order o, PaymentStatus st, boolean paid, boolean waiting, boolean overdue, Mode mode,
                                 BigDecimal received, BigDecimal missing, BigDecimal excess) {
        if (st == PaymentStatus.REFUND_PENDING) return "Đơn hàng đang chờ hoàn tiền. " + NO_TRANSFER + " cho đơn này.";
        if (st == PaymentStatus.REFUNDED) return null;
        if (paid) {
            return excess.signum() > 0 ? "Đơn hàng đã thanh toán đủ, cửa hàng nhận thừa " + vnd(excess) + ". " + NO_TRANSFER + " thêm." + CONTACT : null;
        }
        if (o.getOrderStatus() == OrderStatus.DA_HUY) {
            return received.signum() > 0 ? "Đơn hàng đã hủy nhưng cửa hàng đã nhận " + vnd(received) + " của bạn. " + NO_TRANSFER + " thêm." + CONTACT
                    : "Đơn hàng đã hủy. " + NO_TRANSFER + " cho đơn này.";
        }
        if (received.signum() > 0) {
            if (!waiting) return "Cửa hàng đã nhận " + vnd(received) + " và đang đối soát. " + NO_TRANSFER + " thêm." + CONTACT;
            return missing.signum() > 0
                    ? "Cửa hàng đã nhận " + vnd(received) + ", còn thiếu " + vnd(missing) + ". " + NO_TRANSFER + " tiếp khi chưa được hướng dẫn." + CONTACT
                    : "Cửa hàng đã nhận " + vnd(received) + (excess.signum() > 0 ? ", thừa " + vnd(excess) : "") + " và đang đối soát. " + NO_TRANSFER + " thêm." + CONTACT;
        }
        if (!waiting) return null;
        if (overdue) return "Đơn hàng đã hết thời hạn thanh toán. " + NO_TRANSFER + " cho đơn này.";
        if (mode == Mode.CLOSED) {
            return "Chuyển khoản QR đang tạm đóng. " + NO_TRANSFER + " cho đơn này. Bạn có thể hủy đơn và đặt lại với hình thức thanh toán khi nhận hàng (COD).";
        }
        return null;
    }

    private static String vnd(BigDecimal v) {
        return new DecimalFormat("#,##0", DecimalFormatSymbols.getInstance(Locale.forLanguageTag("vi-VN"))).format(v) + " ₫";
    }
}
