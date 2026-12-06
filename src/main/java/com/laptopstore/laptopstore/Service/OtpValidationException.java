package com.laptopstore.laptopstore.Service;

/**
 * Ngoại lệ nghiệp vụ khi xác thực OTP thất bại (sai mã, hết hạn, vượt quá số lần thử).
 * Dùng với @Transactional(noRollbackFor = OtpValidationException.class) để đảm bảo
 * bộ đếm attemptCount và trạng thái FAILED/EXPIRED vẫn được lưu (commit) vào DB thay vì bị rollback.
 */
public class OtpValidationException extends RuntimeException {
    public OtpValidationException(String message) {
        super(message);
    }
}
