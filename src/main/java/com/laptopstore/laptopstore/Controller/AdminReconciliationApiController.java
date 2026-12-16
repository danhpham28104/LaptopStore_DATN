package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Service.PaymentReconciliation;
import com.laptopstore.laptopstore.Service.ReconciliationQueryService;
import com.laptopstore.laptopstore.dto.ReconciliationView;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.time.LocalDate;
import java.util.Map;

/**
 * [DEMO-5A-E] API đối soát thanh toán – CHỈ ĐỌC, ADMIN và SALE (như trang Đơn hàng). Không có thao tác ghi: nhân viên quyết định bằng
 * {@code POST /admin/orders/update-status/{id}} sẵn có (khóa đơn, có lịch sử người thao tác).
 */
@RestController
@RequestMapping(value = "/admin/api/reconciliation", produces = MediaType.APPLICATION_JSON_VALUE)
@PreAuthorize("hasAnyRole('ADMIN', 'SALE')")
public class AdminReconciliationApiController {

    private final ReconciliationQueryService service;

    public AdminReconciliationApiController(ReconciliationQueryService service) {
        this.service = service;
    }

    @GetMapping
    public ReconciliationView.PageResult<ReconciliationView> list(@RequestParam(required = false) PaymentReconciliation.State state,
                                                                  @RequestParam(required = false) String q,
                                                                  @RequestParam(defaultValue = "0") int page,
                                                                  @RequestParam(defaultValue = "20") int size) {
        return service.list(state, q, page, size);
    }

    @GetMapping("/lookup")
    public ResponseEntity<?> lookup(@RequestParam(required = false) String q) {
        if (q == null || q.isBlank()) {
            return error(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Vui lòng nhập mã đơn hàng hoặc ID để tra cứu.");
        }
        return service.lookup(q).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> error(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy đơn hàng khớp với '" + q.trim() + "'."));
    }

    @GetMapping("/orders/{id}")
    public ResponseEntity<?> get(@PathVariable Long id) {
        return service.get(id).<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> error(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy đơn hàng."));
    }

    @GetMapping("/completed")
    public ReconciliationView.PageResult<ReconciliationView> completed(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) PaymentMethod method,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return service.completed(q, method, fromDate, toDate, page, size);
    }

    @GetMapping("/unmatched")
    public ReconciliationView.PageResult<ReconciliationView.Txn> unmatched(@RequestParam(defaultValue = "0") int page,
                                                                           @RequestParam(defaultValue = "20") int size) {
        return service.unmatched(page, size);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<?> badParameter(MethodArgumentTypeMismatchException ex) {
        return error(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Tham số '" + ex.getName() + "' không hợp lệ.");
    }

    private static ResponseEntity<?> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("success", false, "status", status.value(), "code", code, "message", message));
    }
}
