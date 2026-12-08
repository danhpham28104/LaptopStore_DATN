package com.laptopstore.laptopstore.Service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Payment Service - Quản lý cấu hình SePay QR và xác thực chữ ký Webhook từ cấu hình ứng dụng.
 * Không hardcode tài khoản ngân hàng hay secret; mặc định tắt chế độ thanh toán mô phỏng ngoài profile demo-test.
 */
@Service
public class PaymentService {

    @Value("${payment.sepay.webhook-secret:}")
    private String webhookSecret;

    @Value("${payment.sepay.qr-base-url:https://qr.sepay.vn/img}")
    private String sepayQrBaseUrl = "https://qr.sepay.vn/img";

    @Value("${payment.sepay.va-account:}")
    private String vaAccount = "";

    @Value("${payment.sepay.bank-code:}")
    private String bankCode = "";

    @Value("${order.payment-deadline-minutes:15}")
    private int paymentDeadlineMinutes = 15;

    /** Mặc định TẮT ngoài profile demo-test cục bộ */
    @Value("${app.demo.payment.enabled:false}")
    private boolean demoPaymentEnabled = false;

    @Value("${payment.sepay.webhook.mode:disabled}")
    private String webhookMode = "disabled";

    @Autowired(required = false) // null chỉ trong unit test thuần -> coi như không phải môi trường demo
    private com.laptopstore.laptopstore.config.DemoEnvironment environment;

    /** [DEMO-5A-E] Đang nhận tiền thật thì nút mô phỏng luôn tắt, kể cả khi cờ demo bị bật nhầm: không ai được "trả tiền" miễn phí. */
    public boolean isDemoPaymentEnabled() {
        return demoPaymentEnabled && environment != null && environment.isIsolated() && !"sepay".equalsIgnoreCase(webhookMode == null ? "" : webhookMode.trim());
    }

    public String getVaAccount() {
        return vaAccount;
    }

    public String getBankCode() {
        return bankCode;
    }

    public int getPaymentDeadlineMinutes() {
        return paymentDeadlineMinutes;
    }

    /**
     * Tạo URL QR code thanh toán SePay đọc trực tiếp từ cấu hình payment.sepay.*.
     */
    public String generatePaymentQR(long amount, String orderCode) {
        String safeBase = (sepayQrBaseUrl != null && !sepayQrBaseUrl.isBlank()) ? sepayQrBaseUrl.trim() : "https://qr.sepay.vn/img";
        String safeAcc = vaAccount != null ? URLEncoder.encode(vaAccount.trim(), StandardCharsets.UTF_8) : "";
        String safeBank = bankCode != null ? URLEncoder.encode(bankCode.trim(), StandardCharsets.UTF_8) : "";
        String safeDes = orderCode != null ? URLEncoder.encode(orderCode.trim(), StandardCharsets.UTF_8) : "";
        return safeBase
                + "?acc=" + safeAcc
                + "&bank=" + safeBank
                + "&amount=" + Math.max(0L, amount)
                + "&des=" + safeDes;
    }

    /**
     * Tạo QR Data theo chuẩn NAPAS (dùng lưu dạng text).
     */
    public String generateQrData(long amount, String orderCode) {
        return String.format("|000|1|%d|%s", Math.max(0L, amount), orderCode != null ? orderCode : "");
    }

    /**
     * Chữ ký DEMO cục bộ: HMAC-SHA256 trên body (so sánh constant-time). KHÔNG phải giao thức của SePay – xem SepayWebhookAuthenticator.
     */
    public boolean validateWebhookSignature(String payload, String receivedSignature) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            return false;
        }
        if (payload == null || receivedSignature == null || receivedSignature.isBlank()) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKey = new SecretKeySpec(
                    webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            mac.init(secretKey);
            byte[] hash = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            String computed = HexFormat.of().formatHex(hash).toLowerCase(Locale.ROOT);
            String provided = receivedSignature.trim().toLowerCase(Locale.ROOT);
            return MessageDigest.isEqual(
                    computed.getBytes(StandardCharsets.UTF_8),
                    provided.getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception e) {
            return false;
        }
    }

    public String formatPaymentInfo(String orderCode, long amount) {
        return String.format("Chuyển khoản với nội dung: '%s' | Số tiền: %,d VNĐ",
                orderCode, amount);
    }
}
