package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.entity.Order;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Optional;

@Controller
@RequestMapping("/admin/orders")
public class AdminOrderController {

    private final OrderService orderService;

    /** [DEMO-4A] Mọi thao tác đổi trạng thái từ Admin/Sale đi qua workflow (đồng bộ đổi trả, kiểm tra OTP). */
    private final com.laptopstore.laptopstore.Service.AdminOrderWorkflowService workflowService;

    /** Bắt buộc: trạng thái ReturnRequest quyết định các trạng thái Admin được phép chọn (DA_HOAN_TRA/DA_HOAN_TIEN). */
    private final com.laptopstore.laptopstore.Service.ReturnRequestService returnRequestService;

    /** [DEMO-5C-1 / C1-03] Chỉ đọc: lịch sử trạng thái và sổ giao dịch thanh toán cho trang chi tiết đơn Admin. */
    private final com.laptopstore.laptopstore.Repository.OrderStatusHistoryRepository orderStatusHistoryRepository;
    private final com.laptopstore.laptopstore.Repository.PaymentTransactionRepository paymentTransactionRepository;

    /**
     * [DEMO-4E] Constructor injection: thiếu dependency là lỗi cấu hình và phải lộ ra ngay khi tạo controller,
     * thay vì null-guard im lặng (bản DEMO-4D) khiến danh sách đơn mất trạng thái đổi trả mà không báo lỗi.
     */
    public AdminOrderController(OrderService orderService,
                                com.laptopstore.laptopstore.Service.AdminOrderWorkflowService workflowService,
                                com.laptopstore.laptopstore.Service.ReturnRequestService returnRequestService,
                                com.laptopstore.laptopstore.Repository.OrderStatusHistoryRepository orderStatusHistoryRepository,
                                com.laptopstore.laptopstore.Repository.PaymentTransactionRepository paymentTransactionRepository) {
        this.orderService = java.util.Objects.requireNonNull(orderService, "orderService");
        this.workflowService = java.util.Objects.requireNonNull(workflowService, "workflowService");
        this.returnRequestService = java.util.Objects.requireNonNull(returnRequestService, "returnRequestService");
        this.orderStatusHistoryRepository = java.util.Objects.requireNonNull(orderStatusHistoryRepository, "orderStatusHistoryRepository");
        this.paymentTransactionRepository = java.util.Objects.requireNonNull(paymentTransactionRepository, "paymentTransactionRepository");
    }

    /** [DEMO-5A-E, D-11] Chỉ để ẩn lựa chọn; chốt chặn thật ở OrderService. */
    private static boolean isAdmin() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    private List<OrderStatus> computeAdminAllowedNextStatuses(Order o, com.laptopstore.laptopstore.enums.ReturnStatus retStatus) {
        if (o == null || o.getOrderStatus() == null) return List.of();
        List<OrderStatus> raw = o.getOrderStatus().getAllowedNextStatuses();
        List<OrderStatus> allowed = new java.util.ArrayList<>();
        for (OrderStatus st : raw) {
            // Admin/Sale không được tự đặt YEU_CAU_HOAN_TRA (chỉ khách hàng gửi qua ReturnRequest)
            if (st == OrderStatus.YEU_CAU_HOAN_TRA) continue;
            // Chỉ cho phép DA_HOAN_TRA khi có ReturnRequest PENDING
            if (st == OrderStatus.DA_HOAN_TRA && retStatus != com.laptopstore.laptopstore.enums.ReturnStatus.PENDING) continue;
            // Chỉ cho phép DA_HOAN_TIEN khi có ReturnRequest APPROVED
            if (st == OrderStatus.DA_HOAN_TIEN && retStatus != com.laptopstore.laptopstore.enums.ReturnStatus.APPROVED) continue;
            // Đơn online chưa thanh toán không thể chuyển CHO_THANH_TOAN -> CHO_XAC_NHAN thủ công
            if (o.getOrderStatus() == OrderStatus.CHO_THANH_TOAN && st == OrderStatus.CHO_XAC_NHAN) {
                var pay = o.getPayment();
                boolean isOnline = pay != null && (pay.getMethod() == com.laptopstore.laptopstore.enums.PaymentMethod.SEPAY
                        || pay.getMethod() == com.laptopstore.laptopstore.enums.PaymentMethod.QR_CODE);
                boolean isPaid = pay != null && pay.getStatus() != null && pay.getStatus().isPaid();
                // [DEMO-5A-E] … trừ khi tiền đã nhận đủ/thừa và đang chờ nhân viên đối soát
                int cmp = com.laptopstore.laptopstore.Service.PaymentReconciliation.received(pay)
                        .compareTo(com.laptopstore.laptopstore.Service.PaymentReconciliation.due(o));
                boolean acceptable = pay != null && pay.hasReceivedMoney() && (cmp == 0 || cmp > 0 && isAdmin()); // [D-11]
                if (isOnline && !isPaid && !acceptable) continue;
            }
            allowed.add(st);
        }
        return allowed;
    }

