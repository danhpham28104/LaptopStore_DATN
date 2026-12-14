package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.Service.VoucherWalletService;
import com.laptopstore.laptopstore.entity.User;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

/**
 * Trang Voucher khách hàng ({@code /vouchers}) và API nhận voucher {@code CLAIM_REQUIRED} ({@code POST /vouchers/{id}/claim}).
 *
 * <p>Bảo vệ CSRF tự động vì không nằm trong {@code /api/**}.
 * Luôn xác định người nhận từ {@link Principal} của phiên đăng nhập, tuyệt đối không tin {@code userId} do trình duyệt gửi.</p>
 */
@Controller
public class CustomerVoucherController {

    private final VoucherWalletService walletService;
    private final UserRepository userRepository;

    public CustomerVoucherController(VoucherWalletService walletService, UserRepository userRepository) {
        this.walletService = walletService;
        this.userRepository = userRepository;
    }

    private User resolveCurrentUser(Principal principal) {
        if (principal == null || principal.getName() == null) return null;
        return userRepository.findByUsername(principal.getName()).orElse(null);
    }

    @GetMapping("/vouchers")
    public String voucherCenter(
            @RequestParam(required = false, defaultValue = "") String q,
            Principal principal,
            Model model
    ) {
        User user = resolveCurrentUser(principal);
        VoucherWalletService.CustomerVoucherCenter center = walletService.buildCustomerVoucherCenter(user, q);
        model.addAttribute("voucherCenter", center);
        model.addAttribute("voucherSearchQuery", center.searchQuery());
        model.addAttribute("currentUri", "/vouchers");
        return "vouchers";
    }

    @GetMapping("/user/vouchers")
    public String userVouchersRedirect() {
        return "redirect:/vouchers#my-vouchers";
    }

    @GetMapping("/vouchers/api/center")
    @ResponseBody
    public ResponseEntity<VoucherWalletService.CustomerVoucherCenter> voucherCenterApi(
            @RequestParam(required = false, defaultValue = "") String q,
            Principal principal
    ) {
        User user = resolveCurrentUser(principal);
        return ResponseEntity.ok(walletService.buildCustomerVoucherCenter(user, q));
    }

    @PostMapping("/vouchers/{id}/claim")
    @ResponseBody
    public ResponseEntity<VoucherWalletService.ClaimResult> claimVoucher(
            @PathVariable Long id,
            Principal principal
    ) {
        User user = resolveCurrentUser(principal);
        VoucherWalletService.ClaimResult result = walletService.claimVoucher(user, id);
        return ResponseEntity.status(result.httpStatus()).body(result);
    }
}
