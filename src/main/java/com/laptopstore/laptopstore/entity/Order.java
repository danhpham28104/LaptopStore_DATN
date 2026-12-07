package com.laptopstore.laptopstore.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;

import com.laptopstore.laptopstore.enums.OrderStatus;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

// [DEMO-5A hardening] Chỉ UPDATE cột thực sự đổi: lưu đánh giá/ẩn hiện/ghi chú từ bản đọc cũ không ghi đè trạng thái của giao dịch khác
@org.hibernate.annotations.DynamicUpdate
@Entity
@Table(name = "orders")
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 50, unique = true)
    private String orderCode; // ví dụ: DH20241201-1234


    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    @JsonIgnore
    private User user;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<OrderItem> orderItems = new ArrayList<>();

    @Column(length = 255)
    private String shippingAddress;

    @Column(length = 100)
    private String receiverName;

    @Column(length = 20)
    private String receiverPhone;

    @ManyToOne
    @JoinColumn(name = "voucher_id")
    private Voucher voucher;  // Mã giảm giá đã áp dụng

    @Column(precision = 10, scale = 2)
    private BigDecimal discount = BigDecimal.ZERO;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal totalAmount = BigDecimal.ZERO;

    @Convert(converter = com.laptopstore.laptopstore.config.OrderStatusConverter.class)
    @Column(length = 30, nullable = false)
    private OrderStatus orderStatus = OrderStatus.CHO_XAC_NHAN;

    // 🔹 Cờ đánh dấu đơn hàng đã được trừ tồn kho vật lý hay chưa (chống trừ kho hoặc hoàn kho nhiều lần)
    @Column(name = "inventory_deducted", nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
    private Boolean inventoryDeducted = false;

    // 🔹 Cờ đánh dấu đơn hàng đang giữ tồn kho tạm (reservedStock) trong khi chờ thanh toán / chờ xác nhận
    @Column(name = "inventory_reserved")
    private Boolean inventoryReserved = false;

    // 🔹 Cờ đánh dấu voucher của đơn hàng đã được hoàn lượt khi hủy hay chưa (idempotent)
    @Column(name = "voucher_refunded")
    private Boolean voucherRefunded = false;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @OneToOne(mappedBy = "order", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    private Payment payment;

    // 🔹 OTP Verification
    @Column(nullable = false)
    private Boolean otpVerified = false;

    // 🔹 Thời hạn thanh toán (cho QR payment)
    @Column
    private LocalDateTime paymentDeadline;

    // 🔹 Ghi chú nội bộ cho Admin
    @Column(name = "admin_note", columnDefinition = "TEXT")
    private String adminNote;

    public String getAdminNote() {
        return adminNote;
    }

    public void setAdminNote(String adminNote) {
        this.adminNote = adminNote;
    }

    public Payment getPayment() {
        return payment;
    }

    public void setPayment(Payment payment) {
        this.payment = payment;
        if (payment != null) payment.setOrder(this);
    }

    public Boolean getOtpVerified() {
        return otpVerified;
    }

    public void setOtpVerified(Boolean otpVerified) {
        this.otpVerified = otpVerified;
    }

    public LocalDateTime getPaymentDeadline() {
        return paymentDeadline;
    }

    public void setPaymentDeadline(LocalDateTime paymentDeadline) {
        this.paymentDeadline = paymentDeadline;
    }

    public Order() {}

    public Order(Long id, String orderCode, User user, List<OrderItem> orderItems, String shippingAddress, String receiverName, String receiverPhone, Voucher voucher, BigDecimal discount, BigDecimal totalAmount, OrderStatus orderStatus, LocalDateTime createdAt, Payment payment) {
        this.id = id;
        this.orderCode = orderCode;
        this.user = user;
        this.orderItems = orderItems;
        this.shippingAddress = shippingAddress;
        this.receiverName = receiverName;
        this.receiverPhone = receiverPhone;
        this.voucher = voucher;
        this.discount = discount;
        this.totalAmount = totalAmount;
        this.orderStatus = orderStatus;
        this.createdAt = createdAt;
        this.payment = payment;
    }

    // ===== Helper methods =====
    public void addItem(OrderItem item) {
        if (item != null) {
            orderItems.add(item);
            item.setOrder(this);
        }
    }

    public void removeItem(OrderItem item) {
        if (item != null) {
            orderItems.remove(item);
            item.setOrder(null);
        }
    }

    public void recalcTotal() {
        BigDecimal sum = BigDecimal.ZERO;
        for (OrderItem item : orderItems) {
            if (item.getLineTotal() != null) {
                sum = sum.add(item.getLineTotal());
            }
        }
        this.totalAmount = sum;
    }

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getOrderCode() {
        return orderCode;
    }

    public void setOrderCode(String orderCode) {
        this.orderCode = orderCode;
    }

    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal totalAmount) { this.totalAmount = totalAmount; }


    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }

    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }

    public List<OrderItem> getOrderItems() { return orderItems; }
    public void setOrderItems(List<OrderItem> orderItems) {
        this.orderItems = (orderItems != null) ? orderItems : new ArrayList<>();
    }

    public String getShippingAddress() { return shippingAddress; }
    public void setShippingAddress(String shippingAddress) { this.shippingAddress = shippingAddress; }

    public String getReceiverName() { return receiverName; }
    public void setReceiverName(String receiverName) { this.receiverName = receiverName; }

    public String getReceiverPhone() { return receiverPhone; }
    public void setReceiverPhone(String receiverPhone) { this.receiverPhone = receiverPhone; }

    public BigDecimal getDiscount() {
        return discount;
    }
    public void setDiscount(BigDecimal discount) {
        this.discount = discount;
    }



    public Voucher getVoucher() {
        return voucher;
    }

    public void setVoucher(Voucher voucher) {
        this.voucher = voucher;
    }

    public OrderStatus getOrderStatus() {
        return orderStatus;
    }

    public void setOrderStatus(OrderStatus orderStatus) {
        this.orderStatus = orderStatus;
    }

    public Boolean getInventoryDeducted() {
        return inventoryDeducted != null ? inventoryDeducted : false;
    }

    public boolean isInventoryDeducted() {
        return Boolean.TRUE.equals(inventoryDeducted);
    }

    public void setInventoryDeducted(Boolean inventoryDeducted) {
        this.inventoryDeducted = Boolean.TRUE.equals(inventoryDeducted);
    }

    public Boolean getInventoryReserved() {
        return inventoryReserved != null ? inventoryReserved : false;
    }

    public boolean isInventoryReserved() {
        return Boolean.TRUE.equals(inventoryReserved);
    }

    public void setInventoryReserved(Boolean inventoryReserved) {
        this.inventoryReserved = Boolean.TRUE.equals(inventoryReserved);
    }

    public boolean isVoucherRefunded() {
        return Boolean.TRUE.equals(voucherRefunded);
    }

    public void setVoucherRefunded(Boolean voucherRefunded) {
        this.voucherRefunded = Boolean.TRUE.equals(voucherRefunded);
    }

    public boolean isLockedForEdit() {
        return orderStatus != null && orderStatus.isLockedForEdit();
    }

    @Override
    public String toString() {
        return "Order{" +
                "id=" + id +
                ", user=" + user +
                ", orderItems=" + orderItems +
                ", shippingAddress='" + shippingAddress + '\'' +
                ", receiverName='" + receiverName + '\'' +
                ", receiverPhone='" + receiverPhone + '\'' +
                ", voucher=" + voucher +
                ", discount=" + discount +
                ", totalAmount=" + totalAmount +
                ", orderStatus='" + orderStatus + '\'' +
                ", createdAt=" + createdAt +
                ", payment=" + payment +
                '}';
    }
}