    private boolean isOrderSafelyDeletable(Order o) {
        if (o == null || o.getOrderStatus() != OrderStatus.DA_HUY) return false;
        if (o.isInventoryReserved() || o.isInventoryDeducted()) return false;
        return OrderService.isDeletionSafeForPayment(o.getPayment());
    }

    private void populateOrderWorkflowMeta(List<Order> orders, Model model) {
        java.util.Map<Long, List<OrderStatus>> nextMap = new java.util.HashMap<>();
        java.util.Set<Long> deletableIds = new java.util.HashSet<>();
        java.util.Map<Long, String> returnStatusMap = new java.util.HashMap<>();
        for (Order o : orders) {
            if (o == null || o.getId() == null) continue;
            com.laptopstore.laptopstore.enums.ReturnStatus retStatus = returnRequestService.findByOrderId(o.getId())
                    .map(com.laptopstore.laptopstore.entity.ReturnRequest::getStatus)
                    .orElse(null);
            if (retStatus != null) {
                returnStatusMap.put(o.getId(), retStatus.name());
            }
            nextMap.put(o.getId(), computeAdminAllowedNextStatuses(o, retStatus));
            if (isOrderSafelyDeletable(o)) {
                deletableIds.add(o.getId());
            }
        }
        model.addAttribute("adminNextStatusesMap", nextMap);
        model.addAttribute("deletableOrderIds", deletableIds);
        model.addAttribute("returnStatusByOrderId", returnStatusMap);
    }

    /** 🔹 Danh sách tất cả đơn hàng (Hỗ trợ Lọc theo Trạng thái & Ngày từ Dashboard Cards) */
    @GetMapping
    public String listOrders(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate startDate,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate endDate,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            Model model
    ) {
        List<Order> displayOrders;
        if ((status != null && !status.isBlank()) || startDate != null || endDate != null) {
            List<Order> filteredOrders = orderService.filterOrders(status, startDate, endDate);
            displayOrders = filteredOrders;
            model.addAttribute("orders", filteredOrders);
            model.addAttribute("searchMode", true); // Tắt phân trang khi ở chế độ filter
            model.addAttribute("filterStatus", status);
            model.addAttribute("startDate", startDate != null ? startDate.toString() : "");
            model.addAttribute("endDate", endDate != null ? endDate.toString() : "");
        } else {
            Page<Order> pageData = orderService.getPagedOrders(page, size);
            displayOrders = pageData.getContent();
            model.addAttribute("orders", displayOrders);
            model.addAttribute("currentPage", page);
            model.addAttribute("totalPages", pageData.getTotalPages());
            model.addAttribute("pageSize", size);
            model.addAttribute("searchMode", false);  // 👈 chế độ phân trang
        }

        populateOrderWorkflowMeta(displayOrders, model);
        model.addAttribute("active", "orders");
        return "admin/orders";
    }

