package com.laptopstore.laptopstore.Controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.enums.OrderStatus;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/sepay")
public class SePayWebhookController {

    private static final Logger log = LoggerFactory.getLogger(SePayWebhookController.class);
    private static final Pattern ORDER_CODE_PATTERN = Pattern.compile("DH\\d{8}-\\d{4}");

    @Autowired
    private OrderService orderService;

    @Autowired
    private com.laptopstore.laptopstore.Service.PaymentStatusCheckService paymentStatusCheckService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private com.laptopstore.laptopstore.Service.AnalyticsEventService analyticsEventService;

    @Autowired
    private com.laptopstore.laptopstore.Service.SepayWebhookAuthenticator webhookAuthenticator;

    @PostMapping("/webhook")
    public ResponseEntity<?> webhook(
            HttpServletRequest request
    ) throws java.io.IOException {
        // [DEMO-5A-E] Payload của endpoint này (description/trans_amount) không phải payload SePay: đóng khi nhận tiền thật
        if (!webhookAuthenticator.legacyEndpointAllowed()) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Use /payment/webhook/sepay"));
        }
        byte[] rawBody = com.laptopstore.laptopstore.Service.SepayWebhookAuthenticator.readBody(request);
        if (rawBody == null) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("error", "Payload too large"));
        }
        log.info("Webhook từ SePay (length={})", rawBody.length); // không ghi chữ ký và nội dung giao dịch vào log

        // 🔹 1. Xác thực
        switch (webhookAuthenticator.verify(request, rawBody)) {
            case CLOSED -> {
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", "Webhook closed"));
            }
            case UNAUTHORIZED -> {
                log.warn("⚠️ Unauthorized SePay Webhook attempt: Invalid signature!");
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "Invalid signature"));
            }
            case OK -> { }
        }

        Map<String, Object> payload;
        try {
            payload = objectMapper.readValue(rawBody, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            log.warn("❌ Webhook không phải JSON hợp lệ"); // không in lỗi Jackson: nó trích nội dung
            return ResponseEntity.badRequest().body("INVALID_PAYLOAD");
        }

        if (payload == null || payload.get("description") == null || payload.get("trans_amount") == null) {
            return ResponseEntity.badRequest().body("INVALID_PAYLOAD");
        }

        if (PaymentWebhookController.isOutgoing(payload)) {
            return ResponseEntity.ok("IGNORED_OUTGOING"); // [DEMO-5A-E] tiền ra, không phải tiền nhận
        }

        // 🔹 Idempotency check
        Object rawId = payload.get("id") != null ? payload.get("id") : payload.get("transactionId");
        if (rawId != null && !(rawId instanceof String) && !(rawId instanceof Number)) {
            return ResponseEntity.badRequest().body("INVALID_TRANSACTION_ID");
        }
        String transactionId = rawId == null ? null : rawId.toString();

        if (transactionId == null || transactionId.isBlank()) {
            // Cổng không gửi mã giao dịch: dùng dấu vân tay nội dung để bản gửi lại của CÙNG webhook vẫn bị nhận ra là trùng
            transactionId = "SEPAY_" + org.springframework.util.DigestUtils.md5DigestAsHex(rawBody);
        }

        String rawDescription = payload.get("description").toString();
        long amount;
        try {
            amount = Long.parseLong(payload.get("trans_amount").toString());
        } catch (NumberFormatException e) {
            return ResponseEntity.badRequest().body("INVALID_AMOUNT_FORMAT");
        }

        // 🔹 2. Bóc tách mã đơn hàng bằng Regex (DH20260827-1234)
        String orderCode = extractOrderCode(rawDescription);
        if (orderCode == null) {
            log.warn("⚠️ Không tìm thấy định dạng mã đơn trong description");
            return ResponseEntity.ok("ORDER_CODE_NOT_FOUND");
        }

        // 🔹 3. [DEMO-5A hardening, R3] Cùng một bộ quy tắc (khóa đơn, chống trùng, đối soát) với /payment/webhook/sepay.
        // Trước đây nhánh này tự ghi PAID không khóa và bỏ qua tiền thiếu/thừa/đến muộn.
        com.laptopstore.laptopstore.Service.PaymentStatusCheckService.WebhookProcessResult result;
        try {
            result = paymentStatusCheckService.handlePaymentWebhook(orderCode, transactionId, "SUCCESS", amount);
        } catch (org.springframework.dao.ConcurrencyFailureException busy) {
            log.warn("⏳ Webhook SePay tạm hoãn (txn={}): {}", transactionId, busy.getMessage());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("RETRY_LATER");
        }
        return switch (result.outcome()) {
            case "DUPLICATE" -> ResponseEntity.ok("Already processed");
            case "ORDER_NOT_FOUND" -> ResponseEntity.ok("ORDER_NOT_FOUND"); // tiền vẫn được lưu ở payment_transaction (UNMATCHED)
            case "INVALID_AMOUNT", "INVALID_TRANSACTION_ID" -> ResponseEntity.badRequest().body(result.outcome());
            case "UNDERPAID", "OVERPAID" -> ResponseEntity.ok("INVALID_AMOUNT");
            case "PAID" -> {
                Order paid = orderService.getByOrderCode(orderCode);
                if (paid != null) analyticsEventService.trackPaymentSuccess(paid.getId()); // 🔹 Track PAYMENT_SUCCESS
                yield ResponseEntity.ok("OK");
            }
            default -> ResponseEntity.ok("OK");
        };
    }

    private String extractOrderCode(String description) {
        if (description == null) return null;
        Matcher matcher = ORDER_CODE_PATTERN.matcher(description);
        if (matcher.find()) {
            return matcher.group();
        }
        return description.trim(); // fallback
    }
}
