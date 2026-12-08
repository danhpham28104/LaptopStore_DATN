package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.config.DemoEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Gửi SMS. CHƯA có nhà cung cấp SMS nào được tích hợp: ở máy trình diễn cô lập lời gọi chỉ được ghi nhận (mã hiện trên trang OTP demo), ngoài ra báo
 * chưa gửi được. [DEMO-5C-0] Không bao giờ ghi mã OTP hay số điện thoại đầy đủ ra nhật ký.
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

    public SmsService(DemoEnvironment environment) {
        this.environment = environment;
    }

    public void requireAvailable() {
        if (!environment.isIsolated()) throw new SmsUnavailableException();
    }

    public void sendOtpSms(String phone, String otp) {
        requireAvailable();
        logger.info("[SMS mô phỏng] Không gửi SMS thật tới {}", mask(phone));
    }

    /** 0901234567 → 090****567 */
    public static String mask(String phone) {
        return phone == null || phone.length() < 8 ? "***" : phone.substring(0, 3) + "****" + phone.substring(phone.length() - 3);
    }
}
