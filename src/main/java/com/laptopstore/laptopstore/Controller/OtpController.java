package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.OtpService;
import com.laptopstore.laptopstore.Service.OtpValidationException;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.User;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpSession;
import org.springframework.web.util.WebUtils;

import java.io.Serializable;
import java.security.Principal;
import java.util.HashMap;
import java.util.Map;

/**
 * OTP Controller - Xác thực OTP gắn với đúng đơn hàng và số điện thoại người nhận trong đơn.
 */
@Controller
@RequestMapping("/otp")
public class OtpController {

    @Autowired private OtpService otpService;
    @Autowired private OrderService orderService;
    @Autowired private UserRepository userRepository;

    // ─── [DEMO-3 / D-12] Bộ đệm mã OTP trên màn hình trong HttpSession ─────────────
    // CHỈ dùng khi demoOtpEnabled (môi trường cô lập) hoặc localOtpEnabled (D-12 trên loopback).
    // Mã chỉ nằm trong bộ nhớ HttpSession của chính chủ đơn, gắn với ID bản ghi OTP và thời điểm hết hạn;
    // KHÔNG ghi plaintext vào database, log hay URL.
    static final String DEMO_OTP_SESSION_ATTR = "DEMO_OTP_CODE_CACHE";
    static final String LOCAL_OTP_SESSION_ATTR = "LOCAL_OTP_CODE_CACHE";

    record DemoOtpEntry(Long otpRecordId, String code, long expiresAtEpochMs) implements Serializable {}

    @SuppressWarnings("unchecked")
    private Map<Long, DemoOtpEntry> otpCache(HttpSession session, String attr) {
        Object o = session.getAttribute(attr);
        if (o instanceof Map<?, ?> m) return (Map<Long, DemoOtpEntry>) m;
        Map<Long, DemoOtpEntry> m = new HashMap<>();
        session.setAttribute(attr, m);
        return m;
    }

    private void rememberOnScreenOtp(HttpSession session, String attr, Long orderId, OtpService.OtpSendResult r) {
        boolean modeActive = DEMO_OTP_SESSION_ATTR.equals(attr)
                ? (otpService.isDemoModeEnabled() && r.demoMode())
                : (otpService.isLocalTestOtpEnabled() && r.localTestMode());
        if (session == null || orderId == null || !modeActive
                || r.demoOtpCode() == null || r.otpRecordId() == null) return;
        synchronized (WebUtils.getSessionMutex(session)) {
            Map<Long, DemoOtpEntry> cache = otpCache(session, attr);
            cache.put(orderId, new DemoOtpEntry(r.otpRecordId(), r.demoOtpCode(),
                    System.currentTimeMillis() + r.expiresInSeconds() * 1000L));
            session.setAttribute(attr, cache);
        }
    }

    private String restoreOnScreenOtp(HttpSession session, String attr, Long orderId, OtpService.OtpSendResult r) {
        boolean modeActive = DEMO_OTP_SESSION_ATTR.equals(attr)
                ? (otpService.isDemoModeEnabled() && r.demoMode())
                : (otpService.isLocalTestOtpEnabled() && r.localTestMode());
        if (session == null || orderId == null || !modeActive
                || !r.recordActive() || r.otpRecordId() == null || r.expiresInSeconds() <= 0) return null;
        synchronized (WebUtils.getSessionMutex(session)) {
            DemoOtpEntry e = otpCache(session, attr).get(orderId);
            if (e == null || !e.otpRecordId().equals(r.otpRecordId()) || System.currentTimeMillis() >= e.expiresAtEpochMs()) {
                return null;
            }
            return e.code();
        }
    }

    private void forgetDemoOtp(HttpSession session, Long orderId) {
        if (session == null || orderId == null) return;
        synchronized (WebUtils.getSessionMutex(session)) {
            for (String attr : new String[]{DEMO_OTP_SESSION_ATTR, LOCAL_OTP_SESSION_ATTR}) {
                Object o = session.getAttribute(attr);
                if (o instanceof Map<?, ?> m) {
                    m.remove(orderId);
                    session.setAttribute(attr, m);
                }
            }
        }
    }

    /**
     * Ưu tiên dùng số điện thoại người nhận trong đơn hàng (fallback sang user.phone nếu trống).
     */
    private String resolveOrderPhone(Order order, User user) {
        String receiverPhone = order != null ? otpService.normalizePhone(order.getReceiverPhone()) : "";
        if (otpService.isValidVietnamPhone(receiverPhone)) {
            return receiverPhone;
        }
        String userPhone = user != null ? otpService.normalizePhone(user.getPhone()) : "";
        return userPhone;
    }

