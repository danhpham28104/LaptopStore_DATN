package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.OrderStatusHistoryRepository;
import com.laptopstore.laptopstore.Repository.PaymentRepository;
import com.laptopstore.laptopstore.Repository.PaymentTransactionRepository;
import com.laptopstore.laptopstore.Service.PaymentReconciliation.State;
import com.laptopstore.laptopstore.dto.ReconciliationView;
import com.laptopstore.laptopstore.dto.ReconciliationView.Action;
import com.laptopstore.laptopstore.dto.ReconciliationView.PageResult;
import com.laptopstore.laptopstore.dto.ReconciliationView.Txn;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.OrderItem;
import com.laptopstore.laptopstore.entity.Payment;
import com.laptopstore.laptopstore.entity.PaymentTransaction;
import com.laptopstore.laptopstore.enums.OrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** [DEMO-5A-E] Đọc hồ sơ đối soát. KHÔNG ghi gì: mọi quyết định đi qua thao tác đơn hàng sẵn có (có lịch sử, có khóa). */
@Service
@Transactional(readOnly = true)
public class ReconciliationQueryService {

    private static final int MAX_PAGE = 1_000_000;

    private final OrderRepository orders;
    private final PaymentRepository payments;
    private final PaymentTransactionRepository ledger;
    private final OrderStatusHistoryRepository histories;
    private final OrderService orderService;

    public ReconciliationQueryService(OrderRepository orders, PaymentRepository payments, PaymentTransactionRepository ledger,
                                      OrderStatusHistoryRepository histories, OrderService orderService) {
        this.orders = orders;
        this.payments = payments;
        this.ledger = ledger;
        this.histories = histories;
        this.orderService = orderService;
    }

    /** Các đơn cần nhân viên xử lý về tiền, mới nhất trước. {@code transactions} và {@code history} để trống (xem {@link #get}). */
    public PageResult<ReconciliationView> list(State state, int page, int size) {
        return list(state, null, page, size);
    }

    /** Lọc danh sách đơn cần đối soát theo trạng thái và mã đơn/ID (chỉ đọc). */
    public PageResult<ReconciliationView> list(State state, String keyword, int page, int size) {
        String q = keyword == null ? "" : keyword.trim().toLowerCase(java.util.Locale.ROOT);
        String qNoHash = q.startsWith("#") ? q.substring(1).trim() : q;
        List<Order> all = payments.findNeedingReconciliation().stream().map(Payment::getOrder)
                .filter(o -> {
                    State s = PaymentReconciliation.stateOf(o);
                    if (!s.needsStaff() || (state != null && s != state)) return false;
                    if (qNoHash.isEmpty()) return true;
                    String code = o.getOrderCode() != null ? o.getOrderCode().toLowerCase(java.util.Locale.ROOT) : "";
                    String idStr = o.getId() != null ? String.valueOf(o.getId()) : "";
                    return code.contains(qNoHash) || idStr.contains(qNoHash);
                }).toList();
        int s = clampSize(size), p = clampPage(page);
        List<ReconciliationView> items = all.stream().skip((long) p * s).limit(s).map(o -> view(o, false)).toList();
        return new PageResult<>(items, p, s, all.size(), (all.size() + s - 1) / s);
    }

    public Optional<ReconciliationView> get(Long orderId) {
        return orders.findById(orderId).map(o -> view(o, true));
    }

    /** Tra cứu một đơn bất kỳ (kể cả chưa nhận tiền / đã thanh toán đủ) theo mã đơn hoặc ID (chỉ đọc). */
    public Optional<ReconciliationView> lookup(String query) {
        if (query == null || query.isBlank()) return Optional.empty();
        String trimmed = query.trim();
        Optional<Order> byCode = orders.findByOrderCodeIgnoreCase(trimmed);
        if (byCode.isPresent()) {
            return byCode.map(o -> view(o, true));
        }
        String numeric = trimmed.startsWith("#") ? trimmed.substring(1).trim() : trimmed;
        if (numeric.matches("\\d{1,18}")) {
            return orders.findById(Long.valueOf(numeric)).map(o -> view(o, true));
        }
        return Optional.empty();
    }

    /** Tiền đã vào nhưng không khớp đơn nào. */
    public PageResult<Txn> unmatched(int page, int size) {
        Page<PaymentTransaction> rows = ledger.findByOrderIdIsNullOrderByIdDesc(PageRequest.of(clampPage(page), clampSize(size)));
        return new PageResult<>(rows.map(ReconciliationQueryService::txn).getContent(), rows.getNumber(), rows.getSize(),
                rows.getTotalElements(), rows.getTotalPages());
    }

