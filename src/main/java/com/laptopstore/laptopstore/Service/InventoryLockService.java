package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Repository.ProductVariantRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.Objects;

/**
 * [DEMO-5A hardening, R5/R9] Cách DUY NHẤT để chuẩn bị đọc-rồi-ghi tồn kho: khóa dòng rồi NẠP LẠI trạng thái từ database.
 *
 * <p>{@code SELECT … FOR UPDATE} trên thực thể đã nằm trong persistence context chỉ khóa dòng, KHÔNG cập nhật lại thực thể:
 * tính tiếp trên đó là tính trên số cũ và ghi đè giao dịch vừa commit.</p>
 *
 * <p>Thứ tự khóa toàn hệ thống: Giỏ/khóa chống trùng → Đơn hàng → Sản phẩm (id tăng dần) → Biến thể (id tăng dần) → Chương trình
 * khuyến mãi → Voucher. Không bao giờ khóa biến thể khi chưa khóa sản phẩm của nó; nhờ vậy giữ khóa sản phẩm là đủ để đọc đúng
 * tồn của MỌI biến thể khi tính tổng.</p>
 */
@Service
public class InventoryLockService {

    private final ProductRepository productRepository;
    private final ProductVariantRepository variantRepository;
    @PersistenceContext private EntityManager entityManager;

    public InventoryLockService(ProductRepository productRepository, ProductVariantRepository variantRepository) {
        this.productRepository = productRepository;
        this.variantRepository = variantRepository;
    }

    /** Sau khi trả về, các thực thể Product/ProductVariant tương ứng trong phiên đang được khóa và mang trạng thái mới nhất. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lock(Collection<Long> productIds, Collection<Long> variantIds) {
        entityManager.flush(); // refresh không được làm mất thay đổi chưa ghi của chính giao dịch này
        productIds.stream().filter(Objects::nonNull).distinct().sorted()
                .forEach(id -> productRepository.findByIdForUpdate(id).ifPresent(entityManager::refresh));
        variantIds.stream().filter(Objects::nonNull).distinct().sorted()
                .forEach(id -> variantRepository.findByIdForUpdate(id).ifPresent(entityManager::refresh));
    }
}