    /** Trang nhập OTP */
    @GetMapping("/verify")
    public String showOtpPage(@RequestParam(required = false) Long orderId,
                              Model model,
                              Principal principal) {
        if (principal == null) return "redirect:/login";
        if (orderId == null) return "redirect:/";

        Order order = orderService.getOrderById(orderId).orElse(null);
        if (order == null || order.getUser() == null || !order.getUser().getUsername().equals(principal.getName())) {
            return "redirect:/orders";
        }

        // Nếu đơn đã hủy, chuyển về chi tiết đơn
        if (order.getOrderStatus() == OrderStatus.DA_HUY) {
            return "redirect:/orders/" + orderId;
        }

        // Nếu đơn đã xác thực OTP rồi -> chuyển tiếp đúng đích
        if (Boolean.TRUE.equals(order.getOtpVerified())) {
            if (order.getPayment() != null && (order.getPayment().getMethod() == PaymentMethod.SEPAY
                    || order.getPayment().getMethod() == PaymentMethod.QR_CODE)) {
                return "redirect:/checkout/sepay?orderId=" + orderId;
            }
            return "redirect:/orders/success?orderId=" + orderId;
        }

        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        String phone = resolveOrderPhone(order, user);

        model.addAttribute("order", order);
        model.addAttribute("phone", phone);
        model.addAttribute("orderId", orderId);
        model.addAttribute("demoOtpEnabled", otpService.isDemoModeEnabled());
        model.addAttribute("localOtpEnabled", otpService.isLocalTestOtpEnabled());
        model.addAttribute("pageTitle", "Xác thực OTP – LaptopStore");

        return "otp_verification";
    }

    /**
     * API: Gửi OTP gắn với đơn hàng (POST /otp/send?orderId=1&phone=...)
     */
    @PostMapping("/send")
    @ResponseBody
    public ResponseEntity<?> sendOtp(@RequestParam(required = false) String phone,
                                     @RequestParam(required = false) Long orderId,
                                     Principal principal,
                                     HttpSession session) {
        return handleSendOrResend(phone, orderId, principal, false, session);
    }

    /**
     * API: Gửi lại OTP (POST /otp/resend?orderId=1&phone=...)
     */
    @PostMapping("/resend")
    @ResponseBody
    public ResponseEntity<?> resendOtp(@RequestParam(required = false) String phone,
                                       @RequestParam(required = false) Long orderId,
                                       Principal principal,
                                       HttpSession session) {
        return handleSendOrResend(phone, orderId, principal, true, session);
    }

