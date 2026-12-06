package com.laptopstore.laptopstore.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Đại diện cho một sản phẩm được AI RAG gợi ý trong response.
 * <p>
 * [DEMO-3A] Sau khi nhận từ FastAPI, Spring Boot GHI ĐÈ name/price/url/imageUrl và bổ sung thông số,
 * tồn kho từ database hiện hành (RagGroundingService) — không tin dữ liệu vector có thể đã cũ.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class RecommendedProductDto {

    /** ID sản phẩm trong hệ thống LaptopStore */
    private Long id;

    /** Tên sản phẩm */
    private String name;

    /** Giá bán hiện hành sau giảm (VNĐ) */
    private Double price;

    /** URL trang chi tiết sản phẩm */
    private String url;

    /** URL ảnh đại diện sản phẩm */
    private String imageUrl;

    /** Lý do AI gợi ý sản phẩm này */
    private String reason;

    // ── [DEMO-3A] Dữ liệu xác minh từ DB hiện hành ──
    private String brand;
    private Double originalPrice;
    private Integer salePercent;
    private String cpu;
    private String ram;
    private String gpu;
    private String storage;
    private String display;
    private Integer availableStock;
    private Boolean inStock;

    /** Tồn kho ghi trong vector (FastAPI trả về field "stock") — chỉ dùng để phát hiện dữ liệu cũ, không trả cho client */
    @JsonAlias("stock")
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private Integer availableStockFromVector;

    public RecommendedProductDto(Long id, String name, Double price, String url, String imageUrl, String reason) {
        this.id = id;
        this.name = name;
        this.price = price;
        this.url = url;
        this.imageUrl = imageUrl;
        this.reason = reason;
    }
}
