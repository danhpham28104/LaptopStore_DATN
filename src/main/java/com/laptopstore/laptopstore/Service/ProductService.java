package com.laptopstore.laptopstore.Service;

import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.dto.BestSellerDTO;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.entity.Brand;
import com.laptopstore.laptopstore.entity.Product;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class ProductService {

    @Autowired
    private ProductRepository productRepository;

    @Autowired(required = false)
    private PricingService pricingService;

    // Lấy toàn bộ sản phẩm
    @Transactional(readOnly = true)
    public List<Product> getAllProducts() {
        return productRepository.findAll();
    }

    // ── [DEMO-4A] Storefront: chỉ sản phẩm đang bán. Các hàm getAll/searchByName/getProductById ở trên
    //    vẫn trả cả sản phẩm ẩn để Admin quản lý. ─────────────────────────────────────────────────────

    /** Sản phẩm được phép hiển thị cho khách: chưa xóa và active = true. */
    public static boolean isVisibleOnStorefront(Product p) {
        return p != null && p.isStorefrontVisible();
    }

    public List<Product> getVisibleProducts() {
        return productRepository.findByActiveTrue();
    }

    public Page<Product> getVisiblePaginatedProducts(int page, int size) {
        return productRepository.findByActiveTrue(PageRequest.of(page, size));
    }

    public Page<Product> getVisiblePaginatedProductsByCategorySlug(String categorySlug, int page, int size) {
        return productRepository.findByCategory_SlugAndActiveTrue(categorySlug, PageRequest.of(page, size));
    }

    public Optional<Product> getVisibleProductById(Long id) {
        return productRepository.findById(id).filter(ProductService::isVisibleOnStorefront);
    }

    public List<Product> searchVisibleByName(String keyword) {
        return searchByName(keyword).stream().filter(ProductService::isVisibleOnStorefront).toList();
    }

    public List<Product> getVisibleProductsByBrandId(Long brandId) {
        return productRepository.findByBrand_IdAndActiveTrue(brandId);
    }

    /** Tổng tồn kho toàn hệ thống */
    public long sumTotalStock() {
        return productRepository.sumTotalStock();
    }

    /** Lấy top N sản phẩm bán chạy */
    public List<BestSellerDTO> getTopBestSellers(int limit) {
        return productRepository.getTopBestSellers(limit);
    }


    // Lấy sản phẩm theo ID
    @Transactional(readOnly = true)
    public Optional<Product> getProductById(Long id) {
        return productRepository.findById(id);
    }

    // Tìm theo từ khóa (khớp 1 phần tên, ID, model, hãng, cấu hình)
    @Transactional(readOnly = true)
    public List<Product> searchByName(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return productRepository.findAll();
        }
        return productRepository.searchByKeyword(keyword.trim());
    }

    // Phân trang
    @Transactional(readOnly = true)
    public Page<Product> getPaginatedProducts(int page, int size) {
        Pageable pageable = PageRequest.of(page, size);
        return productRepository.findAll(pageable);
    }

    // Theo thương hiệu
    @Transactional(readOnly = true)
    public List<Product> searchByBrandName(String brandName) {
        return productRepository.findByBrand_NameContainingIgnoreCase(brandName);
    }

    @Transactional(readOnly = true)
    public List<Product> getProductsByBrandId(Long brandId) {
        return productRepository.findByBrand_Id(brandId);
    }

    @Transactional(readOnly = true)
    public List<Product> findByBrand(Brand brand, int limit) {
        if (brand == null) return List.of();
        return productRepository.findByBrandAndIsDeletedFalse(brand, PageRequest.of(0, limit)).getContent();
    }

    // Lưu hoặc cập nhật sản phẩm
    @Transactional
    public Product save(Product product) {
        if (product.getStock() == null) product.setStock(0);
        return productRepository.save(product);
    }

    @Transactional
    public void toggleActive(Long id) {
        productRepository.findById(id).ifPresent(product -> {
            product.setActive(!product.isActive());
            productRepository.save(product);
        });
    }

    // Xóa sản phẩm (Soft delete)
    @Transactional
    public void delete(Long id) {
        productRepository.findById(id).ifPresent(product -> {
            product.setDeleted(true);
            long ts = System.currentTimeMillis();
            if (product.getProductCode() != null && !product.getProductCode().contains("_deleted_")) {
                product.setProductCode(product.getProductCode() + "_deleted_" + ts);
            }
            if (product.getModel() != null && !product.getModel().contains("_deleted_")) {
                product.setModel(product.getModel() + "_deleted_" + ts);
            }
            productRepository.save(product);
        });
    }

    // Kiểm tra mã ID xuất xưởng (productCode) đã tồn tại chưa
    @Transactional(readOnly = true)
    public boolean existsByProductCode(String productCode, Long excludeId) {
        if (productCode == null || productCode.isBlank()) return false;
        return productRepository.countByProductCodeIgnoreCaseExcludingId(productCode.trim(), excludeId) > 0;
    }

    // Tìm sản phẩm theo mã ID xuất xưởng (bao gồm cả sản phẩm đã xóa mềm)
    @Transactional(readOnly = true)
    public Optional<Product> findAnyByProductCode(String productCode) {
        if (productCode == null || productCode.isBlank()) return Optional.empty();
        return productRepository.findAnyByProductCodeIncludingDeleted(productCode.trim());
    }

    // Giải phóng product_code đang nằm ở bản ghi đã xóa mềm (nếu có)
    @Transactional
    public void releaseDeletedProductCode(String productCode) {
        if (productCode == null || productCode.isBlank()) return;
        productRepository.releaseDeletedProductCode(productCode.trim(), System.currentTimeMillis());
    }

    // Kiểm tra model đã tồn tại trong DB chưa (bao gồm cả sản phẩm đã xóa)
    @Transactional(readOnly = true)
    public boolean existsByModel(String model, Long excludeId) {
        if (model == null || model.isBlank()) return false;
        return productRepository.countByModelIgnoreCaseExcludingId(model.trim(), excludeId) > 0;
    }

    // Tìm sản phẩm theo model (bao gồm cả sản phẩm đã xóa mềm)
    @Transactional(readOnly = true)
    public Optional<Product> findAnyByModel(String model) {
        if (model == null || model.isBlank()) return Optional.empty();
        return productRepository.findAnyByModelIncludingDeleted(model.trim());
    }

    @Transactional(readOnly = true)
    public List<Product> getProductsByCategorySlug(String categorySlug) {
        if (categorySlug == null || categorySlug.isBlank()) return List.of();
        return productRepository.findByCategory_SlugAndIsDeletedFalse(categorySlug);
    }

    @Transactional(readOnly = true)
    public Page<Product> getPaginatedProductsByCategorySlug(String categorySlug, int page, int size) {
        Pageable pageable = PageRequest.of(page, size);
        return productRepository.findByCategory_SlugAndIsDeletedFalse(categorySlug, pageable);
    }

    // Tìm kiếm nâng cao (Laptop)
    public List<Product> advancedSearch(String q, String brand, String ram, String cpu,
                                        String color, String storage, Double minPrice, Double maxPrice) {
        return advancedSearch(q, brand, null, ram, cpu, color, storage, minPrice, maxPrice);
    }

    public List<Product> advancedSearch(String q, String brand, String categorySlug, String ram, String cpu,
                                        String color, String storage, Double minPrice, Double maxPrice) {

        String keyword = (q != null && !q.isBlank()) ? q.trim() : null;
        String brandName = (brand != null && !brand.isBlank()) ? brand.trim() : null;
        String catSlug = (categorySlug != null && !categorySlug.isBlank()) ? categorySlug.trim() : null;
        String ramValue = (ram != null && !ram.isBlank()) ? ram.trim() : null;
        String cpuValue = (cpu != null && !cpu.isBlank()) ? cpu.trim() : null;
        String colorValue = (color != null && !color.isBlank()) ? color.trim() : null;
        String storageValue = (storage != null && !storage.isBlank()) ? storage.trim() : null;

        // [DEMO-4A] advancedSearch chỉ phục vụ storefront -> loại sản phẩm ẩn
        // [DEMO-5C-3] Lọc khoảng giá theo giá bán hiệu lực (effectivePrice) từ PricingService
        List<Product> visible = productRepository.searchAdvanced(
                        keyword, brandName, catSlug, ramValue, cpuValue, colorValue, storageValue, null, null)
                .stream().filter(ProductService::isVisibleOnStorefront).toList();
        if (minPrice == null && maxPrice == null) {
            return visible;
        }
        Map<Long, PriceQuote> quotes = quoteAllSafely(visible);
        BigDecimal minBd = minPrice == null ? null : BigDecimal.valueOf(minPrice);
        BigDecimal maxBd = maxPrice == null ? null : BigDecimal.valueOf(maxPrice);
        return visible.stream().filter(p -> {
            BigDecimal eff = effectivePriceOf(p, quotes);
            if (eff == null) return false;
            if (minBd != null && eff.compareTo(minBd) < 0) return false;
            if (maxBd != null && eff.compareTo(maxBd) > 0) return false;
            return true;
        }).toList();
    }

    @Transactional(readOnly = true)
    public List<Product> sortProducts(String sort) {
        // [DEMO-4A] chỉ dùng ở storefront (fragment sắp xếp) -> chỉ sản phẩm đang bán
        List<Product> products = new java.util.ArrayList<>(productRepository.findByActiveTrue());

        if (sort == null || sort.equals("default")) {
            return products;
        }

        switch (sort) {

            case "priceAsc": {
                Map<Long, PriceQuote> quotes = quoteAllSafely(products);
                products.sort((a, b) -> comparePrice(effectivePriceOf(a, quotes), effectivePriceOf(b, quotes)));
                break;
            }

            case "priceDesc": {
                Map<Long, PriceQuote> quotes = quoteAllSafely(products);
                products.sort((a, b) -> comparePrice(effectivePriceOf(b, quotes), effectivePriceOf(a, quotes)));
                break;
            }

            case "newest":
                products.sort((a, b) -> {
                    if (a.getCreatedAt() == null || b.getCreatedAt() == null) return 0;
                    return b.getCreatedAt().compareTo(a.getCreatedAt());
                });
                break;

            case "hot":
                products.sort((a, b) -> {
                    boolean aHot = a.getBadge() != null && a.getBadge().equalsIgnoreCase("HOT");
                    boolean bHot = b.getBadge() != null && b.getBadge().equalsIgnoreCase("HOT");

                    if (aHot && !bHot) return -1;
                    if (!aHot && bHot) return 1;
                    return 0;
                });
                break;
        }

        return products;
    }

    private Map<Long, PriceQuote> quoteAllSafely(List<Product> products) {
        return pricingService == null ? Collections.emptyMap() : pricingService.quoteAll(products);
    }

    private BigDecimal effectivePriceOf(Product p, Map<Long, PriceQuote> quotes) {
        PriceQuote q = p == null || p.getId() == null ? null : quotes.get(p.getId());
        if (q != null && q.effectivePrice() != null) return q.effectivePrice();
        return p == null ? null : p.getFinalPrice();
    }

    private static int comparePrice(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) return 0;
        return a.compareTo(b);
    }

    /**
     * Lấy danh sách sản phẩm theo danh sách ID (dùng cho sync-rag-selected).
     */
    @Transactional(readOnly = true)
    public List<Product> getProductsByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        return productRepository.findAllById(ids);
    }

    /**
     * Lấy sản phẩm có tồn kho thấp (Product.stock <= threshold hoặc Variant.stock <= threshold).
     */
    @Transactional(readOnly = true)
    public List<Product> getLowStockProducts(int threshold) {
        return productRepository.findLowStockProducts(threshold);
    }

    /**
     * Đếm số lượng sản phẩm có tồn kho thấp.
     */
    @Transactional(readOnly = true)
    public long countLowStockProducts(int threshold) {
        return productRepository.countLowStockProducts(threshold);
    }

}
