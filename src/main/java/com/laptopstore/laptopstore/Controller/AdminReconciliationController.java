package com.laptopstore.laptopstore.Controller;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * [DEMO-5C-4] Trang Admin / Sale đối soát thanh toán SePay & giao dịch bất thường.
 * Dữ liệu đọc từ {@link AdminReconciliationApiController}; thao tác đổi trạng thái đi qua {@link AdminOrderController}.
 */
@Controller
@PreAuthorize("hasAnyRole('ADMIN', 'SALE')")
public class AdminReconciliationController {

    private final String assetVersion = Long.toString(System.currentTimeMillis(), 36);

    @GetMapping("/admin/reconciliation")
    public String page(@RequestParam(required = false) Long orderId, Model model) {
        model.addAttribute("pageTitle", "Đối soát thanh toán - LaptopStore Admin");
        model.addAttribute("activePage", "reconciliation");
        model.addAttribute("initialOrderId", orderId);
        model.addAttribute("assetVersion", assetVersion);
        return "admin/reconciliation";
    }
}
