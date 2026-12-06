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
import java.util.List;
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
     */
    @Scheduled(fixedDelay = 60000)
    @Transactional
    public void cleanupOverduePayments() {
        try {
            LocalDateTime now = LocalDateTime.now();
            List<Payment> overduePayments = paymentRepository.findOverduePayments(now);

            for (Payment payment : overduePayments) {
                Order order = payment.getOrder();
                if (order != null && order.getOrderStatus() == OrderStatus.CHO_THANH_TOAN
                        && (payment.getStatus() == null || !payment.getStatus().isPaid())) {
                    try {
                        orderService.cancelOrder(order.getId());
                    } catch (Exception ex) {
                        logger.warn("Order {} cannot be cancelled automatically: {}", order.getOrderCode(), ex.getMessage());
                    }
                    payment.setStatus(PaymentStatus.FAILED);
                    payment.setReconciliationNote("Hết thời hạn thanh toán QR (15 phút) – Đơn hàng đã tự động hủy và nhả tồn giữ kho.");
                    paymentRepository.save(payment);
                    logger.info("⏰ Marked overdue payment FAILED for order {}", order.getOrderCode());
                }
            }
        } catch (Exception e) {
            logger.error("❌ Error cleaning up overdue payments: {}", e.getMessage(), e);
        }
    }

    /**
     * Kiểm tra trạng thái thanh toán của 1 đơn hàng (chỉ đọc & đồng bộ hết hạn, KHÔNG tự giả lập PAID).
     */
    @Transactional
    public void checkPaymentStatusForOrder(Long orderId) {
        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null || order.getPayment() == null) {
            return;
        }
        Payment payment = order.getPayment();
        if (payment.getStatus() != null && payment.getStatus().isPaid()) {
            return;
        }
        if (order.getOrderStatus() == OrderStatus.CHO_THANH_TOAN
                && order.getPaymentDeadline() != null
                && LocalDateTime.now().isAfter(order.getPaymentDeadline())) {
            orderService.cancelOrder(order.getId());
            payment.setStatus(PaymentStatus.FAILED);
            payment.setReconciliationNote("Hết thời hạn thanh toán QR – Đơn hàng đã tự động hủy.");
            paymentRepository.save(payment);
        }
    }

    /**
     * Xử lý Webhook thanh toán SePay với kiểm tra đối soát chặt chẽ:
     * 1. Bắt buộc có orderCode & transactionId.
     * 2. Chống giao dịch trùng (idempotency theo transactionId).
     * 3. Từ chối tự xác nhận nếu đơn đã hủy (DA_HUY) -> ghi chú đối soát hoàn tiền thủ công.
     * 4. Kiểm tra chính xác số tiền: thiếu tiền (UNDERPAID) hoặc thừa tiền (OVERPAID) đều KHÔNG tự xác nhận PAID,
     *    lưu receivedAmount & reconciliationNote để kế toán/Admin đối soát.
     * 5. Chỉ xác nhận PaymentStatus.PAID + confirmQrPayment khi số tiền khớp chính xác và trạng thái hợp lệ.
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

        // 1. Idempotency theo transactionId
        if (paymentRepository.existsByTransactionId(transactionId.trim())) {
            logger.info("ℹ️ Duplicate webhook ignored for transactionId={}", transactionId);
            return new WebhookProcessResult(true, "DUPLICATE", "Giao dịch đã được ghi nhận trước đó.");
        }

        Order order = orderRepository.findByOrderCode(orderCode.trim()).orElse(null);
        if (order == null) {
            logger.warn("⚠️ Order not found for webhook orderCode={}", orderCode);
            return new WebhookProcessResult(false, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng " + orderCode);
        }

        Payment payment = order.getPayment();
        if (payment == null) {
            logger.warn("⚠️ Payment record not found for orderCode={}", orderCode);
            return new WebhookProcessResult(false, "PAYMENT_NOT_FOUND", "Không tìm thấy bản ghi thanh toán cho đơn " + orderCode);
        }

        // 2. Đã thanh toán rồi -> idempotent, không ghi đè
        if (payment.getStatus() != null && payment.getStatus().isPaid()) {
            logger.info("ℹ️ Order {} is already paid; skipping webhook transactionId={}", orderCode, transactionId);
            return new WebhookProcessResult(true, "ALREADY_PAID", "Đơn hàng đã được thanh toán trước đó.");
        }

        NumberFormat nf = NumberFormat.getNumberInstance(new Locale("vi", "VN"));
        long expectedAmount = order.getTotalAmount() != null ? order.getTotalAmount().longValue() : 0L;

        // 3. Giao dịch đến muộn sau khi đơn đã hủy (DA_HUY) -> KHÔNG chuyển PAID, ghi nhận đối soát!
        if (order.getOrderStatus() == OrderStatus.DA_HUY) {
            payment.setReceivedAmount(BigDecimal.valueOf(Math.max(0L, amount)));
            payment.setReconciliationNote(String.format(
                    "CẦN ĐỐI SOÁT (Giao dịch đến muộn sau khi đơn đã hủy): nhận %s ₫ (TXN=%s). Không tự động xác nhận đơn.",
                    nf.format(amount), transactionId.trim()
            ));
            paymentRepository.save(payment);
            logger.warn("⚠️ Late payment webhook after cancellation for order={} | txn={} | amount={}", orderCode, transactionId, amount);
            return new WebhookProcessResult(false, "LATE_AFTER_CANCEL",
                    "Đơn hàng đã bị hủy trước khi nhận giao dịch. Đã lưu ghi chú đối soát hoàn tiền thủ công.");
        }

        // 4. Trạng thái thất bại từ cổng thanh toán
        if ("FAILED".equalsIgnoreCase(status)) {
            payment.setStatus(PaymentStatus.FAILED);
            payment.setTransactionId(transactionId.trim());
            payment.setReconciliationNote("Thanh toán thất bại từ cổng SePay (TXN=" + transactionId.trim() + ").");
            paymentRepository.save(payment);

            if (order.getOrderStatus() != null && order.getOrderStatus().isCancellable()) {
                orderService.cancelOrder(order.getId());
            }
            return new WebhookProcessResult(true, "FAILED", "Đã ghi nhận thanh toán thất bại và hủy đơn.");
        }

        // 5. Chỉ xử lý khi đơn đang CHO_THANH_TOAN và status là SUCCESS/PAID
        if (!"SUCCESS".equalsIgnoreCase(status) && !"PAID".equalsIgnoreCase(status)) {
            return new WebhookProcessResult(false, "UNSUPPORTED_STATUS", "Trạng thái webhook không hợp lệ: " + status);
        }

        if (order.getOrderStatus() != OrderStatus.CHO_THANH_TOAN) {
            payment.setReconciliationNote("Webhook đến khi đơn đang ở trạng thái " + order.getOrderStatus().getDisplayName() + " (TXN=" + transactionId.trim() + ").");
            paymentRepository.save(payment);
            return new WebhookProcessResult(false, "INVALID_ORDER_STATE", "Đơn hàng không ở trạng thái Chờ thanh toán.");
        }

        // 6. Đối soát CHÍNH XÁC số tiền (không tự xác nhận khi thiếu hoặc thừa tiền!)
        if (amount < expectedAmount) {
            payment.setReceivedAmount(BigDecimal.valueOf(Math.max(0L, amount)));
            payment.setReconciliationNote(String.format(
                    "CẦN ĐỐI SOÁT (Thanh toán thiếu tiền): nhận %s ₫ / cần %s ₫ (thiếu %s ₫, TXN=%s). Chưa tự động xác nhận.",
                    nf.format(amount), nf.format(expectedAmount), nf.format(expectedAmount - amount), transactionId.trim()
            ));
            paymentRepository.save(payment);
            logger.warn("⚠️ Underpayment detected for order={}: received={}, expected={}", orderCode, amount, expectedAmount);
            return new WebhookProcessResult(false, "UNDERPAID",
                    "Số tiền chuyển khoản nhỏ hơn tổng đơn hàng. Đã ghi nhận chờ đối soát thủ công.");
        }

        if (amount > expectedAmount) {
            payment.setReceivedAmount(BigDecimal.valueOf(amount));
            payment.setReconciliationNote(String.format(
                    "CẦN ĐỐI SOÁT (Thanh toán thừa tiền): nhận %s ₫ / cần %s ₫ (thừa %s ₫, TXN=%s). Chưa tự động xác nhận cho đến khi đối soát hoàn phần chênh lệch.",
                    nf.format(amount), nf.format(expectedAmount), nf.format(amount - expectedAmount), transactionId.trim()
            ));
            paymentRepository.save(payment);
            logger.warn("⚠️ Overpayment detected for order={}: received={}, expected={}", orderCode, amount, expectedAmount);
            return new WebhookProcessResult(false, "OVERPAID",
                    "Số tiền chuyển khoản lớn hơn tổng đơn hàng. Đã ghi nhận chờ đối soát thủ công.");
        }

        // 7. Số tiền khớp chính xác 100% -> xác nhận thanh toán thật (simulatedDemo = false)
        payment.setStatus(PaymentStatus.PAID);
        payment.setTransactionId(transactionId.trim());
        payment.setReceivedAmount(BigDecimal.valueOf(amount));
        payment.setSimulatedDemo(false);
        payment.setReconciliationNote("Thanh toán SePay thật đã xác nhận khớp số tiền qua Webhook (TXN=" + transactionId.trim() + ").");
        paymentRepository.save(payment);

        orderService.confirmQrPayment(order.getId(), "SePay Webhook");
        logger.info("✅ Real SePay payment confirmed for order={} | txn={} | amount={}", orderCode, transactionId, amount);
        return new WebhookProcessResult(true, "PAID", "Thanh toán khớp số tiền và đã được xác nhận.");
    }
}
