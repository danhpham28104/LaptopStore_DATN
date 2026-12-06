package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.OrderRepository;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntUnaryOperator;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * [DEMO-4E-A] Sinh mã đơn hàng theo định dạng cố định {@code DHyyyyMMdd-NNNN} (NNNN ∈ [1000, 9999]).
 *
 * <p><b>Định dạng không được đổi</b>: SePay webhook bóc mã bằng regex {@code DH\d{8}-\d{4}}
 * (xem {@code SePayWebhookController.ORDER_CODE_PATTERN}) – regex không có ranh giới từ, nên một mã 5 chữ số
 * sẽ bị cắt còn 4 chữ số đầu và có thể khớp nhầm sang đơn khác.</p>
 *
 * <p>Phân tách trách nhiệm (đây KHÔNG phải cơ chế chống trùng tuyệt đối):</p>
 * <ul>
 *   <li>Lớp này chỉ <b>giảm xác suất</b> trùng bằng cách kiểm tra mã đã tồn tại trước khi trả về.
 *       Hai request đồng thời vẫn có thể nhận cùng một mã.</li>
 *   <li>Bảo đảm cuối cùng là <b>unique constraint</b> trên {@code orders.order_code}.</li>
 *   <li>Khi insert vi phạm unique, {@link OrderPlacementService} thử lại toàn bộ giao dịch tạo đơn
 *       với mã mới (giao dịch cũ đã rollback hoàn toàn).</li>
 * </ul>
 *
 * <p>Không còn nhánh "fallback" dùng {@code System.nanoTime()} như trước (nhánh đó không kiểm tra trùng và
 * có thể sinh mã sai định dạng khi {@code nanoTime()} âm). Khi một ngày đã dùng hết 9000 mã, lớp này ném
 * {@link OrderCodeExhaustedException} thay vì trả về một mã không hợp lệ.</p>
 */
@Component
public class OrderCodeGenerator {

    public static final String PREFIX = "DH";
    public static final int MIN_SERIAL = 1000;
    public static final int MAX_SERIAL = 9999;
    /** Số mã tối đa mỗi ngày với định dạng hiện tại. */
    public static final int CAPACITY_PER_DAY = MAX_SERIAL - MIN_SERIAL + 1; // 9000
    /** Định dạng đầy đủ (đúng 4 chữ số) – khớp với regex của SePay webhook. */
    public static final Pattern FULL_PATTERN = Pattern.compile("^DH\\d{8}-\\d{4}$");

    static final int RANDOM_ATTEMPTS = 20;
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final OrderRepository orderRepository;

    /** Nguồn số ngẫu nhiên: nhận cận trên (exclusive) trả về số trong [0, bound). Có thể thay trong test. */
    private volatile IntUnaryOperator randomSource = bound -> ThreadLocalRandom.current().nextInt(bound);

    public OrderCodeGenerator(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    public static String prefixFor(LocalDate date) {
        return PREFIX + date.format(DATE_FMT) + "-";
    }

    public static String format(LocalDate date, int serial) {
        if (serial < MIN_SERIAL || serial > MAX_SERIAL) {
            throw new IllegalArgumentException("Số thứ tự mã đơn phải nằm trong [1000, 9999]: " + serial);
        }
        return prefixFor(date) + serial;
    }

    /** Sinh mã cho ngày hiện tại, có kiểm tra trùng trong DB. */
    public String generate() {
        return generate(LocalDate.now());
    }

    public String generate(LocalDate date) {
        String prefix = prefixFor(date);
        return generate(date,
                code -> orderRepository.findByOrderCode(code).isPresent(),
                () -> new HashSet<>(orderRepository.findOrderCodesByPrefix(prefix)));
    }

    /**
     * Thuật toán (tách khỏi repository để kiểm thử thuần):
     * <ol>
     *   <li>Thử tối đa {@value #RANDOM_ATTEMPTS} số ngẫu nhiên, mỗi số kiểm tra tồn tại (rẻ, giữ mã khó đoán).</li>
     *   <li>Nếu cả {@value #RANDOM_ATTEMPTS} lần đều trùng (ngày rất đông đơn), đọc toàn bộ mã đã dùng trong ngày
     *       và quét tuần tự từ một vị trí ngẫu nhiên để tìm chỗ trống.</li>
     *   <li>Không còn chỗ trống → {@link OrderCodeExhaustedException}.</li>
     * </ol>
     */
    String generate(LocalDate date, Predicate<String> exists, java.util.function.Supplier<Set<String>> usedCodesOfDay) {
        for (int i = 0; i < RANDOM_ATTEMPTS; i++) {
            String candidate = format(date, MIN_SERIAL + randomSource.applyAsInt(CAPACITY_PER_DAY));
            if (!exists.test(candidate)) {
                return candidate;
            }
        }
        Set<String> used = usedCodesOfDay.get();
        int start = randomSource.applyAsInt(CAPACITY_PER_DAY);
        for (int k = 0; k < CAPACITY_PER_DAY; k++) {
            String candidate = format(date, MIN_SERIAL + (start + k) % CAPACITY_PER_DAY);
            if (!used.contains(candidate)) {
                return candidate;
            }
        }
        throw new OrderCodeExhaustedException(date);
    }

    /** Chỉ dùng trong test: cố định chuỗi số ngẫu nhiên để tạo trùng có chủ đích. */
    void setRandomSourceForTest(IntUnaryOperator source) {
        this.randomSource = source != null ? source : bound -> ThreadLocalRandom.current().nextInt(bound);
    }

    /** Kiểm tra một mã có đúng định dạng SePay chấp nhận không. */
    public static boolean isValidFormat(String code) {
        return code != null && FULL_PATTERN.matcher(code).matches();
    }

    /** Ném khi một ngày đã dùng hết 9000 mã. Là IllegalStateException để controller hiển thị thông báo. */
    public static class OrderCodeExhaustedException extends IllegalStateException {
        public OrderCodeExhaustedException(LocalDate date) {
            super("Hệ thống đã đạt giới hạn " + CAPACITY_PER_DAY + " mã đơn hàng trong ngày "
                    + date.format(DATE_FMT) + ". Vui lòng thử lại sau hoặc liên hệ cửa hàng.");
        }
    }

    /** Dùng nội bộ (ví dụ báo cáo/kiểm thử): số mã đã dùng trong ngày. */
    public int countUsed(LocalDate date) {
        List<String> codes = orderRepository.findOrderCodesByPrefix(prefixFor(date));
        return codes == null ? 0 : codes.size();
    }
}
