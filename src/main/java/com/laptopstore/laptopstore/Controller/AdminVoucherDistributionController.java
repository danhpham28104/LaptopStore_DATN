package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Service.VoucherWalletService;
import com.laptopstore.laptopstore.dto.RfmSegmentSummaryDto;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * API quản trị phát voucher vào ví tài khoản khách hàng.
 * Chỉ {@code ROLE_ADMIN} được phép truy cập (chặn {@code USER}, {@code SALE}, {@code WAREHOUSE} và ẩn danh).
 * Endpoint thuộc {@code /admin/**} nên luôn được bảo vệ CSRF mặc định của Spring Security.
 */
@RestController
@RequestMapping("/admin/api/vouchers")
@PreAuthorize("hasRole('ADMIN')")
public class AdminVoucherDistributionController {

    private final VoucherWalletService walletService;

    public AdminVoucherDistributionController(VoucherWalletService walletService) {
        this.walletService = walletService;
    }

    public record DistributeRequest(List<Long> userIds) {}

    /** Lấy danh sách phân khúc khách hàng RFM kèm số lượng để lọc khi phát voucher. */
    @GetMapping("/rfm-segments")
    public ResponseEntity<List<RfmSegmentSummaryDto>> getRfmSegments() {
        return ResponseEntity.ok(walletService.getRfmSegments());
    }

    /** Tìm kiếm tài khoản khách hàng đang hoạt động theo tên đăng nhập, họ tên, email hoặc SĐT (có thể lọc theo phân khúc RFM). */
    @GetMapping("/recipients")
    public ResponseEntity<List<VoucherWalletService.RecipientSummary>> searchRecipients(
            @RequestParam(required = false, defaultValue = "") String q,
            @RequestParam(required = false, defaultValue = "") String segment,
            @RequestParam(required = false, defaultValue = "20") int limit
    ) {
        return ResponseEntity.ok(walletService.searchRecipients(q, segment, limit));
    }

    /** Lấy thông tin voucher và danh sách tài khoản hiện đang sở hữu voucher trong ví kèm thời điểm nhận. */
    @GetMapping("/{id}/recipients")
    public ResponseEntity<?> getVoucherRecipients(@PathVariable Long id) {
        return walletService.getVoucherRecipients(id)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("ok", false, "message", "Không tìm thấy voucher.")));
    }

    /** Phát voucher vào ví một hoặc nhiều tài khoản. Không tiêu lượt và không giảm voucher.quantity. */
    @PostMapping("/{id}/distribute")
    public ResponseEntity<VoucherWalletService.DistributeResult> distributeVoucher(
            @PathVariable Long id,
            @RequestBody(required = false) DistributeRequest body
    ) {
        List<Long> userIds = body != null ? body.userIds() : List.of();
        VoucherWalletService.DistributeResult result = walletService.distributeVoucher(id, userIds);
        if (!result.ok()) {
            HttpStatus status = result.voucherCode() == null ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
            return ResponseEntity.status(status).body(result);
        }
        return ResponseEntity.ok(result);
    }
}
