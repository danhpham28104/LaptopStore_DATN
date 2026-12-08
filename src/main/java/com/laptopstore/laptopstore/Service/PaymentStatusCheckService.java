package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.PaymentRepository;
import com.laptopstore.laptopstore.Repository.PaymentTransactionRepository;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.entity.PaymentTransaction;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.util.Locale;

/**
 * Payment Status Check & Webhook Reconciliation Service:
 * - Xử lý đối soát webhook SePay chặt chẽ: kiểm tra mã đơn, mã giao dịch trùng (idempotency),
 *   số tiền khớp chính xác (không tự xác nhận khi thiếu/thừa tiền), và đơn đã hủy (giao dịch đến muộn).
 * - Tách biệt hoàn toàn giao dịch thật (simulatedDemo=false) và giao dịch mô phỏng DEMO (simulatedDemo=true).
 */
@Service
public class PaymentStatusCheckService {

    private static final Logger logger = LoggerFactory.getLogger(PaymentStatusCheckService.class);
    /** Chặn số vô lý trước khi vượt quá cột DECIMAL(19,2). */
    private static final long MAX_AMOUNT = 1_000_000_000_000_000L;

    @Autowired private PaymentRepository paymentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderService orderService;
    @Autowired private PaymentTransactionRepository ledger;
    private TransactionTemplate transactions;

    @Autowired
    void setTransactionManager(PlatformTransactionManager tm) { this.transactions = new TransactionTemplate(tm); }

    public record WebhookProcessResult(boolean accepted, String outcome, String message) {}

    /**
     * Dọn dẹp định kỳ các đơn thanh toán QR quá hạn (mỗi 60 giây).
     * [DEMO-5A hardening, R3] Mỗi đơn một giao dịch riêng; điều kiện hủy được kiểm tra lại dưới khóa đơn.
     */
    @Scheduled(fixedDelay = 60000)
    public void cleanupOverduePayments() {
        for (Long orderId : orderRepository.findOverdueOrderIds(OrderStatus.CHO_THANH_TOAN, LocalDateTime.now())) {
            try {
                if (orderService.cancelIfPaymentOverdue(orderId)) {
                    logger.info("⏰ Order #{} cancelled: payment overdue", orderId);
                }
            } catch (Exception ex) {
                logger.warn("Order #{} cannot be cancelled automatically: {}", orderId, ex.getMessage());
            }
        }
    }

