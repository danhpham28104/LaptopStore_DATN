package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Service.ReturnRequestService;
import com.laptopstore.laptopstore.entity.ReturnRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.List;

@Controller
@RequestMapping("/admin/returns")
@PreAuthorize("hasAnyRole('ADMIN', 'SALE')")
public class AdminReturnRequestController {

    private final ReturnRequestService returnRequestService;

    public AdminReturnRequestController(ReturnRequestService returnRequestService) {
        this.returnRequestService = returnRequestService;
    }

    @GetMapping
    public String listReturnRequests(Model model) {
        List<ReturnRequest> list = returnRequestService.getAllReturnRequests();
        model.addAttribute("returnRequests", list);
        model.addAttribute("active", "returns");
        model.addAttribute("pageTitle", "Quản Lý Đổi Trả & Hoàn Tiền - LaptopStore Admin");
        return "admin/returns";
    }

    @PostMapping("/{id}/approve")
    public String approveReturnRequest(@PathVariable Long id,
                                       @RequestParam(required = false) String adminNote,
                                       java.security.Principal principal,
                                       RedirectAttributes redirectAttributes) {
        try {
            returnRequestService.approveReturnRequest(id, adminNote, actor(principal));
            redirectAttributes.addFlashAttribute("successMessage",
                    "Đã duyệt trả hàng: đã nhận lại hàng & hoàn kho. Thanh toán chuyển 'Chờ hoàn tiền'.");
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("errorMessage", "Lỗi: " + com.laptopstore.laptopstore.Service.UserMessages.of(e));
        }
        return "redirect:/admin/returns";
    }

    @PostMapping("/{id}/reject")
    public String rejectReturnRequest(@PathVariable Long id,
                                      @RequestParam(required = false) String adminNote,
                                      java.security.Principal principal,
                                      RedirectAttributes redirectAttributes) {
        try {
            returnRequestService.rejectReturnRequest(id, adminNote, actor(principal));
            redirectAttributes.addFlashAttribute("successMessage", "Đã từ chối yêu cầu trả hàng.");
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("errorMessage", "Lỗi: " + com.laptopstore.laptopstore.Service.UserMessages.of(e));
        }
        return "redirect:/admin/returns";
    }

    /** [DEMO-4A] Xác nhận đã hoàn tiền cho khách (yêu cầu đã duyệt) -> đơn "Đã hoàn tiền". */
    @PostMapping("/{id}/refund")
    public String markRefunded(@PathVariable Long id,
                               @RequestParam(required = false) String adminNote,
                               java.security.Principal principal,
                               RedirectAttributes redirectAttributes) {
        try {
            returnRequestService.markRefunded(id, adminNote, actor(principal));
            redirectAttributes.addFlashAttribute("successMessage", "Đã xác nhận hoàn tiền cho yêu cầu #" + id + ".");
        } catch (Exception e) {
            redirectAttributes.addFlashAttribute("errorMessage", "Lỗi: " + com.laptopstore.laptopstore.Service.UserMessages.of(e));
        }
        return "redirect:/admin/returns";
    }

    private static String actor(java.security.Principal principal) {
        return principal != null ? "Admin: " + principal.getName() : "Admin";
    }
}
