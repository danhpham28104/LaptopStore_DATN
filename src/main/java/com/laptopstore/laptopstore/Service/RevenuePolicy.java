package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.enums.OrderStatus;

import java.util.List;

/**
 * [DEMO-4B] Định nghĩa DUY NHẤT về việc trạng thái đơn nào được tính doanh thu.
 * Dashboard, Analytics và Inventory đều dùng chung lớp này để số liệu khớp nhau.
 *
 * <p>Quy ước ghi nhận (thống nhất trong toàn hệ thống):</p>
 * <ul>
 *   <li>Kỳ báo cáo theo <b>ngày đặt đơn</b> ({@code Order.createdAt}).</li>
 *   <li>Doanh thu thuần của một đơn = {@code Order.totalAmount} = Σ lineTotal − discount (voucher trừ đúng 1 lần).</li>
 *   <li>Đơn được tính doanh thu khi cửa hàng đã xác nhận (đã trừ kho) và chưa bị hủy/hoàn trả.</li>
 *   <li>Đơn đang có yêu cầu hoàn trả vẫn tính doanh thu nhưng được tách riêng là "doanh thu có rủi ro";
 *       khi Admin duyệt trả hàng (DA_HOAN_TRA) đơn rời khỏi doanh thu.</li>
 * </ul>
 */
public final class RevenuePolicy {

    private RevenuePolicy() {}

    /** Đơn được tính vào doanh thu thuần. */
    public static final List<OrderStatus> REVENUE_STATUSES = List.of(
            OrderStatus.DA_XAC_NHAN, OrderStatus.CHUAN_BI_HANG, OrderStatus.DANG_GIAO_HANG,
            OrderStatus.DA_GIAO_HANG, OrderStatus.HOAN_THANH, OrderStatus.YEU_CAU_HOAN_TRA);

    /** Đã giao tới khách (doanh thu đã thực hiện). */
    public static final List<OrderStatus> DELIVERED_STATUSES = List.of(
            OrderStatus.DA_GIAO_HANG, OrderStatus.HOAN_THANH, OrderStatus.YEU_CAU_HOAN_TRA);

    /** Đã xác nhận nhưng chưa giao xong. */
    public static final List<OrderStatus> IN_PROGRESS_STATUSES = List.of(
            OrderStatus.DA_XAC_NHAN, OrderStatus.CHUAN_BI_HANG, OrderStatus.DANG_GIAO_HANG);

    /** Chưa được cửa hàng xác nhận – KHÔNG tính doanh thu. */
    public static final List<OrderStatus> PENDING_STATUSES = List.of(
            OrderStatus.CHO_THANH_TOAN, OrderStatus.CHO_XAC_NHAN);

    /** Đã hủy – KHÔNG tính doanh thu. */
    public static final List<OrderStatus> CANCELLED_STATUSES = List.of(OrderStatus.DA_HUY);

    /** Đã hoàn trả / hoàn tiền – KHÔNG tính doanh thu. */
    public static final List<OrderStatus> RETURNED_STATUSES = List.of(OrderStatus.DA_HOAN_TRA, OrderStatus.DA_HOAN_TIEN);

    public static boolean countsAsRevenue(OrderStatus s) {
        return s != null && REVENUE_STATUSES.contains(s);
    }
}
