package com.laptopstore.laptopstore.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import org.hibernate.annotations.SQLDelete;
import org.hibernate.annotations.SQLRestriction;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

// [DEMO-5A hardening] Chỉ UPDATE cột thực sự đổi: lưu đánh giá/ẩn hiện/ghi chú từ bản đọc cũ không ghi đè tồn kho của giao dịch khác
@org.hibernate.annotations.DynamicUpdate
@Entity
@Table(
        name = "product",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_product_code", columnNames = "product_code")
        }
)
@SQLDelete(sql = "UPDATE product SET is_deleted = true WHERE id = ?")
@SQLRestriction("is_deleted = false")
public class Product {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 🔹 Mã ID riêng của mỗi máy (nhập thủ công lúc xuất xưởng, gồm chữ/số)
    @Column(name = "product_code", length = 100, unique = true)
    private String productCode;

    // 🔹 Tên và mã model
    @Column(nullable = false, length = 150)
    private String name; // ví dụ: iPhone 15

    @Column(nullable = false, length = 100)
    private String model; // ví dụ: IP15

    // 🔹 Giá cơ bản (có thể dùng làm giá mặc định)
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal price;

    // 🔹 Tồn kho tổng (nếu không có variant riêng)
    @Column(nullable = false)
    private Integer stock = 0;

    // 🔹 Tồn kho đang bị khoá tạm thời (chờ thanh toán QR)
    @JsonIgnore
    @Column(nullable = false)
    private Integer reservedStock = 0;

    // 🔹 Giá nhập kho (để tính lợi nhuận gộp - ẩn khỏi JSON công khai)
    @JsonIgnore
    @Column(precision = 19, scale = 2)
    private java.math.BigDecimal importPrice;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Column(columnDefinition = "TEXT")
    private String images; // có thể là danh sách URL, ngăn cách bằng dấu phẩy

    // 🔹 Thông tin kỹ thuật chung (Laptop)
    @Column(length = 50)
    private String ram; // ví dụ: 16GB

    @Column(length = 100)
    private String display; // ví dụ: 15.6" FHD 144Hz

    @Column(length = 150)
    private String cpu; // ví dụ: Intel Core i7-13620H / Ryzen 7 7840HS

    @Column(length = 150)
    private String gpu; // ví dụ: RTX 4060 / Iris Xe

    @Column(length = 50)
    private String battery; // ví dụ: 60Wh

    @Column(length = 100)
    private String dimensions;

    @Column(length = 100)
    private String material;

    @CreationTimestamp
    @Column(name = "created_at", nullable = true, updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "is_deleted", nullable = false)
    private boolean isDeleted = false;

    @Column(nullable = false)
    private boolean active = true;

