package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.ReturnRequestRepository;
import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.ReturnRequest;
import com.laptopstore.laptopstore.entity.User;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.ReturnStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * Quy trình đổi trả (DEMO-4A chuẩn hóa).
 *
 * <pre>
 * Khách gửi yêu cầu        : ReturnRequest PENDING   + Order DA_GIAO_HANG/HOAN_THANH -> YEU_CAU_HOAN_TRA
 * Admin duyệt              : ReturnRequest APPROVED  + Order -> DA_HOAN_TRA (hoàn kho 1 lần, thanh toán đã thu -> REFUND_PENDING)
 * Admin xác nhận hoàn tiền : ReturnRequest COMPLETED + Order -> DA_HOAN_TIEN (thanh toán -> REFUNDED)
 * Admin từ chối            : ReturnRequest REJECTED  + Order trở về ĐÚNG trạng thái trước yêu cầu (không đổi kho/tiền)
 * </pre>
 * Mọi thao tác khóa bản ghi (đơn hàng / yêu cầu) để chống bấm trùng và xử lý đồng thời.
 */
@Service
@Transactional
public class ReturnRequestService {

    private static final Logger log = LoggerFactory.getLogger(ReturnRequestService.class);
    static final int MAX_REASON_LENGTH = 1000;

    private final ReturnRequestRepository returnRequestRepository;
    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final OrderService orderService;

    public ReturnRequestService(ReturnRequestRepository returnRequestRepository,
                                OrderRepository orderRepository,
                                UserRepository userRepository,
                                OrderService orderService) {
        this.returnRequestRepository = returnRequestRepository;
        this.orderRepository = orderRepository;
        this.userRepository = userRepository;
        this.orderService = orderService;
    }