    private ReconciliationView view(Order o, boolean detail) {
        Payment p = o.getPayment();
        State state = PaymentReconciliation.stateOf(o);
        BigDecimal due = PaymentReconciliation.due(o), got = PaymentReconciliation.received(p);
        boolean closed = o.getOrderStatus() == OrderStatus.DA_HUY || state == State.REFUND_PENDING || state == State.REFUNDED;
        BigDecimal missing = closed || (p != null && p.getStatus() != null && p.getStatus().isPaid())
                ? BigDecimal.ZERO : due.subtract(got).max(BigDecimal.ZERO);
        BigDecimal excess = closed ? BigDecimal.ZERO : got.subtract(due).max(BigDecimal.ZERO);
        // Đơn PAID trước khi có cột received_amount: số tiền đã thu chính là tiền phải trả
        BigDecimal refund = state == State.REFUND_PENDING ? (got.signum() > 0 ? got : due)
                : state == State.SETTLED_WITH_EXCESS ? excess : BigDecimal.ZERO;
        List<PaymentTransaction> rows = ledger.findByOrderIdOrderByIdAsc(o.getId());
        return new ReconciliationView(o.getId(), o.getOrderCode(), o.getOrderStatus() == null ? null : o.getOrderStatus().name(),
                o.getOrderStatus() == null ? null : o.getOrderStatus().getDisplayName(),
                p == null || p.getMethod() == null ? null : p.getMethod().name(), p == null || p.getStatus() == null ? null : p.getStatus().name(),
                state.name(), state.label(), state.needsStaff(), reason(o, state),
                due, got, missing, excess, refund, o.isInventoryReserved() || o.isInventoryDeducted(),
                PaymentReconciliation.awaiting(o) && o.isInventoryReserved() ? orderService.reconciliationHoldUntil(o) : null,
                rows.isEmpty() ? null : rows.get(rows.size() - 1).getReceivedAt(), p == null ? null : p.getReconciliationNote(), actions(o, state, missing),
                detail ? rows.stream().map(ReconciliationQueryService::txn).toList() : List.of(),
                detail ? histories.findByOrderIdOrderByCreatedAtAsc(o.getId()).stream().map(h -> new ReconciliationView.Step(h.getOldStatus(),
                        h.getNewStatus(), h.getCreatedAt(), h.getUpdatedBy(), h.getNote())).toList() : List.of());
    }

    private static String reason(Order o, State state) {
        boolean cod = o.getPayment() != null && o.getPayment().getMethod() == com.laptopstore.laptopstore.enums.PaymentMethod.COD;
        return switch (state) {
            case UNDERPAID -> "Khách đã chuyển nhưng chưa đủ tiền.";
            case OVERPAID -> "Khách đã chuyển nhiều hơn tiền phải trả.";
            case NEEDS_REVIEW -> cod ? "Đơn COD nhưng có tiền chuyển khoản." : o.getOrderStatus() == OrderStatus.CHO_THANH_TOAN
                    ? "Đã nhận đủ tiền nhưng chưa xác nhận được (hết hàng)." : "Có tiền vào khi đơn không còn chờ thanh toán.";
            case SETTLED_WITH_EXCESS -> "Đơn đã thanh toán, khách chuyển thừa.";
            case REFUND_PENDING -> o.getOrderStatus() == OrderStatus.DA_HUY ? "Đơn đã hủy và có tiền của khách." : "Đơn hoàn trả chờ hoàn tiền.";
            default -> null;
        };
    }

    private List<Action> actions(Order o, State state, BigDecimal missing) {
        List<Action> out = new ArrayList<>();
        if (PaymentReconciliation.awaiting(o)) {
            if (missing.signum() > 0) {
                out.add(new Action("WAIT_TOP_UP", "Yêu cầu khách chuyển thêm " + missing.toPlainString() + " ₫", null, true, null));
            } else {
                String blocked = state == State.OVERPAID && !isAdmin() ? "Chỉ ADMIN được chấp nhận đơn thừa tiền" // [D-11]
                        : o.isInventoryReserved() || enoughStock(o) ? null : "Không còn đủ hàng";
                out.add(new Action("ACCEPT", "Chấp nhận thanh toán", OrderStatus.CHO_XAC_NHAN.name(), blocked == null, blocked));
            }
            out.add(new Action("CANCEL_FOR_REFUND", "Hủy đơn để hoàn tiền", OrderStatus.DA_HUY.name(), true, null));
        }
        if (state == State.REFUND_PENDING || state == State.SETTLED_WITH_EXCESS) {
            out.add(new Action("REFUND_OUTSIDE", "Hoàn tiền ngoài hệ thống (chưa có API hoàn tiền)", null, true, null));
        }
        return out;
    }

    /** Ước lượng để hiện nút; quyết định thật được kiểm tra lại dưới khóa khi bấm. */
    private static boolean enoughStock(Order o) {
        Map<String, Integer> need = new HashMap<>();
        for (OrderItem i : o.getOrderItems()) {
            if (i.getProduct() == null) return false;
            int total = need.merge(i.getVariant() != null ? "v" + i.getVariant().getId() : "p" + i.getProduct().getId(), i.getQuantity(), Integer::sum);
            if ((i.getVariant() != null ? i.getVariant().getAvailableStock() : i.getProduct().getAvailableStock()) < total) return false;
        }
        return true;
    }

    private static boolean isAdmin() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    private static Txn txn(PaymentTransaction t) {
        return new Txn(t.getTransactionId(), t.getSource(), t.getAmount(), t.getOutcome(), t.getOrderStatus(), t.getReceivedTotal(),
                t.getReceivedAt(), t.getOrderCodeReceived());
    }

    private static int clampPage(int page) { return Math.max(0, Math.min(page, MAX_PAGE)); }

    private static int clampSize(int size) { return Math.max(1, Math.min(size, 100)); }
}
