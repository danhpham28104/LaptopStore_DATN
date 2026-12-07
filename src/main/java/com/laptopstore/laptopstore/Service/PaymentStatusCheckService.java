package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.PaymentRepository;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    @Autowired private PaymentRepository paymentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderService orderService;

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
     * Xử lý Webhook thanh toán SePay. Đơn được KHÓA và đọc lại trước mọi quyết định, nên chạy tuần tự với hủy đơn/dọn quá hạn:
     * <ol>
     *   <li>Giao dịch trùng (theo transactionId, kể cả giao dịch chỉ được ghi chú đối soát) → DUPLICATE, không cộng tiền lần hai.</li>
     *   <li>Đơn đã thanh toán / đã hủy / sai trạng thái / sai số tiền mà VẪN nhận được tiền → cộng vào receivedAmount và GHI THÊM
     *       ghi chú đối soát; không xác nhận. Đơn đã hủy → REFUND_PENDING (cần hoàn tiền, chưa phải đã hoàn).</li>
     *   <li>Chỉ khi đơn đang chờ thanh toán và số tiền khớp chính xác mới PAID + chuyển Chờ xác nhận.</li>
     * </ol>
     * Dấu vết tiền đã nhận không bao giờ bị ghi đè hay chuyển thành FAILED.
     */
    @Transactional
    public WebhookProcessResult handlePaymentWebhook(String orderCode, String transactionId, String status, long amount) {
        logger.info("🪝 Webhook received: orderCode={}, status={}, transactionId={}, amount={}",
                orderCode, status, transactionId, amount);

        if (orderCode == null || orderCode.isBlank()) {
            return new WebhookProcessResult(false, "INVALID_ORDER_CODE", "Thiếu mã đơn hàng trong webhook.");
        }
        if (transactionId == null || transactionId.isBlank()) {
            return new WebhookProcessResult(false, "MISSING_TRANSACTION_ID", "Thiếu mã giao dịch (transactionId) để chống xử lý trùng.");
        }
        String txn = transactionId.trim();

        Long orderId = orderRepository.findIdByOrderCode(orderCode.trim()).orElse(null);
        if (orderId == null) {
            logger.warn("⚠️ Order not found for webhook orderCode={}", orderCode);
            return paymentRepository.existsByTransactionId(txn) ? duplicate(txn)
                    : new WebhookProcessResult(false, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng " + orderCode);
        }
        Order order = orderService.lockOrder(orderId);
        Payment payment = order.getPayment();
        if (payment == null) {
            logger.warn("⚠️ Payment record not found for orderCode={}", orderCode);
            return new WebhookProcessResult(false, "PAYMENT_NOT_FOUND", "Không tìm thấy bản ghi thanh toán cho đơn " + orderCode);
        }
        // Kiểm tra trùng DƯỚI KHÓA: hai bản của cùng một webhook đến đồng thời chỉ một bản được ghi nhận
        if (payment.knowsTransaction(txn) || paymentRepository.existsByTransactionId(txn)) {
            return duplicate(txn);
        }

        boolean failed = "FAILED".equalsIgnoreCase(status);
        if (!failed && !"SUCCESS".equalsIgnoreCase(status) && !"PAID".equalsIgnoreCase(status)) {
            return new WebhookProcessResult(false, "UNSUPPORTED_STATUS", "Trạng thái webhook không hợp lệ: " + status);
        }
        NumberFormat nf = NumberFormat.getNumberInstance(new Locale("vi", "VN"));
        long expectedAmount = order.getTotalAmount() != null ? order.getTotalAmount().longValue() : 0L;

        // Đã thanh toán rồi: không đổi trạng thái, nhưng tiền nhận thêm phải có dấu vết để hoàn
        if (payment.getStatus() != null && payment.getStatus().isPaid()) {
            if (!failed) {
                recordMoney(payment, amount, String.format("CẦN ĐỐI SOÁT (Nhận thêm tiền khi đơn đã thanh toán): %s ₫ (TXN=%s).",
                        nf.format(amount), txn));
            }
            logger.info("ℹ️ Order {} is already paid; webhook transactionId={} noted", orderCode, txn);
            return new WebhookProcessResult(true, "ALREADY_PAID", "Đơn hàng đã được thanh toán trước đó.");
        }

        if (failed) {
            // Chỉ đơn đang chờ thanh toán trực tuyến mới phụ thuộc cổng thanh toán (không hủy nhầm đơn COD / đơn đã xử lý)
            if (order.getOrderStatus() != OrderStatus.CHO_THANH_TOAN) {
                return new WebhookProcessResult(false, "INVALID_ORDER_STATE", "Đơn hàng không ở trạng thái Chờ thanh toán.");
            }
            // KHÔNG ghi txn như giao dịch đã nhận tiền: nếu cổng báo lại chính mã đó là SUCCESS thì tiền phải được ghi nhận, không phải "trùng"
            payment.addReconciliationNote("Thanh toán thất bại từ cổng SePay (mã " + txn + ").");
            orderService.cancelOrder(orderId);
            return new WebhookProcessResult(true, "FAILED", "Đã ghi nhận thanh toán thất bại và hủy đơn.");
        }

        // Giao dịch đến muộn sau khi đơn đã hủy -> KHÔNG chuyển PAID; đánh dấu cần hoàn tiền
        if (order.getOrderStatus() == OrderStatus.DA_HUY) {
            recordMoney(payment, amount, String.format(
                    "CẦN ĐỐI SOÁT (Giao dịch đến muộn sau khi đơn đã hủy): nhận %s ₫ (TXN=%s). Không tự động xác nhận đơn.",
                    nf.format(amount), txn));
            if (payment.hasReceivedMoney()) payment.setStatus(PaymentStatus.REFUND_PENDING);
            if (payment.getTransactionId() == null) payment.setTransactionId(txn);
            logger.warn("⚠️ Late payment webhook after cancellation for order={} | txn={} | amount={}", orderCode, txn, amount);
            return new WebhookProcessResult(false, "LATE_AFTER_CANCEL",
                    "Đơn hàng đã bị hủy trước khi nhận giao dịch. Đã lưu ghi chú đối soát hoàn tiền thủ công.");
        }

        if (order.getOrderStatus() != OrderStatus.CHO_THANH_TOAN) {
            recordMoney(payment, amount, String.format("CẦN ĐỐI SOÁT (Webhook đến khi đơn đang ở trạng thái %s): nhận %s ₫ (TXN=%s).",
                    order.getOrderStatus().getDisplayName(), nf.format(amount), txn));
            return new WebhookProcessResult(false, "INVALID_ORDER_STATE", "Đơn hàng không ở trạng thái Chờ thanh toán.");
        }

        // Đối soát CHÍNH XÁC số tiền (không tự xác nhận khi thiếu hoặc thừa tiền!)
        if (amount < expectedAmount) {
            recordMoney(payment, amount, String.format(
                    "CẦN ĐỐI SOÁT (Thanh toán thiếu tiền): nhận %s ₫ / cần %s ₫ (TXN=%s). Chưa tự động xác nhận.",
                    nf.format(amount), nf.format(expectedAmount), txn));
            logger.warn("⚠️ Underpayment detected for order={}: received={}, expected={}", orderCode, amount, expectedAmount);
            return new WebhookProcessResult(false, "UNDERPAID",
                    "Số tiền chuyển khoản nhỏ hơn tổng đơn hàng. Đã ghi nhận chờ đối soát thủ công.");
        }
        if (amount > expectedAmount) {
            recordMoney(payment, amount, String.format(
                    "CẦN ĐỐI SOÁT (Thanh toán thừa tiền): nhận %s ₫ / cần %s ₫ (TXN=%s). Chưa tự động xác nhận.",
                    nf.format(amount), nf.format(expectedAmount), txn));
            logger.warn("⚠️ Overpayment detected for order={}: received={}, expected={}", orderCode, amount, expectedAmount);
            return new WebhookProcessResult(false, "OVERPAID",
                    "Số tiền chuyển khoản lớn hơn tổng đơn hàng. Đã ghi nhận chờ đối soát thủ công.");
        }

        // Số tiền khớp chính xác 100% -> xác nhận thanh toán thật (simulatedDemo = false)
        payment.setStatus(PaymentStatus.PAID);
        payment.setTransactionId(txn);
        payment.setSimulatedDemo(false);
        recordMoney(payment, amount, "Thanh toán SePay thật đã xác nhận khớp số tiền qua Webhook (TXN=" + txn + ").");
        orderService.confirmQrPayment(orderId, "SePay Webhook");
        logger.info("✅ Real SePay payment confirmed for order={} | txn={} | amount={}", orderCode, txn, amount);
        return new WebhookProcessResult(true, "PAID", "Thanh toán khớp số tiền và đã được xác nhận.");
    }

    private static void recordMoney(Payment payment, long amount, String note) {
        logger.info("[Payment][RECONCILE] payment#{}: {}", payment.getId(), note); // bản đầy đủ, cột ghi chú chỉ 500 ký tự
        payment.addReceived(BigDecimal.valueOf(amount));
        payment.addReconciliationNote(note);
    }

    private static WebhookProcessResult duplicate(String txn) {
        logger.info("ℹ️ Duplicate webhook ignored for transactionId={}", txn);
        return new WebhookProcessResult(true, "DUPLICATE", "Giao dịch đã được ghi nhận trước đó.");
    }
}
