package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Service.ProductCostService;
import com.laptopstore.laptopstore.dto.ImportPriceUpdateRequest;
import com.laptopstore.laptopstore.dto.ProductCostView;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * [DEMO-4E-C] API JSON quản lý giá nhập (giá vốn hiện hành) cho trang Admin Products.
 *
 * <p>Quyền: ADMIN và WAREHOUSE (giống quyền nhập kho có giá nhập ở {@code /admin/stock}); SALE/USER bị 403.
 * Các lệnh PUT cần CSRF token (header {@code X-CSRF-TOKEN}) như mọi form Admin.</p>
 *
 * <ul>
 *   <li>{@code GET  /admin/products/{id}/import-price}</li>
 *   <li>{@code PUT  /admin/products/{id}/import-price} – giá cấp sản phẩm (áp dụng cho biến thể chưa có giá riêng)</li>
 *   <li>{@code PUT  /admin/products/{id}/variants/{variantId}/import-price} – giá riêng của một biến thể</li>
 * </ul>
 * Lỗi dữ liệu luôn trả 400 dạng {@code {"error": "<MÃ>", "message": "...", "field": "importPrice"}}; không trả 500.
 */
@RestController
@RequestMapping(value = "/admin/products", produces = MediaType.APPLICATION_JSON_VALUE)
@PreAuthorize("hasAnyRole('ADMIN', 'WAREHOUSE')")
public class AdminProductCostController {

    private final ProductCostService productCostService;

    public AdminProductCostController(ProductCostService productCostService) {
        this.productCostService = productCostService;
    }

    @GetMapping("/{id}/import-price")
    public ProductCostView get(@PathVariable Long id) {
        return productCostService.getCostView(id);
    }

    @PutMapping(value = "/{id}/import-price", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ProductCostView updateProduct(@PathVariable Long id,
                                         @RequestBody(required = false) ImportPriceUpdateRequest body,
                                         Principal principal) {
        return productCostService.updateProductImportPrice(id, body, actor(principal));
    }

    @PutMapping(value = "/{id}/variants/{variantId}/import-price", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ProductCostView updateVariant(@PathVariable Long id,
                                         @PathVariable Long variantId,
                                         @RequestBody(required = false) ImportPriceUpdateRequest body,
                                         Principal principal) {
        return productCostService.updateVariantImportPrice(id, variantId, body, actor(principal));
    }

    private static String actor(Principal p) {
        return p != null ? p.getName() : "unknown";
    }

    // ───────────── lỗi → JSON 400/404 (ưu tiên hơn GlobalExceptionHandler) ─────────────

    @ExceptionHandler(ProductCostService.ImportPriceValidationException.class)
    public ResponseEntity<Map<String, Object>> invalid(ProductCostService.ImportPriceValidationException ex) {
        return error(HttpStatus.BAD_REQUEST, ex.getCode(), ex.getMessage());
    }

    @ExceptionHandler(ProductCostService.NotFoundException.class)
    public ResponseEntity<Map<String, Object>> notFound(ProductCostService.NotFoundException ex) {
        return error(HttpStatus.NOT_FOUND, "NOT_FOUND", ex.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, Object>> malformed(HttpMessageNotReadableException ex) {
        return error(HttpStatus.BAD_REQUEST, "MALFORMED_JSON",
                "Dữ liệu gửi lên không phải JSON hợp lệ. Ví dụ: {\"importPrice\": \"15000000\"}.");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> badPath(MethodArgumentTypeMismatchException ex) {
        return error(HttpStatus.BAD_REQUEST, "INVALID_ID", "Mã sản phẩm/biến thể không hợp lệ.");
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        body.put("message", message);
        body.put("field", "importPrice");
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
