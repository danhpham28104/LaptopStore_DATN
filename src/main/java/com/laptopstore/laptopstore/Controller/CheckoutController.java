package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.enums.PaymentMethod; //  THÊM PaymentMethod
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@Controller
@RequestMapping("/checkout")
public class CheckoutController {

    @Autowired private CartService cartService;
    @Autowired private OrderService orderService;
    @Autowired private ProductService productService;
    @Autowired private UserRepository userRepository;
    @Autowired private AddressService addressService;
    @Autowired private PaymentService paymentService;
    @Autowired private com.laptopstore.laptopstore.Service.AnalyticsEventService analyticsEventService;

    /**  Trang checkout chính — thanh toán toàn giỏ hàng */
    @GetMapping
    public String showCheckout(Model model, HttpServletRequest request, Principal principal) {
        if (principal == null) return "redirect:/login";

        CsrfToken csrfToken = (CsrfToken) request.getAttribute("_csrf");
        model.addAttribute("_csrf", csrfToken);

        String username = principal.getName();
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy user"));

        Cart cart = cartService.getOrCreateCart(user);

        Address defaultAddress = addressService.getDefaultAddress(user.getId());

        model.addAttribute("addresses", addressService.getAddressesByUser(user.getId()));
        model.addAttribute("defaultAddress", addressService.getDefaultAddress(user.getId()));

        model.addAttribute("user", user);
        model.addAttribute("cart", cart);
        model.addAttribute("pageTitle", "Thanh toán – LaptopStore");

        // 🔹 Track BEGIN_CHECKOUT
        analyticsEventService.trackBeginCheckout(
                com.laptopstore.laptopstore.Service.AnalyticsEventService.extractSessionId(request),
                user.getId(),
                com.laptopstore.laptopstore.Service.AnalyticsEventService.extractClientIp(request)
        );

        return "checkout";
    }

