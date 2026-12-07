package com.laptopstore.laptopstore.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.math.BigDecimal;

// [DEMO-5A hardening] Chỉ UPDATE cột thực sự đổi: lưu đánh giá/ẩn hiện/ghi chú từ bản đọc cũ không ghi đè tồn kho của giao dịch khác
@org.hibernate.annotations.DynamicUpdate
@Entity
@Table(name = "product_variant")
public class ProductVariant {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 🔹 Liên kết với sản phẩm chính
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    @org.hibernate.annotations.NotFound(action = org.hibernate.annotations.NotFoundAction.IGNORE)
    @JsonIgnore
    private Product product;

    // 🔹 Các thuộc tính riêng của phiên bản
    @Column(length = 50)
    private String color;

    @Column(length = 50)
    private String storage;

    @Column(nullable = false)
    private Integer stock = 0;

    // 🔹 Tồn kho đang bị khoá tạm thời (chờ thanh toán QR)
    @JsonIgnore
    @Column(nullable = false)
    private Integer reservedStock = 0;

    // 🔹 Giá nhập kho riêng cho biến thể (ẩn khỏi JSON công khai)
    @JsonIgnore
    @Column(precision = 19, scale = 2)
    private java.math.BigDecimal importPrice;

    @Column(columnDefinition = "TEXT")
    private String image; // ảnh riêng cho màu này (nếu có)

    public ProductVariant() {}

    public ProductVariant(Product product, String color, String storage, Integer stock) {
        this.product = product;
        this.color = color;
        this.storage = storage;
        this.stock = stock;
    }

    // ========== GETTER / SETTER ==========
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Product getProduct() { return product; }
    public void setProduct(Product product) { this.product = product; }

    public String getColor() { return color; }
    public void setColor(String color) { this.color = color; }

    public String getStorage() { return storage; }
    public void setStorage(String storage) { this.storage = storage; }

    public Integer getStock() { return stock; }
    public void setStock(Integer stock) { this.stock = stock; }

    public Integer getReservedStock() { return reservedStock != null ? reservedStock : 0; }
    public void setReservedStock(Integer reservedStock) { this.reservedStock = (reservedStock != null) ? Math.max(0, reservedStock) : 0; }

    @Transient
    public int getAvailableStock() {
        int s = (stock != null) ? stock : 0;
        int r = (reservedStock != null) ? reservedStock : 0;
        return Math.max(0, s - r);
    }

    public java.math.BigDecimal getImportPrice() { return importPrice; }
    public void setImportPrice(java.math.BigDecimal importPrice) { this.importPrice = importPrice; }

    public String getImage() { return image; }
    public void setImage(String image) { this.image = image; }

    @Override
    public String toString() {
        return "ProductVariant{" +
                "id=" + id +
                ", color='" + color + '\'' +
                ", storage='" + storage + '\'' +
                ", stock=" + stock +
                '}';
    }
}
