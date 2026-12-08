package com.laptopstore.laptopstore.Controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.PaymentRepository;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.PaymentService;
import com.laptopstore.laptopstore.Service.PaymentStatusCheckService;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.security.Principal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Payment Webhook & Status Controller:
 * - POST /payment/webhook/sepay: xác thực chữ ký HMAC-SHA256, kiểm tra đối soát số tiền/mã đơn/idempotency/đơn hủy.
 * - POST /payment/webhook/vnpay, /momo: đóng (403) do chưa cấu hình xác thực chữ ký riêng.
 * - GET /payment/check: chỉ đọc trạng thái thực tế của đơn (bắt buộc đăng nhập & đúng chủ đơn hoặc ADMIN/SALE).
 * - POST /payment/demo/simulate: CHỈ hoạt động khi app.demo.payment.enabled=true, có CSRF, yêu cầu chủ đơn hoặc ADMIN/SALE,
 *   gắn cờ simulatedDemo=true và nhãn "GIAO DỊCH MÔ PHỎNG (DEMO)" tách biệt hoàn toàn với thanh toán thật.
 */
@Controller
@RequestMapping("/payment")
public class PaymentWebhookController {

    private static final Logger logger = LoggerFactory.getLogger(PaymentWebhookController.class);

    @Autowired private PaymentStatusCheckService paymentStatusCheckService;
    @Autowired private PaymentService paymentService;
    @Autowired private com.laptopstore.laptopstore.Service.SepayWebhookAuthenticator webhookAuthenticator;
    @Autowired private com.laptopstore.laptopstore.Service.OnlinePaymentGate onlinePaymentGate;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private OrderService orderService;
    @Autowired private ObjectMapper objectMapper;

