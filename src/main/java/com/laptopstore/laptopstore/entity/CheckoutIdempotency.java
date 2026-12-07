package com.laptopstore.laptopstore.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;

/**
 * [DEMO-4F-B] Khóa chống trùng cho "Mua ngay" (buy-now), đảm bảo bởi UNIQUE(user_id, idem_key) trong DB.
 *
 * <h3>Vòng đời</h3>
 * <ol>
 *   <li>Trang Mua ngay phát hành một khóa ngẫu nhiên (UUID) cho mỗi lần mở trang.</li>
 *   <li>Khi đặt hàng, bản ghi được INSERT <b>đầu tiên</b> trong cùng giao dịch tạo đơn. Request trùng khóa chạy song
 *       song bị chặn ở chỉ mục unique cho tới khi giao dịch đầu kết thúc.</li>
 *   <li>Cuối giao dịch, {@code order_id} được gán. Bản ghi chỉ tồn tại nếu đơn đã commit; giao dịch rollback (hết hàng,
 *       lỗi voucher, trùng mã đơn...) thì bản ghi cũng biến mất → khóa được dùng lại.</li>
 *   <li>Gửi lại cùng khóa + cùng nội dung → trả lại đơn cũ (không tạo mới). Cùng khóa + nội dung khác → từ chối.</li>
 * </ol>
 *
 * <p>Không dùng khóa ngoại tới {@code orders}/{@code users}: đơn bị hủy có thể bị xóa ({@code deleteOrderSafely}),
 * bản ghi ở lại để request cũ không tạo lại đơn. Không có TTL tự dọn (xem tài liệu 23).</p>
 */
@Entity
@Table(
        name = "checkout_idempotency",
        uniqueConstraints = @UniqueConstraint(name = "uk_checkout_idem_user_key", columnNames = {"user_id", "idem_key"})
)
public class CheckoutIdempotency {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "idem_key", nullable = false, length = 64)
    private String idemKey;

    /** SHA-256 (hex) của nội dung yêu cầu: sản phẩm, biến thể, số lượng, thanh toán, địa chỉ, voucher, đơn giá. */
    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "order_id")
    private Long orderId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected CheckoutIdempotency() {
    }

    public CheckoutIdempotency(Long userId, String idemKey, String requestHash) {
        this.userId = userId;
        this.idemKey = idemKey;
        this.requestHash = requestHash;
        this.createdAt = LocalDateTime.now();
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getIdemKey() { return idemKey; }
    public String getRequestHash() { return requestHash; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public LocalDateTime getCreatedAt() { return createdAt; }
}