    /**
     * Kiểm tra trạng thái thanh toán của 1 đơn hàng (chỉ đọc & đồng bộ hết hạn, KHÔNG tự giả lập PAID).
     */
    public void checkPaymentStatusForOrder(Long orderId) {
        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null || order.getOrderStatus() != OrderStatus.CHO_THANH_TOAN || order.getPaymentDeadline() == null
                || !LocalDateTime.now().isAfter(order.getPaymentDeadline())) {
            return; // không khóa gì khi chưa quá hạn: trang thanh toán gọi liên tục
        }
        orderService.cancelIfPaymentOverdue(orderId);
    }

    /**
     * Xử lý Webhook thanh toán SePay. Đơn được KHÓA và đọc lại trước mọi quyết định, nên chạy tuần tự với hủy đơn/dọn quá hạn/nhân viên.
     *
     * <p>[DEMO-5A-E] Mỗi lần tiền vào = một dòng {@link PaymentTransaction} (UNIQUE mã giao dịch), ghi cùng giao dịch database với
     * {@code Payment.receivedAmount}. Quy tắc theo TỔNG đã nhận của đơn:</p>
     * <ol>
     *   <li>Mã giao dịch đã biết → DUPLICATE, không tác động gì.</li>
     *   <li>Không khớp đơn nào → vẫn lưu bằng chứng (UNMATCHED).</li>
     *   <li>Đơn đã thanh toán / đã hủy / không chờ thanh toán (gồm COD) → chỉ ghi nhận tiền để đối soát. Đơn đã hủy → REFUND_PENDING
     *       (cần hoàn, chưa phải đã hoàn), không hồi sinh.</li>
     *   <li>Đơn chờ thanh toán: TỔNG đã nhận khớp CHÍNH XÁC tiền phải trả → PAID (phải còn giữ/giữ lại được hàng).
     *       Không khớp → UNDERPAID / OVERPAID, chờ nhân viên, không tự hủy (D-7).</li>
     * </ol>
     */
    public WebhookProcessResult handlePaymentWebhook(String orderCode, String transactionId, String status, long amount) {
        logger.info("🪝 Webhook received: status={}, transactionId={}, amount={}", status, transactionId, amount); // mã đơn chưa kiểm: có thể là nội dung chuyển khoản

        if (transactionId == null || transactionId.isBlank()) {
            return new WebhookProcessResult(false, "MISSING_TRANSACTION_ID", "Thiếu mã giao dịch (transactionId) để chống xử lý trùng.");
        }
        String txn = transactionId.trim();
        if (txn.length() > PaymentTransaction.TXN_MAX) {
            return new WebhookProcessResult(false, "INVALID_TRANSACTION_ID", "Mã giao dịch dài quá " + PaymentTransaction.TXN_MAX + " ký tự.");
        }
        boolean failed = "FAILED".equalsIgnoreCase(status);
        if (!failed && !"SUCCESS".equalsIgnoreCase(status) && !"PAID".equalsIgnoreCase(status)) {
            return new WebhookProcessResult(false, "UNSUPPORTED_STATUS", "Trạng thái webhook không hợp lệ: " + status);
        }
        if (!failed && (amount <= 0 || amount > MAX_AMOUNT)) {
            return new WebhookProcessResult(false, "INVALID_AMOUNT", "Số tiền giao dịch không hợp lệ.");
        }
        String code = orderCode == null ? "" : orderCode.trim();
        try {
            return transactions.execute(s -> process(code, txn, failed, amount));
        } catch (DataIntegrityViolationException race) {
            // Cùng mã giao dịch đến đồng thời cho HAI ĐƠN khác nhau (khóa đơn không tuần tự hóa được): UNIQUE chặn bản thứ hai
            if (ledger.existsByTransactionId(txn)) return duplicate(txn);
            throw race;
        }
    }

    private WebhookProcessResult process(String code, String txn, boolean failed, long rawAmount) {
        Long orderId = code.isEmpty() ? null : orderRepository.findIdByOrderCode(code).orElse(null);
        Order order = orderId == null ? null : orderService.lockOrder(orderId);
        Payment payment = order == null ? null : order.getPayment();

        // Kiểm tra trùng DƯỚI KHÓA. Giao dịch từng lưu UNMATCHED mà nay khớp được đơn thì không phải trùng: tiền chưa từng được tính cho ai.
        PaymentTransaction known = ledger.findForUpdate(txn).orElse(null);
        if (known != null && (known.getOrderId() != null || payment == null)) return duplicate(txn);
        if (paymentRepository.existsByTransactionId(txn) || (payment != null && payment.knowsTransaction(txn))) { // dữ liệu trước DEMO-5A-E
            return duplicate(txn);
        }
        BigDecimal amount = BigDecimal.valueOf(rawAmount);

        if (payment == null) {
            if (!failed) {
                ledger.saveAndFlush(new PaymentTransaction(txn, "SEPAY", amount, code));
                // "code" ở đây có thể là nguyên văn nội dung chuyển khoản (tên khách): chỉ lưu vào sổ, không ghi log
                logger.warn("⚠️ [Payment][UNMATCHED] txn={} amount={} không khớp đơn nào", txn, rawAmount);
            }
            if (order != null) return new WebhookProcessResult(false, "PAYMENT_NOT_FOUND", "Không tìm thấy bản ghi thanh toán cho đơn " + code);
            return code.isEmpty() ? new WebhookProcessResult(false, "INVALID_ORDER_CODE", "Thiếu mã đơn hàng trong webhook.")
                    : new WebhookProcessResult(false, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng " + code);
        }
        if (failed) return handleFailed(order, payment, txn);

        PaymentTransaction row = known != null ? known : new PaymentTransaction(txn, "SEPAY", amount, code);
        boolean paidBefore = payment.getStatus() != null && payment.getStatus().isPaid();
        payment.addReceived(row.getAmount());
        BigDecimal got = payment.getReceivedAmount(), due = PaymentReconciliation.due(order);
        String money = vnd(row.getAmount()) + " ₫ (TXN=" + txn + ")";

        WebhookProcessResult result;
        if (paidBefore) {
            result = record(order, row, got, "EXTRA_AFTER_PAID", true, "ALREADY_PAID", "Đơn hàng đã được thanh toán trước đó.",
                    "CẦN ĐỐI SOÁT (Nhận thêm tiền khi đơn đã thanh toán): " + money + ".");
        } else if (order.getOrderStatus() == OrderStatus.DA_HUY) {
            result = record(order, row, got, "LATE_AFTER_CANCEL", false, "LATE_AFTER_CANCEL",
                    "Đơn hàng đã bị hủy trước khi nhận giao dịch. Đã lưu ghi chú đối soát hoàn tiền thủ công.",
                    "CẦN ĐỐI SOÁT (Giao dịch đến muộn sau khi đơn đã hủy): nhận " + money + ". Không tự động xác nhận đơn.");
            payment.setStatus(PaymentStatus.REFUND_PENDING);
            if (payment.getTransactionId() == null) payment.setTransactionId(txn);
        } else if (order.getOrderStatus() != OrderStatus.CHO_THANH_TOAN) {
            result = record(order, row, got, "WRONG_STATE", false, "INVALID_ORDER_STATE", "Đơn hàng không ở trạng thái Chờ thanh toán.",
                    "CẦN ĐỐI SOÁT (Webhook đến khi đơn đang ở trạng thái " + order.getOrderStatus().getDisplayName() + "): nhận " + money + ".");
        } else if (got.compareTo(due) != 0) { // [D-10/D-11] chỉ TỔNG vừa đủ mới tự xác nhận; tổng vượt thì chờ ADMIN, dù lần chuyển cuối đúng bằng tiền đơn
            boolean under = got.compareTo(due) < 0;
            result = record(order, row, got, under ? "UNDERPAID" : "OVERPAID", false, under ? "UNDERPAID" : "OVERPAID",
                    (under ? "Tổng tiền đã nhận nhỏ hơn" : "Tổng tiền đã nhận lớn hơn") + " tổng đơn hàng. Đã ghi nhận chờ đối soát thủ công.",
                    "CẦN ĐỐI SOÁT (Thanh toán " + (under ? "thiếu" : "thừa") + " tiền): nhận " + money + ", tổng " + vnd(got) + " / cần " + vnd(due)
                            + " ₫. Chưa tự động xác nhận.");
        } else if (!orderService.reserveInventoryIfNeeded(order, "SePay Webhook")) {
            // Đủ tiền nhưng hàng đã nhả và bán hết: giữ tiền làm bằng chứng, KHÔNG nhận là đã thanh toán xong cho món không giao được
            result = record(order, row, got, "OUT_OF_STOCK", false, "OUT_OF_STOCK", "Đã nhận tiền nhưng không còn đủ hàng. Chờ nhân viên xử lý.",
                    "CẦN ĐỐI SOÁT (Đủ tiền nhưng hết hàng): nhận " + money + ", tổng " + vnd(got) + " / cần " + vnd(due) + " ₫.");
        } else {
            payment.setStatus(PaymentStatus.PAID);
            payment.setTransactionId(txn);
            payment.setSimulatedDemo(false);
            result = record(order, row, got, "PAID", true, "PAID", "Thanh toán khớp số tiền và đã được xác nhận.",
                    "Thanh toán SePay thật đã xác nhận khớp số tiền qua Webhook (TXN=" + txn + ").");
            orderService.confirmQrPayment(order.getId(), "SePay Webhook");
        }
        logger.info("[Payment][RECEIVED] order={} txn={} amount={} total={} due={} -> {}", code, txn, rawAmount, got, due, result.outcome());
        return result;
    }

    private WebhookProcessResult record(Order order, PaymentTransaction row, BigDecimal receivedTotal, String ledgerOutcome,
                                        boolean accepted, String outcome, String message, String note) {
        row.attach(order, ledgerOutcome, receivedTotal);
        ledger.saveAndFlush(row); // UNIQUE(transaction_id) bảo vệ ngay tại đây, trước khi đổi trạng thái đơn
        order.getPayment().addReconciliationNote(note);
        return new WebhookProcessResult(accepted, outcome, message);
    }

    private WebhookProcessResult handleFailed(Order order, Payment payment, String txn) {
        if (payment.getStatus() != null && payment.getStatus().isPaid()) {
            return new WebhookProcessResult(true, "ALREADY_PAID", "Đơn hàng đã được thanh toán trước đó.");
        }
        // Chỉ đơn đang chờ thanh toán trực tuyến mới phụ thuộc cổng thanh toán (không hủy nhầm đơn COD / đơn đã xử lý)
        if (order.getOrderStatus() != OrderStatus.CHO_THANH_TOAN) {
            return new WebhookProcessResult(false, "INVALID_ORDER_STATE", "Đơn hàng không ở trạng thái Chờ thanh toán.");
        }
        // KHÔNG ghi txn như giao dịch đã nhận tiền: nếu cổng báo lại chính mã đó là SUCCESS thì tiền phải được ghi nhận, không phải "trùng"
        payment.addReconciliationNote("Thanh toán thất bại từ cổng SePay (mã " + txn + ").");
        if (payment.hasReceivedMoney()) { // [D-7] đã có tiền: không tự hủy
            return new WebhookProcessResult(true, "FAILED", "Đã ghi nhận giao dịch thất bại; đơn đang chờ đối soát nên không tự hủy.");
        }
        orderService.cancelOrder(order.getId());
        return new WebhookProcessResult(true, "FAILED", "Đã ghi nhận thanh toán thất bại và hủy đơn.");
    }

    /** [DEMO-5A-E] Ghi sổ giao dịch mô phỏng DEMO, để lịch sử của đơn đầy đủ. Gọi dưới khóa đơn, trước khi đổi trạng thái. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordDemoPayment(Order order, String txn) {
        Payment payment = order.getPayment();
        payment.addReceived(order.getTotalAmount());
        PaymentTransaction row = new PaymentTransaction(txn, "DEMO", order.getTotalAmount(), order.getOrderCode());
        row.attach(order, "PAID", payment.getReceivedAmount());
        ledger.saveAndFlush(row);
    }

    private static String vnd(BigDecimal v) {
        return NumberFormat.getNumberInstance(new Locale("vi", "VN")).format(v);
    }

    private static WebhookProcessResult duplicate(String txn) {
        logger.info("ℹ️ Duplicate webhook ignored for transactionId={}", txn);
        return new WebhookProcessResult(true, "DUPLICATE", "Giao dịch đã được ghi nhận trước đó.");
    }
}
