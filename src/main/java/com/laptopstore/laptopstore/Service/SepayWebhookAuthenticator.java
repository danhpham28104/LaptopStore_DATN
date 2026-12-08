package com.laptopstore.laptopstore.Service;

import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * [DEMO-5A-E] Cửa duy nhất xác thực webhook SePay. Không chắc chắn thì ĐÓNG.
 *
 * <p>{@code payment.sepay.webhook.mode} (biến môi trường SEPAY_WEBHOOK_MODE):</p>
 * <ul>
 *   <li>{@code disabled} – mặc định, và cũng là kết quả của mọi giá trị lạ: không nhận webhook.</li>
 *   <li>{@code demo} – kiểm thử cục bộ: chỉ nhận từ chính máy này (loopback, không qua proxy/tunnel).</li>
 *   <li>{@code sepay} – tiền thật: giao thức HMAC của SePay (developer.sepay.vn/en/sepay-webhooks/xac-thuc, đọc 2026-12-08):
 *       {@code X-SePay-Signature: sha256=hex(HMAC-SHA256(secret, timestamp + "." + body))}, {@code X-SePay-Timestamp} lệch tối đa 5 phút.
 *       CHƯA được kiểm chứng với tài khoản SePay thật.</li>
 * </ul>
 * Khóa lấy từ biến môi trường SEPAY_WEBHOOK_SECRET; khóa mẫu hoặc khóa yếu coi như chưa cấu hình. Không bao giờ ghi khóa/chữ ký vào log.
 */
@Component("sepayWebhookAuthenticator")
public class SepayWebhookAuthenticator {

    public enum Verdict { OK, CLOSED, UNAUTHORIZED }

    private enum Mode { DISABLED, DEMO, SEPAY }

    private static final Logger log = LoggerFactory.getLogger(SepayWebhookAuthenticator.class);
    private static final int MAX_BODY = 64 * 1024, MIN_SECRET = 16;
    private static final long REPLAY_WINDOW_SECONDS = 300;
    /** Giá trị mẫu trong tài liệu/file cấu hình: ai cũng biết. */
    private static final Pattern SAMPLE = Pattern.compile("(?i).*(your[_-]|change[_-]?me|placeholder|example|sample).*", Pattern.DOTALL);
    /** Khóa chỉ dùng để thử: không được xác thực tiền thật. */
    private static final Pattern TEST_ONLY = Pattern.compile("(?i).*(test|demo|local|secret|dummy).*", Pattern.DOTALL);

    @Value("${payment.sepay.webhook.mode:disabled}")
    private String mode;

    @Value("${payment.sepay.webhook-secret:}")
    private String secret;

    private final PaymentService paymentService;

    public SepayWebhookAuthenticator(PaymentService paymentService) {
        this.paymentService = paymentService;
    }

    @PostConstruct
    void announce() {
        if (mode() == Mode.DISABLED) log.info("[SePay] Webhook ĐÓNG (payment.sepay.webhook.mode).");
        else if (!open() && mode() == Mode.DEMO) log.info("[SePay] Webhook demo ĐÓNG: chưa đặt SEPAY_WEBHOOK_SECRET (nút mô phỏng vẫn dùng được).");
        else if (!open()) log.error("[SePay] Webhook ĐÓNG: chế độ {} nhưng SEPAY_WEBHOOK_SECRET trống, là giá trị mẫu hoặc quá yếu.", mode());
        else if (mode() == Mode.DEMO) log.warn("[SePay] Webhook DEMO: chỉ nhận từ máy này, không dùng cho tiền thật.");
        else log.warn("[SePay] Webhook TIỀN THẬT đang mở (giao thức HMAC, chưa kiểm chứng với tài khoản SePay thật).");
    }

    private Mode mode() {
        String m = mode == null ? "" : mode.trim().toLowerCase(Locale.ROOT);
        return m.equals("sepay") ? Mode.SEPAY : m.equals("demo") ? Mode.DEMO : Mode.DISABLED;
    }

    private boolean open() {
        if (mode() == Mode.DISABLED || secret == null || secret.isBlank() || SAMPLE.matcher(secret).matches()) return false;
        return mode() == Mode.DEMO
                || (secret.length() >= MIN_SECRET && secret.chars().distinct().count() >= 8 && !TEST_ONLY.matcher(secret).matches());
    }

    /** Đang đặt ở chế độ tiền thật (chưa chắc đã cấu hình đúng – xem {@link #isOpen()}). */
    public boolean isRealMoney() { return mode() == Mode.SEPAY; }

    /** Webhook có thể nhận và xác thực giao dịch. */
    public boolean isOpen() { return open(); }

    /** Endpoint phụ /api/sepay/webhook có payload không phải của SePay: chỉ phục vụ demo, đóng khi nhận tiền thật. */
    public boolean legacyEndpointAllowed() {
        return mode() != Mode.SEPAY;
    }

    /** Đúng từng byte nhận được (chữ ký tính trên byte gốc); null nếu lớn bất thường – không nạp hết vào bộ nhớ khi chưa xác thực. */
    public static byte[] readBody(HttpServletRequest request) throws IOException {
        if (request.getContentLengthLong() > MAX_BODY) return null;
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        return body.length > MAX_BODY ? null : body;
    }

    public Verdict verify(HttpServletRequest request, byte[] body) {
        if (!open()) return Verdict.CLOSED;
        boolean demo = mode() == Mode.DEMO;
        if (demo && !fromThisMachine(request)) return Verdict.UNAUTHORIZED;
        String signature = request.getHeader("X-SePay-Signature"), timestamp = request.getHeader("X-SePay-Timestamp");
        boolean ok = timestamp != null ? officialSignature(signature, timestamp, body)
                : demo && paymentService.validateWebhookSignature(new String(body, StandardCharsets.UTF_8), signature); // chữ ký demo chỉ ký body
        return ok ? Verdict.OK : Verdict.UNAUTHORIZED;
    }

    private boolean officialSignature(String signature, String timestamp, byte[] body) {
        if (signature == null || !timestamp.matches("\\d{1,12}")) return false;
        if (Math.abs(System.currentTimeMillis() / 1000 - Long.parseLong(timestamp)) > REPLAY_WINDOW_SECONDS) return false;
        try {
            ByteArrayOutputStream signed = new ByteArrayOutputStream();
            signed.writeBytes((timestamp + ".").getBytes(StandardCharsets.US_ASCII));
            signed.writeBytes(body);
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = "sha256=" + HexFormat.of().formatHex(mac.doFinal(signed.toByteArray()));
            return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), signature.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private static boolean fromThisMachine(HttpServletRequest r) {
        for (String proxied : new String[]{"X-Forwarded-For", "Forwarded", "X-Real-IP"}) {
            if (r.getHeader(proxied) != null) return false; // ngrok/cloudflared/nginx chuyển tiếp từ Internet cũng đến từ loopback
        }
        try {
            return r.getRemoteAddr() != null && InetAddress.getByName(r.getRemoteAddr()).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