    /** 🔹 Cập nhật trạng thái đơn hàng (qua Service Layer, có validation chuyển trạng thái) */
    @PostMapping("/update-status/{id}")
    public String updateStatus(
            @PathVariable Long id,
            @RequestParam String status,
            @RequestParam(required = false) String redirectTo,
            @RequestParam(required = false) String note,
            java.security.Principal principal,
            org.springframework.web.servlet.mvc.support.RedirectAttributes redirectAttributes
    ) {
        String performedBy = (principal != null) ? ("Admin: " + principal.getName()) : "Admin";
        try {
            OrderStatus newStatus = OrderStatus.fromStringStrict(status);
            Order updated = workflowService.changeStatus(id, newStatus, performedBy, note);
            String code = updated.getOrderCode() != null ? updated.getOrderCode() : ("#" + id);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Đã chuyển đơn hàng " + code + " sang trạng thái \"" + newStatus.getDisplayName() + "\".");
        } catch (org.springframework.security.access.AccessDeniedException denied) {
            throw denied; // [DEMO-5A-E, D-11] vượt quyền → 403, không phải thông báo nghiệp vụ
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("errorMessage", com.laptopstore.laptopstore.Service.UserMessages.of(e));
        }
        if ("detail".equalsIgnoreCase(redirectTo)) {
            return "redirect:/admin/orders/" + id;
        }
        if ("reconciliation".equalsIgnoreCase(redirectTo)) {
            return "redirect:/admin/reconciliation?orderId=" + id;
        }
        return "redirect:/admin/orders";
    }

    /** 🔹 Cập nhật ghi chú nội bộ Admin */
    @PostMapping("/{id}/note")
    public String updateNote(
            @PathVariable Long id,
            @RequestParam(required = false) String adminNote,
            org.springframework.web.servlet.mvc.support.RedirectAttributes redirectAttributes
    ) {
        try {
            orderService.updateAdminNote(id, adminNote);
            redirectAttributes.addFlashAttribute("successMessage", "Đã lưu ghi chú nội bộ thành công!");
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("errorMessage", com.laptopstore.laptopstore.Service.UserMessages.of(e));
        }
        return "redirect:/admin/orders/" + id;
    }

    /** 🔹 Cập nhật thông tin giao hàng (bị khóa khi đơn đã Hoàn thành) */
    @PostMapping("/{id}/shipping")
    public String updateShippingInfo(
            @PathVariable Long id,
            @RequestParam String receiverName,
            @RequestParam String receiverPhone,
            @RequestParam String shippingAddress,
            org.springframework.web.servlet.mvc.support.RedirectAttributes redirectAttributes
    ) {
        try {
            orderService.updateOrderShippingInfo(id, receiverName, receiverPhone, shippingAddress);
            redirectAttributes.addFlashAttribute("successMessage", "Đã cập nhật thông tin giao hàng thành công!");
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("errorMessage", com.laptopstore.laptopstore.Service.UserMessages.of(e));
        }
        return "redirect:/admin/orders/" + id;
    }

    /** 🔹 Cập nhật số lượng sản phẩm trong đơn (bị khóa khi đơn đã Hoàn thành) */
    @PostMapping("/{id}/items/{itemId}/quantity")
    public String updateOrderItemQuantity(
            @PathVariable Long id,
            @PathVariable Long itemId,
            @RequestParam int quantity,
            org.springframework.web.servlet.mvc.support.RedirectAttributes redirectAttributes
    ) {
        try {
            orderService.updateOrderItemQuantity(id, itemId, quantity);
            redirectAttributes.addFlashAttribute("successMessage", "Đã cập nhật số lượng sản phẩm thành công!");
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("errorMessage", com.laptopstore.laptopstore.Service.UserMessages.of(e));
        }
        return "redirect:/admin/orders/" + id;
    }

    /** 🔹 In hóa đơn HTML */
    @GetMapping("/{id}/print")
    public String printOrder(@PathVariable Long id, Model model) {
        Order order = orderService.getOrderById(id).orElse(null);
        if (order == null) return "redirect:/admin/orders?error=notfound";

        model.addAttribute("order", order);
        model.addAttribute("items", order.getOrderItems());
        model.addAttribute("pageTitle", "In hóa đơn - " + (order.getOrderCode() != null ? order.getOrderCode() : "#" + id));
        return "admin/order_print";
    }

    /** 🔹 Xem chi tiết đơn hàng */
    @GetMapping("/{id}")
    public String viewOrder(@PathVariable Long id, Model model) {
        Order order = orderService.getOrderById(id).orElse(null);
        if (order == null) return "redirect:/admin/orders?error=notfound";

        com.laptopstore.laptopstore.entity.ReturnRequest returnReq = returnRequestService.findByOrderId(order.getId()).orElse(null);
        com.laptopstore.laptopstore.enums.ReturnStatus retStatus = returnReq != null ? returnReq.getStatus() : null;

        // [DEMO-5C-1 / C1-03] Chỉ đọc lịch sử trạng thái, sổ giao dịch thanh toán và số liệu đối soát thực tế từ Backend
        List<com.laptopstore.laptopstore.entity.OrderStatusHistory> statusHistories =
                orderStatusHistoryRepository.findByOrderIdOrderByChangedAtAsc(order.getId());
        List<com.laptopstore.laptopstore.entity.PaymentTransaction> paymentTransactions =
                paymentTransactionRepository.findByOrderIdOrderByIdAsc(order.getId());
        java.math.BigDecimal paymentDue = com.laptopstore.laptopstore.Service.PaymentReconciliation.due(order);
        java.math.BigDecimal paymentReceived = com.laptopstore.laptopstore.Service.PaymentReconciliation.received(order.getPayment());
        com.laptopstore.laptopstore.Service.PaymentReconciliation.State reconciliationState =
                com.laptopstore.laptopstore.Service.PaymentReconciliation.stateOf(order);
        boolean closedOrTerminated = order.getOrderStatus() == OrderStatus.DA_HUY
                || reconciliationState == com.laptopstore.laptopstore.Service.PaymentReconciliation.State.REFUND_PENDING
                || reconciliationState == com.laptopstore.laptopstore.Service.PaymentReconciliation.State.REFUNDED;
        boolean isPaid = order.getPayment() != null && order.getPayment().getStatus() != null && order.getPayment().getStatus().isPaid();
        java.math.BigDecimal paymentMissing = closedOrTerminated || isPaid
                ? java.math.BigDecimal.ZERO
                : paymentDue.subtract(paymentReceived).max(java.math.BigDecimal.ZERO);
        java.math.BigDecimal paymentExcess = closedOrTerminated
                ? java.math.BigDecimal.ZERO
                : paymentReceived.subtract(paymentDue).max(java.math.BigDecimal.ZERO);
        java.math.BigDecimal paymentRefund = reconciliationState == com.laptopstore.laptopstore.Service.PaymentReconciliation.State.REFUND_PENDING
                ? (paymentReceived.signum() > 0 ? paymentReceived : paymentDue)
                : (reconciliationState == com.laptopstore.laptopstore.Service.PaymentReconciliation.State.SETTLED_WITH_EXCESS
                        ? paymentExcess : java.math.BigDecimal.ZERO);

        model.addAttribute("order", order);
        model.addAttribute("items", order.getOrderItems());
        model.addAttribute("returnRequest", returnReq);
        model.addAttribute("statusHistories", statusHistories);
        model.addAttribute("paymentTransactions", paymentTransactions);
        model.addAttribute("paymentDue", paymentDue);
        model.addAttribute("paymentReceived", paymentReceived);
        model.addAttribute("paymentMissing", paymentMissing);
        model.addAttribute("paymentExcess", paymentExcess);
        model.addAttribute("paymentRefund", paymentRefund);
        model.addAttribute("reconciliationState", reconciliationState);
        model.addAttribute("adminNextStatuses", computeAdminAllowedNextStatuses(order, retStatus));
        model.addAttribute("canDeleteOrder", isOrderSafelyDeletable(order));
        model.addAttribute("pageTitle", "Chi tiết đơn hàng #" + id);
        return "admin/order_detail";
    }

    /** 🔹 Xóa đơn hàng */
    /** [DEMO-4A] Chỉ ADMIN được xóa và chỉ xóa được đơn đã hủy, không còn giữ/trừ kho, chưa thu tiền (giữ lịch sử kinh doanh). */
    @PostMapping("/delete/{id}")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('ADMIN')")
    public String deleteOrder(@PathVariable Long id,
                              org.springframework.web.servlet.mvc.support.RedirectAttributes redirectAttributes) {
        try {
            orderService.deleteOrderSafely(id);
            redirectAttributes.addFlashAttribute("successMessage", "Đã xóa đơn hàng đã hủy #" + id + ".");
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("errorMessage", com.laptopstore.laptopstore.Service.UserMessages.of(e));
        }
        return "redirect:/admin/orders";
    }

    @GetMapping("/search")
    public String searchOrders(
            @RequestParam(required = false) String q,
            Model model
    ) {
        List<Order> results = orderService.searchOrders(q);
        model.addAttribute("orders", results);
        model.addAttribute("q", q);
        model.addAttribute("searchMode", true); // 👈 tắt phân trang
        populateOrderWorkflowMeta(results, model);
        model.addAttribute("active", "orders");

        return "admin/orders";
    }

    @GetMapping("/api/suggest")
    @ResponseBody
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public List<java.util.Map<String, Object>> suggestOrders(
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "limit", defaultValue = "8") int limit
    ) {
        if (q == null || q.isBlank()) {
            return List.of();
        }
        int safeLimit = Math.max(1, Math.min(limit, 15));
        java.time.format.DateTimeFormatter fmt = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

        return orderService.searchOrders(q.trim()).stream()
                .limit(safeLimit)
                .map(o -> {
                    java.util.Map<String, Object> item = new java.util.LinkedHashMap<>();
                    item.put("id", o.getId());
                    item.put("orderCode", o.getOrderCode() != null ? o.getOrderCode() : ("#" + o.getId()));
                    item.put("receiverName", o.getReceiverName() != null ? o.getReceiverName() : "");
                    item.put("receiverPhone", o.getReceiverPhone() != null ? o.getReceiverPhone() : "");
                    item.put("totalAmount", o.getTotalAmount() != null ? o.getTotalAmount() : java.math.BigDecimal.ZERO);
                    item.put("statusDisplay", o.getOrderStatus() != null ? o.getOrderStatus().getDisplayName() : "");
                    item.put("createdAt", o.getCreatedAt() != null ? o.getCreatedAt().format(fmt) : "");
                    return item;
                })
                .collect(java.util.stream.Collectors.toList());
    }

    @PostMapping("/bulk-status")
    @ResponseBody
    public java.util.Map<String, Object> bulkUpdateStatus(
            @RequestBody java.util.Map<String, Object> body,
            java.security.Principal principal
    ) {
        List<Long> ids = ((List<?>) body.get("ids")).stream()
                .map(o -> Long.parseLong(o.toString())).collect(java.util.stream.Collectors.toList());
        String status = (String) body.get("status");
        String performedBy = (principal != null) ? ("Admin: " + principal.getName()) : "Admin";

        java.util.Map<String, Object> result = new java.util.HashMap<>();
        OrderStatus newStatus;
        try {
            newStatus = OrderStatus.fromStringStrict(status);
        } catch (Exception e) {
            result.put("updated", 0);
            result.put("failed", ids.size());
            result.put("total", ids.size());
            result.put("errors", List.of(e.getMessage()));
            return result;
        }

        int updated = 0;
        List<String> errors = new java.util.ArrayList<>();
        for (Long id : ids) {
            try {
                workflowService.changeStatus(id, newStatus, performedBy, null);
                updated++;
            } catch (Exception e) {
                errors.add("Đơn #" + id + ": " + e.getMessage());
            }
        }

        result.put("updated", updated);
        result.put("failed", errors.size());
        result.put("total", ids.size());
        result.put("errors", errors);
        return result;
    }

}
