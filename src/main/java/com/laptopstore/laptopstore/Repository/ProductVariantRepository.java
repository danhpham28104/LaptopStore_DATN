package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.ProductVariant;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface ProductVariantRepository extends JpaRepository<ProductVariant, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT v FROM ProductVariant v WHERE v.id = :id")
    Optional<ProductVariant> findByIdForUpdate(@Param("id") Long id);

    // 🔹 Lấy tất cả biến thể của 1 sản phẩm
    List<ProductVariant> findByProduct_Id(Long productId);

    // 🔹 Tìm 1 biến thể theo màu và dung lượng trong cùng sản phẩm
    Optional<ProductVariant> findByProduct_IdAndColorIgnoreCaseAndStorageIgnoreCase(
            Long productId,
            String color,
            String storage
    );

    // 🔹 Tìm tất cả biến thể có tồn kho > 0
    List<ProductVariant> findByStockGreaterThan(Integer minStock);




    /**
     * [DEMO-4E-C] Chỉ cập nhật cột import_price – không ghi đè giá bán, % giảm, tồn kho hay trường nào khác.
     */
    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.data.jpa.repository.Query("UPDATE ProductVariant x SET x.importPrice = :importPrice WHERE x.id = :id")
    int updateImportPrice(@org.springframework.data.repository.query.Param("id") Long id,
                          @org.springframework.data.repository.query.Param("importPrice") java.math.BigDecimal importPrice);
}
