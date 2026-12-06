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
                                     Principal principal) {
        return handleSendOrResend(phone, orderId, principal, false);
    }

    /**
     * API: Gửi lại OTP (POST /otp/resend?orderId=1&phone=...)
     */
    @PostMapping("/resend")
    @ResponseBody
    public ResponseEntity<?> resendOtp(@RequestParam(required = false) String phone,
                                       @RequestParam(required = false) Long orderId,
                                       Principal principal) {
        return handleSendOrResend(phone, orderId, principal, true);
    }

    private ResponseEntity<?> handleSendOrResend(String phoneParam, Long orderId, Principal principal, boolean isResend) {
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
            body.put("alreadyActive", sendResult.alreadyActive());
            body.put("waitSeconds", sendResult.waitSeconds());
            if (sendResult.alreadyActive()) {
                body.put("message", "Mã OTP trước đó vẫn còn hiệu lực. Vui lòng nhập mã đã nhận hoặc chờ "
                        + sendResult.waitSeconds() + " giây để gửi lại mã mới.");
            } else if (sendResult.demoMode()) {
                body.put("demoOtpCode", sendResult.demoOtpCode());
                body.put("message", (isResend ? "Đã tạo lại mã OTP (CHẾ ĐỘ DEMO – KHÔNG GỬI SMS THẬT)." : "Đã tạo mã OTP (CHẾ ĐỘ DEMO – KHÔNG GỬI SMS THẬT)."));
            } else {
                body.put("message", isResend ? "OTP mới đã được gửi đến số điện thoại người nhận." : "OTP đã gửi đến số điện thoại người nhận.");
            }
            return ResponseEntity.ok(body);

        } catch (OtpValidationException e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500)
                    .body(Map.of("success", false, "message", "Lỗi gửi OTP: " + e.getMessage()));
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
                                       Principal principal) {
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

            order.setOtpVerified(true);

            String redirectUrl = "/orders/" + orderId;
            if (order.getPayment() != null) {
                if (order.getPayment().getMethod() == PaymentMethod.SEPAY
                        || order.getPayment().getMethod() == PaymentMethod.QR_CODE) {
                    redirectUrl = "/checkout/sepay?orderId=" + orderId;
                } else if (order.getPayment().getMethod() == PaymentMethod.COD) {
                    order.setOrderStatus(OrderStatus.CHO_XAC_NHAN);
                    redirectUrl = "/orders/success?orderId=" + orderId;
                }
            }
            orderService.saveOrder(order);

            return ResponseEntity.ok(Map.of(
                    "success", true,
                    "message", "OTP xác thực thành công",
                    "redirectUrl", redirectUrl
            ));

        } catch (OtpValidationException e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("success", false, "message", e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(500)
                    .body(Map.of("success", false, "message", "Lỗi: " + e.getMessage()));
        }
    }
}
