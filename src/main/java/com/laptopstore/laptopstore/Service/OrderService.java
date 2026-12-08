package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import com.laptopstore.laptopstore.enums.PaymentStatus;
import com.laptopstore.laptopstore.enums.StockLogType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import org.springframework.beans.factory.annotation.Value;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    @Autowired private CartRepository cartRepository;
    @Autowired private CartItemRepository cartItemRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private VoucherUsageRepository voucherUsageRepository;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private ProductVariantRepository productVariantRepository;
    @Autowired private StockLogService stockLogService;
    @Autowired private OrderStatusHistoryRepository orderStatusHistoryRepository;
    @Autowired private VoucherService voucherService;
    @Autowired private StockLogRepository stockLogRepository;
    /** [DEMO-4E-A] Bộ sinh mã đơn (bắt buộc). Unit test thuần Mockito phải tự gán – không có fallback im lặng. */
    @Autowired private OrderCodeGenerator orderCodeGenerator;
    /** [DEMO-5A] Giá bán hiệu lực và lượt dùng khuyến mãi (null chỉ trong unit test Mockito thuần: coi như không có khuyến mãi). */
    @Autowired private PricingService pricingService;
    @Autowired private PromotionUsageService promotionUsageService;
    /** [DEMO-5A-E, D-9] Số phút giữ hàng THÊM sau hạn thanh toán cho đơn đã nhận tiền nhưng chưa khớp. Bắt buộc có trong cấu hình. */
    private int reconciliationHoldMinutes;

    @Value("${app.payment.reconciliation.hold-minutes}")
    void setReconciliationHoldMinutes(int minutes) {
        if (minutes < 0 || minutes > 24 * 60) { // không giữ hàng vô thời hạn vì gõ nhầm cấu hình
            throw new IllegalArgumentException("app.payment.reconciliation.hold-minutes phải từ 0 đến 1440 phút, đang là " + minutes);
        }
        this.reconciliationHoldMinutes = minutes;
    }

    @Value("${order.payment-deadline-minutes:15}")
    private int paymentDeadlineMinutes = 15;
    /** [DEMO-5A hardening] Khóa + nạp lại tồn kho (null chỉ trong unit test Mockito thuần). */
    @Autowired(required = false) private InventoryLockService inventoryLockService;
    /** [DEMO-4F-B] Khóa chống trùng Mua ngay (null trong unit test Mockito – chỉ dùng khi có claim). */
    @Autowired(required = false) private com.laptopstore.laptopstore.Repository.CheckoutIdempotencyRepository checkoutIdempotencyRepository;

    /** [DEMO-4F-B] Yêu cầu "giữ chỗ" khóa chống trùng trong cùng giao dịch tạo đơn Mua ngay. */
    public record BuyNowClaim(Long userId, String key, String requestHash) {}

    /** [DEMO-5A hardening] Không giữ được khóa chống trùng vì MỘT REQUEST CÙNG KHÓA đang chạy (khác với hệ thống bận nói chung). */
    static class BuyNowClaimBusyException extends org.springframework.dao.ConcurrencyFailureException {
        BuyNowClaimBusyException(Throwable cause) { super("Khóa chống trùng Mua ngay đang được xử lý", cause); }
    }
    /** [DEMO-4E post-review 2] Dùng để tách bản Cart cũ (open-in-view) trước khi đọc lại dưới khóa. */
    @jakarta.persistence.PersistenceContext private jakarta.persistence.EntityManager entityManager;


    /** [DEMO-5C-0] null chỉ trong unit test Mockito thuần. */
    @Autowired(required = false) private OnlinePaymentGate onlinePaymentGate;

    /** [DEMO-5C-0] Mọi đường tạo đơn đều qua đây: chưa nhận được chuyển khoản thì không tạo đơn chờ chuyển khoản. */
    private void requireOnlinePaymentAllowed(PaymentMethod method) {
        if (onlinePaymentGate != null) onlinePaymentGate.requireAllowed(method);
    }

    @Value("${order.return-window-days:7}")
    private int returnWindowDays = 7;

    public int getReturnWindowDays() {
        return returnWindowDays;
    }

    // =========================================================================
    // 🔹 HELPER KIỂM TRA TRẠNG THÁI & KHÓA DỮ LIỆU ĐƠN HÀNG
    // =========================================================================

    /**
     * Kiểm tra tính hợp lệ của bước chuyển trạng thái theo luồng chuẩn hóa.
     */
    public boolean isValidTransition(OrderStatus currentStatus, OrderStatus targetStatus) {
        if (currentStatus == null || targetStatus == null) {
            return false;
        }
        return currentStatus.canTransitionTo(targetStatus);
    }

    /**
     * Validate bước chuyển trạng thái trước khi cập nhật.
     * Không cho phép chuyển lùi, nhảy bước hoặc chuyển sang trạng thái không hợp lệ.
     */
    public void validateStatusTransition(OrderStatus currentStatus, OrderStatus targetStatus) {
        if (currentStatus == null || targetStatus == null) {
            throw new IllegalArgumentException("Trạng thái đơn hàng không hợp lệ.");
        }
        if (currentStatus == targetStatus) {
            return;
        }
        if (!currentStatus.canTransitionTo(targetStatus)) {
            throw new IllegalStateException(String.format(
                    "Không thể chuyển trạng thái đơn hàng từ '%s' (%s) sang '%s' (%s). Luồng hợp lệ tiếp theo: %s",
                    currentStatus.getDisplayName(), currentStatus.name(),
                    targetStatus.getDisplayName(), targetStatus.name(),
                    currentStatus.getAllowedNextStatuses().isEmpty()
                            ? "Không còn (trạng thái kết thúc)"
                            : currentStatus.getAllowedNextStatuses().stream()
                                    .map(s -> s.getDisplayName() + " [" + s.name() + "]")
                                    .reduce((a, b) -> a + ", " + b).orElse("")
            ));
        }
    }

    /**
     * Khóa chỉnh sửa dữ liệu khi đơn hàng đã hoàn tất (HOAN_THANH) hoặc ở trạng thái ngoại lệ/hủy.
     * Chỉ cho phép xử lý quy trình hoàn trả.
     */
    public void validateOrderEditable(Order order) {
        if (order == null) {
            throw new IllegalArgumentException("Không tìm thấy đơn hàng.");
        }
        if (order.isLockedForEdit()) {
            throw new IllegalStateException(
                    "Đơn hàng " + order.getOrderCode() + " đang ở trạng thái '"
                            + order.getOrderStatus().getDisplayName()
                            + "', dữ liệu đã bị khóa (không cho phép sửa thông tin đơn, sản phẩm hay số lượng). "
                            + "Chỉ cho phép xử lý quy trình hoàn trả nếu đủ điều kiện.");
        }
    }

    // =========================================================================
    // 🔹 NGHIỆP VỤ TRỪ KHO (KHI CHUYỂN SANG DA_XAC_NHAN) & HOÀN KHO TỰ ĐỘNG
    // =========================================================================

    /**
     * Kiểm tra tồn kho và trừ kho ngay lập tức khi đơn hàng chuyển sang DA_XAC_NHAN.
     * - Kiểm tra tồn kho tất cả sản phẩm trước khi trừ để tránh overselling.
     * - Idempotent: nếu inventoryDeducted = true thì không trừ kho thêm lần nữa.
     * - Ghi lịch sử xuất kho (StockLogType.EXPORT_ORDER).
     */
    /**
     * [DEMO-4B, sửa ở DEMO-4E-C] Giá nhập hiện hành: ưu tiên biến thể, sau đó sản phẩm; {@code null} nếu chưa có dữ liệu.
     * <ul>
     *   <li>{@code null} = CHƯA CÓ DỮ LIỆU → không bao giờ coi là 0 (dòng hàng thiếu giá vốn).</li>
     *   <li>{@code 0} = giá vốn đã biết bằng 0 (ví dụ hàng tặng) – chỉ ghi được qua API khi Admin xác nhận
     *       {@code confirmZero}. Trước DEMO-4E-C, 0 bị coi như chưa có dữ liệu.</li>
     *   <li>Giá trị âm (dữ liệu cũ sai) bị bỏ qua như chưa có dữ liệu.</li>
     * </ul>
     */
    static BigDecimal resolveCurrentImportPrice(Product product, ProductVariant variant) {
        if (variant != null && isKnownCost(variant.getImportPrice())) {
            return variant.getImportPrice();
        }
        if (product != null && isKnownCost(product.getImportPrice())) {
            return product.getImportPrice();
        }
        return null;
    }

    static boolean isKnownCost(BigDecimal importPrice) {
        return importPrice != null && importPrice.signum() >= 0;
    }

    private void deductInventoryForOrder(Order order, String performedBy) {
        if (order.isInventoryDeducted()) {
            log.warn("[Inventory][DEDUCT-SKIP] Đơn {} đã được trừ kho trước đó (inventoryDeducted=true). Bỏ qua trừ kho lặp lại.",
                    order.getOrderCode());
            return;
        }

        List<OrderItem> items = order.getOrderItems();
        if (items == null || items.isEmpty()) {
            throw new IllegalStateException("Đơn hàng " + order.getOrderCode() + " không có sản phẩm nào để xác nhận.");
        }
        lockInventory(items);

        // Bước 1: Khóa hàng tồn kho & kiểm tra đủ hàng trước khi trừ
        List<String> insufficientItems = new ArrayList<>();
        boolean wasReserved = order.isInventoryReserved();

        for (OrderItem item : items) {
            Product product = item.getProduct();
            ProductVariant variant = item.getVariant();
            int reqQty = item.getQuantity();

            if (product == null) {
                insufficientItems.add("Sản phẩm không tồn tại (SL cần: " + reqQty + ")");
                continue;
            }

            if (variant != null) {
                ProductVariant lockedVariant = lockVariant(variant);
                int physicalStock = lockedVariant.getStock() != null ? lockedVariant.getStock() : 0;
                int checkStock = wasReserved ? physicalStock : lockedVariant.getAvailableStock();
                if (checkStock < reqQty) {
                    insufficientItems.add(String.format("%s (%s - %s): cần %d, còn %d",
                            product.getName(), lockedVariant.getColor(), lockedVariant.getStorage(), reqQty, checkStock));
                }
            } else {
                Product lockedProduct = lockProduct(product);
                int physicalStock = lockedProduct.getStock() != null ? lockedProduct.getStock() : 0;
                int checkStock = wasReserved ? physicalStock : lockedProduct.getAvailableStock();
                if (checkStock < reqQty) {
                    insufficientItems.add(String.format("%s: cần %d, còn %d",
                            lockedProduct.getName(), reqQty, checkStock));
                }
            }
        }

        if (!insufficientItems.isEmpty()) {
            String message = "Không đủ tồn kho để xác nhận đơn hàng " + order.getOrderCode()
                    + ". Sản phẩm thiếu hàng: " + String.join("; ", insufficientItems);
            log.warn("[Inventory][INSUFFICIENT] {}", message);
            throw new IllegalStateException(message);
        }

        // Bước 2: Trừ kho vật lý (và giải phóng phần reservedStock tương ứng nếu đơn đã giữ kho)
        String actor = (performedBy != null && !performedBy.isBlank()) ? performedBy : "Admin";
        for (OrderItem item : items) {
            Product product = lockProduct(item.getProduct());
            ProductVariant variant = item.getVariant() != null ? lockVariant(item.getVariant()) : null;
            int qty = item.getQuantity();

            // [DEMO-4B] Chốt giá vốn tại thời điểm xuất kho để lợi nhuận không bị đổi khi Admin sửa giá nhập sau này
            if (item.getUnitCost() == null) {
                item.setUnitCost(resolveCurrentImportPrice(product, variant));
            }

            if (variant != null) {
                int oldVariantStock = variant.getStock() != null ? variant.getStock() : 0;
                int newVariantStock = oldVariantStock - qty;
                variant.setStock(newVariantStock);
                if (wasReserved) {
                    variant.setReservedStock(Math.max(0, variant.getReservedStock() - qty));
                }
                productVariantRepository.save(variant);

                if (product.getVariants() != null && !product.getVariants().isEmpty()) {
                    product.updateTotalStock();
                    product.updateTotalReservedStock();
                } else {
                    int oldProdStock = product.getStock() != null ? product.getStock() : 0;
                    product.setStock(Math.max(0, oldProdStock - qty));
                    if (wasReserved) {
                        product.setReservedStock(Math.max(0, product.getReservedStock() - qty));
                    }
                }
                productRepository.save(product);

                stockLogService.logVariant(
                        product, variant, order, StockLogType.EXPORT_ORDER,
                        -qty, newVariantStock, actor,
                        "Xuất kho khi xác nhận đơn hàng " + order.getOrderCode()
                );
                log.info("[Inventory][DEDUCT] Đơn={} | SP={} | Biến thể={} - {} | -{} | Tồn biến thể: {} -> {} | Reserved={}",
                        order.getOrderCode(), product.getName(), variant.getColor(), variant.getStorage(),
                        qty, oldVariantStock, newVariantStock, variant.getReservedStock());
            } else {
                int oldStock = product.getStock() != null ? product.getStock() : 0;
                int newStock = oldStock - qty;
                product.setStock(newStock);
                if (wasReserved) {
                    product.setReservedStock(Math.max(0, product.getReservedStock() - qty));
                }
                productRepository.save(product);

                stockLogService.log(
                        product, order, StockLogType.EXPORT_ORDER,
                        -qty, newStock, actor,
                        "Xuất kho khi xác nhận đơn hàng " + order.getOrderCode()
                );
                log.info("[Inventory][DEDUCT] Đơn={} | SP={} | -{} | Tồn: {} -> {} | Reserved={}",
                        order.getOrderCode(), product.getName(), qty, oldStock, newStock, product.getReservedStock());
            }
        }

        order.setInventoryReserved(false);
        order.setInventoryDeducted(true);
        log.info("[Inventory][DEDUCT-DONE] Đã trừ kho thành công và đánh dấu inventoryDeducted=true cho đơn {}", order.getOrderCode());
    }

    /**
     * Giải phóng tồn kho tạm (reservedStock) khi hủy đơn ở trạng thái chưa trừ kho vật lý.
     * Idempotent: chỉ chạy khi inventoryReserved == true.
     */
    private void releaseReservedInventoryForOrder(Order order, String performedBy, String reasonNote) {
        if (!order.isInventoryReserved()) {
            return;
        }
        String actor = (performedBy != null && !performedBy.isBlank()) ? performedBy : "System";
        if (order.getOrderItems() != null) {
            lockInventory(order.getOrderItems());
            for (OrderItem item : order.getOrderItems()) {
                if (item.getProduct() == null) continue;
                Product product = lockProduct(item.getProduct());
                ProductVariant variant = item.getVariant() != null ? lockVariant(item.getVariant()) : null;
                int qty = item.getQuantity();

                if (variant != null) {
                    int oldReserved = variant.getReservedStock();
                    int newReserved = Math.max(0, oldReserved - qty);
                    variant.setReservedStock(newReserved);
                    productVariantRepository.save(variant);
                    if (product.getVariants() != null && !product.getVariants().isEmpty()) {
                        product.updateTotalReservedStock();
                    } else {
                        product.setReservedStock(Math.max(0, product.getReservedStock() - qty));
                    }
                    productRepository.save(product);

                    stockLogService.logVariant(
                            product, variant, order, StockLogType.CANCEL_RESTORE,
                            0, variant.getStock() != null ? variant.getStock() : 0, actor,
                            reasonNote + " (Giải phóng giữ kho -" + qty + ", tồn khả dụng tăng lại)"
                    );
                } else {
                    int oldReserved = product.getReservedStock();
                    int newReserved = Math.max(0, oldReserved - qty);
                    product.setReservedStock(newReserved);
                    productRepository.save(product);

                    stockLogService.log(
                            product, order, StockLogType.CANCEL_RESTORE,
                            0, product.getStock() != null ? product.getStock() : 0, actor,
                            reasonNote + " (Giải phóng giữ kho -" + qty + ", tồn khả dụng tăng lại)"
                    );
                }
            }
        }
        order.setInventoryReserved(false);
        log.info("[Inventory][RELEASE-RESERVE] Đã giải phóng tồn giữ tạm cho đơn {}", order.getOrderCode());
    }

    /**
     * [DEMO-5A hardening] Khóa mọi sản phẩm rồi mọi biến thể của đơn theo thứ tự chuẩn và nạp lại tồn kho mới nhất, MỘT LẦN trước
     * vòng lặp. {@link #lockProduct}/{@link #lockVariant} trong vòng lặp chỉ lấy lại thực thể đã khóa.
     */
    private void lockInventory(java.util.Collection<OrderItem> items) {
        if (inventoryLockService == null) return;
        inventoryLockService.lock(
                items.stream().map(OrderItem::getProduct).filter(java.util.Objects::nonNull).map(Product::getId).toList(),
                items.stream().filter(i -> i.getProduct() != null).map(OrderItem::getVariant)
                        .filter(java.util.Objects::nonNull).map(ProductVariant::getId).toList());
    }

    private Product lockProduct(Product product) {
        if (product == null || product.getId() == null) return product;
        return productRepository.findByIdForUpdate(product.getId()).orElse(product);
    }

    private ProductVariant lockVariant(ProductVariant variant) {
        if (variant == null || variant.getId() == null) return variant;
        return productVariantRepository.findByIdForUpdate(variant.getId()).orElse(variant);
    }

    /**
     * Hoàn kho tự động khi hủy đơn (từ DA_XAC_NHAN / CHUAN_BI_HANG -> DA_HUY)
     * hoặc khi xác nhận hoàn trả hàng (YEU_CAU_HOAN_TRA -> DA_HOAN_TRA).
     * - Idempotent: chỉ hoàn kho khi inventoryDeducted = true; sau khi hoàn đặt inventoryDeducted = false.
     * - Ghi lịch sử nhập kho tương ứng.
     */
    private void restoreInventoryForOrder(Order order, String performedBy, StockLogType logType, String reasonNote) {
        if (!order.isInventoryDeducted()) {
            log.info("[Inventory][RESTORE-SKIP] Đơn {} chưa trừ kho (inventoryDeducted=false). Không hoàn kho.",
                    order.getOrderCode());
            return;
        }

        String actor = (performedBy != null && !performedBy.isBlank()) ? performedBy : "System";
        if (order.getOrderItems() != null) {
            lockInventory(order.getOrderItems());
            for (OrderItem item : order.getOrderItems()) {
                if (item.getProduct() == null) continue;
                // [DEMO-4A] Khóa dòng tồn kho khi hoàn kho (trước đây chỉ khóa khi trừ kho)
                Product product = lockProduct(item.getProduct());
                ProductVariant variant = item.getVariant() != null ? lockVariant(item.getVariant()) : null;
                int qty = item.getQuantity();

                if (variant != null) {
                    int oldVariantStock = variant.getStock() != null ? variant.getStock() : 0;
                    int newVariantStock = oldVariantStock + qty;
                    variant.setStock(newVariantStock);
                    productVariantRepository.save(variant);

                    if (product.getVariants() != null && !product.getVariants().isEmpty()) {
                        product.updateTotalStock();
                    } else {
                        int oldProdStock = product.getStock() != null ? product.getStock() : 0;
                        product.setStock(oldProdStock + qty);
                    }
                    productRepository.save(product);

                    stockLogService.logVariant(
                            product, variant, order, logType,
                            qty, newVariantStock, actor, reasonNote
                    );
                    log.info("[Inventory][RESTORE] Đơn={} | SP={} | Biến thể={} - {} | +{} | Tồn biến thể: {} -> {}",
                            order.getOrderCode(), product.getName(), variant.getColor(), variant.getStorage(),
                            qty, oldVariantStock, newVariantStock);
                } else {
                    int oldStock = product.getStock() != null ? product.getStock() : 0;
                    int newStock = oldStock + qty;
                    product.setStock(newStock);
                    productRepository.save(product);

                    stockLogService.log(
                            product, order, logType,
                            qty, newStock, actor, reasonNote
                    );
                    log.info("[Inventory][RESTORE] Đơn={} | SP={} | +{} | Tồn: {} -> {}",
                            order.getOrderCode(), product.getName(), qty, oldStock, newStock);
                }
            }
        }

        order.setInventoryDeducted(false);
        log.info("[Inventory][RESTORE-DONE] Đã hoàn kho và đặt inventoryDeducted=false cho đơn {}", order.getOrderCode());
    }

    // =========================================================================
    // 🔹 CẬP NHẬT TRẠNG THÁI ĐƠN HÀNG (SERVICE LAYER DUY NHẤT)
    // =========================================================================

    @Transactional(rollbackFor = Exception.class)
    public void updateStatus(Long id, OrderStatus newStatus) {
        updateOrderStatus(id, newStatus, "Admin", null);
    }

    /**
     * Chuyển trạng thái đơn hàng có kiểm tra luồng hợp lệ, xử lý trừ/hoàn kho nguyên tử và ghi log đầy đủ.
     */
    /**
     * [DEMO-4A] Đọc đơn hàng kèm khóa ghi (SELECT ... FOR UPDATE).
     * Fallback findById chỉ phục vụ unit test Mockito (repository giả không có truy vấn khóa).
     *
     * <p>[DEMO-5A hardening, R2/R3] Khóa xong phải NẠP LẠI: open-in-view hoặc lần đọc trước trong cùng giao dịch đã đưa đơn vào
     * persistence context, FOR UPDATE không cập nhật bản đó – quyết định tiếp trên trạng thái cũ làm trừ/hoàn kho hai lần hoặc
     * hồi sinh đơn đã hủy. flush trước để không mất thay đổi của chính giao dịch này (gọi lồng nhau). Cascade nạp lại cả
     * OrderItem và Payment.</p>
     */
    private Order loadOrderForUpdate(Long id) {
        Order order = orderRepository.findByIdForUpdate(id)
                .or(() -> orderRepository.findById(id))
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy đơn hàng #" + id));
        if (entityManager != null && entityManager.contains(order)) {
            entityManager.flush();
            entityManager.refresh(order);
        }
        return order;
    }

    /** Đơn đã khóa và mới nhất, dùng cho các luồng thanh toán: mọi nơi ghi Payment phải giữ khóa đơn trước. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Order lockOrder(Long id) {
        return loadOrderForUpdate(id);
    }

    /**
     * [DEMO-5A-E] Nhân viên chấp nhận tiền đang chờ đối soát: chỉ khi tổng tiền ĐÃ NHẬN (có bằng chứng giao dịch) đủ hoặc thừa. Không có chỗ
     * nào để nhập tay số tiền. Người thao tác được lưu ở OrderStatusHistory (không ghi vào ghi chú đối soát vì khách xem được). Phần thừa vẫn phải hoàn – không tự coi là đã hoàn.
     */
    private String acceptReconciledPayment(Order order, String actor) {
        Payment payment = order.getPayment();
        BigDecimal due = PaymentReconciliation.due(order), received = PaymentReconciliation.received(payment);
        java.text.NumberFormat nf = java.text.NumberFormat.getNumberInstance(new java.util.Locale("vi", "VN"));
        if (received.signum() <= 0) {
            throw new IllegalStateException("Đơn " + order.getOrderCode()
                    + " thanh toán trực tuyến nhưng chưa nhận được tiền, không thể chuyển sang Chờ xác nhận.");
        }
        if (received.compareTo(due) < 0) {
            throw new IllegalStateException("Đơn " + order.getOrderCode() + " mới nhận " + nf.format(received) + " ₫ / " + nf.format(due)
                    + " ₫, còn thiếu " + nf.format(due.subtract(received)) + " ₫. Chờ khách chuyển thêm hoặc hủy đơn để hoàn tiền.");
        }
        BigDecimal excess = received.subtract(due);
        if (excess.signum() > 0 && !currentUserIsAdmin()) { // [D-11] chốt ở service: mọi đường gọi đều bị chặn, không chỉ ẩn nút
            log.warn("[Payment][RECONCILE-DENIED] {} không phải ADMIN, đơn {} thừa {}", actor, order.getOrderCode(), excess);
            throw new org.springframework.security.access.AccessDeniedException("Đơn " + order.getOrderCode() + " nhận thừa " + nf.format(excess)
                    + " ₫: chỉ ADMIN được chấp nhận.");
        }
        payment.setStatus(PaymentStatus.PAID);
        String evidence = "Nhân viên đã đối soát: chấp nhận " + nf.format(received) + " ₫ / " + nf.format(due) + " ₫"
                + (excess.signum() > 0 ? ", thừa " + nf.format(excess) + " ₫ CẦN HOÀN (chưa hoàn)." : ".");
        payment.addReconciliationNote(evidence);
        log.info("[Payment][RECONCILE-ACCEPT] Đơn {} | nhận={} | cần={} | bởi {}", order.getOrderCode(), received, due, actor);
        return evidence;
    }

    private static boolean currentUserIsAdmin() {
        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.isAuthenticated() && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }

    /**
     * [DEMO-5A-E] Giữ hàng lại cho đơn đã bị nhả giữ. Khóa theo thứ tự chuẩn, chỉ lấy phần tồn KHẢ DỤNG (không đụng hàng giữ cho đơn khác), tất cả
     * hoặc không gì cả.
     *
     * @return false nếu không đủ hàng (không ghi gì; không ném lỗi để nơi gọi còn lưu được bằng chứng tiền)
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public boolean reserveInventoryIfNeeded(Order order, String actor) {
        List<OrderItem> items = order.getOrderItems();
        if (order.isInventoryReserved() || order.isInventoryDeducted() || items == null || items.isEmpty()) return true;
        lockInventory(items);
        java.util.Map<String, Integer> need = new java.util.HashMap<>();
        for (OrderItem item : items) {
            if (item.getProduct() == null) return false;
            int total = need.merge(item.getVariant() != null ? "v" + item.getVariant().getId() : "p" + item.getProduct().getId(),
                    item.getQuantity(), Integer::sum);
            int available = item.getVariant() != null ? lockVariant(item.getVariant()).getAvailableStock()
                    : lockProduct(item.getProduct()).getAvailableStock();
            if (available < total) return false;
        }
        for (OrderItem item : items) {
            Product product = lockProduct(item.getProduct());
            int qty = item.getQuantity();
            String note = "Giữ lại hàng (" + qty + " máy) sau đối soát cho đơn " + order.getOrderCode();
            if (item.getVariant() != null) {
                ProductVariant variant = lockVariant(item.getVariant());
                variant.setReservedStock(variant.getReservedStock() + qty);
                productVariantRepository.save(variant);
                if (product.getVariants() != null && !product.getVariants().isEmpty()) {
                    product.updateTotalReservedStock();
                } else {
                    product.setReservedStock(product.getReservedStock() + qty);
                }
                productRepository.save(product);
                stockLogService.logVariant(product, variant, order, StockLogType.RESERVE, 0,
                        variant.getStock() != null ? variant.getStock() : 0, actor, note);
            } else {
                product.setReservedStock(product.getReservedStock() + qty);
                productRepository.save(product);
                stockLogService.log(product, order, StockLogType.RESERVE, 0, product.getStock() != null ? product.getStock() : 0, actor, note);
            }
        }
        order.setInventoryReserved(true);
        log.info("[Inventory][RE-RESERVE] Đã giữ lại hàng cho đơn {}", order.getOrderCode());
        return true;
    }

    private static boolean isOnlinePayment(Order order) {
        return order.getPayment() != null && order.getPayment().getMethod() != null
                && order.getPayment().getMethod() != PaymentMethod.COD;
    }

    @Transactional(rollbackFor = Exception.class)
    public Order updateOrderStatus(Long id, OrderStatus newStatus, String performedBy, String customNote) {
        Order order = loadOrderForUpdate(id);

        if (newStatus == null) {
            throw new IllegalArgumentException("Trạng thái đích không hợp lệ.");
        }

        OrderStatus oldStatus = order.getOrderStatus() != null ? order.getOrderStatus() : OrderStatus.CHO_XAC_NHAN;
        if (oldStatus == newStatus) {
            log.debug("[Order][STATUS-IDEMPOTENT] Đơn {} đã ở trạng thái {}, bỏ qua cập nhật trùng lặp.",
                    order.getOrderCode(), newStatus.name());
            return order;
        }

        // Validate bước chuyển trạng thái hợp lệ (không nhảy bước, không chuyển lùi)
        validateStatusTransition(oldStatus, newStatus);

        String actor = (performedBy != null && !performedBy.isBlank()) ? performedBy : "Admin";

        if (oldStatus == OrderStatus.CHO_THANH_TOAN && newStatus == OrderStatus.CHO_XAC_NHAN) {
            // [DEMO-4A] Đơn thanh toán trực tuyến chưa nhận đủ tiền không được đẩy sang "Chờ xác nhận" thủ công
            if (isOnlinePayment(order) && (order.getPayment().getStatus() == null || !order.getPayment().getStatus().isPaid())) {
                // Lưu cả vào lịch sử đơn: ghi chú thanh toán bị cắt ở 500 ký tự, lịch sử thì không
                String evidence = acceptReconciledPayment(order, actor);
                customNote = customNote == null || customNote.isBlank() ? evidence : customNote + " | " + evidence;
            }
            // [DEMO-5A-E] Hàng giữ có thể đã được nhả trong lúc chờ đối soát: phải giữ lại được mới đi tiếp
            if (!reserveInventoryIfNeeded(order, actor)) {
                throw new IllegalStateException("Đơn " + order.getOrderCode() + " không còn đủ hàng (hàng giữ đã được nhả trong lúc chờ đối soát). "
                        + "Hãy nhập thêm hàng rồi thử lại, hoặc hủy đơn để hoàn tiền cho khách.");
            }
        }

        log.info("[Order][STATUS] Chuyển trạng thái đơn {}: {} -> {} (bởi {})",
                order.getOrderCode(), oldStatus.name(), newStatus.name(), actor);

        switch (newStatus) {
            case DA_XAC_NHAN:
                // Trừ kho ngay khi xác nhận đơn (chỉ trừ nếu inventoryDeducted == false)
                deductInventoryForOrder(order, actor);
                break;

            case CHUAN_BI_HANG:
            case DANG_GIAO_HANG:
                // Không trừ kho lại ở các bước xử lý / vận chuyển
                break;

            case DA_GIAO_HANG:
            case HOAN_THANH:
                // Không trừ kho khi hoàn thành; cập nhật thanh toán COD sang PAID nếu đang PENDING
                if (order.getPayment() != null
                        && (order.getPayment().getStatus() == PaymentStatus.PENDING
                            || order.getPayment().getStatus() == PaymentStatus.UNPAID)
                        && !isOnlinePayment(order)) {
                    // COD: tiền được thu khi giao hàng
                    order.getPayment().setStatus(PaymentStatus.PAID);
                }
                break;

            case DA_HUY:
                log.info("[Order][CANCEL] Hủy đơn {} từ trạng thái {} bởi {}",
                        order.getOrderCode(), oldStatus.name(), actor);
                if (order.isInventoryDeducted()) {
                    restoreInventoryForOrder(
                            order, actor, StockLogType.CANCEL_RESTORE,
                            "Hoàn kho tự động khi hủy đơn " + order.getOrderCode()
                    );
                } else if (order.isInventoryReserved()) {
                    releaseReservedInventoryForOrder(
                            order, actor,
                            "Hủy đơn " + order.getOrderCode()
                    );
                }
                refundVoucherIfApplied(order);
                // [DEMO-4A] Đồng bộ thanh toán: đã thu tiền -> chờ hoàn tiền; chưa thu -> đóng giao dịch
                if (order.getPayment() != null && order.getPayment().getStatus() != null) {
                    PaymentStatus ps = order.getPayment().getStatus();
                    if (ps.isPaid()) {
                        order.getPayment().setStatus(PaymentStatus.REFUND_PENDING);
                        order.getPayment().addReconciliationNote(
                                "Đơn bị hủy sau khi đã thanh toán – cần hoàn tiền cho khách.");
                    } else if (order.getPayment().hasReceivedMoney() && ps != PaymentStatus.REFUNDED) {
                        // [DEMO-5A hardening] Tiền thiếu/thừa đang chờ đối soát: KHÔNG được biến thành FAILED
                        order.getPayment().setStatus(PaymentStatus.REFUND_PENDING);
                        order.getPayment().addReconciliationNote("Đơn bị hủy khi đã nhận tiền chưa đối soát – cần hoàn tiền cho khách.");
                    } else if (ps == PaymentStatus.PENDING || ps == PaymentStatus.UNPAID) {
                        order.getPayment().setStatus(PaymentStatus.FAILED);
                    }
                }
                break;

            case YEU_CAU_HOAN_TRA:
                log.info("[Order][RETURN_REQUEST] Ghi nhận yêu cầu hoàn trả đơn {} bởi {}",
                        order.getOrderCode(), actor);
                break;

            case DA_HOAN_TRA:
                if (order.isInventoryDeducted()) {
                    // [DEMO-4A] Hàng hoàn trả ghi CANCEL_RESTORE (không tính vào "nhập kho" từ nhà cung cấp)
                    restoreInventoryForOrder(
                            order, actor, StockLogType.CANCEL_RESTORE,
                            "Hoàn kho từ đơn hoàn trả " + order.getOrderCode()
                    );
                }
                if (order.getPayment() != null && order.getPayment().getStatus() != null
                        && order.getPayment().getStatus().isPaid()) {
                    order.getPayment().setStatus(PaymentStatus.REFUND_PENDING);
                }
                log.info("[Order][RETURNED] Đã hoàn trả đơn {} thành công (inventoryDeducted={})",
                        order.getOrderCode(), order.isInventoryDeducted());
                break;

            case DA_HOAN_TIEN:
                if (order.getPayment() != null && order.getPayment().getStatus() != null
                        && (order.getPayment().getStatus() == PaymentStatus.REFUND_PENDING
                            || order.getPayment().getStatus().isPaid())) {
                    order.getPayment().setStatus(PaymentStatus.REFUNDED);
                }
                log.info("[Order][REFUND] Đã hoàn tiền cho đơn {} | Số tiền={} | Thực hiện bởi={}",
                        order.getOrderCode(), order.getTotalAmount(), actor);
                break;

            default:
                break;
        }

        order.setOrderStatus(newStatus);
        Order savedOrder = orderRepository.save(order);

        OrderStatusHistory history = new OrderStatusHistory();
        history.setOrder(savedOrder);
        history.setOldStatus(oldStatus.name());
        history.setStatus(newStatus);
        history.setChangedAt(LocalDateTime.now());
        history.setUpdatedBy(actor);
        history.setNote((customNote != null && !customNote.isBlank())
                ? customNote
                : ("Cập nhật trạng thái: " + oldStatus.getDisplayName() + " → " + newStatus.getDisplayName()));
        orderStatusHistoryRepository.save(history);

        return savedOrder;
    }

    public boolean isOrderEligibleForReturn(Order order) {
        if (order == null) {
            return false;
        }
        OrderStatus st = order.getOrderStatus();
        if (st != OrderStatus.DA_GIAO_HANG && st != OrderStatus.HOAN_THANH) {
            return false;
        }

        LocalDateTime deliveredAt = orderStatusHistoryRepository
                .findFirstByOrderIdAndNewStatusOrderByCreatedAtDesc(order.getId(), OrderStatus.DA_GIAO_HANG.name())
                .map(OrderStatusHistory::getCreatedAt)
                .orElseGet(() -> orderStatusHistoryRepository
                        .findFirstByOrderIdAndNewStatusOrderByCreatedAtDesc(order.getId(), OrderStatus.HOAN_THANH.name())
                        .map(OrderStatusHistory::getCreatedAt)
                        .orElse(order.getCreatedAt()));

        if (deliveredAt == null) {
            return false;
        }

        return !deliveredAt.plusDays(returnWindowDays).isBefore(LocalDateTime.now());
    }

    // [DEMO-4A] requestReturnOrder(...) đã bị loại bỏ: chỉ đổi trạng thái đơn mà KHÔNG tạo ReturnRequest
    // nên Admin không thấy yêu cầu ở /admin/returns. Dùng ReturnRequestService.createReturnRequest.

    @Transactional(rollbackFor = Exception.class)
    public void updateAdminNote(Long id, String adminNote) {
        Order order = loadOrderForUpdate(id);
        validateOrderEditable(order);
        order.setAdminNote(adminNote);
        orderRepository.save(order);
    }

    /**
     * Cập nhật thông tin giao nhận đơn hàng (khóa khi đơn đã HOAN_THANH hoặc ở trạng thái kết thúc).
     */
    @Transactional(rollbackFor = Exception.class)
    public Order updateOrderShippingInfo(Long id, String receiverName, String receiverPhone, String shippingAddress) {
        Order order = loadOrderForUpdate(id);
        validateOrderEditable(order);
        order.setReceiverName(receiverName);
        order.setReceiverPhone(receiverPhone);
        order.setShippingAddress(shippingAddress);
        return orderRepository.save(order);
    }

    /**
     * Cập nhật số lượng sản phẩm trong đơn hàng (chỉ cho phép trước khi khóa/trừ kho; khóa hoàn toàn khi HOAN_THANH).
     */
    @Transactional(rollbackFor = Exception.class)
    public Order updateOrderItemQuantity(Long orderId, Long orderItemId, int newQuantity) {
        Order order = loadOrderForUpdate(orderId);
        validateOrderEditable(order);
        if (order.isInventoryDeducted()) {
            throw new IllegalStateException("Đơn hàng đã trừ kho, không thể thay đổi số lượng sản phẩm.");
        }
        // [DEMO-4A] Chỉ sửa số lượng khi đơn COD còn chờ xác nhận, chưa thu tiền, không dùng voucher:
        // QR/SePay đã phát hành số tiền cố định; voucher có điều kiện đơn tối thiểu/tỷ lệ giảm.
        if (order.getOrderStatus() != OrderStatus.CHO_XAC_NHAN) {
            throw new IllegalStateException("Chỉ được sửa số lượng khi đơn đang Chờ xác nhận.");
        }
        if (isOnlinePayment(order) || (order.getPayment() != null && order.getPayment().getStatus() != null
                && order.getPayment().getStatus().isPaid())) {
            throw new IllegalStateException("Đơn thanh toán trực tuyến/đã thanh toán không được sửa số lượng.");
        }
        if (order.getVoucher() != null) {
            throw new IllegalStateException("Đơn có áp dụng mã giảm giá không được sửa số lượng; hãy hủy và đặt lại.");
        }
        if (newQuantity < 1) {
            throw new IllegalArgumentException("Số lượng phải lớn hơn 0.");
        }
        OrderItem target = order.getOrderItems().stream()
                .filter(i -> orderItemId.equals(i.getId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy sản phẩm trong đơn hàng."));
        int delta = newQuantity - target.getQuantity();
        if (delta != 0 && order.isInventoryReserved() && target.getProduct() != null) {
            // Điều chỉnh tồn giữ tương ứng (trước đây đổi số lượng nhưng reservedStock giữ nguyên)
            lockInventory(List.of(target));
            Product product = lockProduct(target.getProduct());
            ProductVariant variant = target.getVariant() != null ? lockVariant(target.getVariant()) : null;
            if (variant != null) {
                if (delta > 0 && variant.getAvailableStock() < delta) {
                    throw new IllegalStateException("Không đủ tồn kho khả dụng để tăng số lượng (còn "
                            + variant.getAvailableStock() + ").");
                }
                variant.setReservedStock(Math.max(0, variant.getReservedStock() + delta));
                productVariantRepository.save(variant);
                if (product.getVariants() != null && !product.getVariants().isEmpty()) {
                    product.updateTotalReservedStock();
                } else {
                    product.setReservedStock(Math.max(0, product.getReservedStock() + delta));
                }
            } else {
                if (delta > 0 && product.getAvailableStock() < delta) {
                    throw new IllegalStateException("Không đủ tồn kho khả dụng để tăng số lượng (còn "
                            + product.getAvailableStock() + ").");
                }
                product.setReservedStock(Math.max(0, product.getReservedStock() + delta));
            }
            productRepository.save(product);
        }
        target.setQuantity(newQuantity);
        target.recalc();
        order.recalcTotal();
        if (order.getPayment() != null) {
            order.getPayment().setAmount(order.getTotalAmount());
        }
        return orderRepository.save(order);
    }

    /**
     * ✅ Tạo đơn hàng từ giỏ hàng.
     * Lưu ý nghiệp vụ: Chỉ kiểm tra tồn kho sơ bộ khi đặt hàng, KHÔNG trừ kho ngay lúc tạo đơn.
     * Tồn kho sẽ được kiểm tra lại và trừ chính thức khi đơn chuyển sang DA_XAC_NHAN.
     */
    @Transactional(rollbackFor = Exception.class)
    public Order createOrderFromCart(
            User user,
            String receiverName,
            String shippingAddress,
            String receiverPhone,
            PaymentMethod paymentMethod,
            String voucherCode
    ) {
        return createOrderFromCart(user, receiverName, shippingAddress, receiverPhone, paymentMethod, voucherCode, null);
    }

    /**
     * [DEMO-4E-A] Như trên nhưng nhận mã đơn đã sinh sẵn ({@code orderCode != null}) để
     * {@link OrderPlacementService} có thể thử lại với mã khác khi insert vi phạm unique constraint.
     * Toàn bộ giữ kho, trừ voucher, tạo Payment, xóa giỏ nằm trong CÙNG giao dịch này: nếu insert lỗi thì tất cả
     * cùng rollback, lần thử sau bắt đầu lại từ trạng thái sạch.
     */
    @Transactional(rollbackFor = Exception.class)
    public Order createOrderFromCart(
            User user,
            String receiverName,
            String shippingAddress,
            String receiverPhone,
            PaymentMethod paymentMethod,
            String voucherCode,
            String orderCode
    ) {
        return createOrderFromCart(user, receiverName, shippingAddress, receiverPhone, paymentMethod, voucherCode,
                orderCode, null, null);
    }

    /**
     * [DEMO-4F-A] Tạo đơn từ giỏ và ĐỐI CHIẾU DƯỚI KHÓA với nội dung khách đã xác nhận.
     *
     * @param expected         snapshot từ trang Checkout ({@code null} = không đối chiếu – chỉ dùng cho mã nội bộ/test
     *                         service; luồng web luôn truyền snapshot)
     * @param expectedDiscount mức giảm voucher khách đã xem trước; bắt buộc khi có {@code voucherCode} và có snapshot
     * @throws CheckoutSnapshotService.CheckoutSnapshotMismatchException khi khác – toàn bộ giao dịch rollback: không Order,
     *         Payment, giữ kho, StockLog, VoucherUsage, không trừ lượt voucher, không xóa CartItem
     */
    @Transactional(rollbackFor = Exception.class)
    public Order createOrderFromCart(
            User user,
            String receiverName,
            String shippingAddress,
            String receiverPhone,
            PaymentMethod paymentMethod,
            String voucherCode,
            String orderCode,
            com.laptopstore.laptopstore.dto.CheckoutSnapshot expected,
            BigDecimal expectedDiscount
    ) {
        requireOnlinePaymentAllowed(paymentMethod);
        // [DEMO-4E-A] Khóa giỏ hàng: hai request đặt hàng trùng nhau (double-click/F5) chạy tuần tự,
        // request sau thấy giỏ đã trống -> không tạo đơn thứ hai, không giữ kho/trừ voucher lần hai.
        Cart staleOrLocked = cartRepository.findByUserIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalStateException("Không tìm thấy giỏ hàng"));

        // [DEMO-4E post-review 2] Một nguồn dữ liệu duy nhất sau khi khóa.
        // Với open-in-view, controller đã nạp Cart + items vào persistence context (syncCartPrices) TRƯỚC giao dịch
        // này; truy vấn FOR UPDATE ở trên chờ khóa đúng nhưng trả lại chính bản Cart cũ đang được quản lý. Nếu tab khác
        // đã xóa món trong lúc đó, collection cũ còn tham chiếu CartItem không tồn tại -> Hibernate lỗi khi dọn giỏ
        // (ObjectOptimisticLockingFailure / EntityNotFound -> HTTP 500).
        // Cách xử lý: flush (không có thay đổi nào bị mất), tách Cart cũ (cascade DETACH tách luôn items cũ),
        // rồi đọc lại Cart dưới khóa đang giữ -> Cart và collection mới đúng trạng thái DB tại thời điểm khóa.
        // Không dùng refresh(): cascade REFRESH chạm vào CartItem đã bị xóa -> EntityNotFoundException.
        // [DEMO-4F-A] Mở rộng từ detach(Cart) sang clear(): không chỉ Cart mà cả Product/ProductVariant/Voucher do
        // controller hoặc @ModelAttribute toàn cục (GlobalAttributes "vouchers") nạp trước đó cũng có thể cũ.
        // FOR UPDATE trên thực thể đã được quản lý KHÔNG nạp lại trạng thái -> giá/mức giảm/tồn giữ chỗ cũ
        // (đã tái hiện: đổi giá/voucher trong khe race vẫn tạo đơn theo giá trị cũ). clear() buộc mọi lần đọc sau đây
        // (đều dưới khóa) lấy trạng thái DB. An toàn: applyVoucherIfValid vốn đã clear giữa giao dịch
        // (clearAutomatically), và không thực thể nào được truyền vào đây được ghi lại qua cascade.
        entityManager.flush();
        entityManager.clear();
        Cart cart = cartRepository.findByUserIdForUpdate(user.getId())
                .orElseThrow(() -> new IllegalStateException("Không tìm thấy giỏ hàng"));
        // [DEMO-5A] Khóa sản phẩm TRƯỚC khi nạp CartItem: CartItem.product luôn được nạp kèm (@NotFound), và FOR UPDATE trên
        // thực thể đã nạp không đọc lại trạng thái. Trước đây hai khách cùng đặt một sản phẩm không có biến thể có thể cùng
        // đọc reservedStock cũ rồi ghi đè nhau (giữ 1 thay vì 2 -> bán vượt tồn). Thứ tự id tăng dần như vòng lặp bên dưới.
        cartItemRepository.findProductIds(cart.getId()).stream().sorted().forEach(productRepository::findByIdForUpdate);
        // Sao chép ngay để khởi tạo collection trong phiên này (VoucherRepository @Modifying(clearAutomatically)
        // ở giữa hàm sẽ tách Cart khỏi phiên trước lệnh cart.getItems().clear() cuối hàm).
        List<CartItem> cartItems = new ArrayList<>(cart.getItems());
        if (cartItems.isEmpty()) {
            throw new IllegalStateException("Giỏ hàng trống hoặc đơn hàng vừa được tạo. Vui lòng kiểm tra mục Đơn hàng của tôi.");
        }

        // [DEMO-4F-A] Đối chiếu dưới khóa, TRƯỚC mọi thao tác ghi (giữ kho, voucher, Payment, StockLog, xóa giỏ).
        // [DEMO-5A] Một báo giá DUY NHẤT cho cả đối chiếu lẫn OrderItem: giá đối chiếu chính là giá sẽ ghi.
        java.util.Map<Long, com.laptopstore.laptopstore.dto.PriceQuote> quotes =
                quoteAll(cartItems.stream().map(CartItem::getProduct).toList());
        if (expected != null) {
            if (!expected.getUserId().equals(user.getId())) {
                throw new CheckoutSnapshotService.CheckoutSnapshotMismatchException(
                        List.of("Phiên thanh toán không thuộc tài khoản hiện tại"));
            }
            List<String> diffs = expected.differencesFrom(com.laptopstore.laptopstore.dto.CheckoutSnapshot.linesOf(cartItems, quotes));
            if (!diffs.isEmpty()) {
                log.warn("[Checkout][SNAPSHOT-MISMATCH] user={} | {}", user.getId(), diffs);
                throw new CheckoutSnapshotService.CheckoutSnapshotMismatchException(diffs);
            }
        }

        Order order = new Order();
        order.setOrderCode(resolveOrderCode(orderCode));
        order.setUser(user);
        order.setReceiverName(receiverName);
        order.setShippingAddress(shippingAddress);
        order.setReceiverPhone(receiverPhone);
        order.setInventoryDeducted(false);
        order.setCreatedAt(LocalDateTime.now());

        boolean isOnlinePrepay = (paymentMethod == PaymentMethod.QR_CODE || paymentMethod == PaymentMethod.SEPAY);
        if (isOnlinePrepay) {
            order.setOrderStatus(OrderStatus.CHO_THANH_TOAN);
            order.setPaymentDeadline(LocalDateTime.now().plusMinutes(paymentDeadlineMinutes));
        } else {
            order.setOrderStatus(OrderStatus.CHO_XAC_NHAN);
        }

        BigDecimal total = BigDecimal.ZERO;

        // Sắp xếp item theo productId, variantId trước khi khóa bi quan (PESSIMISTIC_WRITE) để tránh deadlock
        List<CartItem> sortedItems = new ArrayList<>(cartItems);
        sortedItems.sort(java.util.Comparator
                .comparing((CartItem ci) -> ci.getProduct() != null && ci.getProduct().getId() != null ? ci.getProduct().getId() : 0L)
                .thenComparing(ci -> ci.getVariant() != null && ci.getVariant().getId() != null ? ci.getVariant().getId() : 0L));

        for (CartItem ci : sortedItems) {
            Product p = lockProduct(ci.getProduct());
            if (p == null || p.isDeleted() || !p.isActive()) {
                throw new IllegalStateException("Sản phẩm '" + (p != null ? p.getName() : "N/A") + "' hiện đang ngừng kinh doanh!");
            }
            int reqQty = ci.getQuantity();
            if (reqQty < 1) {
                throw new IllegalArgumentException("Số lượng đặt hàng không hợp lệ!");
            }

            ProductVariant variant = ci.getVariant() != null ? lockVariant(ci.getVariant()) : null;
            if (variant != null && variant.getProduct() != null && !variant.getProduct().getId().equals(p.getId())) {
                throw new IllegalArgumentException("Biến thể đã chọn không thuộc sản phẩm '" + p.getName() + "'!");
            }
            if (variant == null && p.getVariants() != null && !p.getVariants().isEmpty()) {
                throw new IllegalArgumentException("Vui lòng chọn biến thể cho sản phẩm '" + p.getName() + "'!");
            }

            if (variant != null) {
                int available = variant.getAvailableStock();
                if (available < reqQty) {
                    throw new IllegalStateException("Biến thể '" + p.getName()
                            + " - " + variant.getColor() + " " + variant.getStorage()
                            + "' không đủ tồn kho khả dụng (cần " + reqQty + ", còn " + available + ")");
                }
                // Giữ kho tạm (chưa trừ tồn kho vật lý) để chặn 2 đơn đồng thời đặt vượt tồn
                variant.setReservedStock(variant.getReservedStock() + reqQty);
                productVariantRepository.save(variant);
                if (p.getVariants() != null && !p.getVariants().isEmpty()) {
                    p.updateTotalReservedStock();
                } else {
                    p.setReservedStock(p.getReservedStock() + reqQty);
                }
                productRepository.save(p);
            } else {
                int available = p.getAvailableStock();
                if (available < reqQty) {
                    throw new IllegalStateException("Sản phẩm '" + p.getName()
                            + "' không đủ tồn kho khả dụng (cần " + reqQty + ", còn " + available + ")");
                }
                p.setReservedStock(p.getReservedStock() + reqQty);
                productRepository.save(p);
            }

            // Luôn tính lại giá bán hiện tại từ Backend (không tin unitPriceAtAdd cũ hay frontend)
            OrderItem oi = new OrderItem();
            oi.setProduct(p);
            oi.setVariant(variant);
            oi.setQuantity(reqQty);
            oi.applyQuote(quotes.get(p.getId()));

            order.addItem(oi);
            total = total.add(oi.getLineTotal());
        }

        order.setInventoryReserved(true);

        claimPromotions(quotes.values());
        total = applyVoucherIfValid(order, total, voucherCode);
        // [DEMO-4F-A] Mức giảm thực tế phải đúng mức khách đã xem trước. Lệch -> ném lỗi, giao dịch rollback
        // (kể cả lượt voucher vừa trừ, kho vừa giữ).
        if (expected != null) {
            verifyExpectedDiscount(voucherCode, order.getDiscount(), expectedDiscount);
        }
        order.setTotalAmount(total);

        Payment payment = new Payment();
        payment.setOrder(order);
        payment.setAmount(total);
        payment.setMethod(paymentMethod);
        payment.setStatus(PaymentStatus.PENDING);
        payment.setCreatedAt(LocalDateTime.now());
        order.setPayment(payment);

        Order saved = orderRepository.save(order);
        paymentRepository.save(payment);

        // Ghi nhật ký giữ kho tạm (RESERVE)
        String actorName = user != null ? user.getUsername() : "Customer";
        for (OrderItem oi : saved.getOrderItems()) {
            if (oi.getVariant() != null) {
                stockLogService.logVariant(oi.getProduct(), oi.getVariant(), saved, StockLogType.RESERVE,
                        0, oi.getVariant().getStock() != null ? oi.getVariant().getStock() : 0, actorName,
                        "Giữ kho tạm (" + oi.getQuantity() + " máy) cho đơn hàng " + saved.getOrderCode());
            } else {
                stockLogService.log(oi.getProduct(), saved, StockLogType.RESERVE,
                        0, oi.getProduct().getStock() != null ? oi.getProduct().getStock() : 0, actorName,
                        "Giữ kho tạm (" + oi.getQuantity() + " máy) cho đơn hàng " + saved.getOrderCode());
            }
        }

        // 🔹 Ghi VoucherUsage nếu đơn có dùng voucher
        saveVoucherUsageIfApplied(saved);
        recordPromotionUsage(saved);

        OrderStatusHistory history = new OrderStatusHistory();
        history.setOrder(saved);
        history.setStatus(saved.getOrderStatus());
        history.setChangedAt(LocalDateTime.now());
        history.setNote("Đơn hàng đã được khởi tạo (" + saved.getOrderStatus().getDisplayName() + ")");
        history.setUpdatedBy(user != null ? user.getUsername() : "Customer");
        orderStatusHistoryRepository.save(history);

        cartItemRepository.deleteAll(cartItems);
        cart.getItems().clear();
        cart.recalcTotals();
        cartRepository.save(cart);
        // [DEMO-5A hardening] Ghi hết TRONG giao dịch: tranh chấp lộ ra ở đây (rollback, dọn phiên) chứ không ở commit, để lần thử
        // lại của OrderPlacementService không kế thừa thao tác dở dang trong phiên open-in-view
        entityManager.flush();

        log.info("[Order][CREATE] Tạo đơn hàng {} từ giỏ hàng | Status={} | inventoryDeducted=false",
                saved.getOrderCode(), saved.getOrderStatus().name());
        return saved;
    }

    /**
     * ✅ Tạo đơn hàng “Mua ngay”.
     * Chỉ kiểm tra tồn kho sơ bộ khi đặt hàng, KHÔNG trừ kho ngay (chỉ trừ khi chuyển sang DA_XAC_NHAN).
     */
    @Transactional(rollbackFor = Exception.class)
    public Order createOrderInstant(
            User user,
            Product product,
            ProductVariant variant,
            int quantity,
            String receiverName,
            String shippingAddress,
            String receiverPhone,
            PaymentMethod paymentMethod,
            String voucherCode
    ) {
        return createOrderInstant(user, product, variant, quantity, receiverName, shippingAddress, receiverPhone,
                paymentMethod, voucherCode, null);
    }

    /** [DEMO-4E-A] Biến thể nhận mã đơn sinh sẵn – xem {@link #createOrderFromCart(User, String, String, String, PaymentMethod, String, String)}. */
    @Transactional(rollbackFor = Exception.class)
    public Order createOrderInstant(
            User user,
            Product product,
            ProductVariant variant,
            int quantity,
            String receiverName,
            String shippingAddress,
            String receiverPhone,
            PaymentMethod paymentMethod,
            String voucherCode,
            String orderCode
    ) {
        return createOrderInstant(user, product, variant, quantity, receiverName, shippingAddress, receiverPhone,
                paymentMethod, voucherCode, orderCode, null, null, null);
    }

    /**
     * [DEMO-4F-B] Mua ngay có khóa chống trùng và đối chiếu đơn giá dưới khóa.
     *
     * @param claim             {@code null} = không chống trùng (mã nội bộ/test service); luồng web luôn truyền
     * @param expectedUnitPrice đơn giá khách đã thấy; {@code null} = không đối chiếu
     * @param expectedDiscount  mức giảm voucher khách đã xem trước; khi có {@code claim} (luồng web) được đối chiếu như
     *                          Checkout giỏ hàng: có mã thì bắt buộc và phải trùng mức giảm tính dưới khóa
     */
    @Transactional(rollbackFor = Exception.class)
    public Order createOrderInstant(
            User user,
            Product product,
            ProductVariant variant,
            int quantity,
            String receiverName,
            String shippingAddress,
            String receiverPhone,
            PaymentMethod paymentMethod,
            String voucherCode,
            String orderCode,
            BuyNowClaim claim,
            BigDecimal expectedUnitPrice,
            BigDecimal expectedDiscount
    ) {
        if (user == null) throw new RuntimeException("Người dùng không hợp lệ");
        if (product == null) throw new RuntimeException("Sản phẩm không tồn tại");
        if (quantity < 1) throw new IllegalArgumentException("Số lượng đặt hàng phải lớn hơn hoặc bằng 1!");
        requireOnlinePaymentAllowed(paymentMethod);

        // [DEMO-4F-B] Product/Variant truyền vào do controller nạp (OSIV) có thể cũ; FOR UPDATE trên thực thể đang được
        // quản lý không nạp lại trạng thái -> giữ kho ghi đè giá trị cũ (mất cập nhật khi 2 người mua cùng lúc).
        // Như createOrderFromCart: flush + clear để mọi lần đọc dưới khóa lấy trạng thái DB.
        entityManager.flush();
        entityManager.clear();

        // [DEMO-4F-B] INSERT khóa chống trùng ĐẦU TIÊN: request trùng khóa chờ ở chỉ mục unique (không chạm kho/voucher);
        // giao dịch này rollback thì bản ghi cũng rollback -> khóa dùng lại được.
        com.laptopstore.laptopstore.entity.CheckoutIdempotency claimRow = null;
        if (claim != null) {
            try {
                claimRow = checkoutIdempotencyRepository.saveAndFlush(
                        new com.laptopstore.laptopstore.entity.CheckoutIdempotency(claim.userId(), claim.key(), claim.requestHash()));
            } catch (org.springframework.dao.ConcurrencyFailureException sameKeyStillRunning) {
                throw new BuyNowClaimBusyException(sameKeyStillRunning);
            }
        }

        Product lockedProduct = lockProduct(product);
        if (lockedProduct.isDeleted() || !lockedProduct.isActive()) {
            throw new IllegalStateException("Sản phẩm '" + lockedProduct.getName() + "' hiện đang ngừng kinh doanh!");
        }
        // [DEMO-4F-B] Đơn giá dưới khóa phải đúng đơn giá khách đã thấy ở trang Mua ngay
        com.laptopstore.laptopstore.dto.PriceQuote quote = quoteAll(List.of(lockedProduct)).get(lockedProduct.getId());
        if (expectedUnitPrice != null && quote.effectivePrice() != null
                && quote.effectivePrice().compareTo(expectedUnitPrice) != 0) {
            throw new CheckoutSnapshotService.CheckoutSnapshotMismatchException(List.of("Giá " + lockedProduct.getName()
                    + " thay đổi: " + expectedUnitPrice.setScale(0, java.math.RoundingMode.HALF_UP).toPlainString() + " ₫ → "
                    + quote.effectivePrice().setScale(0, java.math.RoundingMode.HALF_UP).toPlainString() + " ₫"));
        }

        ProductVariant lockedVariant = variant != null ? lockVariant(variant) : null;
        if (lockedVariant != null && lockedVariant.getProduct() != null
                && !lockedVariant.getProduct().getId().equals(lockedProduct.getId())) {
            throw new IllegalArgumentException("Biến thể đã chọn không thuộc sản phẩm '" + lockedProduct.getName() + "'!");
        }
        if (lockedVariant == null && lockedProduct.getVariants() != null && !lockedProduct.getVariants().isEmpty()) {
            throw new IllegalArgumentException("Vui lòng chọn biến thể cho sản phẩm '" + lockedProduct.getName() + "'!");
        }

        if (lockedVariant != null) {
            int available = lockedVariant.getAvailableStock();
            if (available < quantity) {
                throw new IllegalStateException("Biến thể '" + lockedProduct.getName()
                        + " - " + lockedVariant.getColor() + " " + lockedVariant.getStorage()
                        + "' không đủ tồn kho khả dụng (cần " + quantity + ", còn " + available + ")");
            }
            lockedVariant.setReservedStock(lockedVariant.getReservedStock() + quantity);
            productVariantRepository.save(lockedVariant);
            if (lockedProduct.getVariants() != null && !lockedProduct.getVariants().isEmpty()) {
                lockedProduct.updateTotalReservedStock();
            } else {
                lockedProduct.setReservedStock(lockedProduct.getReservedStock() + quantity);
            }
            productRepository.save(lockedProduct);
        } else {
            int available = lockedProduct.getAvailableStock();
            if (available < quantity) {
                throw new IllegalStateException("Sản phẩm '" + lockedProduct.getName()
                        + "' không đủ tồn kho khả dụng (cần " + quantity + ", còn " + available + ")");
            }
            lockedProduct.setReservedStock(lockedProduct.getReservedStock() + quantity);
            productRepository.save(lockedProduct);
        }

        Order order = new Order();
        order.setOrderCode(resolveOrderCode(orderCode));
        order.setUser(user);
        order.setReceiverName(receiverName);
        order.setShippingAddress(shippingAddress);
        order.setReceiverPhone(receiverPhone);
        order.setInventoryDeducted(false);
        order.setInventoryReserved(true);
        order.setCreatedAt(LocalDateTime.now());

        boolean isOnlinePrepay = (paymentMethod == PaymentMethod.QR_CODE || paymentMethod == PaymentMethod.SEPAY);
        if (isOnlinePrepay) {
            order.setOrderStatus(OrderStatus.CHO_THANH_TOAN);
            order.setPaymentDeadline(LocalDateTime.now().plusMinutes(paymentDeadlineMinutes));
        } else {
            order.setOrderStatus(OrderStatus.CHO_XAC_NHAN);
        }

        OrderItem orderItem = new OrderItem();
        orderItem.setOrder(order);
        orderItem.setProduct(lockedProduct);
        orderItem.setVariant(lockedVariant);
        orderItem.setQuantity(quantity);
        orderItem.applyQuote(quote);

        order.addItem(orderItem);
        BigDecimal total = orderItem.getLineTotal();

        claimPromotions(List.of(quote));
        total = applyVoucherIfValid(order, total, voucherCode);
        // [DEMO-4F-B] Luồng web Mua ngay: mức giảm phải đúng mức khách đã xem trước (lệch -> rollback toàn bộ)
        if (claim != null) {
            verifyExpectedDiscount(voucherCode, order.getDiscount(), expectedDiscount);
        }
        order.setTotalAmount(total);

        Payment payment = new Payment();
        payment.setOrder(order);
        payment.setAmount(total);
        payment.setMethod(paymentMethod);
        payment.setStatus(PaymentStatus.PENDING);
        payment.setCreatedAt(LocalDateTime.now());
        order.setPayment(payment);

        Order savedOrder = orderRepository.save(order);
        paymentRepository.save(payment);

        String actorName = user.getUsername() != null ? user.getUsername() : "Customer";
        if (lockedVariant != null) {
            stockLogService.logVariant(lockedProduct, lockedVariant, savedOrder, StockLogType.RESERVE,
                    0, lockedVariant.getStock() != null ? lockedVariant.getStock() : 0, actorName,
                    "Giữ kho tạm (" + quantity + " máy) cho đơn Mua ngay " + savedOrder.getOrderCode());
        } else {
            stockLogService.log(lockedProduct, savedOrder, StockLogType.RESERVE,
                    0, lockedProduct.getStock() != null ? lockedProduct.getStock() : 0, actorName,
                    "Giữ kho tạm (" + quantity + " máy) cho đơn Mua ngay " + savedOrder.getOrderCode());
        }

        // 🔹 Ghi VoucherUsage nếu đơn có dùng voucher
        saveVoucherUsageIfApplied(savedOrder);
        recordPromotionUsage(savedOrder);

        OrderStatusHistory history = new OrderStatusHistory();
        history.setOrder(savedOrder);
        history.setStatus(savedOrder.getOrderStatus());
        history.setChangedAt(LocalDateTime.now());
        history.setNote("Đơn hàng đã được khởi tạo - Mua ngay (" + savedOrder.getOrderStatus().getDisplayName() + ")");
        history.setUpdatedBy(user != null ? user.getUsername() : "Customer");
        orderStatusHistoryRepository.save(history);

        if (claimRow != null) {
            claimRow.setOrderId(savedOrder.getId());
            checkoutIdempotencyRepository.save(claimRow);
        }
        entityManager.flush(); // như createOrderFromCart

        log.info("[Order][CREATE-INSTANT] Tạo đơn hàng {} | Status={} | inventoryDeducted=false",
                savedOrder.getOrderCode(), savedOrder.getOrderStatus().name());
        return savedOrder;
    }

    private java.util.Map<Long, com.laptopstore.laptopstore.dto.PriceQuote> quoteAll(List<Product> products) {
        if (pricingService != null) return pricingService.quoteAll(products);
        java.util.Map<Long, com.laptopstore.laptopstore.dto.PriceQuote> regular = new java.util.HashMap<>();
        for (Product p : products) regular.put(p.getId(), PricingService.quote(p, List.of()));
        return regular;
    }

    private void claimPromotions(java.util.Collection<com.laptopstore.laptopstore.dto.PriceQuote> quotes) {
        if (promotionUsageService != null) promotionUsageService.claim(quotes);
    }

    private void recordPromotionUsage(Order saved) {
        if (promotionUsageService != null) promotionUsageService.record(saved);
    }

    private BigDecimal applyVoucherIfValid(Order order, BigDecimal total, String voucherCode) {
        if (voucherCode == null || voucherCode.isBlank()) return total;

        Voucher v;
        BigDecimal discount;

        if (voucherService != null) {
            List<VoucherService.ProductLine> lines = new ArrayList<>();
            if (order.getOrderItems() != null) {
                for (OrderItem oi : order.getOrderItems()) {
                    lines.add(new VoucherService.ProductLine(oi.getProduct(), oi.getQuantity(), oi.getPrice()));
                }
            }
            VoucherService.VoucherValidationResult vr = voucherService.validateAndCalculate(voucherCode, order.getUser(), lines);
            if (!vr.valid()) {
                throw new IllegalStateException(vr.message());
            }
            v = vr.voucher();
            discount = vr.discount();
        } else {
            // Fallback cho pure Mockito unit test không inject VoucherService
            Optional<Voucher> opt = voucherRepository.findByCode(voucherCode.trim());
            if (opt.isEmpty()) {
                throw new IllegalStateException("Mã giảm giá '" + voucherCode.trim() + "' không tồn tại.");
            }
            v = opt.get();
            boolean valid =
                    Boolean.TRUE.equals(v.getActive()) &&
                            v.getQuantity() > 0 &&
                            (v.getStartDate() == null || !LocalDateTime.now().isBefore(v.getStartDate())) &&
                            (v.getEndDate() == null || !LocalDateTime.now().isAfter(v.getEndDate())) &&
                            (v.getMinOrderValue() == null || total.compareTo(v.getMinOrderValue()) >= 0);
            if (!valid) {
                throw new IllegalStateException("Mã giảm giá '" + v.getCode() + "' không hợp lệ hoặc đã hết hạn.");
            }
            discount = calculateDiscount(total, v);
            if (discount.compareTo(total) > 0) discount = total;
        }

        // Trừ lượt nguyên tử (chống 2 đơn đồng thời vượt quá số lượt còn lại)
        int updated = voucherRepository.decrementQuantityIfAvailable(v.getId());
        if (updated == 0) {
            throw new IllegalStateException("Mã giảm giá '" + v.getCode() + "' vừa hết lượt sử dụng!");
        }
        v.setQuantity(Math.max(0, v.getQuantity() - 1));
        v = voucherRepository.findById(v.getId()).orElse(v);

        order.setVoucher(v);
        order.setDiscount(discount);

        return total.subtract(discount).max(BigDecimal.ZERO);
    }

    /** [DEMO-4F-A] Có voucher thì bắt buộc có mức giảm đã xem trước và phải trùng mức giảm tính dưới khóa. */
    static void verifyExpectedDiscount(String voucherCode, BigDecimal actualDiscount, BigDecimal expectedDiscount) {
        boolean hasVoucher = voucherCode != null && !voucherCode.isBlank();
        BigDecimal actual = actualDiscount != null ? actualDiscount : BigDecimal.ZERO;
        if (!hasVoucher) {
            if (expectedDiscount != null && expectedDiscount.signum() != 0) {
                throw new CheckoutSnapshotService.CheckoutSnapshotMismatchException(
                        List.of("Mã giảm giá đã bị gỡ khỏi đơn"));
            }
            return;
        }
        if (expectedDiscount == null) {
            throw new CheckoutSnapshotService.CheckoutSnapshotMismatchException(
                    List.of("Mã giảm giá '" + voucherCode.trim() + "' chưa được áp dụng để xem mức giảm trước khi đặt hàng"));
        }
        if (actual.compareTo(expectedDiscount) != 0) {
            throw new CheckoutSnapshotService.CheckoutSnapshotMismatchException(
                    List.of("Mức giảm của mã '" + voucherCode.trim() + "' thay đổi: "
                            + expectedDiscount.setScale(0, java.math.RoundingMode.HALF_UP).toPlainString() + " ₫ → "
                            + actual.setScale(0, java.math.RoundingMode.HALF_UP).toPlainString() + " ₫"));
        }
    }

    /**
     * Hoàn lượt sử dụng Voucher khi đơn hàng bị hủy (idempotent qua cờ voucherRefunded).
     */
    private void refundVoucherIfApplied(Order order) {
        if (order == null || order.getVoucher() == null || order.isVoucherRefunded()) {
            return;
        }
        try {
            voucherRepository.incrementQuantity(order.getVoucher().getId());
            if (order.getId() != null) {
                voucherUsageRepository.findByOrder_Id(order.getId()).ifPresent(voucherUsageRepository::delete);
            }
            order.setVoucherRefunded(true);
            log.info("[Voucher][REFUND] Đã hoàn lại 1 lượt sử dụng mã '{}' cho đơn hủy {}",
                    order.getVoucher().getCode(), order.getOrderCode());
        } catch (Exception e) {
            log.warn("[Voucher][REFUND-WARN] Không thể hoàn lượt voucher cho đơn {}: {}",
                    order.getOrderCode(), e.getMessage());
        }
    }

    private BigDecimal calculateDiscount(BigDecimal total, Voucher v) {
        BigDecimal discount;
        if ("PERCENT".equalsIgnoreCase(v.getDiscountType())) {
            discount = total.multiply(v.getDiscountValue().divide(BigDecimal.valueOf(100)));
            if (v.getMaxDiscountAmount() != null && discount.compareTo(v.getMaxDiscountAmount()) > 0) {
                discount = v.getMaxDiscountAmount();
            }
        } else {
            discount = v.getDiscountValue();
        }
        return discount;
    }

    /**
     * Ghi VoucherUsage record sau khi order đã được persist.
     * Phải gọi SAU orderRepository.save() để order.id không null.
     *
     * @param order  Đơn hàng đã được persist (có id)
     */
    public void saveVoucherUsageIfApplied(Order order) {
        if (order == null || order.getVoucher() == null || order.getDiscount() == null
                || order.getDiscount().compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        // Tránh ghi trùng nếu webhook gọi lại
        if (voucherUsageRepository.findByOrder_Id(order.getId()).isPresent()) {
            return;
        }
        try {
            VoucherUsage usage = new VoucherUsage(
                    order.getVoucher(),
                    order.getUser(),
                    order,
                    order.getDiscount()
            );
            voucherUsageRepository.save(usage);
        } catch (Exception e) {
            // Log nhưng không fail order flow
            org.slf4j.LoggerFactory.getLogger(OrderService.class)
                    .warn("[VoucherUsage] Không ghi được VoucherUsage cho order {}: {}",
                            order.getOrderCode(), e.getMessage());
        }
    }


    @Transactional(rollbackFor = Exception.class)
    public void cancelOrder(Long orderId) {
        Order order = loadOrderForUpdate(orderId);

        if (order.getOrderStatus() == null || !order.getOrderStatus().isCancellable()) {
            throw new IllegalStateException("Không thể hủy đơn hàng ở trạng thái '"
                    + (order.getOrderStatus() != null ? order.getOrderStatus().getDisplayName() : "") + "'!");
        }

        updateOrderStatus(orderId, OrderStatus.DA_HUY, "Customer/System", "Đơn hàng đã bị hủy");
    }

    /**
     * [DEMO-5A hardening, R3] Hủy đơn quá hạn thanh toán. Điều kiện được kiểm tra DƯỚI KHÓA: tiền về trước thì không hủy nữa.
     * Dùng chung cho cả hai bộ quét định kỳ và GET /payment/check.
     *
     * <p>[DEMO-5A-E, D-7] Đã nhận tiền (thiếu/thừa) → KHÔNG tự hủy: giữ nguyên đơn và bằng chứng tiền để nhân viên đối soát. Hàng chỉ được giữ
     * thêm {@code app.payment.reconciliation.hold-minutes} phút sau hạn thanh toán rồi nhả; muốn đi tiếp phải giữ lại được hàng
     * ({@link #reserveInventoryIfNeeded}).</p>
     *
     * @return true nếu đơn bị hủy
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean cancelIfPaymentOverdue(Long orderId) {
        Order order = loadOrderForUpdate(orderId);
        if (order.getOrderStatus() != OrderStatus.CHO_THANH_TOAN || order.getPaymentDeadline() == null
                || !LocalDateTime.now().isAfter(order.getPaymentDeadline())
                || (order.getPayment() != null && order.getPayment().getStatus() != null && order.getPayment().getStatus().isPaid())) {
            return false;
        }
        if (PaymentReconciliation.awaiting(order)) {
            if (order.isInventoryReserved() && PaymentReconciliation.holdExpired(order.getPaymentDeadline(), reconciliationHoldMinutes, LocalDateTime.now())) {
                releaseReservedInventoryForOrder(order, "System", "Hết thời gian giữ hàng chờ đối soát thanh toán, đơn " + order.getOrderCode());
                order.getPayment().addReconciliationNote("Đã nhả hàng giữ (hết thời gian chờ đối soát); đơn KHÔNG bị hủy.");
                orderRepository.save(order);
            }
            return false;
        }
        Order cancelled = updateOrderStatus(orderId, OrderStatus.DA_HUY, "Customer/System", "Đơn hàng đã bị hủy");
        if (cancelled.getPayment() != null) {
            cancelled.getPayment().addReconciliationNote(
                    "Hết thời hạn thanh toán QR – Đơn hàng đã tự động hủy và nhả tồn giữ kho.");
        }
        return true;
    }

    /** Thời điểm hàng giữ của đơn chờ đối soát sẽ được nhả. */
    public LocalDateTime reconciliationHoldUntil(Order order) {
        return order.getPaymentDeadline() == null ? null : PaymentReconciliation.holdUntil(order.getPaymentDeadline(), reconciliationHoldMinutes);
    }

    /** [DEMO-5A hardening, R2] Khách xác thực OTP xong. Dưới khóa: đơn vừa bị hủy thì không được sống lại. */
    @Transactional(rollbackFor = Exception.class)
    public Order markOtpVerified(Long orderId) {
        Order order = loadOrderForUpdate(orderId);
        if (order.getOrderStatus() == OrderStatus.DA_HUY) {
            throw new IllegalStateException("Đơn hàng đã bị hủy, không thể xác thực OTP.");
        }
        order.setOtpVerified(true);
        if (!isOnlinePayment(order) && order.getOrderStatus() == OrderStatus.CHO_THANH_TOAN) {
            order.setOrderStatus(OrderStatus.CHO_XAC_NHAN);
        }
        return orderRepository.save(order);
    }

    /**
     * [DEMO-4A] Khách hàng tự hủy đơn: chỉ đơn của chính mình và chỉ khi CHƯA được cửa hàng xác nhận
     * (CHO_THANH_TOAN / CHO_XAC_NHAN). Sau khi xác nhận, chỉ Admin/Sale mới hủy được (hoàn kho tự động).
     */
    @Transactional(rollbackFor = Exception.class)
    public void cancelOrderByCustomer(Long orderId, String username) {
        Order order = loadOrderForUpdate(orderId);
        if (order.getUser() == null || username == null || !username.equals(order.getUser().getUsername())) {
            throw new SecurityException("Bạn không có quyền hủy đơn hàng này.");
        }
        OrderStatus st = order.getOrderStatus();
        if (st == OrderStatus.DA_HUY) {
            return; // idempotent: bấm hủy 2 lần / refresh
        }
        if (st == null || !st.isPendingPayment()) {
            throw new IllegalStateException("Đơn hàng đã được cửa hàng xác nhận ("
                    + (st != null ? st.getDisplayName() : "") + "), vui lòng liên hệ cửa hàng để hủy.");
        }
        updateOrderStatus(orderId, OrderStatus.DA_HUY, "Khách hàng: " + username, "Khách hàng tự hủy đơn");
    }

    /**
     * [DEMO-4A] Từ chối yêu cầu hoàn trả: đưa đơn về ĐÚNG trạng thái trước khi khách gửi yêu cầu
     * (Đã giao hàng hoặc Hoàn thành), không đổi kho/thanh toán. Không đi qua state machine thông thường
     * vì đây là thao tác "hoàn tác" có kiểm soát.
     */
    @Transactional(rollbackFor = Exception.class)
    public Order revertReturnRequest(Long orderId, String performedBy, String note) {
        Order order = loadOrderForUpdate(orderId);
        if (order.getOrderStatus() != OrderStatus.YEU_CAU_HOAN_TRA) {
            throw new IllegalStateException("Đơn " + order.getOrderCode() + " không ở trạng thái Yêu cầu hoàn trả (hiện tại: "
                    + (order.getOrderStatus() != null ? order.getOrderStatus().getDisplayName() : "?") + ").");
        }
        OrderStatus previous = orderStatusHistoryRepository
                .findFirstByOrderIdAndNewStatusOrderByCreatedAtDesc(orderId, OrderStatus.YEU_CAU_HOAN_TRA.name())
                .map(h -> OrderStatus.fromString(h.getOldStatus()))
                .filter(s -> s == OrderStatus.DA_GIAO_HANG || s == OrderStatus.HOAN_THANH)
                .orElse(OrderStatus.DA_GIAO_HANG);
        order.setOrderStatus(previous);
        Order saved = orderRepository.save(order);

        OrderStatusHistory history = new OrderStatusHistory();
        history.setOrder(saved);
        history.setOldStatus(OrderStatus.YEU_CAU_HOAN_TRA.name());
        history.setStatus(previous);
        history.setChangedAt(LocalDateTime.now());
        history.setUpdatedBy(performedBy != null && !performedBy.isBlank() ? performedBy : "Admin");
        history.setNote("Từ chối yêu cầu hoàn trả" + (note != null && !note.isBlank() ? ": " + note : ""));
        orderStatusHistoryRepository.save(history);
        return saved;
    }

    /**
     * [DEMO-4A] Xóa đơn hàng: chỉ cho phép đơn ĐÃ HỦY, không còn giữ/trừ kho và chưa thu tiền.
     * Đơn hợp lệ phải được giữ lại làm lịch sử kinh doanh (doanh thu, kho, đối soát).
     */
    @Transactional(rollbackFor = Exception.class)
    public void deleteOrderSafely(Long id) {
        Order order = loadOrderForUpdate(id);
        if (order.getOrderStatus() != OrderStatus.DA_HUY) {
            throw new IllegalStateException("Chỉ được xóa đơn đã hủy. Đơn " + order.getOrderCode()
                    + " đang ở trạng thái '" + (order.getOrderStatus() != null ? order.getOrderStatus().getDisplayName() : "?") + "'.");
        }
        if (order.isInventoryReserved() || order.isInventoryDeducted()) {
            throw new IllegalStateException("Đơn " + order.getOrderCode() + " vẫn còn giữ/trừ kho, không thể xóa.");
        }
        if (!isDeletionSafeForPayment(order.getPayment())) {
            throw new IllegalStateException("Đơn " + order.getOrderCode() + " có giao dịch đã thu tiền/chờ hoàn tiền, không thể xóa.");
        }
        // Gỡ các bản ghi phụ thuộc có khóa ngoại tới orders (MySQL/H2 đều chặn xóa nếu còn):
        //  - Nhật ký kho: GIỮ LẠI để kiểm toán (ghi chú đã chứa mã đơn), chỉ gỡ liên kết order_id.
        //  - Lịch sử trạng thái, VoucherUsage: thuộc riêng đơn này -> xóa cùng đơn.
        if (stockLogRepository != null) {
            for (StockLog l : stockLogRepository.findByOrder_Id(order.getId())) {
                l.setOrder(null);
                stockLogRepository.save(l);
            }
        }
        if (orderStatusHistoryRepository != null) {
            orderStatusHistoryRepository.deleteAll(orderStatusHistoryRepository.findByOrderIdOrderByCreatedAtAsc(order.getId()));
        }
        if (voucherUsageRepository != null) {
            voucherUsageRepository.findByOrder_Id(order.getId()).ifPresent(voucherUsageRepository::delete);
        }
        orderRepository.delete(order);
    }

    /** Đơn đã/đang dính tiền thật (đã thu, chờ hoàn, hoặc còn dấu vết tiền nhận) phải giữ lại để đối soát. */
    public static boolean isDeletionSafeForPayment(Payment payment) {
        if (payment == null) return true;
        PaymentStatus ps = payment.getStatus();
        return !payment.hasReceivedMoney() && (ps == null || !(ps.isPaid() || ps == PaymentStatus.REFUND_PENDING));
    }

    /**
     * ✅ Xác nhận thanh toán QR thành công → chuyển sang CHO_XAC_NHAN để Admin duyệt và trừ kho
     */
    @Transactional(rollbackFor = Exception.class)
    public void confirmQrPayment(Long orderId, String performedBy) {
        Order order = loadOrderForUpdate(orderId);

        if (!OrderStatus.CHO_THANH_TOAN.equals(order.getOrderStatus())) {
            log.debug("[Order][QR-SKIP] Đơn {} hiện đang ở trạng thái {}, bỏ qua confirmQrPayment.",
                    order.getOrderCode(), order.getOrderStatus());
            return;
        }

        if (order.getPayment() != null) {
            order.getPayment().setStatus(PaymentStatus.PAID);
        }
        String actor = (performedBy != null && !performedBy.isBlank()) ? performedBy : "System";
        updateOrderStatus(orderId, OrderStatus.CHO_XAC_NHAN, actor, "Thanh toán QR thành công – Chờ xác nhận đơn hàng");
    }

    // ===========================
    // 🔹 CRUD & QUERIES
    // ===========================

    public List<Order> getAllOrders() { return orderRepository.findAll(); }

    public List<Order> getOrdersByUser(Long userId) { return orderRepository.findByUser_Id(userId); }

    public Optional<Order> getOrderById(Long id) { return orderRepository.findById(id); }

    public List<Order> searchOrders(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return orderRepository.findAll(Sort.by("createdAt").descending());
        }
        return orderRepository.searchOrdersByKeyword(keyword.trim());
    }

    public Optional<Order> findById(Long id) { return orderRepository.findById(id); }

    public void deleteOrder(Long id) { orderRepository.deleteById(id); }

    public Order saveOrder(Order order) { return orderRepository.save(order); }

    public Order getByOrderCode(String code) {
        return orderRepository.findByOrderCode(code).orElse(null);
    }

    /**
     * [DEMO-4E-A] Lấy mã đơn: dùng mã được truyền vào (đã kiểm tra định dạng) hoặc sinh mới.
     * Việc kiểm tra tồn kho trước khi insert chỉ giảm xác suất trùng; bảo đảm cuối cùng là unique constraint
     * {@code orders.order_code} + cơ chế thử lại trong {@link OrderPlacementService}.
     */
    private String resolveOrderCode(String preassigned) {
        if (preassigned != null) {
            if (!OrderCodeGenerator.isValidFormat(preassigned)) {
                throw new IllegalArgumentException("Mã đơn hàng không đúng định dạng DHyyyyMMdd-NNNN: " + preassigned);
            }
            return preassigned;
        }
        if (orderCodeGenerator == null) {
            throw new IllegalStateException("OrderCodeGenerator chưa được cấu hình cho OrderService");
        }
        return orderCodeGenerator.generate();
    }

    /** [DEMO-4B] Doanh thu thuần của 1 ngày (theo ngày đặt đơn) – chỉ đơn thuộc RevenuePolicy.REVENUE_STATUSES. */
    public BigDecimal getRevenueByDate(LocalDate date) {
        return orderRepository.sumRevenueByDateRange(date.atStartOfDay(), date.atTime(java.time.LocalTime.MAX),
                RevenuePolicy.REVENUE_STATUSES).orElse(BigDecimal.ZERO);
    }

    public int countOrdersByDate(LocalDate date) {
        return orderRepository.countOrdersByDate(date);
    }

    public List<Order> getRecentOrders(int limit) {
        return orderRepository.findRecentOrders(limit);
    }

    public Page<Order> getPagedOrders(int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        return orderRepository.findAll(pageable);
    }

    public List<Order> getOrdersByDateRange(LocalDate startDate, LocalDate endDate) {
        if (startDate == null) startDate = LocalDate.now().minusDays(6);
        if (endDate == null) endDate = LocalDate.now();
        LocalDateTime start = startDate.atStartOfDay();
        LocalDateTime end = endDate.atTime(23, 59, 59);
        return orderRepository.findOrdersByDateRange(start, end);
    }

    public BigDecimal getRevenueByDateRange(LocalDate startDate, LocalDate endDate) {
        if (startDate == null) startDate = LocalDate.now().minusDays(6);
        if (endDate == null) endDate = LocalDate.now();
        LocalDateTime start = startDate.atStartOfDay();
        LocalDateTime end = endDate.atTime(java.time.LocalTime.MAX);
        // [DEMO-4B] Cùng định nghĩa với SalesMetricsService.netRevenue
        return orderRepository.sumRevenueByDateRange(start, end, RevenuePolicy.REVENUE_STATUSES).orElse(BigDecimal.ZERO);
    }

    public long countOrdersByDateRange(LocalDate startDate, LocalDate endDate) {
        if (startDate == null) startDate = LocalDate.now().minusDays(6);
        if (endDate == null) endDate = LocalDate.now();
        LocalDateTime start = startDate.atStartOfDay();
        LocalDateTime end = endDate.atTime(23, 59, 59);
        return orderRepository.countOrdersByDateRange(start, end);
    }

    public long countOrdersByStatusesInRange(LocalDate startDate, LocalDate endDate, List<OrderStatus> statuses) {
        if (startDate == null) startDate = LocalDate.now().minusDays(6);
        if (endDate == null) endDate = LocalDate.now();
        if (statuses == null || statuses.isEmpty()) return 0;
        LocalDateTime start = startDate.atStartOfDay();
        LocalDateTime end = endDate.atTime(23, 59, 59);
        return orderRepository.countOrdersByDateRangeAndStatuses(start, end, statuses);
    }

    public List<Order> filterOrders(String statusGroup, LocalDate startDate, LocalDate endDate) {
        LocalDateTime start = startDate != null ? startDate.atStartOfDay() : LocalDate.now().minusYears(1).atStartOfDay();
        LocalDateTime end = endDate != null ? endDate.atTime(23, 59, 59) : LocalDate.now().atTime(23, 59, 59);

        List<Order> orders = orderRepository.findOrdersByDateRange(start, end);

        if (statusGroup == null || statusGroup.isBlank() || statusGroup.equalsIgnoreCase("all")) {
            return orders;
        }

        List<OrderStatus> targetStatuses;
        if (statusGroup.equalsIgnoreCase("success")) {
            targetStatuses = OrderStatus.SUCCESS_STATUSES;
        } else if (statusGroup.equalsIgnoreCase("pending")) {
            targetStatuses = OrderStatus.PENDING_STATUSES;
        } else if (statusGroup.equalsIgnoreCase("cancelled")) {
            targetStatuses = OrderStatus.CANCELLED_STATUSES;
        } else {
            OrderStatus st = OrderStatus.fromString(statusGroup);
            targetStatuses = List.of(st);
        }

        return orders.stream()
                .filter(o -> o.getOrderStatus() != null && targetStatuses.contains(o.getOrderStatus()))
                .toList();
    }

    public java.util.Map<String, Object> getDailyRevenueDataInRange(LocalDate startDate, LocalDate endDate) {
        if (startDate == null) startDate = LocalDate.now().minusDays(6);
        if (endDate == null) endDate = LocalDate.now();
        if (startDate.isAfter(endDate)) {
            LocalDate temp = startDate;
            startDate = endDate;
            endDate = temp;
        }

        List<String> labels = new ArrayList<>();
        List<BigDecimal> revenues = new ArrayList<>();
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd/MM");

        LocalDate current = startDate;
        while (!current.isAfter(endDate)) {
            labels.add(current.format(fmt));
            BigDecimal rev = getRevenueByDate(current);
            revenues.add(rev != null ? rev : BigDecimal.ZERO);
            current = current.plusDays(1);
        }

        java.util.Map<String, Object> map = new java.util.HashMap<>();
        map.put("labels", labels);
        map.put("revenues", revenues);
        return map;
    }

    /**
     * @deprecated [DEMO-4B] Bỏ qua dòng thiếu giá vốn (làm lợi nhuận bị thổi phồng). Dùng
     * SalesMetricsService.summarize(...).getCogs() kèm costStatus/costCoveragePercent.
     */
    @Deprecated
    public BigDecimal getCogsInRange(LocalDate startDate, LocalDate endDate) {
        if (startDate == null) startDate = LocalDate.now().minusDays(6);
        if (endDate == null) endDate = LocalDate.now();
        LocalDateTime start = startDate.atStartOfDay();
        LocalDateTime end = endDate.atTime(23, 59, 59);

        List<Order> orders = orderRepository.findOrdersByDateRange(start, end).stream()
            .filter(o -> RevenuePolicy.countsAsRevenue(o.getOrderStatus()))
            .toList();

        BigDecimal totalCogs = BigDecimal.ZERO;
        for (Order order : orders) {
            for (OrderItem item : order.getOrderItems()) {
                BigDecimal importPrice = item.getUnitCost();
                if (importPrice != null) {
                    // giá vốn đã chốt khi xuất kho
                } else if (item.getVariant() != null && item.getVariant().getImportPrice() != null) {
                    importPrice = item.getVariant().getImportPrice();
                } else if (item.getProduct() != null && item.getProduct().getImportPrice() != null) {
                    importPrice = item.getProduct().getImportPrice();
                }
                if (importPrice != null) {
                    totalCogs = totalCogs.add(importPrice.multiply(BigDecimal.valueOf(item.getQuantity())));
                }
            }
        }
        return totalCogs;
    }

    public BigDecimal getTotalDiscountInRange(LocalDate startDate, LocalDate endDate) {
        if (startDate == null) startDate = LocalDate.now().minusDays(6);
        if (endDate == null) endDate = LocalDate.now();
        LocalDateTime start = startDate.atStartOfDay();
        LocalDateTime end = endDate.atTime(23, 59, 59);
        BigDecimal result = orderRepository.sumDiscountByDateRange(start, end, RevenuePolicy.REVENUE_STATUSES);
        return result != null ? result : BigDecimal.ZERO;
    }

}
