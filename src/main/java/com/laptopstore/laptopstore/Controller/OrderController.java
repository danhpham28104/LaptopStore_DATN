package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.OrderStatusHistoryRepository;
import com.laptopstore.laptopstore.Service.CartService;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.ProductService;
import com.laptopstore.laptopstore.Service.UserService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.security.Principal;
import java.util.ArrayList;
import java.util.List;

/**
 * Controller quản lý Đơn hàng người dùng – tích hợp Checkout
 */
@Controller
@RequestMapping("/orders")
public class OrderController {

    @Autowired private com.laptopstore.laptopstore.Service.OnlinePaymentGate onlinePaymentGate;
    @Autowired
    private OrderService orderService;
    @Autowired
    private com.laptopstore.laptopstore.Service.ReturnRequestService returnRequestService;
    @Autowired
    private UserService userService;
    @Autowired
    private CartService cartService;
    @Autowired
    private ProductService productService;
    @Autowired
    private OrderStatusHistoryRepository orderStatusHistoryRepository;
    @Autowired
    private OrderRepository orderRepository;


    /** 🔹 Danh sách đơn hàng của người dùng */
    @GetMapping
    public String listOrders(
            @RequestParam(required = false) String status,
            Principal principal,
            Model model) {
        if (principal == null) return "redirect:/login";

        OrderStatus filterStatus = null;
        if (status != null && !status.isBlank()) {
            try {
                filterStatus = OrderStatus.fromStringStrict(status);
            } catch (Exception ignored) {}
        }

        List<Order> orders;
        if (filterStatus == null) {
            orders = orderRepository.findByUser_UsernameOrderByCreatedAtDesc(principal.getName());
        } else if (filterStatus == OrderStatus.CHO_XAC_NHAN) {
            orders = orderRepository.findByUser_UsernameAndOrderStatusInOrderByCreatedAtDesc(
                    principal.getName(),
                    List.of(OrderStatus.CHO_XAC_NHAN, OrderStatus.DA_XAC_NHAN, OrderStatus.CHUAN_BI_HANG)
            );
        } else if (filterStatus == OrderStatus.DA_HUY) {
            orders = orderRepository.findByUser_UsernameAndOrderStatusInOrderByCreatedAtDesc(
                    principal.getName(),
                    OrderStatus.CANCELLED_STATUSES
            );
        } else {
            orders = orderRepository.findByUser_UsernameAndOrderStatusOrderByCreatedAtDesc(
                    principal.getName(),
                    filterStatus
            );
        }

        model.addAttribute("orders", orders);
        model.addAttribute("currentStatus", status);
        model.addAttribute("pageTitle", "Đơn hàng của bạn – LaptopStore");
        return "orders"; // ↔ templates/orders.html
    }

    /** 🔹 Chi tiết một đơn hàng */
    @GetMapping("/{id}")
    public String orderDetail(@PathVariable Long id, Principal principal, Model model) {
        if (principal == null) return "redirect:/login";

        Order order = orderService.getOrderById(id)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy đơn hàng"));

        // 🛡️ BẢO MẬT: Kiểm tra quyền sở hữu đơn hàng
        if (order.getUser() == null || !order.getUser().getUsername().equals(principal.getName())) {
            return "redirect:/orders?error=unauthorized";
        }

        model.addAttribute("order", order);

        List<OrderStatusHistory> histories = orderStatusHistoryRepository
                .findByOrderIdOrderByChangedAtAsc(order.getId());
        model.addAttribute("statusHistories", histories);

        // [DEMO-5C-1 / C1-04] Chuẩn hóa ghi chú hiển thị cho khách (loại bỏ mã kỹ thuật TXN=... mà không sửa dữ liệu DB/Admin)
        java.util.Map<Long, String> customerHistoryNotes = new java.util.HashMap<>();
        if (histories != null) {
            for (OrderStatusHistory h : histories) {
                if (h != null && h.getId() != null) {
                    customerHistoryNotes.put(h.getId(), sanitizeNoteForCustomer(h.getNote()));
                }
            }
        }
        model.addAttribute("customerHistoryNotes", customerHistoryNotes);

        // Thêm thông tin thanh toán nếu có
        if (order.getPayment() != null) {
            model.addAttribute("payment", order.getPayment());
            model.addAttribute("customerReconciliationNote",
                    sanitizeNoteForCustomer(order.getPayment().getReconciliationNote()));
        }

        model.addAttribute("paymentView", onlinePaymentGate.view(order));

        model.addAttribute("isEligibleForReturn", orderService.isOrderEligibleForReturn(order));
        model.addAttribute("returnWindowDays", orderService.getReturnWindowDays());

        model.addAttribute("pageTitle", "Chi tiết đơn hàng #" + id);
        return "order_detail"; // ↔ templates/order_detail.html
    }

