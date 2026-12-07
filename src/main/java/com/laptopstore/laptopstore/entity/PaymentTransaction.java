package com.laptopstore.laptopstore.entity;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * [DEMO-5A-E] Sổ giao dịch: MỘT DÒNG cho mỗi lần tiền vào tài khoản. Chỉ thêm, không sửa số tiền, không xóa.
 *
 * <ul>
 *   <li>{@code UNIQUE(transaction_id)} là bảo đảm cuối cùng: một giao dịch ngân hàng chỉ có tác động tài chính một lần, kể cả khi hai
 *       webhook đến đồng thời cho hai đơn khác nhau.</li>
 *   <li>{@code order_id} NULL = tiền đã vào nhưng không khớp đơn nào – vẫn phải có bằng chứng để nhân viên tra soát.</li>
 *   <li>Ghi trong CÙNG giao dịch với {@code Payment.receivedAmount}, dưới khóa đơn.</li>
 * </ul>
 *
 * <p>Không có khóa ngoại tới {@code orders}. {@code outcome} là chuỗi, không phải enum của database, để thêm giá trị mới không cần đổi
 * schema.</p>
 */
@Entity
@Table(name = "payment_transaction",
        uniqueConstraints = @UniqueConstraint(name = "uk_payment_transaction_txn", columnNames = "transaction_id"),
        indexes = @Index(name = "idx_payment_transaction_order", columnList = "order_id"))
public class PaymentTransaction {

    public static final int TXN_MAX = 100;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Mã giao dịch của cổng thanh toán. */
    @Column(name = "transaction_id", nullable = false, updatable = false, length = TXN_MAX)
    private String transactionId;

    /** SEPAY (tiền thật) hoặc DEMO (mô phỏng). */
    @Column(nullable = false, updatable = false, length = 20)
    private String source;

    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    /** Nội dung/mã đơn mà cổng gửi, nguyên văn. */
    @Column(name = "order_code_received", updatable = false)
    private String orderCodeReceived;

    @Column(name = "order_id")
    private Long orderId;

    /** Kết quả xử lý lúc nhận: PAID, UNDERPAID, OVERPAID, LATE_AFTER_CANCEL, EXTRA_AFTER_PAID, WRONG_STATE, OUT_OF_STOCK, UNMATCHED. */
    @Column(nullable = false, length = 30)
    private String outcome;

    /** Trạng thái đơn lúc nhận tiền. */
    @Column(name = "order_status", length = 30)
    private String orderStatus;

    /** Tổng đã nhận của đơn SAU giao dịch này. */
    @Column(name = "received_total", precision = 19, scale = 2)
    private BigDecimal receivedTotal;

    @Column(name = "received_at", nullable = false, updatable = false)
    private LocalDateTime receivedAt;

    protected PaymentTransaction() {
    }

    public PaymentTransaction(String transactionId, String source, BigDecimal amount, String orderCodeReceived) {
        this.transactionId = transactionId;
        this.source = source;
        this.amount = amount;
        this.orderCodeReceived = orderCodeReceived == null || orderCodeReceived.length() <= 255
                ? orderCodeReceived : orderCodeReceived.substring(0, 255);
        this.outcome = "UNMATCHED";
        this.receivedAt = LocalDateTime.now();
    }

    /** Gắn vào đơn (giao dịch mới, hoặc giao dịch trước đây chưa khớp đơn nào). Đã gắn rồi thì không gắn lại. */
    public void attach(Order order, String outcome, BigDecimal receivedTotal) {
        if (orderId != null) throw new IllegalStateException("Giao dịch " + transactionId + " đã thuộc đơn #" + orderId);
        this.orderId = order.getId();
        this.orderStatus = order.getOrderStatus() != null ? order.getOrderStatus().name() : null;
        this.outcome = outcome;
        this.receivedTotal = receivedTotal;
    }

    public Long getId() { return id; }
    public String getTransactionId() { return transactionId; }
    public String getSource() { return source; }
    public BigDecimal getAmount() { return amount; }
    public String getOrderCodeReceived() { return orderCodeReceived; }
    public Long getOrderId() { return orderId; }
    public String getOutcome() { return outcome; }
    public String getOrderStatus() { return orderStatus; }
    public BigDecimal getReceivedTotal() { return receivedTotal; }
    public LocalDateTime getReceivedAt() { return receivedAt; }
}
