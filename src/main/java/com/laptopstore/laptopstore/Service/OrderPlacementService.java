package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.CheckoutIdempotencyRepository;
import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.entity.CheckoutIdempotency;
import com.laptopstore.laptopstore.entity.Order;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import com.laptopstore.laptopstore.entity.User;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * [DEMO-4E-A] Điểm vào duy nhất để controller tạo đơn hàng, có thử lại an toàn khi trùng {@code order_code}.
 *
 * <h3>Vì sao được phép thử lại toàn bộ lần tạo đơn?</h3>
 * <ul>
 *   <li>Lớp này <b>không</b> có {@code @Transactional}. Mỗi lần thử gọi một phương thức {@code @Transactional}
 *       của {@link OrderService}; giữ kho ({@code reservedStock}), trừ lượt voucher, tạo Payment, ghi StockLog,
 *       VoucherUsage, lịch sử trạng thái và xóa giỏ hàng đều nằm trong <b>cùng một giao dịch</b>.</li>
 *   <li>Khi insert vi phạm unique constraint, giao dịch đó rollback toàn bộ ⇒ chưa có tác dụng phụ nào tồn tại.</li>
 *   <li>Không có tác dụng phụ ngoài DB trong giao dịch tạo đơn (OTP gửi ở bước sau; analytics ghi ở controller
 *       sau khi tạo đơn thành công; SePay chỉ được gọi khi khách mở trang thanh toán).</li>
 *   <li>Nếu đang có giao dịch bao ngoài (caller tự mở transaction), lớp này <b>không</b> thử lại vì giao dịch ngoài
 *       đã bị đánh dấu rollback-only và phần việc trước đó sẽ không được hoàn tác riêng.</li>
 * </ul>
 *
 * <h3>Chỉ thử lại khi lỗi chắc chắn do trùng mã</h3>
 * Lỗi {@link DataIntegrityViolationException} (hoặc lỗi chờ khóa khi một giao dịch khác đang insert cùng mã) chỉ được
 * coi là trùng mã nếu thông báo lỗi chứa đúng mã vừa thử, hoặc mã đó đã tồn tại trong DB. Mọi lỗi toàn vẹn khác
 * được ném nguyên trạng.
 */
@Service
public class OrderPlacementService {

    private static final Logger log = LoggerFactory.getLogger(OrderPlacementService.class);

    /** Số lần thử tối đa (lần đầu + 2 lần thử lại). */
    public static final int MAX_ATTEMPTS = 3;

    private final OrderService orderService;
    private final OrderCodeGenerator orderCodeGenerator;
    private final OrderRepository orderRepository;
    private final CheckoutIdempotencyRepository idempotencyRepository;

    /** [DEMO-4F-B] Khóa chống trùng hợp lệ: 16–64 ký tự chữ, số, gạch ngang (UUID do trang Mua ngay sinh). */
    static final java.util.regex.Pattern IDEMPOTENCY_KEY = java.util.regex.Pattern.compile("^[A-Za-z0-9-]{16,64}$");

    public OrderPlacementService(OrderService orderService,
                                 OrderCodeGenerator orderCodeGenerator,
                                 OrderRepository orderRepository,
                                 CheckoutIdempotencyRepository idempotencyRepository) {
        this.orderService = orderService;
        this.orderCodeGenerator = orderCodeGenerator;
        this.orderRepository = orderRepository;
        this.idempotencyRepository = idempotencyRepository;
    }

    /** [DEMO-4F-B] Kết quả Mua ngay: {@code replayed=true} khi khóa đã được dùng và đơn cũ được trả lại. */
    public record PlacementResult(Order order, boolean replayed) {}

    public Order placeFromCart(User user, String receiverName, String shippingAddress, String receiverPhone,
                               PaymentMethod paymentMethod, String voucherCode) {
        return placeFromCart(user, receiverName, shippingAddress, receiverPhone, paymentMethod, voucherCode, null, null);
    }