    /** [DEMO-5C-1 / C1-04] Che/thay mã kỹ thuật nội bộ (TXN=..., trạng thái thô) thành câu chữ thân thiện cho khách. */
    static String sanitizeNoteForCustomer(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cleaned = raw
                .replaceAll("\\s*\\(TXN=[^)]*\\)", "")
                .replaceAll("(?i)\\bTXN=[^\\s,;)]+", "mã giao dịch ngân hàng")
                .replaceAll("\\s*\\(mã\\s+[A-Za-z0-9_-]+\\)", "")
                .replaceAll("\\bWebhook\\b", "hệ thống thanh toán")
                .replaceAll("\\bSEPAY\\b", "chuyển khoản SePay")
                .replaceAll("\\bQR_CODE\\b", "chuyển khoản QR")
                .replaceAll("\\bREFUND_PENDING\\b", "chờ hoàn tiền")
                .replaceAll("\\bREFUNDED\\b", "đã hoàn tiền")
                .replaceAll("\\bPENDING\\b", "chờ thanh toán")
                .replaceAll("\\bFAILED\\b", "thất bại")
                .replaceAll("\\bPAID\\b", "đã thanh toán")
                .replaceAll("\\s{2,}", " ")
                .trim();
        return cleaned.isEmpty() ? null : cleaned;
    }

    /** 🔹 Hủy đơn hàng */
    @PostMapping("/cancel/{id}")
    public String cancelOrder(@PathVariable Long id, Principal principal) {
        if (principal == null) return "redirect:/login";

        Order order = orderService.getOrderById(id)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy đơn hàng"));

        // 🛡️ BẢO MẬT: Kiểm tra quyền sở hữu đơn hàng
        if (order.getUser() == null || !order.getUser().getUsername().equals(principal.getName())) {
            return "redirect:/orders?error=unauthorized";
        }

        try {
            orderService.cancelOrderByCustomer(id, principal.getName());
        } catch (IllegalStateException | SecurityException | org.springframework.dao.DataAccessException
                 | org.springframework.transaction.TransactionException e) {
            return "redirect:/orders/" + id + "?cancelError=" + java.net.URLEncoder.encode(com.laptopstore.laptopstore.Service.UserMessages.of(e), java.nio.charset.StandardCharsets.UTF_8);
        }
        return "redirect:/orders?cancelSuccess=true";
    }

    /** 🔹 Yêu cầu hoàn trả đơn hàng */
    @PostMapping("/return/{id}")
    public String requestReturnOrder(@PathVariable Long id,
                                     @RequestParam(required = false) String reason,
                                     Principal principal,
                                     org.springframework.web.servlet.mvc.support.RedirectAttributes redirectAttributes) {
        if (principal == null) return "redirect:/login";

        Order order = orderService.getOrderById(id)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy đơn hàng"));

        // 🛡️ BẢO MẬT: Kiểm tra quyền sở hữu đơn hàng
        if (order.getUser() == null || !order.getUser().getUsername().equals(principal.getName())) {
            return "redirect:/orders?error=unauthorized";
        }

        try {
            // [DEMO-4A] Luôn tạo ReturnRequest để Admin thấy & xử lý ở /admin/returns (trước đây chỉ đổi trạng thái đơn)
            returnRequestService.createReturnRequest(id, order.getUser().getId(),
                    (reason != null && !reason.isBlank()) ? reason : "Khách hàng yêu cầu hoàn trả đơn hàng.");
            redirectAttributes.addFlashAttribute("successMessage", "Đã gửi yêu cầu hoàn trả. Cửa hàng sẽ phản hồi sớm nhất!");
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("errorMessage", com.laptopstore.laptopstore.Service.UserMessages.of(e));
        }

        return "redirect:/orders/" + id;
    }