    // 🔹 Liên kết với thương hiệu
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "brand_id")
    @JsonIgnore
    private Brand brand;

    // 🔹 Liên kết với danh mục
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id")
    @JsonIgnore
    private Category category;

    // 🔹 Danh sách biến thể (color, storage, giá, tồn kho riêng)
    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<ProductVariant> variants = new ArrayList<>();

    @Column(name = "sale_percent", nullable = false)
    private Integer salePercent = 0;

    @Column(name = "badge")
    private String badge; // HOT / NEW / SALE...

    @Column(name = "average_rating")
    private Double averageRating;

    @Column(name = "review_count")
    private Integer reviewCount = 0;



    public Product() {}

    public Product(Long id, String name, String model, BigDecimal price, Integer stock, String description, String images,
                   String ram, String display, String cpu, String gpu,
                   String battery, String dimensions, String material,
                   LocalDateTime createdAt, LocalDateTime updatedAt,
                   boolean isDeleted, Brand brand, List<ProductVariant> variants) {
        this.id = id;
        this.name = name;
        this.model = model;
        this.price = price;
        this.stock = stock;
        this.description = description;
        this.images = images;
        this.ram = ram;
        this.display = display;
        this.cpu = cpu;
        this.gpu = gpu;
        this.battery = battery;
        this.dimensions = dimensions;
        this.material = material;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.isDeleted = isDeleted;
        this.brand = brand;
        this.variants = variants;
    }

    // ===============================================================
    // ✅ Helper Methods (quản lý quan hệ OneToMany)
    public BigDecimal getFinalPrice() {
        if (salePercent == null || salePercent <= 0) {
            return price;
        }
        return price.subtract(price.multiply(BigDecimal.valueOf(salePercent)).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP));
    }

    public Integer getSoldQuantity() {
        return stock != null ? stock : 0;
    }


    public void addVariant(ProductVariant variant) {
        variants.add(variant);
        variant.setProduct(this);
        updateTotalStock();
    }

    public void removeVariant(ProductVariant variant) {
        variants.remove(variant);
        variant.setProduct(null);
        updateTotalStock();
    }
    public void updateTotalStock() {
        if (variants == null || variants.isEmpty()) {
            this.stock = 0;
        } else {
            this.stock = variants.stream()
                    .map(ProductVariant::getStock)
                    .reduce(0, Integer::sum);
        }
    }



    // ✅ Getter / Setter
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getProductCode() { return productCode; }
    public void setProductCode(String productCode) { this.productCode = productCode; }

    public String getDisplayId() {
        return (productCode != null && !productCode.isBlank()) ? productCode : (id != null ? String.valueOf(id) : "");
    }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }

    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }

    public Integer getStock() { return stock; }
    public void setStock(Integer stock) { this.stock = (stock != null) ? stock : 0; }

    public Integer getReservedStock() { return reservedStock != null ? reservedStock : 0; }
    public void setReservedStock(Integer reservedStock) { this.reservedStock = (reservedStock != null) ? Math.max(0, reservedStock) : 0; }

    @Transient
    public int getAvailableStock() {
        int s = (stock != null) ? stock : 0;
        int r = (reservedStock != null) ? reservedStock : 0;
        return Math.max(0, s - r);
    }

    public void updateTotalReservedStock() {
        if (variants != null && !variants.isEmpty()) {
            this.reservedStock = variants.stream()
                    .mapToInt(v -> v.getReservedStock() != null ? v.getReservedStock() : 0)
                    .sum();
        }
    }

    public java.math.BigDecimal getImportPrice() { return importPrice; }
    public void setImportPrice(java.math.BigDecimal importPrice) { this.importPrice = importPrice; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getImages() { return images; }
    public void setImages(String images) { this.images = images; }

    public String getRam() { return ram; }
    public void setRam(String ram) { this.ram = ram; }

    public String getDisplay() { return display; }
    public void setDisplay(String display) { this.display = display; }

    public String getCpu() { return cpu; }
    public void setCpu(String cpu) { this.cpu = cpu; }

    public String getGpu() { return gpu; }
    public void setGpu(String gpu) { this.gpu = gpu; }

    public String getBattery() { return battery; }
    public void setBattery(String battery) { this.battery = battery; }

    public String getDimensions() { return dimensions; }
    public void setDimensions(String dimensions) { this.dimensions = dimensions; }

    public String getMaterial() { return material; }
    public void setMaterial(String material) { this.material = material; }

    public Brand getBrand() { return brand; }
    public void setBrand(Brand brand) { this.brand = brand; }

    public Category getCategory() { return category; }
    public void setCategory(Category category) { this.category = category; }

    public List<ProductVariant> getVariants() { return variants; }
    public void setVariants(List<ProductVariant> variants) { this.variants = variants; }

    public boolean isDeleted() {
        return isDeleted;
    }

    public void setDeleted(boolean deleted) {
        isDeleted = deleted;
    }

    public boolean isActive() {
        return active;
    }

    /** [DEMO-4A] Được phép hiển thị cho khách ở storefront: đang bán và chưa bị xóa mềm. */
    @jakarta.persistence.Transient
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isStorefrontVisible() {
        return active && !isDeleted;
    }

    public void setActive(boolean active) {
        this.active = active;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public Integer getSalePercent() {
        return salePercent;
    }

    public void setSalePercent(Integer salePercent) {
        this.salePercent = salePercent;
    }

    public String getBadge() {
        return badge;
    }

    public void setBadge(String badge) {
        this.badge = badge;
    }

    public Double getAverageRating() {
        return averageRating;
    }

    public void setAverageRating(Double averageRating) {
        this.averageRating = averageRating;
    }

    public Integer getReviewCount() {
        return reviewCount != null ? reviewCount : 0;
    }

    public void setReviewCount(Integer reviewCount) {
        this.reviewCount = (reviewCount != null) ? reviewCount : 0;
    }

    // ===============================================================
    @Override
    public String toString() {
        return "Product{" +
                "id=" + id +
                ", name='" + name + '\'' +
                ", model='" + model + '\'' +
                ", price=" + price +
                ", stock=" + stock +
                ", ram='" + ram + '\'' +
                ", display='" + display + '\'' +
                ", cpu='" + cpu + '\'' +
                ", gpu='" + gpu + '\'' +
                ", variants=" + variants.size() +
                '}';
    }
}