    /** [DEMO-4F-A] Đặt từ giỏ, đối chiếu dưới khóa với snapshot đã xác nhận và mức giảm voucher đã xem trước. */
    public Order placeFromCart(User user, String receiverName, String shippingAddress, String receiverPhone,
                               PaymentMethod paymentMethod, String voucherCode,
                               com.laptopstore.laptopstore.dto.CheckoutSnapshot expected,
                               java.math.BigDecimal expectedDiscount) {
        try {
            return executeWithOrderCodeRetry(
                    code -> orderService.createOrderFromCart(user, receiverName, shippingAddress, receiverPhone,
                            paymentMethod, voucherCode, code, expected, expectedDiscount),
                    orderCodeGenerator::generate);
        } catch (ConcurrencyFailureException busy) {
            throw new PlacementBusyException(busy);
        }
    }

    public Order placeInstant(User user, Product product, ProductVariant variant, int quantity,
                              String receiverName, String shippingAddress, String receiverPhone,
                              PaymentMethod paymentMethod, String voucherCode) {
        return executeWithOrderCodeRetry(
                code -> orderService.createOrderInstant(user, product, variant, quantity, receiverName,
                        shippingAddress, receiverPhone, paymentMethod, voucherCode, code),
                orderCodeGenerator::generate);
    }

