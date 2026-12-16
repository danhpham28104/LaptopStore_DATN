package com.laptopstore.laptopstore.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * [DEMO-5A-E] Hồ sơ đối soát của một đơn – chỉ đọc, dành cho ADMIN/SALE. Không chứa họ tên, số điện thoại, địa chỉ khách.
 *
 * @param state            {@link com.laptopstore.laptopstore.Service.PaymentReconciliation.State}
 * @param needsStaff       cần nhân viên can thiệp
 * @param amountMissing    còn thiếu (0 nếu không thiếu hoặc đơn không còn chờ thanh toán)
 * @param amountExcess     thừa so với tiền phải trả
 * @param amountToRefund   số tiền hệ thống biết chắc là PHẢI hoàn (chưa hoàn); 0 khi nhân viên chưa quyết định
 * @param inventoryHeld    hàng đang được giữ/đã trừ cho đơn
 * @param holdUntil        thời điểm hàng giữ sẽ bị nhả (chỉ khi đang chờ đối soát và còn giữ)
 * @param actions          việc nhân viên làm được ngay
 * @param transactions     sổ giao dịch; rỗng với đơn trước DEMO-5A-E (khi đó xem {@code note})
 * @param history          lịch sử trạng thái đơn
 */
public record ReconciliationView(Long orderId, String orderCode, String orderStatus, String orderStatusLabel,
                                 String paymentMethod, String paymentStatus,
                                 String state, String stateLabel, boolean needsStaff, String reason,
                                 BigDecimal amountDue, BigDecimal amountReceived, BigDecimal amountMissing,
                                 BigDecimal amountExcess, BigDecimal amountToRefund,
                                 boolean inventoryHeld, LocalDateTime holdUntil, LocalDateTime lastReceivedAt,
                                 String note, List<Action> actions, List<Txn> transactions, List<Step> history,
                                 boolean unverifiedCollection, String refundBasis, LocalDateTime completedAt) {

    /** @param enabled false kèm {@code blockedReason} nếu hiện chưa làm được */
    public record Action(String code, String label, String targetStatus, boolean enabled, String blockedReason) {}

    public record Txn(String transactionId, String source, BigDecimal amount, String outcome, String orderStatusAtReceipt,
                      BigDecimal receivedTotal, LocalDateTime receivedAt, String orderCodeReceived) {}

    public record Step(String from, String to, LocalDateTime at, String by, String note) {}

    public record PageResult<T>(List<T> items, int page, int size, long totalItems, int totalPages) {}
}
