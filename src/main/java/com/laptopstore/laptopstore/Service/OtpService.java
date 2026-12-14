package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.OtpRepository;
import com.laptopstore.laptopstore.entity.OtpVerification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

/**
 * OTP Service - Quản lý OTP xác thực gắn chặt với đơn hàng & số điện thoại người nhận.
 * - Sửa lỗi rollback bộ đếm nhập sai bằng noRollbackFor = OtpValidationException.class.
 * - Tách riêng chế độ OTP Demo (app.demo.otp.enabled, mặc định false ngoài profile demo-test).
 */
@Service
public class OtpService {

    private static final Logger logger = LoggerFactory.getLogger(OtpService.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    @Autowired private OtpRepository otpRepository;
    @Autowired private SmsService smsService;
    @Autowired private com.laptopstore.laptopstore.config.DemoEnvironment environment;
    @Autowired(required = false) private com.laptopstore.laptopstore.config.LocalOtpGate localOtpGate;
    @Autowired private PasswordEncoder passwordEncoder;

    @Value("${otp.length:6}")
    private int otpLength = 6;

    @Value("${otp.expiry-minutes:5}")
    private int otpExpiryMinutes = 5;

    @Value("${otp.max-attempts:5}")
    private int otpMaxAttempts = 5;

    @Value("${otp.resend-wait-seconds:60}")
    private int otpResendWaitSeconds = 60;

    /** Mặc định TẮT ngoài môi trường demo-test cục bộ */
    @Value("${app.demo.otp.enabled:false}")
    private boolean demoOtpEnabled = false;

    /**
     * @param otpRecordId       ID bản ghi OTP đang hiệu lực (dùng để đối chiếu bộ đệm mã Demo trong phiên)
     * @param expiresInSeconds  số giây còn lại trước khi OTP hết hạn (UI đếm ngược đúng, không reset 5:00)
     * @param recordActive      bản ghi còn ở trạng thái SENT (chưa VERIFIED/FAILED/SUPERSEDED)
     */
    public record OtpSendResult(boolean demoMode, String demoOtpCode, String normalizedPhone, boolean alreadyActive,
                                long waitSeconds, Long otpRecordId, long expiresInSeconds, boolean recordActive,
                                boolean localTestMode) {
        public OtpSendResult(boolean demoMode, String demoOtpCode, String normalizedPhone, boolean alreadyActive, long waitSeconds) {
            this(demoMode, demoOtpCode, normalizedPhone, alreadyActive, waitSeconds, null, 0, false, false);
        }

        public OtpSendResult(boolean demoMode, String demoOtpCode, String normalizedPhone, boolean alreadyActive,
                             long waitSeconds, Long otpRecordId, long expiresInSeconds, boolean recordActive) {
            this(demoMode, demoOtpCode, normalizedPhone, alreadyActive, waitSeconds, otpRecordId, expiresInSeconds, recordActive, false);
        }
    }

    /** [DEMO-5C-0] Cờ demo chỉ có tác dụng trên máy trình diễn cô lập. */
    public boolean isDemoModeEnabled() {
        return demoOtpEnabled && environment.isIsolated();
    }

    /** [D-12] OTP thử nghiệm cục bộ trên máy cá nhân (loopback), độc lập với các cổng thanh toán. */
    public boolean isLocalTestOtpEnabled() {
        return localOtpGate != null && localOtpGate.isLocalOtpEnabled() && !isDemoModeEnabled();
    }

    /**
     * Chuẩn hóa số điện thoại Việt Nam: bỏ khoảng trắng, dấu ngoặc, dấu gạch; đổi +84/84 đầu sang 0.
     */
    public String normalizePhone(String rawPhone) {
        if (rawPhone == null) return "";
        String cleaned = rawPhone.replaceAll("[\\s\\-().]", "").trim();
        if (cleaned.startsWith("+84")) {
            cleaned = "0" + cleaned.substring(3);
        } else if (cleaned.startsWith("84") && cleaned.length() == 11) {
            cleaned = "0" + cleaned.substring(2);
        }
        return cleaned;
    }

    public boolean isValidVietnamPhone(String normalizedPhone) {
        return normalizedPhone != null && normalizedPhone.matches("^0\\d{9}$");
    }

    // ===== PUBLIC METHODS =====

    @Transactional
    public void sendOtp(String phone) {
        sendOtpForOrder(phone, null);
    }

    @Transactional
    public OtpSendResult sendOtpForOrder(String rawPhone, Long orderId) {
        return sendOtpForOrder(rawPhone, orderId, true);
    }

    /**
     * Tạo và gửi OTP một lần gắn chặt với (normalizedPhone, orderId).
     * Khi strictCooldown=false (tự động mở lại trang /otp/verify), nếu đã có OTP còn hạn trong cooldown thì
     * trả alreadyActive=true + waitSeconds thay vì lỗi 400 làm kẹt đồng hồ đếm ngược.
     */
    @Transactional
    public OtpSendResult sendOtpForOrder(String rawPhone, Long orderId, boolean strictCooldown) {
        String phone = normalizePhone(rawPhone);
        if (!isValidVietnamPhone(phone)) {
            throw new OtpValidationException("Số điện thoại người nhận không hợp lệ (cần đúng 10 chữ số bắt đầu bằng 0).");
        }

        smsService.requireAvailable(); // không gửi được thì không tạo mã, cũng không bảo khách "mã cũ còn hiệu lực"
        Optional<OtpVerification> existingOtp = (orderId != null)
                ? otpRepository.findLatestByPhoneAndOrderId(phone, orderId)
                : otpRepository.findLatestByPhone(phone);

        if (existingOtp.isPresent()) {
            OtpVerification existing = existingOtp.get();
            if (!existing.isExpired()) {
                LocalDateTime lastResend = existing.getLastResendAt();
                LocalDateTime now = LocalDateTime.now();
                if (lastResend != null && now.isBefore(lastResend.plusSeconds(otpResendWaitSeconds))) {
                    long secondsWait = Math.max(1, otpResendWaitSeconds - ChronoUnit.SECONDS.between(lastResend, now));
                    if (strictCooldown) {
                        throw new OtpValidationException("Vui lòng chờ " + secondsWait + " giây trước khi gửi lại OTP.");
                    }
                    long expiresIn = existing.getExpiryTime() != null
                            ? Math.max(0, ChronoUnit.SECONDS.between(now, existing.getExpiryTime())) : 0;
                    return new OtpSendResult(isDemoModeEnabled(), null, phone, true, secondsWait,
                            existing.getId(), expiresIn, "SENT".equals(existing.getStatus()), isLocalTestOtpEnabled());
                }
            }
        }

        // Vô hiệu hóa các mã SENT cũ của cùng (phone, orderId) để đảm bảo chỉ mã mới nhất có hiệu lực
        List<OtpVerification> oldActives = otpRepository.findActiveByPhoneAndOrderId(phone, orderId);
        for (OtpVerification old : oldActives) {
            old.setStatus("SUPERSEDED");
            otpRepository.save(old);
        }

        String otp = generateOtp();
        String otpHash = passwordEncoder.encode(otp);
        LocalDateTime expiryTime = LocalDateTime.now().plusMinutes(otpExpiryMinutes);

        OtpVerification otpRecord = new OtpVerification(phone, otpHash, expiryTime);
        otpRecord.setOrderId(orderId);
        otpRecord.setLastResendAt(LocalDateTime.now());
        otpRepository.save(otpRecord);

        smsService.sendOtpSms(phone, otp);
        boolean demo = isDemoModeEnabled();
        boolean localTest = isLocalTestOtpEnabled();
        logger.info("OTP generated for orderId={} | phone={} | demoMode={} | localOtpMode={}",
                orderId, SmsService.mask(phone), demo, localTest);

        return new OtpSendResult(demo, (demo || localTest) ? otp : null, phone, false, otpResendWaitSeconds,
                otpRecord.getId(), otpExpiryMinutes * 60L, true, localTest);
    }

    @Transactional(noRollbackFor = OtpValidationException.class)
    public boolean verifyOtp(String phone, String otpInput) {
        return verifyOtpForOrder(phone, null, otpInput);
    }

    /**
     * Xác thực OTP gắn với đúng (normalizedPhone, orderId).
     * QUAN TRỌNG: noRollbackFor = OtpValidationException.class đảm bảo attemptCount và trạng thái
     * FAILED/EXPIRED được COMMIT thật vào DB khi khách nhập sai mã (không bị rollback).
     */
    @Transactional(noRollbackFor = OtpValidationException.class)
    public boolean verifyOtpForOrder(String rawPhone, Long orderId, String otpInput) {
        String phone = normalizePhone(rawPhone);
        Optional<OtpVerification> optOtp = (orderId != null)
                ? otpRepository.findLatestByPhoneAndOrderId(phone, orderId)
                : otpRepository.findLatestByPhone(phone);

        if (optOtp.isEmpty()) {
            throw new OtpValidationException("OTP không tồn tại, đã được sử dụng hoặc không khớp đơn hàng. Vui lòng gửi lại OTP mới.");
        }

        OtpVerification otp = optOtp.get();

        if (otp.isVerified()) {
            throw new OtpValidationException("Mã OTP này đã được sử dụng (chỉ dùng một lần).");
        }

        if (otp.isExpired()) {
            otp.setStatus("EXPIRED");
            otpRepository.save(otp);
            throw new OtpValidationException("Mã OTP đã hết hạn. Vui lòng gửi lại OTP mới.");
        }

        if (otp.isMaxAttemptsReached(otpMaxAttempts)) {
            otp.setStatus("FAILED");
            otpRepository.save(otp);
            throw new OtpValidationException("Bạn đã nhập sai OTP quá " + otpMaxAttempts + " lần. Vui lòng gửi lại OTP mới.");
        }

        if (otpInput == null || !passwordEncoder.matches(otpInput.trim(), otp.getOtpHash())) {
            otp.incrementAttempt();
            int remainingAttempts = Math.max(0, otpMaxAttempts - otp.getAttemptCount());
            if (remainingAttempts == 0) {
                otp.setStatus("FAILED");
            }
            otpRepository.save(otp);

            if (remainingAttempts == 0) {
                throw new OtpValidationException("OTP không chính xác. Bạn đã hết số lần thử (" + otpMaxAttempts + " lần), vui lòng gửi lại OTP mới.");
            }
            throw new OtpValidationException("OTP không chính xác. Còn " + remainingAttempts + " lần thử.");
        }

        otp.setStatus("VERIFIED");
        otp.setVerifiedAt(LocalDateTime.now());
        otpRepository.save(otp);

        logger.info("OTP verified successfully for orderId={} | phone={}", orderId, SmsService.mask(phone));
        return true;
    }

    public boolean isOtpVerified(String rawPhone) {
        String phone = normalizePhone(rawPhone);
        Optional<OtpVerification> otp = otpRepository.findLatestVerifiedByPhone(phone);
        if (otp.isEmpty()) {
            return false;
        }
        LocalDateTime verifiedTime = otp.get().getVerifiedAt();
        if (verifiedTime == null) {
            return false;
        }
        return LocalDateTime.now().isBefore(verifiedTime.plusMinutes(otpExpiryMinutes));
    }

    @Transactional
    public void cleanupExpiredOtps() {
        var expiredOtps = otpRepository.findExpiredOtps(LocalDateTime.now());
        if (!expiredOtps.isEmpty()) {
            otpRepository.deleteAll(expiredOtps);
            logger.info("Cleaned up {} expired OTPs", expiredOtps.size());
        }
    }

    private String generateOtp() {
        int bound = (int) Math.pow(10, otpLength);
        int otp = SECURE_RANDOM.nextInt(bound);
        return String.format("%0" + otpLength + "d", otp);
    }
}
