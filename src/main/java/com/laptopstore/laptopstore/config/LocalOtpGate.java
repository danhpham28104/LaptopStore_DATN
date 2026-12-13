package com.laptopstore.laptopstore.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.Set;

/**
 * [DEMO-5C / D-12] Cổng bật OTP thử nghiệm cục bộ trên profile thường (mặc định TẮT).
 *
 * <p>Khi bật ({@code app.local.otp.enabled=true}), ứng dụng bắt buộc phải ràng buộc
 * {@code server.address} vào địa chỉ loopback thực tế (ví dụ {@code 127.0.0.1} hoặc {@code ::1})
 * và không được chạy ở chế độ nhận tiền thật ({@code payment.sepay.webhook.mode=sepay}).
 * Kiểm tra ngay lúc khởi động để fail-closed trước khi nhận bất kỳ request nào.</p>
 */
@Component("localOtpGate")
public class LocalOtpGate {

    private static final Logger logger = LoggerFactory.getLogger(LocalOtpGate.class);
    private static final Set<String> WILDCARD_ADDRESSES = Set.of("0.0.0.0", "::", "0:0:0:0:0:0:0:0", "*");

    @Value("${app.local.otp.enabled:false}")
    private boolean localOtpEnabled = false;

    @Value("${server.address:}")
    private String serverAddress = "";

    @Value("${payment.sepay.webhook.mode:disabled}")
    private String webhookMode = "disabled";

    @PostConstruct
    public void validateStartupConfig() {
        if (!localOtpEnabled) {
            return;
        }
        if (isRealMoneyMode()) {
            throw new IllegalStateException(
                    "[D-12] Không được phép bật app.local.otp.enabled=true khi payment.sepay.webhook.mode=sepay (nhận tiền thật).");
        }
        if (!isLoopbackBindAddress(serverAddress)) {
            throw new IllegalStateException(
                    "[D-12] app.local.otp.enabled=true bắt buộc phải ràng buộc server.address vào địa chỉ loopback (127.0.0.1, ::1 hoặc localhost), giá trị hiện tại='"
                            + (serverAddress == null ? "" : serverAddress.trim()) + "'.");
        }
        logger.warn("[D-12] OTP thử nghiệm cục bộ đang BẬT (ràng buộc loopback server.address={}). KHÔNG gửi SMS thật.",
                serverAddress.trim());
    }

    public boolean isLocalOtpEnabled() {
        return localOtpEnabled && !isRealMoneyMode() && isLoopbackBindAddress(serverAddress);
    }

    private boolean isRealMoneyMode() {
        return "sepay".equalsIgnoreCase(webhookMode == null ? "" : webhookMode.trim());
    }

    /**
     * Chỉ chấp nhận địa chỉ bind loopback thực tế; từ chối rỗng và wildcard (0.0.0.0, ::, *).
     */
    public static boolean isLoopbackBindAddress(String rawAddress) {
        if (rawAddress == null) return false;
        String trimmed = rawAddress.trim();
        if (trimmed.isEmpty()) return false;
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        if (trimmed.isEmpty() || WILDCARD_ADDRESSES.contains(trimmed)) {
            return false;
        }
        try {
            InetAddress ia = InetAddress.getByName(trimmed);
            return ia.isLoopbackAddress() && !ia.isAnyLocalAddress();
        } catch (Exception e) {
            return false;
        }
    }
}
