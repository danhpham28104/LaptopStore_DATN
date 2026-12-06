package com.laptopstore.laptopstore.entity;


import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "payment")
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 🔹 Liên kết với Order
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    // 🔹 Phương thức thanh toán (COD, MOMO,...)
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PaymentMethod method;

    // 🔹 Trạng thái giao dịch
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PaymentStatus status = PaymentStatus.PENDING;

    // 🔹 Tổng tiền thanh toán
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    // 🔹 Mã giao dịch (từ MoMo, VNPay,...)
    @Column(length = 100, unique = true)
    private String transactionId;

    // 🔹 QR Code URL và Data (cho hiển thị QR)
    @Column(length = 500)
    private String qrCodeUrl;

    @Column(columnDefinition = "LONGTEXT")
    private String qrCodeData;

    // 🔹 Đánh dấu giao dịch mô phỏng DEMO (tách biệt hoàn toàn với giao dịch ngân hàng thật)
    @Column(name = "simulated_demo", nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
    private Boolean simulatedDemo = false;

    // 🔹 Số tiền thực nhận từ webhook / đối soát (phát hiện thanh toán thiếu hoặc thừa)
    @Column(name = "received_amount", precision = 19, scale = 2)
    private BigDecimal receivedAmount;

    // 🔹 Ghi chú đối soát (thanh toán thiếu/thừa, giao dịch đến muộn sau khi hủy đơn, hoặc mô phỏng DEMO)
    @Column(name = "reconciliation_note", length = 500)
    private String reconciliationNote;

    @CreationTimestamp
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;

    // ===== Getter & Setter =====
    public Long getId() { return id; }

    public Order getOrder() { return order; }
    public void setOrder(Order order) { this.order = order; }

    public PaymentMethod getMethod() { return method; }
    public void setMethod(PaymentMethod method) { this.method = method; }

    public PaymentStatus getStatus() { return status; }
    public void setStatus(PaymentStatus status) { this.status = status; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public String getTransactionId() { return transactionId; }
    public void setTransactionId(String transactionId) { this.transactionId = transactionId; }

    public String getQrCodeUrl() { return qrCodeUrl; }
    public void setQrCodeUrl(String qrCodeUrl) { this.qrCodeUrl = qrCodeUrl; }

    public String getQrCodeData() { return qrCodeData; }
    public void setQrCodeData(String qrCodeData) { this.qrCodeData = qrCodeData; }

    public boolean isSimulatedDemo() { return Boolean.TRUE.equals(simulatedDemo); }
    public Boolean getSimulatedDemo() { return simulatedDemo != null ? simulatedDemo : false; }
    public void setSimulatedDemo(Boolean simulatedDemo) { this.simulatedDemo = Boolean.TRUE.equals(simulatedDemo); }

    public BigDecimal getReceivedAmount() { return receivedAmount; }
    public void setReceivedAmount(BigDecimal receivedAmount) { this.receivedAmount = receivedAmount; }

    public String getReconciliationNote() { return reconciliationNote; }
    public void setReconciliationNote(String reconciliationNote) { this.reconciliationNote = reconciliationNote; }

    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }

    public void setId(Long id) {
        this.id = id;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    @Override
    public String toString() {
        return "Payment{" +
                "id=" + id +
                ", method=" + method +
                ", status=" + status +
                ", amount=" + amount +
                ", transactionId='" + transactionId + '\'' +
                '}';
    }
}
