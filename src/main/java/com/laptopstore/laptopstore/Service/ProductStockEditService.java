package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import com.laptopstore.laptopstore.enums.StockLogType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * [DEMO-5A hardening, R6] Áp dụng ô "tồn kho" của form sửa sản phẩm mà không ghi đè hàng đã bán trong lúc form đang mở.
 *
 * <p>Form gửi kèm SỐ GỐC (tồn lúc mở form). Chỉ khi người dùng thật sự sửa ô đó VÀ tồn hiện tại vẫn đúng bằng số gốc thì mới đổi
 * (có StockLog). Sửa trên số đã cũ, hoặc form không có số gốc mà số gửi lên khác tồn hiện tại → không đổi, trả về lý do.
 * {@code reservedStock} không bao giờ lấy từ form.</p>
 */
@Service
public class ProductStockEditService {

    /** @param original tồn lúc mở form; {@code null} = form đời cũ không gửi */
    public record VariantEdit(Long id, Integer submitted, Integer original) {}

    private final ProductRepository productRepository;
    private final InventoryLockService inventoryLockService;
    private final StockLogService stockLogService;

    public ProductStockEditService(ProductRepository productRepository, InventoryLockService inventoryLockService, StockLogService stockLogService) {
        this.productRepository = productRepository;
        this.inventoryLockService = inventoryLockService;
        this.stockLogService = stockLogService;
    }

    /** @return lý do các ô tồn kho KHÔNG được áp dụng (rỗng = mọi thứ đúng như người dùng nhập) */
    @Transactional
    public List<String> apply(Long productId, Integer submitted, Integer original, List<VariantEdit> edits, String actor) {
        inventoryLockService.lock(List.of(productId), edits.stream().map(VariantEdit::id).toList());
        Product product = productRepository.findById(productId).orElseThrow();
        List<String> refused = new ArrayList<>();

        if (product.getVariants() == null || product.getVariants().isEmpty()) {
            Integer target = decide("Tồn kho", nz(product.getStock()), submitted, original, refused);
            if (target != null) {
                int delta = target - nz(product.getStock());
                String note = note(product.getStock(), target);
                product.setStock(target);
                stockLogService.log(product, null, StockLogType.ADJUSTMENT, delta, target, actor, note);
            }
        } else {
            Map<Long, ProductVariant> byId = product.getVariants().stream().collect(Collectors.toMap(ProductVariant::getId, v -> v));
            for (VariantEdit e : edits) {
                ProductVariant v = byId.get(e.id());
                if (v == null) continue;
                Integer target = decide("Biến thể " + v.getColor() + " " + v.getStorage(), nz(v.getStock()), e.submitted(), e.original(), refused);
                if (target != null) {
                    int delta = target - nz(v.getStock());
                    String note = note(v.getStock(), target);
                    v.setStock(target);
                    stockLogService.logVariant(product, v, null, StockLogType.ADJUSTMENT, delta, target, actor, note);
                }
            }
            product.updateTotalStock();          // tính lại dưới khóa sản phẩm: tồn của mọi biến thể đều mới nhất
            product.updateTotalReservedStock();
        }
        productRepository.save(product);
        return refused;
    }

    private static Integer decide(String label, int current, Integer submitted, Integer original, List<String> refused) {
        if (submitted == null || submitted == current || Objects.equals(submitted, original)) return null;
        int target = Math.max(0, submitted);
        if (original != null && original == current) return target == current ? null : target;
        refused.add(label + " hiện là " + current + " (bạn nhập " + submitted + ")");
        return null;
    }

    private static String note(Integer from, int to) {
        return "Sửa tồn kho ở trang sản phẩm: " + nz(from) + " → " + to;
    }

    private static int nz(Integer i) { return i == null ? 0 : i; }
}
