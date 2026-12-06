package com.laptopstore.laptopstore.Controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.PaymentRepository;
import com.laptopstore.laptopstore.Service.PaymentService;
import com.laptopstore.laptopstore.Service.PaymentStatusCheckService;
import com.laptopstore.laptopstore.entity.Order;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.security.Principal;
import java.util.Map;

/**
 * Payment Webhook Controller - Nhận callback từ payment provider
 * 
 * Được gọi từ SEPAY, VNPay, Momo... khi thanh toán thành công/thất bại
 */
@Controller
@RequestMapping("/payment")
public class PaymentWebhookController {

    private static final Logger logger = LoggerFactory.getLogger(PaymentWebhookController.class);

    @Autowired
    private PaymentStatusCheckService paymentStatusCheckService;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ObjectMapper objectMapper;

    /**
     * Webhook từ SEPAY
     * POST /payment/webhook/sepay
     * Body: { orderCode, transactionId, status, amount }
     */
    @PostMapping("/webhook/sepay")
    @ResponseBody
    public ResponseEntity<?> sepayWebhook(
            @RequestHeader(value = "X-SePay-Signature", required = false) String signature,
            @RequestBody String rawBody
    ) {
        logger.info("🪝 SEPAY Webhook received: signature={}, rawBody={}", signature, rawBody);

        // 🔹 1. Verify HMAC-SHA256 signature
        if (!paymentService.validateWebhookSignature(rawBody, signature)) {
            logger.warn("⚠️ Unauthorized SEPAY Webhook attempt: Invalid signature!");
            return ResponseEntity.status(401).body(Map.of("error", "Invalid signature"));
        }

        try {
            Map<String, Object> payload = objectMapper.readValue(rawBody, new TypeReference<Map<String, Object>>() {});

            String transactionId = payload.get("transactionId") != null ? payload.get("transactionId").toString()
                    : (payload.get("id") != null ? payload.get("id").toString() : null);

            // 🔹 2. Idempotency check
            if (transactionId != null && !transactionId.isBlank() && paymentRepository.existsByTransactionId(transactionId)) {
                logger.info("ℹ️ Transaction {} already processed", transactionId);
                return ResponseEntity.ok("Already processed");
            }

            String orderCode = payload.get("orderCode") != null ? payload.get("orderCode").toString() : null;
            String status = payload.get("status") != null ? payload.get("status").toString() : "SUCCESS";
            Long amount = payload.get("amount") != null ? ((Number) payload.get("amount")).longValue() : 0L;

            // 🔹 Xử lý webhook
            paymentStatusCheckService.handlePaymentWebhook(orderCode, transactionId, status, amount);

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Webhook processed"
            ));

        } catch (Exception e) {
            logger.error("❌ Error processing SEPAY webhook: {}", e.getMessage(), e);
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "message", "Error: " + e.getMessage()));
        }
    }

    /**
     * Webhook từ VNPay (Đóng mặc định vì chưa cấu hình xác thực chữ ký HMAC VNPay)
     * POST /payment/webhook/vnpay
     */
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

    /**
     * Webhook từ Momo (Đóng mặc định vì chưa cấu hình xác thực chữ ký HMAC Momo)
     * POST /payment/webhook/momo
     */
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
     * API: Check payment status manually (yêu cầu đăng nhập và đúng chủ đơn hoặc ADMIN/SALE)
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

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "Payment status checked"
            ));

        } catch (Exception e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "message", e.getMessage()));
        }
    }
}