    /**  Trang checkout nhanh (Mua ngay) */
    @GetMapping("/buy-now")
    public String buyNow(@RequestParam Long productId,
                         @RequestParam(required = false) Long variantId,
                         @RequestParam(defaultValue = "1") int quantity,
                         Model model,
                         HttpServletRequest request,
                         Principal principal) {

        //  Chưa đăng nhập
        if (principal == null) return "redirect:/login";

        // CSRF
        CsrfToken csrfToken = (CsrfToken) request.getAttribute("_csrf");
        if (csrfToken != null) model.addAttribute("_csrf", csrfToken);

        // Lấy user
        User user = userRepository.findByUsername(principal.getName())
                .orElseThrow(() -> new RuntimeException("Không tìm thấy người dùng"));

        // Lấy sản phẩm
        Product product = productService.getProductById(productId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy sản phẩm ID = " + productId));

        // Lấy biến thể nếu có chọn
        ProductVariant selectedVariant = null;
        if (variantId != null) {
            selectedVariant = product.getVariants()
                    .stream()
                    .filter(v -> v.getId().equals(variantId))
                    .findFirst()
                    .orElse(null);
        }

        // Lấy danh sách địa chỉ
        model.addAttribute("addresses", addressService.getAddressesByUser(user.getId()));
        model.addAttribute("defaultAddress", addressService.getDefaultAddress(user.getId()));

        // Gửi dữ liệu xuống view
        model.addAttribute("user", user);
        model.addAttribute("finalPrice", product.getFinalPrice());
        model.addAttribute("product", product);
        model.addAttribute("quantity", quantity);
        model.addAttribute("variantId", variantId);
        model.addAttribute("selectedVariant", selectedVariant); //  để hiển thị trong tóm tắt đơn hàng
        model.addAttribute("variants", product.getVariants());
        model.addAttribute("brand", product.getBrand());
        model.addAttribute("pageTitle", "Mua ngay – " + product.getName());

        return "checkout_buynow";
    }

    @PostMapping("/place")
    public String placeOrder(@RequestParam(required = false) Long variantId,
                             @RequestParam Long addressId,
                             @RequestParam PaymentMethod paymentMethod,
                             @RequestParam(required = false) String voucherCode,
                             @RequestParam(required = false) Long productId,
                             @RequestParam(required = false, defaultValue = "1") int quantity,
                             Principal principal,
                             HttpServletRequest request) {

        if (principal == null) return "redirect:/login";

        String username = principal.getName();
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy user"));

        // lấy address và kiểm tra quyền sở hữu (chống IDOR)
        Address address = addressService.getById(addressId);
        if (address == null || address.getUser() == null || !address.getUser().getId().equals(user.getId())) {
            throw new IllegalArgumentException("Địa chỉ giao hàng không hợp lệ hoặc không thuộc tài khoản của bạn!");
        }

        String fullAddress = String.join(", ",
                address.getAddressLine(),
                address.getWard(),
                address.getDistrict(),
                address.getCity()
        );
        String receiverName = address.getFullName();
        String receiverPhone = address.getPhone();

        Order order;
        // Mua ngay
        if (productId != null) {
            Product product = productService.getProductById(productId)
                    .orElseThrow(() -> new RuntimeException("Không tìm thấy sản phẩm"));

            ProductVariant variant = null;
            if (variantId != null) {
                variant = product.getVariants()
                        .stream()
                        .filter(v -> v.getId().equals(variantId))
                        .findFirst()
                        .orElse(null);
            }

            order = orderService.createOrderInstant(user, product, variant, quantity,
                    receiverName, fullAddress, receiverPhone, paymentMethod, voucherCode);
        }
        // Giỏ hàng
        else {
            order = orderService.createOrderFromCart(user,
                    receiverName, fullAddress, receiverPhone, paymentMethod, voucherCode);
        }

        // 🔹 Track ORDER_CREATED event
        String sessionId = com.laptopstore.laptopstore.Service.AnalyticsEventService.extractSessionId(request);
        analyticsEventService.trackOrderCreated(sessionId, user.getId(), order.getId(),
                com.laptopstore.laptopstore.Service.AnalyticsEventService.extractClientIp(request));

        if (voucherCode != null && !voucherCode.isBlank()) {
            boolean applied = order.getVoucher() != null;
            analyticsEventService.trackApplyVoucher(sessionId, user.getId(), voucherCode, applied);
        }

        // 🔹 ĐÃ TẠO ORDER, NHƯNG CHƯA HOÀN THÀNH
        // Bước tiếp theo: OTP Verification
        return "redirect:/otp/verify?orderId=" + order.getId();
    }


    @GetMapping("/sepay")
    public String sepayPayment(@RequestParam Long orderId, Model model, Principal principal) {
        if (principal == null) return "redirect:/login";

        Order order = orderService.getOrderById(orderId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn hàng"));

        // 🛡️ BẢO MẬT: Kiểm tra quyền sở hữu đơn hàng
        if (order.getUser() == null || !order.getUser().getUsername().equals(principal.getName())) {
            return "redirect:/orders?error=unauthorized";
        }

        // 🔹 Kiểm tra OTP đã xác thực hay chưa
        if (!order.getOtpVerified()) {
            return "redirect:/otp/verify?orderId=" + orderId;
        }

        // 🔹 Tạo QR code thanh toán
        String orderCode = order.getOrderCode();
        String qrUrl = paymentService.generatePaymentQR(
                order.getTotalAmount().longValue(),
                orderCode
        );

        // 🔹 Lưu QR code vào Payment
        if (order.getPayment() != null) {
            order.getPayment().setQrCodeUrl(qrUrl);
            order.getPayment().setQrCodeData(paymentService.generateQrData(
                    order.getTotalAmount().longValue(),
                    orderCode
            ));
            // Set payment deadline (15 phút)
            order.setPaymentDeadline(java.time.LocalDateTime.now().plusMinutes(15));
            orderService.saveOrder(order);
        }

        model.addAttribute("order", order);
        model.addAttribute("qrUrl", qrUrl);
        model.addAttribute("pageTitle", "Thanh toán SePay – " + orderCode);

        return "payment_sepay";
    }






}
