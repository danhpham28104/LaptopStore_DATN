package com.laptopstore.laptopstore.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;

import java.math.BigDecimal;

@Entity
@Table(name = "orderitem")
public class OrderItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private int quantity = 1;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal price = BigDecimal.ZERO;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal lineTotal = BigDecimal.ZERO;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id", nullable = false)
    @JsonIgnore
    private Order order;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    @org.hibernate.annotations.NotFound(action = org.hibernate.annotations.NotFoundAction.IGNORE)
    @JsonIgnore
    private Product product;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "variant_id")
    @JsonIgnore
    private ProductVariant variant;

    /**
     * [DEMO-4B] Giá vốn/đơn vị CHỐT tại thời điểm xuất kho (xác nhận đơn). NULL = chưa có dữ liệu
     * (đơn cũ trước DEMO-4B hoặc sản phẩm chưa khai báo giá nhập) – KHÔNG được coi là 0.
     */
    @Column(name = "unit_cost", precision = 19, scale = 2)
    private BigDecimal unitCost;


    public OrderItem() {}

    public OrderItem(Long id, int quantity, BigDecimal price,
                     Order order, Product product, ProductVariant variant) {
        this.id = id;
        this.quantity = Math.max(1, quantity);
        this.price = (price != null) ? price : BigDecimal.ZERO;
        this.order = order;
        this.product = product;
        this.variant = variant;
        recalc();
    }


    // ===== Hooks & Helpers =====
    @PrePersist
    @PreUpdate
    private void preSave() {

        if (quantity < 1) quantity = 1;
        if (price == null) price = BigDecimal.ZERO;
        recalc();
    }

    //  gọi sau khi thay đổi quantity/price
    public void recalc() {
        this.lineTotal = price.multiply(BigDecimal.valueOf(quantity));
    }

    // ===== Getters / Setters =====
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public int getQuantity() { return quantity; }
    public void setQuantity(int quantity) {
        this.quantity = Math.max(1, quantity);
        recalc();
    }

    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) {
        this.price = (price != null) ? price : BigDecimal.ZERO;
        recalc();
    }

    public BigDecimal getLineTotal() { return lineTotal; }
    public void setLineTotal(BigDecimal lineTotal) { this.lineTotal = lineTotal; } // thường không cần set trực tiếp

    public Order getOrder() { return order; }
    public void setOrder(Order order) { this.order = order; }

    public Product getProduct() { return product; }
    public void setProduct(Product product) { this.product = product; }

    public BigDecimal getUnitCost() { return unitCost; }
    public void setUnitCost(BigDecimal unitCost) { this.unitCost = unitCost; }

    public ProductVariant getVariant() {
        return variant;
    }

    public void setVariant(ProductVariant variant) {
        this.variant = variant;
    }

    @Override
    public String toString() {
        // ✅ tránh in order/product để không lazy-load/log dài
        return "OrderItem{" +
                "id=" + id +
                ", quantity=" + quantity +
                ", price=" + price +
                ", lineTotal=" + lineTotal +
                '}';
    }
}
