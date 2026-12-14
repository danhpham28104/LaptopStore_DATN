package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Service.PricingService;
import com.laptopstore.laptopstore.Service.ProductService;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.*;

@RestController
@RequestMapping("/api/products")
public class ProductApiController {

    @Autowired
    private ProductService productService;

    @Autowired
    private PricingService pricingService;

    /**
     * Gợi ý tìm kiếm sản phẩm trực tiếp theo 1 phần từ khóa (autocomplete)
     */
    @GetMapping("/suggest")
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public ResponseEntity<List<Map<String, Object>>> suggestProducts(
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "limit", defaultValue = "8") int limit
    ) {
        if (q == null || q.isBlank()) {
            return ResponseEntity.ok(List.of());
        }
        int safeLimit = Math.max(1, Math.min(limit, 15));
        // [DEMO-4A] Gợi ý tìm kiếm của storefront: loại sản phẩm ẩn/đã xóa
        List<Product> matches = productService.searchByName(q.trim()).stream()
                .filter(Product::isStorefrontVisible).toList();
        List<Product> slice = matches.subList(0, Math.min(matches.size(), safeLimit));
        Map<Long, PriceQuote> quotes = pricingService == null ? Collections.emptyMap() : pricingService.quoteAll(slice);

        List<Map<String, Object>> results = new ArrayList<>();
        for (Product p : slice) {
            PriceQuote quote = quoteFor(p, quotes);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", p.getId());
            item.put("productCode", p.getDisplayId());
            item.put("name", p.getName());
            item.put("model", p.getModel() != null ? p.getModel() : "");
            item.put("brandName", p.getBrand() != null ? p.getBrand().getName() : "Khác");
            item.put("categoryName", p.getCategory() != null ? p.getCategory().getName() : "");
            item.put("cpu", p.getCpu() != null ? p.getCpu() : "");
            item.put("ram", p.getRam() != null ? p.getRam() : "");
            item.put("price", quote.listPrice());
            item.put("regularPrice", quote.regularPrice());
            item.put("effectivePrice", quote.effectivePrice());
            item.put("finalPrice", quote.effectivePrice());
            item.put("savings", quote.savings());
            item.put("savingsPercent", quote.savingsPercent());
            item.put("salePercent", quote.savingsPercent());
            item.put("promoted", quote.promoted());
            item.put("promotionName", quote.promoted() ? quote.promotion().name() : null);
            item.put("stock", p.getStock() != null ? p.getStock() : 0);

            String mainImg = "/images/default-avatar.png";
            if (p.getImages() != null && !p.getImages().isBlank()) {
                mainImg = p.getImages().split(",")[0].trim();
            }
            item.put("image", mainImg);
            results.add(item);
        }

        return ResponseEntity.ok(results);
    }

    /**
     * Lay chi tiet san pham + danh sach bien the dang JSON de hien thi Quick Select Modal
     */
    @GetMapping("/{id}")
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public ResponseEntity<Map<String, Object>> getProductDetailsApi(@PathVariable Long id) {
        Optional<Product> opt = productService.getVisibleProductById(id);
        if (opt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }

        Product p = opt.get();
        PriceQuote quote = quoteFor(p, Collections.emptyMap());
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("id", p.getId());
        res.put("productCode", p.getDisplayId());
        res.put("model", p.getModel());
        res.put("name", p.getName());
        res.put("brandName", p.getBrand() != null ? p.getBrand().getName() : "Khác");
        res.put("price", quote.listPrice());
        res.put("regularPrice", quote.regularPrice());
        res.put("effectivePrice", quote.effectivePrice());
        res.put("finalPrice", quote.effectivePrice());
        res.put("savings", quote.savings());
        res.put("savingsPercent", quote.savingsPercent());
        res.put("salePercent", quote.savingsPercent());
        res.put("promoted", quote.promoted());
        res.put("promotionName", quote.promoted() ? quote.promotion().name() : null);
        res.put("stock", p.getStock() != null ? p.getStock() : 0);

        String mainImg = "/images/default-avatar.png";
        if (p.getImages() != null && !p.getImages().isBlank()) {
            mainImg = p.getImages().split(",")[0].trim();
        }
        res.put("image", mainImg);

        // List variants
        List<Map<String, Object>> variantList = new ArrayList<>();
        if (p.getVariants() != null) {
            for (ProductVariant v : p.getVariants()) {
                Map<String, Object> vMap = new HashMap<>();
                vMap.put("id", v.getId());
                vMap.put("color", v.getColor() != null ? v.getColor() : "");
                vMap.put("storage", v.getStorage() != null ? v.getStorage() : "");
                vMap.put("stock", v.getStock() != null ? v.getStock() : 0);
                vMap.put("image", v.getImage() != null && !v.getImage().isBlank() ? v.getImage() : mainImg);
                variantList.add(vMap);
            }
        }
        res.put("variants", variantList);

        return ResponseEntity.ok(res);
    }

    private PriceQuote quoteFor(Product p, Map<Long, PriceQuote> quotes) {
        PriceQuote existing = p.getId() != null ? quotes.get(p.getId()) : null;
        if (existing != null) return existing;
        if (pricingService != null) return pricingService.quote(p);
        return PriceQuote.regular(p.getId(), p.getPrice(), p.getPrice() != null ? p.getFinalPrice() : null);
    }
}