    /**
     * [DEMO-4F-B] Mua ngay chống trùng phía server.
     *
     * <ol>
     *   <li>Khóa sai định dạng → {@link IdempotencyKeyInvalidException}.</li>
     *   <li>Khóa đã dùng (đơn đã commit) → trả lại đúng đơn đó ({@code replayed}); nội dung khác → từ chối.</li>
     *   <li>Chưa dùng → tạo đơn; bản ghi khóa được INSERT trong cùng giao dịch, UNIQUE(user_id, idem_key) chặn
     *       request song song. Request thua nhận lỗi unique sau khi request thắng commit → tra lại và trả đơn đó.</li>
     * </ol>
     * Không dựa vào session hay {@code synchronized}: hai instance ứng dụng dùng chung DB vẫn đúng.
     */
    public PlacementResult placeInstantIdempotent(User user, Product product, ProductVariant variant, int quantity,
                                                  String receiverName, String shippingAddress, String receiverPhone,
                                                  PaymentMethod paymentMethod, String voucherCode,
                                                  java.math.BigDecimal expectedUnitPrice,
                                                  java.math.BigDecimal expectedDiscount,
                                                  String idempotencyKey, String requestHash) {
        if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) {
            throw new IdempotencyKeyInvalidException(
                    "Phiên Mua ngay không hợp lệ hoặc đã cũ. Vui lòng tải lại trang và đặt hàng lại.");
        }
        Long userId = user.getId();
        java.util.Optional<CheckoutIdempotency> existing = idempotencyRepository.findByUserIdAndIdemKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            return replay(existing.get(), user, requestHash);
        }
        OrderService.BuyNowClaim claim = new OrderService.BuyNowClaim(userId, idempotencyKey, requestHash);
        try {
            Order order = executeWithOrderCodeRetry(
                    code -> orderService.createOrderInstant(user, product, variant, quantity, receiverName,
                            shippingAddress, receiverPhone, paymentMethod, voucherCode, code, claim, expectedUnitPrice,
                            expectedDiscount),
                    orderCodeGenerator::generate);
            return new PlacementResult(order, false);
        } catch (DataIntegrityViolationException | ConcurrencyFailureException ex) {
            // Có thể là request trùng khóa vừa thua ở chỉ mục unique -> tra lại bản ghi đã commit
            java.util.Optional<CheckoutIdempotency> winner = idempotencyRepository.findByUserIdAndIdemKey(userId, idempotencyKey);
            if (winner.isPresent()) {
                log.info("[BuyNow][IDEMPOTENT] user={} key={} – request trùng song song, trả lại đơn đã tạo", userId, idempotencyKey);
                return replay(winner.get(), user, requestHash);
            }
            if (ex instanceof ConcurrencyFailureException && !(ex instanceof OrderService.BuyNowClaimBusyException)) {
                throw new PlacementBusyException(ex);
            }
            if (ex instanceof ConcurrencyFailureException) {
                // Request còn lại chưa kết thúc (hết thời gian chờ khóa) – không tạo đơn, không 500
                throw new IdempotencyInProgressException(
                        "Đơn Mua ngay này đang được xử lý. Vui lòng đợi vài giây rồi kiểm tra mục Đơn hàng của tôi.");
            }
            throw ex;
        }
    }

    /**
     * [DEMO-5A hardening, R4] Yêu cầu này đã tạo đơn chưa? Phải hỏi TRƯỚC mọi kiểm tra thay đổi theo thời gian (giá, khuyến mãi, tồn,
     * địa chỉ, sản phẩm ẩn/hiện): chính đơn đó có thể vừa dùng lượt khuyến mãi cuối làm giá đổi.
     *
     * @return đơn cũ nếu cùng người, cùng khóa, cùng nội dung; rỗng nếu khóa chưa dùng (hoặc sai định dạng)
     * @throws IdempotencyKeyReuseException khóa đã dùng cho nội dung khác
     */
    public java.util.Optional<Order> findReplay(User user, String idempotencyKey, String requestHash) {
        if (idempotencyKey == null || !IDEMPOTENCY_KEY.matcher(idempotencyKey).matches()) return java.util.Optional.empty();
        return idempotencyRepository.findByUserIdAndIdemKey(user.getId(), idempotencyKey)
                .map(row -> replay(row, user, requestHash).order());
    }

    private PlacementResult replay(CheckoutIdempotency row, User user, String requestHash) {
        if (!row.getUserId().equals(user.getId())) {
            // Không thể xảy ra (tra cứu luôn theo user) – phòng thủ
            throw new IdempotencyKeyInvalidException("Phiên Mua ngay không hợp lệ. Vui lòng tải lại trang.");
        }
        if (requestHash != null && !requestHash.equals(row.getRequestHash())) {
            throw new IdempotencyKeyReuseException(
                    "Nội dung đặt hàng khác với lần gửi trước của cùng phiên Mua ngay. Vui lòng tải lại trang để đặt đơn mới.");
        }
        Order order = row.getOrderId() == null ? null : orderRepository.findById(row.getOrderId()).orElse(null);
        if (order == null || order.getUser() == null || !order.getUser().getId().equals(user.getId())) {
            throw new IdempotencyKeyReuseException(
                    "Yêu cầu này đã được xử lý trước đó và đơn hàng không còn. Vui lòng tải lại trang Mua ngay để đặt đơn mới.");
        }
        return new PlacementResult(order, true);
    }

    /**
     * [DEMO-4F-B] Dấu vân tay nội dung yêu cầu (SHA-256 hex). Server tự tính từ tham số đã kiểm tra – client không gửi.
     */
    public static String requestHash(Long userId, Long productId, Long variantId, int quantity, PaymentMethod paymentMethod,
                                     Long addressId, String voucherCode, java.math.BigDecimal expectedUnitPrice) {
        String canonical = String.join("|",
                String.valueOf(userId), String.valueOf(productId), String.valueOf(variantId), String.valueOf(quantity),
                String.valueOf(paymentMethod), String.valueOf(addressId),
                voucherCode == null ? "" : voucherCode.trim().toUpperCase(java.util.Locale.ROOT),
                expectedUnitPrice == null ? "" : expectedUnitPrice.stripTrailingZeros().toPlainString());
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Lõi thử lại (public để kiểm thử với nguồn mã cố định).
     *
     * @param attempt    một lần tạo đơn trọn vẹn trong giao dịch riêng, nhận mã đơn cần dùng
     * @param codeSource nguồn mã đơn cho từng lần thử
     */
    public Order executeWithOrderCodeRetry(Function<String, Order> attempt, Supplier<String> codeSource) {
        boolean outerTx = TransactionSynchronizationManager.isActualTransactionActive();
        int maxAttempts = outerTx ? 1 : MAX_ATTEMPTS;
        RuntimeException last = null;

        for (int i = 1; i <= maxAttempts; i++) {
            String code = codeSource.get();
            try {
                return attempt.apply(code);
            } catch (DataIntegrityViolationException | ConcurrencyFailureException ex) {
                if (!isOrderCodeConflict(ex, code)) {
                    // [DEMO-5A hardening, R9] Deadlock / dữ liệu vừa đổi: giao dịch đã rollback trọn vẹn nên chạy lại từ đầu là an toàn
                    if (!outerTx && i < maxAttempts && ex instanceof ConcurrencyFailureException c && UserMessages.isRetryable(c)) {
                        log.warn("[Checkout][RETRY] Tranh chấp dữ liệu (lần {}/{}), thử lại: {}", i, maxAttempts, ex.getMessage());
                        continue;
                    }
                    throw ex; // lỗi toàn vẹn khác (khóa ngoại, NOT NULL...), hết giờ chờ khóa, hoặc hết lượt thử
                }
                last = ex;
                if (outerTx) {
                    log.error("[OrderCode][CONFLICT] Trùng mã {} trong giao dịch bao ngoài – không thử lại", code);
                    break;
                }
                log.warn("[OrderCode][RETRY] Trùng mã {} khi insert (lần {}/{}), giao dịch đã rollback – thử lại với mã mới",
                        code, i, maxAttempts);
            }
        }
        throw new OrderCodeConflictException(
                "Không thể tạo mã đơn hàng duy nhất do có nhiều đơn được đặt cùng lúc. Vui lòng thử lại.", last);
    }

    /** Lỗi chắc chắn do trùng mã khi: thông báo lỗi chứa mã vừa thử, hoặc mã đó đã có trong DB (đơn khác đã commit). */
    boolean isOrderCodeConflict(RuntimeException ex, String code) {
        if (code == null) return false;
        for (Throwable t = ex; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && msg.contains(code)) {
                return true;
            }
            if (t.getCause() == t) break;
        }
        try {
            return orderRepository.findByOrderCode(code).isPresent();
        } catch (RuntimeException lookupFailure) {
            log.warn("[OrderCode] Không kiểm tra được mã {} sau lỗi insert: {}", code, lookupFailure.getMessage());
            return false;
        }
    }

    /** [DEMO-4F-B] Thiếu/sai khóa chống trùng. */
    public static class IdempotencyKeyInvalidException extends IllegalStateException {
        public IdempotencyKeyInvalidException(String message) { super(message); }
    }

    /** [DEMO-4F-B] Khóa đã dùng cho nội dung khác, hoặc đơn của khóa không còn. */
    public static class IdempotencyKeyReuseException extends IllegalStateException {
        public IdempotencyKeyReuseException(String message) { super(message); }
    }

    /** [DEMO-4F-B] Request trùng khóa khác vẫn đang chạy (hết thời gian chờ khóa DB). */
    public static class IdempotencyInProgressException extends IllegalStateException {
        public IdempotencyInProgressException(String message) { super(message); }
    }

    /** [DEMO-5A hardening, R8] Không lấy được khóa/tranh chấp kéo dài. Giao dịch đã rollback: KHÔNG có đơn, kho, voucher nào bị ghi. */
    public static class PlacementBusyException extends IllegalStateException {
        public PlacementBusyException(Throwable cause) {
            super("Hệ thống đang bận nên đơn hàng CHƯA được tạo. Vui lòng thử lại sau ít phút.", cause);
        }
    }

    /** Hết số lần thử do trùng mã liên tiếp. Là IllegalStateException để controller hiển thị thông báo thân thiện. */
    public static class OrderCodeConflictException extends IllegalStateException {
        public OrderCodeConflictException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