    private ResponseEntity<?> handleSendOrResend(String phoneParam, Long orderId, Principal principal, boolean isResend,
                                                 HttpSession session) {
        try {
            if (principal == null) {
                return ResponseEntity.status(401)
                        .body(Map.of("success", false, "message", "Chưa đăng nhập"));
            }

            String targetPhone = otpService.normalizePhone(phoneParam);
            if (orderId != null) {
                Order order = orderService.getOrderById(orderId).orElse(null);
                if (order == null || order.getUser() == null || !order.getUser().getUsername().equals(principal.getName())) {
                    return ResponseEntity.status(403)
                            .body(Map.of("success", false, "message", "Bạn không có quyền gửi OTP cho đơn hàng này"));
                }
                if (Boolean.TRUE.equals(order.getOtpVerified())) {
                    return ResponseEntity.badRequest()
                            .body(Map.of("success", false, "message", "Đơn hàng này đã hoàn tất xác thực OTP."));
                }
                User user = userRepository.findByUsername(principal.getName()).orElse(null);
                // Luôn ưu tiên SĐT người nhận từ đơn hàng ở Backend (không để client giả mạo SĐT khác)
                String orderPhone = resolveOrderPhone(order, user);
                if (!orderPhone.isBlank()) {
                    targetPhone = orderPhone;
                }
            }

            if (!otpService.isValidVietnamPhone(targetPhone)) {
                return ResponseEntity.badRequest()
                        .body(Map.of("success", false, "message", "Số điện thoại người nhận không hợp lệ (cần 10 chữ số bắt đầu bằng 0)."));
            }

            OtpService.OtpSendResult sendResult = otpService.sendOtpForOrder(targetPhone, orderId, isResend);

            Map<String, Object> body = new HashMap<>();
            body.put("success", true);
            body.put("phone", sendResult.normalizedPhone());
            body.put("demoMode", sendResult.demoMode());
            body.put("localOtpMode", sendResult.localTestMode());
            body.put("alreadyActive", sendResult.alreadyActive());
            body.put("waitSeconds", sendResult.waitSeconds());
            body.put("expiresInSeconds", sendResult.expiresInSeconds());
            if (sendResult.alreadyActive()) {
                if (sendResult.demoMode()) {
                    String restored = restoreOnScreenOtp(session, DEMO_OTP_SESSION_ATTR, orderId, sendResult);
                    if (restored != null) {
                        body.put("demoOtpCode", restored);
                        body.put("demoOtpRestored", true);
                    }
                } else if (sendResult.localTestMode()) {
                    String restored = restoreOnScreenOtp(session, LOCAL_OTP_SESSION_ATTR, orderId, sendResult);
                    if (restored != null) {
                        body.put("localOtpCode", restored);
                        body.put("localOtpRestored", true);
                    }
                }
                body.put("message", "Mã OTP trước đó vẫn còn hiệu lực. Vui lòng nhập mã đã nhận hoặc chờ "
                        + sendResult.waitSeconds() + " giây để gửi lại mã mới.");
            } else if (sendResult.demoMode()) {
                rememberOnScreenOtp(session, DEMO_OTP_SESSION_ATTR, orderId, sendResult);
                body.put("demoOtpCode", sendResult.demoOtpCode());
                body.put("message", (isResend ? "Đã tạo lại mã OTP (CHẾ ĐỘ DEMO – KHÔNG GỬI SMS THẬT)." : "Đã tạo mã OTP (CHẾ ĐỘ DEMO – KHÔNG GỬI SMS THẬT)."));
            } else if (sendResult.localTestMode()) {
                rememberOnScreenOtp(session, LOCAL_OTP_SESSION_ATTR, orderId, sendResult);
                body.put("localOtpCode", sendResult.demoOtpCode());
                body.put("message", (isResend
                        ? "Đã tạo lại mã OTP thử nghiệm cục bộ (KHÔNG gửi SMS thật)."
                        : "Đã tạo mã OTP thử nghiệm cục bộ (KHÔNG gửi SMS thật)."));
            } else {
                body.put("message", isResend ? "OTP mới đã được gửi đến số điện thoại người nhận." : "OTP đã gửi đến số điện thoại người nhận.");
            }
            return ResponseEntity.ok(body);

        } catch (OtpValidationException e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "message", e.getMessage()));
        } catch (com.laptopstore.laptopstore.Service.SmsService.SmsUnavailableException e) {
            return ResponseEntity.status(503)
                    .body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500)
                    .body(Map.of("success", false, "message", "Không gửi được OTP. Vui lòng thử lại sau."));
        }
    }

    /**
     * API: Xác thực OTP gắn với đúng đơn hàng & SĐT người nhận
     */
    @PostMapping("/verify")
    @ResponseBody
    public ResponseEntity<?> verifyOtp(@RequestParam(required = false) String phone,
                                       @RequestParam String code,
                                       @RequestParam Long orderId,
                                       Principal principal,
                                       HttpSession session) {
        try {
            if (principal == null) {
                return ResponseEntity.status(401)
                        .body(Map.of("success", false, "message", "Chưa đăng nhập"));
            }

            if (code == null || !code.trim().matches("^\\d{6}$")) {
                return ResponseEntity.badRequest()
                        .body(Map.of("success", false, "message", "Mã OTP phải gồm đúng 6 chữ số."));
            }

            Order order = orderService.getOrderById(orderId).orElse(null);
            if (order == null || order.getUser() == null || !order.getUser().getUsername().equals(principal.getName())) {
                return ResponseEntity.status(403)
                        .body(Map.of("success", false, "message", "Bạn không có quyền thực hiện trên đơn hàng này"));
            }

            if (order.getOrderStatus() == OrderStatus.DA_HUY) {
                return ResponseEntity.badRequest()
                        .body(Map.of("success", false, "message", "Đơn hàng đã bị hủy, không thể xác thực OTP."));
            }

            if (Boolean.TRUE.equals(order.getOtpVerified())) {
                return ResponseEntity.badRequest()
                        .body(Map.of("success", false, "message", "Đơn hàng này đã xác thực OTP trước đó."));
            }

            User user = userRepository.findByUsername(principal.getName()).orElse(null);
            String targetPhone = resolveOrderPhone(order, user);
            if (targetPhone.isBlank()) {
                targetPhone = otpService.normalizePhone(phone);
            }

            // Xác thực OTP gắn chặt (targetPhone, orderId) — dùng 1 lần, commit bộ đếm sai nếu lỗi
            otpService.verifyOtpForOrder(targetPhone, orderId, code.trim());
            forgetDemoOtp(session, orderId);

            order = orderService.markOtpVerified(orderId);

            String redirectUrl = "/orders/" + orderId;
            if (order.getPayment() != null) {
                if (order.getPayment().getMethod() == PaymentMethod.SEPAY
                        || order.getPayment().getMethod() == PaymentMethod.QR_CODE) {
                    redirectUrl = "/checkout/sepay?orderId=" + orderId;
                } else if (order.getPayment().getMethod() == PaymentMethod.COD) {
                    redirectUrl = "/orders/success?orderId=" + orderId;
                }
            }

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "OTP xác thực thành công",
                    "redirectUrl", redirectUrl
            ));

        } catch (org.springframework.dao.ConcurrencyFailureException busy) {
            return ResponseEntity.status(503)
                    .body(Map.of("success", false, "message", "Đơn hàng đang được xử lý nên chưa xác thực được. Vui lòng gửi lại mã OTP mới và thử lại."));
        } catch (OtpValidationException | IllegalStateException e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500)
                    .body(Map.of("success", false, "message", "Không xác thực được OTP. Vui lòng thử lại."));
        }
    }
}
