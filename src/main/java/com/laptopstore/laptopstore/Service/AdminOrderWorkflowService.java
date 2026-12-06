package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.ReturnRequest;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.ReturnStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * [DEMO-4A] Cổng duy nhất cho thao tác đổi trạng thái đơn từ màn hình Admin/Sale.
 * <ul>
 *   <li>Không cho Admin tự đặt "Yêu cầu hoàn trả" (phải do khách gửi, có ReturnRequest).</li>
 *   <li>"Đã hoàn trả" / "Đã hoàn tiền" đi qua ReturnRequestService để Order và ReturnRequest luôn đồng bộ.</li>
 *   <li>Không xác nhận đơn chưa hoàn tất OTP (đơn có thể là đơn bỏ ngang/giả mạo).</li>
 * </ul>
 * OrderService.updateOrderStatus vẫn là nơi duy nhất thực thi state machine + kho + thanh toán.
 */
@Service
public class AdminOrderWorkflowService {

    private final OrderService orderService;
    private final ReturnRequestService returnRequestService;
    private final OrderRepository orderRepository;

    public AdminOrderWorkflowService(OrderService orderService,
                                     ReturnRequestService returnRequestService,
                                     OrderRepository orderRepository) {
        this.orderService = orderService;
        this.returnRequestService = returnRequestService;
        this.orderRepository = orderRepository;
    }

    @Transactional(rollbackFor = Exception.class)
    public Order changeStatus(Long orderId, OrderStatus target, String actor, String note) {
        if (target == null) {
            throw new IllegalArgumentException("Trạng thái đích không hợp lệ.");
        }
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy đơn hàng #" + orderId));

        switch (target) {
            case YEU_CAU_HOAN_TRA:
                throw new IllegalStateException("Yêu cầu hoàn trả phải do khách hàng gửi từ trang đơn hàng.");
            case DA_HOAN_TRA: {
                ReturnRequest req = returnRequestService.findByOrderId(orderId)
                        .orElseThrow(() -> new IllegalStateException("Đơn chưa có yêu cầu trả hàng để duyệt."));
                if (req.getStatus() == ReturnStatus.PENDING) {
                    returnRequestService.approveReturnRequest(req.getId(), note, actor);
                } else if (order.getOrderStatus() != OrderStatus.DA_HOAN_TRA) {
                    throw new IllegalStateException("Yêu cầu trả hàng đã ở trạng thái " + req.getStatus().getDisplayName() + ".");
                }
                return orderRepository.findById(orderId).orElse(order);
            }
            case DA_HOAN_TIEN: {
                ReturnRequest req = returnRequestService.findByOrderId(orderId)
                        .orElseThrow(() -> new IllegalStateException("Đơn chưa có yêu cầu trả hàng."));
                returnRequestService.markRefunded(req.getId(), note, actor);
                return orderRepository.findById(orderId).orElse(order);
            }
            case DA_XAC_NHAN:
                if (order.getOrderStatus() != OrderStatus.DA_XAC_NHAN && !Boolean.TRUE.equals(order.getOtpVerified())) {
                    throw new IllegalStateException("Đơn " + order.getOrderCode()
                            + " chưa được khách xác thực OTP, không thể xác nhận.");
                }
                return orderService.updateOrderStatus(orderId, target, actor, note);
            default:
                return orderService.updateOrderStatus(orderId, target, actor, note);
        }
    }
}
