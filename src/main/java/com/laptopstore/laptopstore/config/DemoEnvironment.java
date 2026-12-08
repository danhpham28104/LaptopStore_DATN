package com.laptopstore.laptopstore.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * [DEMO-5C-0] Đây có phải máy trình diễn/kiểm thử CÔ LẬP không? Các tính năng demo (OTP hiện trên màn hình, nút trả tiền giả lập) chỉ được chạy ở đó:
 * một cờ {@code app.demo.*.enabled} bật nhầm ngoài profile demo-test không đủ để biến chúng thành OTP/thanh toán của khách thật.
 */
@Component("demoEnvironment")
public class DemoEnvironment {

    @Value("${app.demo.isolated:false}")
    private boolean isolated;

    @Value("${payment.sepay.webhook.mode:disabled}")
    private String webhookMode;

    @Value("${app.demo.otp.enabled:false}")
    private boolean demoOtp;

    @Value("${app.demo.payment.enabled:false}")
    private boolean demoPayment;

    @PostConstruct
    void announce() {
        if ((demoOtp || demoPayment) && !isIsolated()) {
            LoggerFactory.getLogger(DemoEnvironment.class).error("[DEMO] Cờ OTP/thanh toán demo đang bật nhưng KHÔNG phải môi trường cô lập: bỏ qua các cờ này.");
        }
    }

    /** Đang nhận tiền thật thì không bao giờ là môi trường cô lập. */
    public boolean isIsolated() {
        return isolated && !"sepay".equalsIgnoreCase(webhookMode == null ? "" : webhookMode.trim());
    }
}
