package com.laptopstore.laptopstore.Repository;

import com.laptopstore.laptopstore.entity.CartItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface CartItemRepository extends JpaRepository<CartItem, Long> {
    List<CartItem> findByCart_Id(Long cartId);

    /** [DEMO-5A] Chỉ lấy id (không nạp Product) để khóa sản phẩm trước khi đọc trạng thái của chúng. */
    @org.springframework.data.jpa.repository.Query("SELECT DISTINCT ci.product.id FROM CartItem ci WHERE ci.cart.id = :cartId")
    List<Long> findProductIds(@org.springframework.data.repository.query.Param("cartId") Long cartId);


    Optional<CartItem> findByCart_IdAndProduct_Id(Long cartId, Long productId);

    void deleteByCart_IdAndProduct_Id(Long cartId, Long productId);
}