    /**
     * Webhook từ SEPAY (xác thực HMAC-SHA256 + đối soát chặt chẽ)
     * POST /payment/webhook/sepay
     */
    @PostMapping("/webhook/sepay")
    @ResponseBody
    public ResponseEntity<?> sepayWebhook(
            jakarta.servlet.http.HttpServletRequest request
    ) throws java.io.IOException {
        byte[] rawBody = com.laptopstore.laptopstore.Service.SepayWebhookAuthenticator.readBody(request);
        if (rawBody == null) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("success", false, "error", "Payload too large"));
        }
        logger.info("🪝 SEPAY Webhook received (length={})", rawBody.length);

        // 1. Xác thực
        switch (webhookAuthenticator.verify(request, rawBody)) {
            case CLOSED -> { // 503: cổng (nếu có) sẽ gửi lại sau khi cấu hình đúng, không mất giao dịch
                logger.warn("⚠️ SEPAY webhook bị từ chối: chưa mở nhận webhook");
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body(Map.of("success", false, "outcome", "WEBHOOK_CLOSED", "message", "Chưa mở nhận webhook."));
            }
            case UNAUTHORIZED -> {
                logger.warn("⚠️ Unauthorized SEPAY Webhook attempt: Invalid signature!");
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                        .body(Map.of("success", false, "error", "Invalid signature"));
            }
            case OK -> { }
        }

        try {
            Map<String, Object> payload = objectMapper.readValue(rawBody, new TypeReference<Map<String, Object>>() {});
            if (payload == null) { // JSON "null"
                return ResponseEntity.badRequest().body(Map.of("success", false, "message", "Lỗi phân tích dữ liệu webhook."));
            }

            String transactionId = extractString(payload, "transactionId", "id", "referenceCode");
            if (transactionId == null || transactionId.isBlank()) {
                return ResponseEntity.badRequest()
                        .body(Map.of("success", false, "outcome", "MISSING_TRANSACTION_ID",
                                "message", "Thiếu mã giao dịch (transactionId)"));
            }

            if (isOutgoing(payload)) { // [DEMO-5A-E] SePay báo cả tiền RA (ví dụ cửa hàng hoàn tiền cho khách): không phải tiền nhận
                return ResponseEntity.ok(Map.of("success", true, "outcome", "IGNORED_OUTGOING", "message", "Bỏ qua giao dịch tiền ra."));
            }
            String orderCode = extractString(payload, "orderCode", "code", "content");
            String status = extractString(payload, "status");
            if (status == null || status.isBlank()) {
                status = "SUCCESS";
            }

            long amount = extractAmount(payload);

            PaymentStatusCheckService.WebhookProcessResult result =
                    paymentStatusCheckService.handlePaymentWebhook(orderCode, transactionId, status, amount);

            Map<String, Object> resp = new HashMap<>();
            resp.put("success", result.accepted());
            resp.put("outcome", result.outcome());
            resp.put("message", result.message());

            if ("ORDER_NOT_FOUND".equals(result.outcome()) || "PAYMENT_NOT_FOUND".equals(result.outcome())) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND).body(resp);
            }
            if (java.util.Set.of("INVALID_ORDER_CODE", "UNSUPPORTED_STATUS", "INVALID_AMOUNT", "INVALID_TRANSACTION_ID").contains(result.outcome())) {
                return ResponseEntity.badRequest().body(resp);
            }
            return ResponseEntity.ok(resp);

        } catch (org.springframework.dao.ConcurrencyFailureException busy) {
            // Chưa ghi nhận gì (giao dịch đã rollback): báo lỗi tạm thời để cổng gửi lại, KHÔNG nhận là xong
            logger.warn("⏳ SEPAY webhook deferred: {}", busy.getMessage());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("success", false, "outcome", "RETRY_LATER", "message", "Hệ thống đang bận, vui lòng gửi lại."));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            logger.warn("❌ SEPAY webhook không phải JSON hợp lệ");
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "message", "Lỗi phân tích dữ liệu webhook."));
        } catch (Exception e) {
            // [DEMO-5A-E] Lỗi của MÌNH, đã rollback: báo 500 để cổng gửi lại, đừng đổ cho dữ liệu (400) rồi mất giao dịch
            logger.error("❌ Error processing SEPAY webhook: {}", e.getMessage(), e);
            return ResponseEntity.internalServerError()
                    .body(Map.of("success", false, "outcome", "RETRY_LATER", "message", "Hệ thống gặp lỗi, vui lòng gửi lại."));
        }
    }

    @PostMapping("/webhook/vnpay")
    @ResponseBody
    public ResponseEntity<?> vnpayWebhook(@RequestBody(required = false) Map<String, Object> payload) {
        logger.warn("⚠️ Rejected unsigned VNPay webhook request");
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of(
                        "success", false,
                        "message", "VNPay webhook bị vô hiệu hóa do chưa cấu hình xác thực chữ ký bảo mật"
                ));
    }

    @PostMapping("/webhook/momo")
    @ResponseBody
    public ResponseEntity<?> momoWebhook(@RequestBody(required = false) Map<String, Object> payload) {
        logger.warn("⚠️ Rejected unsigned Momo webhook request");
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of(
                        "resultCode", 403,
                        "message", "Momo webhook bị vô hiệu hóa do chưa cấu hình xác thực chữ ký bảo mật"
                ));
    }

    /**
     * API: Kiểm tra trạng thái thanh toán thực tế (KHÔNG reload trang, KHÔNG gia hạn deadline).
     * GET /payment/check?orderId=1
     */
    @GetMapping("/check")
    @ResponseBody
    public ResponseEntity<?> checkPaymentStatus(
            @RequestParam Long orderId,
            Principal principal,
            Authentication authentication
    ) {
        if (principal == null || authentication == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "message", "Vui lòng đăng nhập để kiểm tra thanh toán"));
        }

        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("success", false, "message", "Không tìm thấy đơn hàng"));
        }

        boolean isPrivileged = authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ROLE_SALE".equals(a.getAuthority()));
        boolean isOwner = order.getUser() != null && principal.getName().equals(order.getUser().getUsername());

        if (!isPrivileged && !isOwner) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "message", "Bạn không có quyền kiểm tra đơn hàng này"));
        }

        try {
            paymentStatusCheckService.checkPaymentStatusForOrder(orderId);
        } catch (org.springframework.dao.ConcurrencyFailureException busy) {
            logger.debug("[Payment][CHECK] đơn #{} đang được xử lý, trả trạng thái hiện có", orderId);
        }
        Order fresh = orderRepository.findById(orderId).orElse(order);
        Payment payment = fresh.getPayment();

        boolean paid = payment != null && payment.getStatus() != null && payment.getStatus().isPaid();
        long remainingSeconds = 0;
        if (fresh.getPaymentDeadline() != null) {
            remainingSeconds = Math.max(0L, Duration.between(LocalDateTime.now(), fresh.getPaymentDeadline()).getSeconds());
        }
        // [DEMO-5A-E, D-7] Đã có tiền vào: đơn không bị hủy vì quá hạn nên không được báo "đã hủy" cho khách
        boolean awaiting = com.laptopstore.laptopstore.Service.PaymentReconciliation.awaiting(fresh);
        boolean expired = !paid && !awaiting && (fresh.getOrderStatus() == OrderStatus.DA_HUY
                || (fresh.getPaymentDeadline() != null && remainingSeconds <= 0));

        Map<String, Object> body = new HashMap<>();
        body.put("success", true);
        body.put("orderId", fresh.getId());
        body.put("orderStatus", fresh.getOrderStatus() != null ? fresh.getOrderStatus().name() : "");
        body.put("paymentStatus", payment != null && payment.getStatus() != null ? payment.getStatus().name() : "PENDING");
        body.put("paid", paid);
        body.put("expired", expired);
        body.put("awaitingReconciliation", awaiting);
        body.put("remainingSeconds", remainingSeconds);
        // [DEMO-5C-0] Trang đang mở dựa vào đây để ẩn QR; mọi số tiền do Backend tính
        com.laptopstore.laptopstore.Service.OnlinePaymentGate.View view = onlinePaymentGate.view(fresh);
        body.put("payable", view.payable());
        body.put("qrAllowed", view.qrAllowed());
        body.put("totalAmount", view.total());
        body.put("receivedAmount", view.received());
        body.put("missingAmount", view.missing());
        body.put("excessAmount", view.excess());
        body.put("customerNotice", view.notice() != null ? view.notice() : "");
        body.put("simulatedDemo", payment != null && payment.isSimulatedDemo());
        body.put("reconciliationNote", payment != null && payment.getReconciliationNote() != null ? payment.getReconciliationNote() : "");
        return ResponseEntity.ok(body);
    }

    /**
     * Endpoint mô phỏng thanh toán SePay (CHẾ ĐỘ DEMO) — có bảo vệ CSRF, chỉ chạy khi app.demo.payment.enabled=true.
     * Chỉ cho phép chủ sở hữu đơn hàng hoặc ADMIN/SALE thực hiện.
     */
    @PostMapping("/demo/simulate")
    @Transactional
    public Object simulateDemoPayment(
            @RequestParam Long orderId,
            @RequestParam(defaultValue = "SUCCESS") String outcome,
            Principal principal,
            Authentication authentication,
            RedirectAttributes redirectAttributes
    ) {
        // 1. Cổng khóa cứng: cấm tuyệt đối ngoài môi trường demo-test
        if (!paymentService.isDemoPaymentEnabled()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false,
                            "message", "Chức năng mô phỏng thanh toán chỉ được bật trong môi trường demo-test cục bộ."));
        }

        if (principal == null || authentication == null) {
            return "redirect:/login";
        }

        Order order = orderRepository.findById(orderId).orElse(null);
        if (order == null) {
            redirectAttributes.addFlashAttribute("errorMessage", "Không tìm thấy đơn hàng.");
            return "redirect:/orders";
        }

        boolean isPrivileged = authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ROLE_SALE".equals(a.getAuthority()));
        boolean isOwner = order.getUser() != null && principal.getName().equals(order.getUser().getUsername());
        if (!isPrivileged && !isOwner) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "message", "Bạn không có quyền mô phỏng thanh toán cho đơn hàng này."));
        }

        if (!Boolean.TRUE.equals(order.getOtpVerified())) {
            return "redirect:/otp/verify?orderId=" + orderId;
        }

        order = orderService.lockOrder(orderId); // [DEMO-5A hardening] quyết định trên trạng thái mới nhất, tuần tự với webhook/hủy đơn
        Payment payment = order.getPayment();
        if (payment == null) {
            redirectAttributes.addFlashAttribute("errorMessage", "Đơn hàng không có thông tin thanh toán.");
            return "redirect:/orders/" + orderId;
        }

        if (payment.getStatus() != null && payment.getStatus().isPaid()) {
            return "redirect:/orders/" + orderId;
        }

        if (order.getOrderStatus() != OrderStatus.CHO_THANH_TOAN) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "Chỉ có thể mô phỏng thanh toán cho đơn đang ở trạng thái Chờ thanh toán.");
            return "redirect:/orders/" + orderId;
        }

        if (order.getPaymentDeadline() != null && LocalDateTime.now().isAfter(order.getPaymentDeadline())) {
            boolean awaiting = com.laptopstore.laptopstore.Service.PaymentReconciliation.awaiting(order);
            paymentStatusCheckService.checkPaymentStatusForOrder(orderId);
            redirectAttributes.addFlashAttribute("errorMessage", awaiting
                    ? "Đơn hàng đã quá thời hạn thanh toán và đang chờ cửa hàng đối soát số tiền đã nhận."
                    : "Đơn hàng đã quá thời hạn thanh toán và đã bị hủy.");
            return "redirect:/orders/" + orderId;
        }

        if (payment.hasReceivedMoney()) {
            // [DEMO-5A-E] D-7: không hủy đơn đã có tiền. D-11: mô phỏng "thành công" không phải đường vòng để chấp nhận đơn thiếu/thừa tiền
            redirectAttributes.addFlashAttribute("errorMessage", "Đơn hàng đã nhận được tiền và đang chờ đối soát, không thể mô phỏng thanh toán.");
            return "redirect:/orders/" + orderId;
        }

        if ("FAIL".equalsIgnoreCase(outcome)) {
            payment.setSimulatedDemo(true);
            payment.setStatus(PaymentStatus.FAILED);
            payment.setTransactionId("DEMO_FAIL_" + order.getOrderCode() + "_" + UUID.randomUUID().toString().substring(0, 6));
            payment.addReconciliationNote("GIAO DỊCH MÔ PHỎNG (DEMO) – Thất bại theo kịch bản kiểm thử (không phải giao dịch ngân hàng thật).");
            paymentRepository.save(payment);
            orderService.cancelOrder(order.getId());

            redirectAttributes.addFlashAttribute("errorMessage",
                    "Đã mô phỏng thanh toán thất bại (GIAO DỊCH MÔ PHỎNG DEMO). Đơn hàng đã được hủy và hoàn lại tồn kho/voucher.");
            return "redirect:/orders/" + orderId;
        }

        // Thành công (DEMO): tách biệt rõ bằng simulatedDemo = true và prefix DEMO_SEPAY_
        payment.setSimulatedDemo(true);
        payment.setStatus(PaymentStatus.PAID);
        payment.setTransactionId("DEMO_SEPAY_" + order.getOrderCode() + "_" + UUID.randomUUID().toString().substring(0, 6));
        paymentStatusCheckService.recordDemoPayment(order, payment.getTransactionId());
        payment.addReconciliationNote("GIAO DỊCH MÔ PHỎNG (DEMO) – Xác nhận giả lập bởi " + principal.getName() + " (không có chuyển khoản ngân hàng thật).");
        paymentRepository.save(payment);

        orderService.confirmQrPayment(order.getId(), "DEMO Payment Simulator (" + principal.getName() + ")");

        redirectAttributes.addFlashAttribute("successMessage",
                "✅ Thanh toán thành công (GIAO DỊCH MÔ PHỎNG DEMO – không phải giao dịch ngân hàng thật). Đơn hàng đang chờ nhân viên xác nhận.");
        return "redirect:/orders/" + orderId;
    }

    private String extractString(Map<String, Object> payload, String... keys) {
        for (String key : keys) {
            Object val = payload.get(key);
            if ((val instanceof String || val instanceof Number) && !val.toString().isBlank()) { // object/mảng/true không phải mã
                return val.toString().trim();
            }
        }
        return null;
    }

    /** Số tiền VND nguyên; -1 nếu thiếu hoặc không hợp lệ (không âm thầm cắt phần lẻ hay coi là 0). */
    private long extractAmount(Map<String, Object> payload) {
        Object val = payload.get("amount");
        if (val == null) val = payload.get("transferAmount");
        try {
            return val == null ? -1L : new java.math.BigDecimal(val.toString().trim()).longValueExact();
        } catch (NumberFormatException | ArithmeticException invalid) {
            return -1L;
        }
    }

    static boolean isOutgoing(Map<String, Object> payload) {
        return "out".equalsIgnoreCase(String.valueOf(payload.get("transferType")));
    }
}
