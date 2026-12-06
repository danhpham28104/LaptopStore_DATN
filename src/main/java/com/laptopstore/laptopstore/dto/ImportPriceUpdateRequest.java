package com.laptopstore.laptopstore.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * [DEMO-4E-C] Body của {@code PUT /admin/products/{id}/import-price} và
 * {@code PUT /admin/products/{id}/variants/{variantId}/import-price}.
 *
 * <pre>
 * { "importPrice": "15000000" }                      // đặt giá nhập (chuỗi hoặc số JSON, tối đa 2 chữ số thập phân)
 * { "importPrice": "0", "confirmZero": true }        // giá vốn bằng 0 – phải xác nhận rõ
 * { "clear": true }                                   // xóa: quay về "chưa có dữ liệu" (KHÔNG phải 0)
 * </pre>
 * {@code importPrice} giữ dạng {@link JsonNode} để tự kiểm tra – chuỗi/kiểu sai trả 400 thay vì lỗi parse 500.
 */
public class ImportPriceUpdateRequest {
    private JsonNode importPrice;
    private Boolean confirmZero;
    private Boolean clear;

    public JsonNode getImportPrice() { return importPrice; }
    public void setImportPrice(JsonNode importPrice) { this.importPrice = importPrice; }
    public Boolean getConfirmZero() { return confirmZero; }
    public void setConfirmZero(Boolean confirmZero) { this.confirmZero = confirmZero; }
    public Boolean getClear() { return clear; }
    public void setClear(Boolean clear) { this.clear = clear; }
}
