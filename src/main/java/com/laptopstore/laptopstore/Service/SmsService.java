package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.config.DemoEnvironment;
import com.laptopstore.laptopstore.config.LocalOtpGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Gửi SMS. CHƯA có nhà cung cấp SMS nào được tích hợp: chỉ cho phép khi là máy trình diễn cô lập
 * hoặc chế độ OTP thử nghiệm cục bộ (D-12, bắt buộc bind loopback). Ngoài ra từ chối trung thực.
 * [DEMO-5C-0] Không bao giờ ghi mã OTP hay số điện thoại đầy đủ ra nhật ký.
 */
@Service
public class SmsService {

    /** Chưa gửi được SMS: khách không thể nhận mã, đừng báo là đã gửi. */
    public static class SmsUnavailableException extends RuntimeException {
        SmsUnavailableException() {
            super("Cửa hàng chưa gửi được SMS xác thực. Đơn hàng của bạn vẫn được lưu, vui lòng liên hệ cửa hàng để được hỗ trợ.");
        }
    }

    private static final Logger logger = LoggerFactory.getLogger(SmsService.class);

    private final DemoEnvironment environment;
    private final LocalOtpGate localOtpGate;

    public SmsService(DemoEnvironment environment) {
        this(environment, null);
    }

    @Autowired
    public SmsService(DemoEnvironment environment, LocalOtpGate localOtpGate) {
        this.environment = environment;
        this.localOtpGate = localOtpGate;
    }

    public void requireAvailable() {
        boolean localAllowed = localOtpGate != null && localOtpGate.isLocalOtpEnabled();
        if (!environment.isIsolated() && !localAllowed) {
            throw new SmsUnavailableException();
        }
    }

    public void sendOtpSms(String phone, String otp) {
        requireAvailable();
        if (environment.isIsolated()) {
            logger.info("[SMS mô phỏng] Không gửi SMS thật tới {}", mask(phone));
        } else {
            logger.info("[OTP thử nghiệm cục bộ] Không gửi SMS thật tới {}", mask(phone));
        }
    }

    /** 0901234567 → 090****567 */
    public static String mask(String phone) {
        return phone == null || phone.length() < 8 ? "***" : phone.substring(0, 3) + "****" + phone.substring(phone.length() - 3);
    }
}
