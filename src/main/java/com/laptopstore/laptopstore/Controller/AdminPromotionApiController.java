package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Service.PromotionCampaignService;
import com.laptopstore.laptopstore.Service.PromotionCampaignService.PromotionException;
import com.laptopstore.laptopstore.dto.PromotionRequest;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.enums.PromotionEffectiveStatus;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * [DEMO-5A] API JSON quản lý chương trình khuyến mãi. CHỈ ADMIN (SALE/WAREHOUSE/USER → 403). Lệnh ghi cần CSRF
 * (header {@code X-CSRF-TOKEN}).
 *
 * <p>Lỗi: {@code {"success":false,"status":400,"code":"VALIDATION_FAILED","message":"…","fieldErrors":{"name":"…"}}}.
 * Mã: {@code VALIDATION_FAILED}, {@code MALFORMED_JSON}, {@code INVALID_PARAMETER} (400) · {@code NOT_FOUND} (404) ·
 * {@code STALE_VERSION}, {@code CAMPAIGN_ACTIVE}, {@code INVALID_STATE} (409) · {@code BUSY} (503, chưa làm gì – thử lại).</p>
 */
@RestController
@RequestMapping(value = "/admin/api/promotions", produces = MediaType.APPLICATION_JSON_VALUE)
@PreAuthorize("hasRole('ADMIN')")
public class AdminPromotionApiController {

    private final PromotionCampaignService service;

    public AdminPromotionApiController(PromotionCampaignService service) {
        this.service = service;
    }

    @GetMapping
    public PromotionCampaignService.PageResult list(@RequestParam(required = false) PromotionEffectiveStatus status,
                                                    @RequestParam(required = false) String q,
                                                    @RequestParam(defaultValue = "0") int page,
                                                    @RequestParam(defaultValue = "20") int size) {
        return service.list(status, q, page, size);
    }

    @GetMapping("/{id}")
    public PromotionView get(@PathVariable Long id) {
        return service.get(id);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<PromotionView> create(@RequestBody PromotionRequest body, Principal principal) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.create(body, principal.getName()));
    }

    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public PromotionView update(@PathVariable Long id, @RequestBody PromotionRequest body, Principal principal) {
        return service.update(id, body, principal.getName());
    }

    @PostMapping("/{id}/activate")
    public PromotionView activate(@PathVariable Long id, Principal principal) {
        return service.activate(id, principal.getName());
    }

    @PostMapping("/{id}/pause")
    public PromotionView pause(@PathVariable Long id, Principal principal) {
        return service.pause(id, principal.getName());
    }

    /** Các chương trình khác trùng thời gian và trùng sản phẩm. */
    @GetMapping("/{id}/conflicts")
    public List<PromotionView.Conflict> conflicts(@PathVariable Long id) {
        return service.conflicts(id);
    }

    /** Giá dự kiến trên từng sản phẩm (dùng được khi còn DRAFT). */
    @GetMapping("/{id}/preview")
    public PromotionView.Preview preview(@PathVariable Long id) {
        return service.preview(id);
    }

    @GetMapping("/{id}/usage")
    public PromotionView.Usage usage(@PathVariable Long id, @RequestParam(defaultValue = "0") int page) {
        return service.usage(id, page);
    }

    /** [DEMO-5C-2] Xem trước sản phẩm áp dụng và xung đột ngay trong lúc soạn thảo (trước khi lưu). */
    @PostMapping(value = "/preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    public PromotionView.DraftPreview draftPreview(@RequestBody PromotionRequest body,
                                                   @RequestParam(required = false) Long excludeId) {
        return service.draftPreview(body, excludeId);
    }

    /** [DEMO-5C-2] Danh mục & thương hiệu để chọn phạm vi áp dụng. */
    @GetMapping("/catalog/options")
    public PromotionCampaignService.CatalogOptions catalogOptions() {
        return service.catalogOptions();
    }

    /** [DEMO-5C-2] Tìm kiếm sản phẩm phục vụ chọn nhiều sản phẩm cụ thể. */
    @GetMapping("/catalog/products")
    public List<PromotionCampaignService.ProductOption> catalogProducts(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) Long brandId,
            @RequestParam(required = false) String stockFilter,
            @RequestParam(defaultValue = "30") int limit) {
        return service.searchCatalogProducts(q, categoryId, brandId, stockFilter, limit);
    }

    // ───────────── lỗi → JSON (ưu tiên hơn GlobalExceptionHandler) ─────────────

    @ExceptionHandler(PromotionException.class)
    public ResponseEntity<Map<String, Object>> promotionError(PromotionException ex) {
        HttpStatus status = switch (ex.getCode()) {
            case VALIDATION_FAILED -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case STALE_VERSION, CAMPAIGN_ACTIVE, INVALID_STATE -> HttpStatus.CONFLICT;
        };
        return error(status, ex.getCode().name(), ex.getMessage(), ex.getFieldErrors());
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<Map<String, Object>> concurrentEdit(ObjectOptimisticLockingFailureException ex) {
        return error(HttpStatus.CONFLICT, "STALE_VERSION",
                "Chương trình vừa được người khác thay đổi. Vui lòng tải lại trước khi lưu.", Map.of());
    }

    /** [hardening R8] Hết giờ chờ khóa / deadlock: giao dịch đã rollback. (Xung đột version là lớp con, đã có handler riêng ở trên.) */
    @ExceptionHandler(org.springframework.dao.ConcurrencyFailureException.class)
    public ResponseEntity<Map<String, Object>> busy(org.springframework.dao.ConcurrencyFailureException ex) {
        return error(HttpStatus.SERVICE_UNAVAILABLE, "BUSY", com.laptopstore.laptopstore.Service.UserMessages.BUSY, Map.of());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> malformed(HttpMessageNotReadableException ex) {
        return error(HttpStatus.BAD_REQUEST, "MALFORMED_JSON",
                "Dữ liệu gửi lên không đúng định dạng JSON (ngày giờ Việt Nam dạng 2026-12-20T08:00:00, không kèm Z hay múi giờ; số lượng là số nguyên).", Map.of());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> badParameter(MethodArgumentTypeMismatchException ex) {
        return error(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER", "Tham số '" + ex.getName() + "' không hợp lệ.", Map.of());
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String code, String message, Map<String, String> fields) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("status", status.value());
        body.put("code", code);
        body.put("message", message);
        body.put("fieldErrors", fields);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