    /** 🔹 Mua lại đơn hàng cũ */
    @PostMapping("/{id}/reorder")
    public String reorder(@PathVariable Long id, Principal principal,
                          RedirectAttributes redirectAttributes) {
        if (principal == null) return "redirect:/login";

        // 1. Lấy đơn hàng + kiểm tra ownership
        Order order = orderService.getOrderById(id)
                .orElseThrow(() -> new RuntimeException("Order not found"));

        if (order.getUser() == null || !order.getUser().getUsername().equals(principal.getName())) {
            return "redirect:/orders";
        }

        // 2. Lấy cart của user
        User user = userService.getUserByUsername(principal.getName())
                .orElseThrow(() -> new RuntimeException("User not found"));
        Cart cart = cartService.getOrCreateCart(user);

        int addedCount = 0;
        List<String> outOfStockItems = new ArrayList<>();

        // 3. Loop qua OrderItems, thêm vào cart
        if (order.getOrderItems() != null) {
            for (OrderItem item : order.getOrderItems()) {
                Product p = item.getProduct();
                ProductVariant v = item.getVariant();

                String pName = (p != null && p.getName() != null) ? p.getName() : "Sản phẩm";

                // Check product còn tồn tại và không bị xóa
                if (p == null || p.isDeleted()) {
                    outOfStockItems.add(pName + " (không còn bán)");
                    continue;
                }

                int available = (v != null) ? (v.getStock() != null ? v.getStock() : 0) : (p.getStock() != null ? p.getStock() : 0);
                if (available <= 0) {
                    outOfStockItems.add(pName + " (hết hàng)");
                    continue;
                }

                int qty = Math.min(item.getQuantity(), available);
                cartService.addToCart(cart, p, v, qty);
                addedCount++;
            }
        }

        // 4. Flash message
        if (addedCount > 0) {
            redirectAttributes.addFlashAttribute("success",
                    addedCount + " sản phẩm đã được thêm vào giỏ hàng");
            redirectAttributes.addFlashAttribute("successMessage",
                    addedCount + " sản phẩm đã được thêm vào giỏ hàng");
        }
        if (!outOfStockItems.isEmpty()) {
            redirectAttributes.addFlashAttribute("warning",
                    "Một số sản phẩm không thể thêm: " + String.join(", ", outOfStockItems));
            redirectAttributes.addFlashAttribute("errorMessage",
                    "Một số sản phẩm không thể thêm: " + String.join(", ", outOfStockItems));
        }

        return "redirect:/cart";
    }

    /** 🔹 Trang xác nhận thành công */
    @GetMapping("/success")
    public String orderSuccess(@RequestParam(required = false) Long orderId, Principal principal, Model model) {
        model.addAttribute("pageTitle", "Đặt hàng thành công – LaptopStore");

        if (orderId != null && principal != null) {
            Order order = orderService.findById(orderId).orElse(null);

            if (order != null && order.getUser() != null && order.getUser().getUsername().equals(principal.getName())) {
                // Không hiển thị xác nhận hoàn tất đặt hàng khi khách chưa xác thực OTP
                if (!Boolean.TRUE.equals(order.getOtpVerified())) {
                    return "redirect:/otp/verify?orderId=" + orderId;
                }
                model.addAttribute("order", order);

                // Gợi ý SP cùng brand với SP vừa mua
                if (order.getOrderItems() != null && !order.getOrderItems().isEmpty()) {
                    OrderItem firstItem = order.getOrderItems().get(0);
                    if (firstItem != null && firstItem.getProduct() != null && firstItem.getProduct().getBrand() != null) {
                        List<Product> recommended = productService
                                .findByBrand(firstItem.getProduct().getBrand(), 4); // lấy 4 SP
                        model.addAttribute("recommendedProducts", recommended);
                    }
                }
            }
        }

        return "order_success"; // ↔ templates/order_success.html
    }
}
