package com.laptopstore.laptopstore.Controller;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** [DEMO-5C-2] Giao diện Admin quản lý chương trình giảm giá trực tiếp trên sản phẩm. Chỉ ADMIN. */
@Controller
@PreAuthorize("hasRole('ADMIN')")
public class AdminPromotionController {

    /** Đổi mỗi lần khởi động để tránh cache JS/CSS cũ giữa các bản build. */
    private final String assetVersion = Long.toString(System.currentTimeMillis(), 36);

    @GetMapping("/admin/promotions")
    public String page(Model model) {
        model.addAttribute("pageTitle", "Quản lý Giảm giá sản phẩm - LaptopStore Admin");
        model.addAttribute("activePage", "promotions");
        model.addAttribute("assetVersion", assetVersion);
        return "admin/promotions";
    }
}
