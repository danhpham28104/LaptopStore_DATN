package com.laptopstore.laptopstore.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.laptopstore.laptopstore.Repository.OrderItemRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Repository.ProductVariantRepository;
import com.laptopstore.laptopstore.dto.ImportPriceUpdateRequest;
import com.laptopstore.laptopstore.dto.ProductCostView;
import com.laptopstore.laptopstore.dto.ProductCostView.CostSource;
import com.laptopstore.laptopstore.dto.ProductCostView.ImportPriceStatus;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.entity.ProductVariant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * [DEMO-4E-C] Quản lý giá nhập (giá vốn hiện hành) của Product / ProductVariant.
 *
 * <h3>Vị trí lưu và thứ tự ưu tiên (trùng với {@link OrderService#resolveCurrentImportPrice})</h3>
 * <ol>
 *   <li>{@code product_variant.import_price} của đúng biến thể khách mua;</li>
 *   <li>nếu biến thể chưa có → {@code product.import_price} (giá chung của sản phẩm);</li>
 *   <li>cả hai chưa có → thiếu giá vốn (không bao giờ coi là 0).</li>
 * </ol>
 * Khi xuất kho (xác nhận đơn) giá vốn hiệu lực được chốt vào {@code orderitem.unit_cost}. Lớp này
 * <b>không bao giờ</b> sửa {@code unit_cost}, giá bán, % giảm, tồn kho hay voucher: chỉ chạy
 * {@code UPDATE ... SET import_price = ?} trên đúng một dòng.
 */
@Service
public class ProductCostService {

    private static final Logger log = LoggerFactory.getLogger(ProductCostService.class);

    /** DECIMAL(19,2): tối đa 17 chữ số phần nguyên, 2 chữ số thập phân. */
    static final int MAX_INTEGER_DIGITS = 17;
    private static final Pattern PLAIN_DECIMAL = Pattern.compile("^\\d{1," + MAX_INTEGER_DIGITS + "}(\\.\\d{1,2})?$");

    private final ProductRepository productRepository;
    private final ProductVariantRepository variantRepository;
    private final OrderItemRepository orderItemRepository;

    public ProductCostService(ProductRepository productRepository,
                              ProductVariantRepository variantRepository,
                              OrderItemRepository orderItemRepository) {
        this.productRepository = productRepository;
        this.variantRepository = variantRepository;
        this.orderItemRepository = orderItemRepository;
    }

    // ───────────────────────── đọc ─────────────────────────

    @Transactional(readOnly = true)
    public ProductCostView getCostView(Long productId) {
        Product p = productRepository.findById(productId)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy sản phẩm #" + productId));
        return toView(p, variantRepository.findByProduct_Id(productId));
    }

    // ───────────────────────── ghi ─────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public ProductCostView updateProductImportPrice(Long productId, ImportPriceUpdateRequest req, String actor) {
        BigDecimal value = parse(req);
        Product locked = productRepository.findByIdForUpdate(productId)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy sản phẩm #" + productId));
        BigDecimal old = locked.getImportPrice();
        productRepository.updateImportPrice(productId, value);
        log.info("[ImportPrice][PRODUCT] #{} {} -> {} bởi {}", productId, old, value, actor);
        return getCostView(productId);
    }

    @Transactional(rollbackFor = Exception.class)
    public ProductCostView updateVariantImportPrice(Long productId, Long variantId, ImportPriceUpdateRequest req, String actor) {
        BigDecimal value = parse(req);
        productRepository.findById(productId)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy sản phẩm #" + productId));
        ProductVariant locked = variantRepository.findByIdForUpdate(variantId)
                .orElseThrow(() -> new NotFoundException("Không tìm thấy biến thể #" + variantId));
        if (locked.getProduct() == null || !productId.equals(locked.getProduct().getId())) {
            throw new NotFoundException("Biến thể #" + variantId + " không thuộc sản phẩm #" + productId);
        }
        BigDecimal old = locked.getImportPrice();
        variantRepository.updateImportPrice(variantId, value);
        log.info("[ImportPrice][VARIANT] product #{} variant #{} {} -> {} bởi {}", productId, variantId, old, value, actor);
        return getCostView(productId);
    }

    // ───────────────────────── kiểm tra dữ liệu vào ─────────────────────────

    /**
     * @return giá trị mới (scale 2), hoặc {@code null} khi {@code clear=true} (quay về "chưa có dữ liệu").
     * @throws ImportPriceValidationException với mã lỗi rõ ràng – không bao giờ để lỗi parse thành HTTP 500.
     */
    BigDecimal parse(ImportPriceUpdateRequest req) {
        if (req == null) {
            throw new ImportPriceValidationException("REQUIRED", "Thiếu dữ liệu giá nhập.");
        }
        boolean clear = Boolean.TRUE.equals(req.getClear());
        JsonNode node = req.getImportPrice();
        boolean hasValue = node != null && !node.isNull() && !(node.isTextual() && node.asText().isBlank());
        if (clear && hasValue) {
            throw new ImportPriceValidationException("CONFLICT",
                    "Không thể vừa nhập giá vừa chọn xóa giá nhập. Chọn một trong hai.");
        }
        if (clear) {
            return null;
        }
        if (!hasValue) {
            throw new ImportPriceValidationException("REQUIRED",
                    "Vui lòng nhập giá nhập (số ≥ 0) hoặc chọn xóa giá nhập. Để trống KHÔNG có nghĩa là 0.");
        }

        BigDecimal value;
        if (node.isNumber()) {
            try {
                value = new BigDecimal(node.asText());
            } catch (NumberFormatException ex) {
                throw new ImportPriceValidationException("INVALID_FORMAT", "Giá nhập không phải số hợp lệ.");
            }
        } else if (node.isTextual()) {
            String raw = node.asText().trim();
            if (raw.startsWith("-")) {
                throw new ImportPriceValidationException("NEGATIVE", "Giá nhập không được âm.");
            }
            if (!PLAIN_DECIMAL.matcher(raw).matches()) {
                throw new ImportPriceValidationException("INVALID_FORMAT",
                        "Giá nhập chỉ gồm chữ số, tối đa 2 chữ số thập phân, dùng dấu chấm thập phân, "
                                + "không dùng dấu phân cách hàng nghìn (ví dụ: 15000000 hoặc 15000000.50).");
            }
            value = new BigDecimal(raw);
        } else {
            throw new ImportPriceValidationException("INVALID_FORMAT", "Giá nhập phải là số hoặc chuỗi số.");
        }

        if (value.signum() < 0) {
            throw new ImportPriceValidationException("NEGATIVE", "Giá nhập không được âm.");
        }
        BigDecimal stripped = value.stripTrailingZeros();
        if (stripped.scale() > 2) {
            throw new ImportPriceValidationException("TOO_MANY_DECIMALS", "Giá nhập chỉ được tối đa 2 chữ số thập phân.");
        }
        if (stripped.precision() - stripped.scale() > MAX_INTEGER_DIGITS) {
            throw new ImportPriceValidationException("TOO_LARGE", "Giá nhập vượt quá giới hạn lưu trữ (17 chữ số phần nguyên).");
        }
        if (value.signum() == 0 && !Boolean.TRUE.equals(req.getConfirmZero())) {
            throw new ImportPriceValidationException("ZERO_NOT_CONFIRMED",
                    "Giá nhập 0 ₫ nghĩa là giá vốn bằng 0 (lợi nhuận = toàn bộ doanh thu). "
                            + "Nếu đúng, gửi kèm confirmZero=true; nếu chưa biết giá nhập, hãy để trống/xóa thay vì nhập 0.");
        }
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    // ───────────────────────── dựng view ─────────────────────────

    private ProductCostView toView(Product p, List<ProductVariant> variants) {
        ProductCostView v = new ProductCostView();
        v.setProductId(p.getId());
        v.setProductCode(p.getProductCode());
        v.setProductName(p.getName());
        v.setSalePrice(p.getFinalPrice());
        v.setImportPrice(p.getImportPrice());
        v.setImportPriceStatus(status(p.getImportPrice()));
        boolean hasVariants = variants != null && !variants.isEmpty();
        v.setHasVariants(hasVariants);

        if (hasVariants) {
            int usingProduct = 0, missing = 0;
            List<ProductVariant> sorted = variants.stream()
                    .sorted(Comparator.comparing(ProductVariant::getId)).toList();
            for (ProductVariant pv : sorted) {
                ProductCostView.VariantCost vc = new ProductCostView.VariantCost();
                vc.setVariantId(pv.getId());
                vc.setLabel(joinLabel(pv.getColor(), pv.getStorage()));
                vc.setImportPrice(pv.getImportPrice());
                vc.setImportPriceStatus(status(pv.getImportPrice()));
                BigDecimal eff = OrderService.resolveCurrentImportPrice(p, pv);
                vc.setEffectiveImportPrice(eff);
                CostSource src = OrderService.isKnownCost(pv.getImportPrice()) ? CostSource.VARIANT
                        : (eff != null ? CostSource.PRODUCT : CostSource.NONE);
                vc.setCostSource(src);
                if (src == CostSource.PRODUCT) usingProduct++;
                if (src == CostSource.NONE) missing++;
                v.getVariants().add(vc);
            }
            v.setVariantsUsingProductPrice(usingProduct);
            v.setVariantsMissingCost(missing);
            if (usingProduct > 0 && sorted.size() > 1) {
                v.getWarnings().add(usingProduct + " biến thể đang dùng chung giá nhập cấp sản phẩm. Nếu các cấu hình có giá vốn khác nhau, "
                        + "hãy nhập giá riêng cho từng biến thể để lợi nhuận không bị sai.");
            }
            if (missing > 0) {
                v.getWarnings().add(missing + " biến thể chưa có giá nhập: lợi nhuận của các dòng bán ra sẽ ở trạng thái thiếu giá vốn.");
            }
        } else {
            BigDecimal eff = OrderService.resolveCurrentImportPrice(p, null);
            v.setEffectiveImportPrice(eff);
            v.setCostSource(eff != null ? CostSource.PRODUCT : CostSource.NONE);
        }

        BigDecimal sale = p.getFinalPrice();
        if (sale != null) {
            boolean anyAboveSale = (OrderService.isKnownCost(p.getImportPrice()) && p.getImportPrice().compareTo(sale) > 0)
                    || v.getVariants().stream().anyMatch(x -> x.getImportPrice() != null && x.getImportPrice().compareTo(sale) > 0);
            if (anyAboveSale) {
                v.getWarnings().add("Giá nhập đang cao hơn giá bán hiện tại – bán ra sẽ lỗ (vẫn được lưu).");
            }
        }
        boolean anyZero = v.getImportPriceStatus() == ImportPriceStatus.ZERO
                || v.getVariants().stream().anyMatch(x -> x.getImportPriceStatus() == ImportPriceStatus.ZERO);
        if (anyZero) {
            v.getWarnings().add("Có giá nhập bằng 0 ₫: được tính là giá vốn bằng 0, không phải 'chưa có dữ liệu'.");
        }

        v.setRevenueItemsWithLockedCost(orderItemRepository.countRevenueItemsWithLockedCost(p.getId(), RevenuePolicy.REVENUE_STATUSES));
        v.setRevenueItemsWithoutLockedCost(orderItemRepository.countRevenueItemsWithoutLockedCost(p.getId(), RevenuePolicy.REVENUE_STATUSES));
        return v;
    }

    private static ImportPriceStatus status(BigDecimal price) {
        if (!OrderService.isKnownCost(price)) return ImportPriceStatus.MISSING;
        return price.signum() == 0 ? ImportPriceStatus.ZERO : ImportPriceStatus.SET;
    }

    private static String joinLabel(String color, String storage) {
        String c = color == null ? "" : color.trim();
        String s = storage == null ? "" : storage.trim();
        return (c + " " + s).trim();
    }

    // ───────────────────────── lỗi ─────────────────────────

    public static class ImportPriceValidationException extends RuntimeException {
        private final String code;
        public ImportPriceValidationException(String code, String message) {
            super(message);
            this.code = code;
        }
        public String getCode() { return code; }
    }

    public static class NotFoundException extends RuntimeException {
        public NotFoundException(String message) { super(message); }
    }
}