    /**
     * Tạo yêu cầu đổi trả từ khách hàng.
     * Gọi trùng (bấm 2 lần / refresh) khi yêu cầu vẫn đang chờ xử lý -> trả lại chính yêu cầu đó, không tạo thêm.
     */
    public ReturnRequest createReturnRequest(Long orderId, Long userId, String reason) {
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy đơn hàng #" + orderId));

        if (order.getUser() == null || userId == null || !order.getUser().getId().equals(userId)) {
            throw new SecurityException("Đơn hàng này không thuộc về tài khoản của bạn.");
        }

        Optional<ReturnRequest> existing = returnRequestRepository.findByOrder_Id(orderId);
        if (existing.isPresent()) {
            if (existing.get().getStatus() == ReturnStatus.PENDING) {
                return existing.get();
            }
            throw new IllegalStateException("Đơn hàng này đã có yêu cầu trả hàng ("
                    + existing.get().getStatus().getDisplayName() + "), không thể gửi lại.");
        }

        if (order.getOrderStatus() != OrderStatus.DA_GIAO_HANG
                && order.getOrderStatus() != OrderStatus.HOAN_THANH) {
            throw new IllegalStateException("Chỉ đơn hàng Đã giao hàng hoặc Hoàn thành mới có thể tạo yêu cầu trả hàng.");
        }
        if (!orderService.isOrderEligibleForReturn(order)) {
            throw new IllegalStateException("Đã quá thời hạn " + orderService.getReturnWindowDays()
                    + " ngày kể từ khi nhận hàng, không thể yêu cầu trả hàng.");
        }

        String cleanReason = reason == null ? "" : reason.strip();
        if (cleanReason.isEmpty()) {
            throw new IllegalArgumentException("Vui lòng nhập lý do trả hàng.");
        }
        if (cleanReason.length() > MAX_REASON_LENGTH) {
            cleanReason = cleanReason.substring(0, MAX_REASON_LENGTH);
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy người dùng #" + userId));

        ReturnRequest req = returnRequestRepository.save(
                new ReturnRequest(order, user, cleanReason, order.getTotalAmount()));

        // Chuyển trạng thái đơn hàng qua OrderService để kiểm tra luồng & ghi lịch sử
        orderService.updateOrderStatus(orderId, OrderStatus.YEU_CAU_HOAN_TRA, user.getUsername(), cleanReason);
        log.info("[Return] Tạo yêu cầu #{} cho đơn {}", req.getId(), order.getOrderCode());
        return req;
    }

    /** Admin duyệt: nhận lại hàng, hoàn kho đúng 1 lần, thanh toán đã thu chuyển chờ hoàn tiền. */
    public ReturnRequest approveReturnRequest(Long returnRequestId, String adminNote) {
        return approveReturnRequest(returnRequestId, adminNote, "Admin");
    }

    public ReturnRequest approveReturnRequest(Long returnRequestId, String adminNote, String actor) {
        ReturnRequest req = lockRequest(returnRequestId);
        if (req.getStatus() != ReturnStatus.PENDING) {
            throw new IllegalStateException("Yêu cầu này đã được xử lý trước đó (" + req.getStatus().getDisplayName() + ").");
        }
        Order order = orderRepository.findByIdForUpdate(req.getOrder().getId())
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy đơn hàng của yêu cầu."));
        if (order.getOrderStatus() != OrderStatus.YEU_CAU_HOAN_TRA) {
            throw new IllegalStateException("Đơn " + order.getOrderCode() + " không ở trạng thái Yêu cầu hoàn trả.");
        }
        orderService.updateOrderStatus(order.getId(), OrderStatus.DA_HOAN_TRA, actor,
                adminNote != null && !adminNote.isBlank() ? adminNote : "Duyệt yêu cầu trả hàng #" + req.getId());
        req.setStatus(ReturnStatus.APPROVED);
        req.setAdminNote(adminNote);
        return returnRequestRepository.save(req);
    }

    /** Admin xác nhận đã hoàn tiền cho khách: đơn -> DA_HOAN_TIEN, yêu cầu -> COMPLETED. */
    public ReturnRequest markRefunded(Long returnRequestId, String adminNote, String actor) {
        ReturnRequest req = lockRequest(returnRequestId);
        if (req.getStatus() == ReturnStatus.COMPLETED) {
            return req; // idempotent
        }
        if (req.getStatus() != ReturnStatus.APPROVED) {
            throw new IllegalStateException("Chỉ yêu cầu đã duyệt mới được xác nhận hoàn tiền.");
        }
        orderService.updateOrderStatus(req.getOrder().getId(), OrderStatus.DA_HOAN_TIEN, actor,
                adminNote != null && !adminNote.isBlank() ? adminNote : "Đã hoàn tiền cho yêu cầu #" + req.getId());
        req.setStatus(ReturnStatus.COMPLETED);
        if (adminNote != null && !adminNote.isBlank()) req.setAdminNote(adminNote);
        return returnRequestRepository.save(req);
    }

    /** Từ chối: đơn trở về trạng thái trước yêu cầu (Đã giao hàng / Hoàn thành), không đổi kho/thanh toán. */
    public ReturnRequest rejectReturnRequest(Long returnRequestId, String adminNote) {
        return rejectReturnRequest(returnRequestId, adminNote, "Admin");
    }

    public ReturnRequest rejectReturnRequest(Long returnRequestId, String adminNote, String actor) {
        ReturnRequest req = lockRequest(returnRequestId);
        if (req.getStatus() != ReturnStatus.PENDING) {
            throw new IllegalStateException("Yêu cầu này đã được xử lý trước đó (" + req.getStatus().getDisplayName() + ").");
        }
        orderService.revertReturnRequest(req.getOrder().getId(), actor, adminNote);
        req.setStatus(ReturnStatus.REJECTED);
        req.setAdminNote(adminNote);
        return returnRequestRepository.save(req);
    }

    @Transactional(readOnly = true)
    public Optional<ReturnRequest> findByOrderId(Long orderId) {
        return returnRequestRepository.findByOrder_Id(orderId);
    }

    @Transactional(readOnly = true)
    public List<ReturnRequest> getAllReturnRequests() {
        return returnRequestRepository.findAllByOrderByCreatedAtDesc();
    }

    private ReturnRequest lockRequest(Long id) {
        return returnRequestRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy yêu cầu #" + id));
    }
}
