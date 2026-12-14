package com.laptopstore.laptopstore.assistant;

import com.laptopstore.laptopstore.Repository.OrderItemRepository;
import com.laptopstore.laptopstore.Repository.OrderRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.Service.InventoryMetricsService;
import com.laptopstore.laptopstore.Service.PricingService;
import com.laptopstore.laptopstore.Service.PromotionCampaignService;
import com.laptopstore.laptopstore.Service.ReconciliationQueryService;
import com.laptopstore.laptopstore.Service.RevenuePolicy;
import com.laptopstore.laptopstore.Service.SalesMetricsService;
import com.laptopstore.laptopstore.assistant.AssistantAnswer.Insight;
import com.laptopstore.laptopstore.assistant.AssistantAnswer.Link;
import com.laptopstore.laptopstore.assistant.AssistantAnswer.Metric;
import com.laptopstore.laptopstore.assistant.AssistantAnswer.Table;
import com.laptopstore.laptopstore.dto.InventorySummaryDto;
import com.laptopstore.laptopstore.dto.InventorySummaryDto.ProductStock;
import com.laptopstore.laptopstore.dto.InventorySummaryDto.StockStatus;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.dto.ReconciliationView;
import com.laptopstore.laptopstore.dto.SalesSummaryDto;
import com.laptopstore.laptopstore.dto.SalesSummaryDto.CostStatus;
import com.laptopstore.laptopstore.dto.SalesSummaryDto.ProductSales;
import com.laptopstore.laptopstore.entity.OrderItem;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.enums.PromotionDiscountType;
import com.laptopstore.laptopstore.enums.PromotionEffectiveStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * [DEMO-5B] Công cụ dữ liệu của trợ lý. CHỈ ĐỌC: mọi con số lấy từ các service đã nghiệm thu (SalesMetricsService, InventoryMetricsService,
 * PromotionCampaignService, ReconciliationQueryService) nên luôn khớp Dashboard; lớp này chỉ chọn số và viết thành câu. Không trả thông tin cá nhân.
 */
@Service
@Transactional(readOnly = true)
public class AssistantDataService {

    /** @param second kỳ thứ hai khi so sánh */
    public record Query(AssistantIntent intent, Period period, Period second, Integer limit, String question) {}

    private static final double CANCEL_ALERT_PERCENT = 20; // như cảnh báo trên Dashboard
    private static final int ENDING_SOON_DAYS = 7;
    private static final DateTimeFormatter VN = DateTimeFormatter.ofPattern("dd/MM/yyyy"), VN_TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");
    private static final String POLICY = "Doanh thu chỉ gồm đơn cửa hàng đã xác nhận và chưa hủy/hoàn trả, tính theo ngày đặt đơn.";
    static final List<String> STARTERS = List.of("Doanh thu tháng này là bao nhiêu?", "Top 5 laptop bán chạy nhất?", "Những sản phẩm nào sắp hết hàng?",
            "Có bao nhiêu đơn chờ xác nhận?", "Tóm tắt hoạt động kinh doanh 30 ngày gần nhất.");

    private final SalesMetricsService sales;
    private final InventoryMetricsService inventory;
    private final ReconciliationQueryService reconciliation;
    private final PromotionCampaignService promotions;
    private final PricingService pricing;
    private final ProductRepository products;
    private final OrderRepository orders;
    private final OrderItemRepository orderItems;
    private final VoucherSummaryService vouchers;

    public AssistantDataService(SalesMetricsService sales, InventoryMetricsService inventory, ReconciliationQueryService reconciliation,
                                PromotionCampaignService promotions, PricingService pricing, ProductRepository products, OrderRepository orders,
                                OrderItemRepository orderItems, VoucherSummaryService vouchers) {
        this.sales = sales;
        this.inventory = inventory;
        this.reconciliation = reconciliation;
        this.promotions = promotions;
        this.pricing = pricing;
        this.products = products;
        this.orders = orders;
        this.orderItems = orderItems;
        this.vouchers = vouchers;
    }

    public AssistantAnswer answer(Query q, LocalDate today) {
        return switch (q.intent()) {
            case REVENUE -> revenue(q, today);
            case REVENUE_COMPARE -> compare(q, today);
            case TOP_PRODUCTS -> topProducts(q, today);
            case PROFIT -> profit(q, today);
            case STOCK -> stock(q);
            case SLOW_MOVERS -> slowMovers(q);
            case ORDERS -> orders(q, today);
            case RECONCILIATION -> reconciliation();
            case PROMOTIONS -> promotions();
            case PROMOTION_USAGE -> promotionUsage(today);
            case ON_SALE -> onSale(q);
            case VOUCHERS -> vouchers(q);
            case VOUCHER_STRATEGY -> voucherStrategy(q, today);
            case BUSINESS_SUMMARY, ANALYSIS, STRATEGY -> summary(q, today);
            case PRIORITIES -> priorities(today);
            default -> throw new IllegalArgumentException("Không có dữ liệu cho " + q.intent());
        };
    }

    // ───────────────────────── doanh thu ─────────────────────────

    private AssistantAnswer revenue(Query q, LocalDate today) {
        Period p = or(q.period(), Period.month(today, today));
        SalesSummaryDto s = sales.summarize(p.from(), p.to());
        Draft d = new Draft(q.intent(), p, "SalesMetricsService");
        d.say(s.getRevenueOrders() == 0
                ? p.label() + " (" + p.text() + ") chưa ghi nhận doanh thu: không có đơn nào được xác nhận."
                : p.label() + " (" + p.text() + "), doanh thu thuần là " + vnd(s.getNetRevenue()) + " từ " + s.getRevenueOrders() + " đơn, bán ra " + s.getItemsSold() + " máy.");
        d.money("netRevenue", "Doanh thu thuần", s.getNetRevenue()).count("revenueOrders", "Đơn tính doanh thu", s.getRevenueOrders());
        if (s.getAverageOrderValue() != null) d.money("averageOrderValue", "Trung bình mỗi đơn", s.getAverageOrderValue());
        if (s.getRevenueOrders() > 0) d.money("collectedRevenue", "Đã thu tiền", s.getCollectedRevenue());
        revenueNotes(d, s);
        d.link("Đối chiếu trên Dashboard", dashboard(p));
        d.suggest("So sánh doanh thu tháng này với tháng trước", "Top 5 laptop bán chạy nhất?", "Lợi nhuận tháng này thế nào?");
        return d.build();
    }

    private AssistantAnswer compare(Query q, LocalDate today) {
        Period a = or(q.period(), Period.month(today, today)), b = q.second();
        if (b != null && b.from().isAfter(a.from())) { Period t = a; a = b; b = t; } // kỳ mới hơn là kỳ chính
        // Tháng/tuần chưa hết mà so với cả tháng/tuần trước thì luôn "giảm": chỉ so cùng số ngày
        if (b == null || (b.kind() == a.kind() && b.days() > a.days() && a.previous().from().equals(b.from()))) b = a.previous();
        SalesSummaryDto x = sales.summarize(a.from(), a.to()), y = sales.summarize(b.from(), b.to());
        BigDecimal diff = x.getNetRevenue().subtract(y.getNetRevenue()), pct = percentChange(x.getNetRevenue(), y.getNetRevenue());
        Draft d = new Draft(q.intent(), a, "SalesMetricsService");
        d.say(a.label() + " (" + a.text() + ") đạt " + vnd(x.getNetRevenue()) + ", " + b.label().toLowerCase(Locale.ROOT) + " (" + b.text() + ") đạt " + vnd(y.getNetRevenue()) + ". "
                + (pct == null ? (diff.signum() == 0 ? "Cả hai kỳ đều chưa có doanh thu." : "Kỳ so sánh không có doanh thu nên không tính được tỷ lệ phần trăm.")
                : diff.signum() == 0 ? "Hai kỳ bằng nhau." : (diff.signum() > 0 ? "Tăng " : "Giảm ") + vnd(diff.abs()) + " (" + percent(pct.abs()) + ")."));
        d.money("netRevenue", a.label(), x.getNetRevenue()).money("previousRevenue", b.label(), y.getNetRevenue()).money("difference", "Chênh lệch", diff);
        if (pct != null) d.metric("changePercent", "Thay đổi", pct, "PERCENT", (pct.signum() > 0 ? "+" : "") + percent(pct));
        d.table("So sánh hai kỳ", List.of("Kỳ", "Doanh thu thuần", "Số đơn", "Số máy", "Trung bình/đơn"), "01111",
                List.of(compareRow(a, x), compareRow(b, y)));
        revenueNotes(d, x);
        d.link("Đối chiếu " + a.label().toLowerCase(Locale.ROOT), dashboard(a)).link("Đối chiếu " + b.label().toLowerCase(Locale.ROOT), dashboard(b));
        d.suggest("Top 5 laptop bán chạy nhất?", "Tóm tắt tình hình kinh doanh tháng này");
        return d.build();
    }

    private static List<String> compareRow(Period p, SalesSummaryDto s) {
        return List.of(p.label() + " (" + p.text() + ")", vnd(s.getNetRevenue()), num(s.getRevenueOrders()), num(s.getItemsSold()),
                s.getAverageOrderValue() == null ? "–" : vnd(s.getAverageOrderValue()));
    }

    private void revenueNotes(Draft d, SalesSummaryDto s) {
        d.note(POLICY);
        if (s.getPendingOrders() > 0) d.note("Chưa tính " + s.getPendingOrders() + " đơn đang chờ xử lý (" + vnd(s.getPendingAmount()) + ").");
        if (s.getSimulatedPaymentOrders() > 0) {
            d.note("Trong đó " + vnd(s.getSimulatedPaymentRevenue()) + " từ " + s.getSimulatedPaymentOrders() + " đơn thanh toán MÔ PHỎNG (demo), không phải tiền thật.");
        }
        if (s.getReturnRequestedOrders() > 0) d.note("Có " + s.getReturnRequestedOrders() + " đơn đang yêu cầu hoàn trả (" + vnd(s.getReturnRequestedRevenue()) + "), doanh thu này có thể bị trừ.");
    }

    private AssistantAnswer topProducts(Query q, LocalDate today) {
        Period p = or(q.period(), Period.lastDays(today, 30));
        SalesSummaryDto s = sales.summarize(p.from(), p.to());
        Set<Long> only = mentioned(q.question());
        List<ProductSales> rows = s.getProducts().stream().filter(r -> only.isEmpty() || only.contains(r.getProductId())).toList();
        Draft d = new Draft(q.intent(), p, "SalesMetricsService");
        long units = rows.stream().mapToLong(ProductSales::getUnitsSold).sum();
        if (rows.isEmpty()) {
            d.say((only.isEmpty() ? "Chưa có sản phẩm nào" : "Sản phẩm bạn hỏi chưa") + " được bán trong " + p.label().toLowerCase(Locale.ROOT) + " (" + p.text() + ").");
        } else {
            ProductSales best = rows.get(0);
            long tied = rows.stream().filter(r -> r.getUnitsSold() == best.getUnitsSold()).count();
            d.say(only.isEmpty() ? p.label() + " (" + p.text() + "), bán chạy nhất là " + best.getProductName() + " với " + best.getUnitsSold() + " máy, doanh thu " + vnd(best.getNetRevenue())
                    + (tied > 1 ? " (có " + tied + " sản phẩm cùng bán " + best.getUnitsSold() + " máy, xếp theo doanh thu)" : "") + ". Tổng cộng bán " + units + " máy thuộc " + rows.size() + " sản phẩm."
                    : p.label() + " (" + p.text() + "), " + (rows.size() == 1 ? best.getProductName() : "các sản phẩm bạn hỏi") + " bán được " + units + " máy.");
            int limit = q.limit() != null ? q.limit() : 5;
            List<List<String>> t = new ArrayList<>();
            for (ProductSales r : rows.stream().limit(limit).toList()) {
                t.add(List.of(String.valueOf(t.size() + 1), r.getProductName(), num(r.getUnitsSold()), num(r.getOrderCount()), vnd(r.getNetRevenue())));
            }
            d.table("Xếp hạng theo số máy bán ra", List.of("#", "Sản phẩm", "Số máy", "Số đơn", "Doanh thu thuần"), "00111", t);
        }
        d.count("unitsSold", "Tổng số máy", units).count("productCount", "Sản phẩm có bán", rows.size());
        d.note(POLICY + " Doanh thu từng sản phẩm đã trừ phần voucher của đơn.");
        d.link("Đối chiếu trên Dashboard", dashboard(p));
        d.suggest("Những sản phẩm nào sắp hết hàng?", "Sản phẩm nào lợi nhuận tốt?", "Laptop nào bán chậm?");
        return d.build();
    }

    private AssistantAnswer profit(Query q, LocalDate today) {
        Period p = or(q.period(), Period.month(today, today));
        SalesSummaryDto s = sales.summarize(p.from(), p.to());
        Draft d = new Draft(q.intent(), p, "SalesMetricsService");
        d.say(switch (s.getCostStatus()) {
            case NO_SALES -> p.label() + " (" + p.text() + ") chưa có đơn tính doanh thu nên chưa có lợi nhuận.";
            case NO_DATA -> p.label() + " (" + p.text() + ") có doanh thu " + vnd(s.getNetRevenue()) + " nhưng các sản phẩm đã bán chưa khai báo giá nhập, nên không tính được lợi nhuận.";
            default -> p.label() + " (" + p.text() + "), lợi nhuận gộp là " + vnd(s.getGrossProfit())
                    + (s.getGrossMarginPercent() == null ? "" : ", biên lợi nhuận " + percent(s.getGrossMarginPercent()))
                    + (s.getCostStatus() == CostStatus.INCOMPLETE ? " (mới tính trên phần hàng có giá nhập)." : ".");
        });
        d.money("netRevenue", "Doanh thu thuần", s.getNetRevenue());
        if (s.getGrossProfit() != null) {
            d.money("cogs", "Giá vốn", s.getCogs()).money("grossProfit", "Lợi nhuận gộp", s.getGrossProfit());
            if (s.getGrossMarginPercent() != null) d.metric("grossMargin", "Biên lợi nhuận", s.getGrossMarginPercent(), "PERCENT", percent(s.getGrossMarginPercent()));
        }
        List<List<String>> t = s.getProducts().stream()
                .sorted(Comparator.comparing(ProductSales::getGrossProfit, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(q.limit() != null ? q.limit() : 10)
                .map(r -> List.of(r.getProductName(), num(r.getUnitsSold()), vnd(r.getNetRevenue()), r.getGrossProfit() == null ? "Chưa có giá nhập" : vnd(r.getGrossProfit()))).toList();
        if (!t.isEmpty()) d.table("Lợi nhuận theo sản phẩm", List.of("Sản phẩm", "Số máy", "Doanh thu thuần", "Lợi nhuận gộp"), "0111", t);
        costNote(d, s);
        d.note("Lợi nhuận gộp chưa trừ chi phí vận hành (mặt bằng, lương, vận chuyển…).");
        d.link("Đối chiếu trên Dashboard", dashboard(p));
        d.suggest("Doanh thu tháng này là bao nhiêu?", "Top 5 laptop bán chạy nhất?");
        return d.build();
    }

    private static void costNote(Draft d, SalesSummaryDto s) {
        switch (s.getCostStatus()) {
            case ESTIMATED -> d.note("Lợi nhuận là ƯỚC TÍNH: một phần dùng giá nhập hiện tại thay cho giá lúc bán.");
            case INCOMPLETE -> d.note("Lợi nhuận CHƯA ĐẦY ĐỦ: thiếu giá nhập của " + s.getUnitsMissingCost() + " máy (" + String.join(", ", s.getProductsMissingCost()) + ").");
            case NO_DATA -> d.note("Chưa có giá nhập nên không tính được lợi nhuận.");
            default -> { }
        }
    }

    // ───────────────────────── tồn kho ─────────────────────────

    private static boolean urgent(ProductStock r) {
        return r.isActive() && (r.getStatus() == StockStatus.OUT_OF_STOCK || r.getStatus() == StockStatus.LOW_STOCK || r.getStatus() == StockStatus.AT_RISK);
    }

    /** Hàng đang bán được xếp trước; cùng mức bán thì hàng còn ít hơn xếp trước. */
    private static final Comparator<ProductStock> RESTOCK_FIRST = Comparator.comparingLong(ProductStock::getSold30d).reversed()
            .thenComparingLong(ProductStock::getAvailable).thenComparing(ProductStock::getProductName);

    private AssistantAnswer stock(Query q) {
        InventorySummaryDto s = inventory.summarize();
        String n = QuestionParser.normalize(q.question());
        Set<Long> only = mentioned(q.question());
        boolean outOnly = n.contains("het hang") && !n.contains("sap het") && !n.contains("nhap");
        Draft d = new Draft(q.intent(), null, "InventoryMetricsService");
        List<ProductStock> rows;
        if (!only.isEmpty()) {
            rows = s.getProducts().stream().filter(r -> only.contains(r.getProductId())).toList();
            d.say(rows.size() == 1 ? rows.get(0).getProductName() + " còn " + rows.get(0).getAvailable() + " máy có thể bán (trong kho " + rows.get(0).getPhysical()
                    + ", đang giữ cho đơn " + rows.get(0).getReserved() + ")."
                    : "Các sản phẩm bạn hỏi còn tổng cộng " + rows.stream().mapToLong(ProductStock::getAvailable).sum() + " máy có thể bán.");
        } else {
            rows = s.getProducts().stream().filter(r -> outOnly ? r.isActive() && r.getStatus() == StockStatus.OUT_OF_STOCK : urgent(r)).sorted(RESTOCK_FIRST).toList();
            long urgentCount = s.getOutOfStockCount() + s.getLowStockCount() + s.getAtRiskCount();
            d.say(outOnly ? (s.getOutOfStockCount() == 0 ? "Không có sản phẩm đang bán nào hết hàng." : "Có " + s.getOutOfStockCount() + " sản phẩm đang bán đã hết hàng.")
                    : urgentCount == 0 ? "Chưa có sản phẩm nào sắp hết hàng."
                    : "Có " + s.getLowStockCount() + " sản phẩm sắp hết (còn từ 1 đến " + s.getLowStockThreshold() + " máy) và " + s.getOutOfStockCount() + " sản phẩm đã hết hàng."
                    + (s.getAtRiskCount() == 0 ? "" : " Thêm " + s.getAtRiskCount() + " sản phẩm có nguy cơ hết trong 7 ngày theo tốc độ bán hiện tại."));
        }
        if (only.isEmpty()) {
            d.count("outOfStock", "Hết hàng", s.getOutOfStockCount()).count("lowStock", "Sắp hết", s.getLowStockCount())
                    .count("atRisk", "Nguy cơ hết", s.getAtRiskCount()).count("availableStock", "Tổng khả dụng", s.getAvailableStock());
        } else {
            d.count("available", "Có thể bán", rows.stream().mapToLong(ProductStock::getAvailable).sum()).count("physical", "Trong kho", rows.stream().mapToLong(ProductStock::getPhysical).sum())
                    .count("reserved", "Đang giữ", rows.stream().mapToLong(ProductStock::getReserved).sum());
        }
        if (!rows.isEmpty()) {
            d.table(only.isEmpty() ? "Sản phẩm cần chú ý" : "Tồn kho", List.of("Sản phẩm", "Trong kho", "Đang giữ", "Khả dụng", "Bán 30 ngày", "Tình trạng"), "011110",
                    rows.stream().limit(q.limit() != null ? q.limit() : 15).map(r -> List.of(r.getProductName(), num(r.getPhysical()), num(r.getReserved()), num(r.getAvailable()),
                            num(r.getSold30d()), r.getStatusLabel())).toList());
        }
        if (only.isEmpty()) restockInsights(d, rows);
        d.note("Khả dụng = trong kho − đang giữ cho đơn chờ. Chỉ tính sản phẩm đang bán.");
        d.link("Trang Phân tích tồn kho", "/admin/analytics/inventory");
        d.suggest("Top 5 laptop bán chạy nhất?", "Laptop nào bán chậm?", "Tôi nên ưu tiên kiểm tra sản phẩm nào?");
        return d.build();
    }

    private static void restockInsights(Draft d, List<ProductStock> rows) {
        List<ProductStock> selling = rows.stream().filter(r -> urgent(r) && r.getSold30d() > 0).sorted(RESTOCK_FIRST).toList();
        if (!selling.isEmpty()) {
            d.insight("danger", "Ưu tiên nhập: " + selling.stream().limit(3).map(r -> r.getProductName() + " (bán " + r.getSold30d() + " máy/30 ngày, còn " + r.getAvailable() + ")")
                    .collect(Collectors.joining("; ")) + ".");
        }
        // Hết hàng thì không có máy để bán: số bán bằng 0 KHÔNG nói lên nhu cầu, càng không phải hàng ế
        long out = rows.stream().filter(r -> r.isActive() && r.getStatus() == StockStatus.OUT_OF_STOCK && r.getSold30d() == 0).count();
        if (out > 0) d.insight("info", out + " sản phẩm đang hết hàng nên không có máy để bán; chưa đủ căn cứ để biết khách có cần hay không. Nên xem lịch sử bán trước khi hết hàng và nhu cầu khách hỏi rồi mới quyết định nhập lại.");
        long low = rows.stream().filter(r -> urgent(r) && r.getStatus() != StockStatus.OUT_OF_STOCK && r.getSold30d() == 0).count();
        if (low > 0) d.insight("info", low + " sản phẩm còn ít máy và chưa có đơn tính doanh thu trong 30 ngày; nên theo dõi thêm, chưa đủ căn cứ để kết luận bán chậm.");
    }

    private AssistantAnswer slowMovers(Query q) {
        InventorySummaryDto s = inventory.summarize();
        Draft d = new Draft(q.intent(), null, "InventoryMetricsService");
        int limit = q.limit() != null ? q.limit() : 5;
        List<ProductStock> rows;
        if (s.isHasSalesHistory90d()) {
            rows = inventory.slowMovers(s, 90, limit);
            d.say(rows.isEmpty() ? "Không có sản phẩm nào còn hàng để đánh giá." : "Trong 90 ngày qua, bán chậm nhất là " + rows.get(0).getProductName() + " (" + rows.get(0).getSold90d() + " máy).");
        } else {
            rows = s.getProducts().stream().filter(r -> r.isActive() && r.getAvailable() > 0 && r.getSold30d() == 0).limit(limit).toList();
            d.say("Cửa hàng " + (s.getEarliestSaleDate() == null ? "chưa có đơn bán nào" : "mới có dữ liệu bán từ " + LocalDate.parse(s.getEarliestSaleDate()).format(VN))
                    + " nên chưa đủ 90 ngày để kết luận sản phẩm nào bán chậm."
                    + (rows.isEmpty() ? "" : " Dưới đây là hàng còn trong kho mà 30 ngày qua chưa bán được máy nào."));
        }
        if (!rows.isEmpty()) {
            d.table("Sản phẩm bán ít", List.of("Sản phẩm", "Trong kho", "Bán 30 ngày", "Bán 90 ngày"), "0111",
                    rows.stream().map(r -> List.of(r.getProductName(), num(r.getPhysical()), num(r.getSold30d()), num(r.getSold90d()))).toList());
        }
        d.note("Không tính sản phẩm hết hàng: không có máy để bán thì không gọi là bán chậm. Hệ thống chưa theo dõi thời gian tồn kho nên chưa xác định được hàng tồn lâu ngày.");
        d.link("Trang Phân tích tồn kho", "/admin/analytics/inventory");
        d.suggest("Top 5 laptop bán chạy nhất?", "Những sản phẩm nào sắp hết hàng?");
        return d.build();
    }

    /** Sản phẩm/thương hiệu được nhắc tên trong câu hỏi. Rỗng = không nhắc tên nào. */
    private Set<Long> mentioned(String question) {
        Set<String> words = new HashSet<>(Arrays.asList(QuestionParser.normalize(question).split(" ")));
        Map<Long, Integer> score = new HashMap<>();
        for (Product p : products.findAll()) {
            Set<String> names = new HashSet<>(Arrays.asList(QuestionParser.normalize(p.getName() + " " + (p.getBrand() == null ? "" : p.getBrand().getName())).split(" ")));
            int hit = 0;
            for (String w : names) {
                boolean brand = p.getBrand() != null && w.equals(QuestionParser.normalize(p.getBrand().getName()));
                if (words.contains(w) && (brand || (w.length() >= 3 && w.matches(".*[a-z].*"))) && !GENERIC.contains(w)) hit++;
            }
            if (hit > 0) score.put(p.getId(), hit);
        }
        int best = score.values().stream().max(Integer::compare).orElse(0);
        return score.entrySet().stream().filter(e -> e.getValue() == best).map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    private static final Set<String> GENERIC = Set.of(
            "laptop", "gaming", "san", "pham", "may", "tinh", "hinh", "man", "inch",
            "model", "top", "ban", "hang", "con", "kho", "ton", "sap", "het", "can", "nhap",
            "hien", "tai", "the", "nao", "thang", "nam", "ngay", "tuan", "quy",
            "doanh", "thu", "nhat", "chay", "van", "phong", "hoc", "tap", "moi");

    // ───────────────────────── đơn hàng ─────────────────────────

    private Map<OrderStatus, Long> statusCounts(LocalDateTime from, LocalDateTime to) {
        Map<OrderStatus, Long> m = new EnumMap<>(OrderStatus.class);
        for (Object[] r : orders.countOrdersGroupedByStatus(from, to)) {
            if (r[0] != null) m.put((OrderStatus) r[0], ((Number) r[1]).longValue());
        }
        return m;
    }

    private Map<OrderStatus, Long> statusCountsNow(LocalDate today) {
        return statusCounts(LocalDateTime.of(2000, 1, 1, 0, 0), today.atTime(LocalTime.MAX));
    }

    private AssistantAnswer orders(Query q, LocalDate today) {
        Period p = q.period();
        String n = QuestionParser.normalize(q.question());
        Map<OrderStatus, Long> c = p == null ? statusCountsNow(today) : statusCounts(p.from().atStartOfDay(), p.to().atTime(LocalTime.MAX));
        long total = c.values().stream().mapToLong(Long::longValue).sum();
        OrderStatus focus = n.contains("cho xac nhan") ? OrderStatus.CHO_XAC_NHAN : n.contains("cho thanh toan") ? OrderStatus.CHO_THANH_TOAN
                : n.contains("huy") ? OrderStatus.DA_HUY : n.contains("dang giao") ? OrderStatus.DANG_GIAO_HANG
                : n.contains("hoan thanh") ? OrderStatus.HOAN_THANH : n.contains("da giao") ? OrderStatus.DA_GIAO_HANG
                : n.contains("hoan tra") || n.contains("tra hang") ? OrderStatus.YEU_CAU_HOAN_TRA : null;
        String when = p == null ? "" : p.label() + " (" + p.text() + "), ";
        Draft d = new Draft(q.intent(), p, "OrderRepository (đếm theo trạng thái)");
        if (focus != null) {
            long k = c.getOrDefault(focus, 0L);
            String name = focus.getDisplayName().toLowerCase(Locale.ROOT);
            d.say(cap(when + (p == null ? "hiện " : "") + (k == 0 ? "không có đơn nào ở trạng thái " + name : "có " + k + " đơn " + (p == null ? "" : "đặt trong kỳ ") + "đang ở trạng thái " + name)
                    + ", trên tổng số " + total + " đơn."));
            d.count(focus.name(), focus.getDisplayName(), k).count("totalOrders", "Tổng số đơn", total);
            if (focus == OrderStatus.DA_HUY && total > 0) {
                BigDecimal rate = percentOf(k, total);
                d.metric("cancelRate", "Tỷ lệ hủy", rate, "PERCENT", percent(rate));
            }
            d.link("Xem danh sách đơn", "/admin/orders?status=" + focus.name());
        } else {
            long pending = sum(c, RevenuePolicy.PENDING_STATUSES), ok = sum(c, RevenuePolicy.REVENUE_STATUSES), cancelled = sum(c, RevenuePolicy.CANCELLED_STATUSES);
            d.say(total == 0 ? cap(when + "chưa có đơn hàng nào.") : cap(when + (p == null ? "cửa hàng có tổng cộng " : "có ") + total + " đơn: " + ok + " đơn đã xác nhận, " + pending + " đơn đang chờ và " + cancelled + " đơn đã hủy."));
            d.count("totalOrders", "Tổng số đơn", total).count("confirmed", "Đã xác nhận", ok).count("pending", "Đang chờ", pending).count("cancelled", "Đã hủy", cancelled);
            d.link("Trang Đơn hàng", "/admin/orders");
        }
        if (total > 0) {
            d.table("Số đơn theo trạng thái", List.of("Trạng thái", "Số đơn"), "01",
                    c.entrySet().stream().filter(e -> e.getValue() > 0).map(e -> List.of(e.getKey().getDisplayName(), num(e.getValue()))).toList());
        }
        d.note(p == null ? "Tính trên toàn bộ đơn tới thời điểm hỏi." : "Tính theo ngày đặt đơn; trạng thái là trạng thái hiện tại.");
        d.suggest("Có bao nhiêu đơn chờ xác nhận?", "Có đơn nào đang chờ đối soát thanh toán không?", "Hôm nay có bao nhiêu đơn?");
        return d.build();
    }

    private AssistantAnswer reconciliation() {
        ReconciliationView.PageResult<ReconciliationView> r = reconciliation.list(null, 0, 100);
        long unmatched = reconciliation.unmatched(0, 1).totalItems();
        Draft d = new Draft(AssistantIntent.RECONCILIATION, null, "ReconciliationQueryService");
        Map<String, Long> byState = r.items().stream().collect(Collectors.groupingBy(ReconciliationView::stateLabel, LinkedHashMap::new, Collectors.counting()));
        d.say(r.totalItems() == 0 ? "Không có đơn nào đang chờ đối soát thanh toán."
                : "Có " + r.totalItems() + " đơn cần nhân viên xử lý về tiền: " + byState.entrySet().stream().map(e -> e.getValue() + " đơn " + e.getKey().toLowerCase(Locale.ROOT)).collect(Collectors.joining(", ")) + ".");
        d.count("needReconciliation", "Đơn cần xử lý", r.totalItems()).count("unmatched", "Tiền chưa khớp đơn nào", unmatched);
        if (!r.items().isEmpty()) {
            d.table("Đơn cần xử lý", List.of("Mã đơn", "Tình trạng", "Phải trả", "Đã nhận", "Còn thiếu", "Cần hoàn/thừa"), "001111", r.items().stream().limit(15)
                    .map(v -> List.of(v.orderCode(), v.stateLabel(), vnd(v.amountDue()), vnd(v.amountReceived()), vnd(v.amountMissing()),
                            vnd(v.amountToRefund().signum() > 0 ? v.amountToRefund() : v.amountExcess()))).toList());
        }
        if (unmatched > 0) d.insight("warning", "Có " + unmatched + " khoản tiền vào chưa khớp được với đơn nào, cần kiểm tra sao kê.");
        d.link("Trang Đơn hàng", "/admin/orders");
        d.suggest("Có bao nhiêu đơn chờ xác nhận?", "Có vấn đề gì đáng chú ý không?");
        return d.build();
    }

    // ───────────────────────── khuyến mãi ─────────────────────────

    private List<PromotionView> campaigns() { return promotions.list(null, null, 0, 100).items(); }

    private static String statusLabel(PromotionEffectiveStatus s) {
        return switch (s) {
            case DRAFT -> "Nháp";
            case SCHEDULED -> "Sắp chạy";
            case ACTIVE -> "Đang chạy";
            case PAUSED -> "Tạm dừng";
            case EXPIRED -> "Đã hết hạn";
            case EXHAUSTED -> "Hết lượt";
        };
    }

    private boolean endingSoon(PromotionView v) {
        return v.effectiveStatus() == PromotionEffectiveStatus.ACTIVE && v.endAt().isBefore(pricing.now().plusDays(ENDING_SOON_DAYS));
    }

    private AssistantAnswer promotions() {
        List<PromotionView> all = campaigns(), running = all.stream().filter(v -> v.effectiveStatus() == PromotionEffectiveStatus.ACTIVE).toList();
        Draft d = new Draft(AssistantIntent.PROMOTIONS, null, "PromotionCampaignService");
        long soon = running.stream().filter(this::endingSoon).count();
        d.say(running.isEmpty() ? "Hiện không có chương trình khuyến mãi nào đang chạy" + (all.isEmpty() ? "." : " (có " + all.size() + " chương trình ở trạng thái khác).")
                : "Có " + running.size() + " chương trình đang chạy" + (soon > 0 ? ", trong đó " + soon + " chương trình hết hạn trong " + ENDING_SOON_DAYS + " ngày tới" : "") + ".");
        d.count("running", "Đang chạy", running.size()).count("endingSoon", "Sắp hết hạn", soon).count("total", "Tổng số chương trình", all.size());
        if (!all.isEmpty()) {
            d.table("Chương trình khuyến mãi", List.of("Chương trình", "Mức giảm", "Bắt đầu", "Kết thúc", "Đã dùng", "Trạng thái"), "010010",
                    all.stream().sorted(Comparator.comparing(v -> v.effectiveStatus() != PromotionEffectiveStatus.ACTIVE)).limit(15).map(v -> List.of(v.name(),
                            v.discountType() == PromotionDiscountType.PERCENT ? percent(v.discountValue()) : vnd(v.discountValue()), v.startAt().format(VN), v.endAt().format(VN),
                            v.usedCount() + (v.usageLimit() == null ? "" : "/" + v.usageLimit()) + " đơn", statusLabel(v.effectiveStatus()) + (endingSoon(v) ? " – sắp hết hạn" : ""))).toList());
        }
        d.suggest("Chương trình nào được sử dụng nhiều?", "Sản phẩm nào đang giảm giá?");
        return d.build();
    }

    private AssistantAnswer promotionUsage(LocalDate today) {
        List<PromotionView> all = campaigns().stream().sorted(Comparator.comparingInt(PromotionView::usedCount).reversed()).toList();
        Map<Long, long[]> sold = new HashMap<>(); // [số đơn, số máy]
        Map<Long, BigDecimal> given = new HashMap<>();
        Map<Long, Set<Long>> orderIds = new HashMap<>();
        for (OrderItem i : orderItems.findItemsForAnalytics(LocalDateTime.of(2000, 1, 1, 0, 0), today.atTime(LocalTime.MAX))) {
            if (i.getPromotionId() == null || !RevenuePolicy.countsAsRevenue(i.getOrder().getOrderStatus())) continue;
            sold.computeIfAbsent(i.getPromotionId(), k -> new long[2])[1] += i.getQuantity();
            if (orderIds.computeIfAbsent(i.getPromotionId(), k -> new HashSet<>()).add(i.getOrder().getId())) sold.get(i.getPromotionId())[0]++;
            if (i.getRegularUnitPrice() != null) {
                given.merge(i.getPromotionId(), i.getRegularUnitPrice().subtract(i.getPrice()).multiply(BigDecimal.valueOf(i.getQuantity())), BigDecimal::add);
            }
        }
        Draft d = new Draft(AssistantIntent.PROMOTION_USAGE, null, "PromotionCampaignService + OrderItem.promotionId");
        long uses = all.stream().mapToLong(PromotionView::usedCount).sum();
        d.say(all.isEmpty() ? "Cửa hàng chưa có chương trình khuyến mãi nào." : uses == 0 ? "Chưa có đơn nào dùng chương trình khuyến mãi."
                : "Được dùng nhiều nhất là \"" + all.get(0).name() + "\" với " + all.get(0).usedCount() + " đơn. Tổng cộng các chương trình đã được dùng " + uses + " lượt.");
        d.count("totalUses", "Tổng lượt dùng", uses).count("campaigns", "Số chương trình", all.size());
        if (!all.isEmpty()) {
            d.table("Mức độ sử dụng", List.of("Chương trình", "Lượt dùng", "Đơn tính doanh thu", "Số máy", "Tiền đã giảm thêm", "Trạng thái"), "011110", all.stream().limit(15).map(v -> {
                long[] k = sold.getOrDefault(v.id(), new long[2]);
                return List.of(v.name(), num(v.usedCount()), num(k[0]), num(k[1]), vnd(given.getOrDefault(v.id(), BigDecimal.ZERO)), statusLabel(v.effectiveStatus()));
            }).toList());
        }
        d.note("Lượt dùng gồm cả đơn sau đó bị hủy; ba cột giữa chỉ tính đơn được ghi nhận doanh thu.");
        d.note("Không thể kết luận khuyến mãi làm tăng doanh thu: không có nhóm đối chứng để biết khách có mua nếu không giảm giá.");
        d.suggest("Chương trình khuyến mãi nào đang hoạt động?", "Sản phẩm nào đang giảm giá?");
        return d.build();
    }

    private AssistantAnswer onSale(Query q) {
        List<Product> active = products.findAll().stream().filter(Product::isStorefrontVisible).toList();
        Map<Long, PriceQuote> quotes = pricing.quoteAll(active);
        List<Product> rows = active.stream().filter(x -> quotes.get(x.getId()) != null && quotes.get(x.getId()).effectivePrice().compareTo(quotes.get(x.getId()).listPrice()) < 0)
                .sorted(Comparator.comparing(x -> percentChange(quotes.get(x.getId()).effectivePrice(), quotes.get(x.getId()).listPrice()))).toList();
        Draft d = new Draft(q.intent(), null, "PricingService");
        d.say(rows.isEmpty() ? "Hiện không có sản phẩm nào đang giảm giá." : "Có " + rows.size() + " trên " + active.size() + " sản phẩm đang bán được giảm giá.");
        d.count("onSale", "Đang giảm giá", rows.size()).count("active", "Đang bán", active.size());
        if (!rows.isEmpty()) {
            d.table("Sản phẩm đang giảm giá", List.of("Sản phẩm", "Giá niêm yết", "Giá bán", "Giảm", "Nguồn"), "01110", rows.stream().limit(q.limit() != null ? q.limit() : 15).map(x -> {
                PriceQuote k = quotes.get(x.getId());
                return List.of(x.getName(), vnd(k.listPrice()), vnd(k.effectivePrice()), percent(percentChange(k.effectivePrice(), k.listPrice()).abs()),
                        k.source() == PriceQuote.Source.PROMOTION ? "Khuyến mãi: " + k.promotion().name() : "Giảm giá sẵn");
            }).toList());
        }
        d.note("Chưa gồm voucher khách nhập lúc đặt hàng.");
        d.suggest("Chương trình khuyến mãi nào đang hoạt động?", "Top 5 laptop bán chạy nhất?");
        return d.build();
    }

    // ───────────────────────── voucher ─────────────────────────

    private static final String VOUCHER_NOTE = "Voucher là mã khách nhập lúc đặt hàng, khác với chương trình khuyến mãi tự động giảm giá.";
    private static final java.util.regex.Pattern CODE_LIKE = java.util.regex.Pattern.compile("(?=\\p{Alnum}*[A-Za-z])(?=\\p{Alnum}*\\d)\\p{Alnum}{4,}|[A-Z]{5,}");

    private AssistantAnswer vouchers(Query q) {
        VoucherSummaryService.Summary s = vouchers.summarize();
        String n = QuestionParser.normalize(q.question());
        List<String> words = Arrays.asList(q.question().split("[^\\p{L}\\p{N}_-]+"));
        List<VoucherSummaryService.Row> asked = s.rows().stream().filter(r -> words.stream().anyMatch(w -> w.equalsIgnoreCase(r.code()))).toList();
        String unknown = asked.isEmpty() ? words.stream().filter(w -> CODE_LIKE.matcher(w).matches() && !w.equalsIgnoreCase("voucher") && !w.equalsIgnoreCase("vouchers") && !w.equalsIgnoreCase("coupon")).findFirst().orElse(null) : null;
        if (unknown != null && q.question().equals(q.question().toUpperCase(Locale.ROOT)) && unknown.chars().noneMatch(Character::isDigit)) unknown = null; // cả câu viết hoa: đó là chữ, không phải mã
        Draft d = new Draft(q.intent(), null, "VoucherService");
        List<VoucherSummaryService.Row> show = asked.isEmpty() ? s.rows() : asked;
        if (s.rows().isEmpty()) d.say("Cửa hàng chưa có voucher nào.");
        else if (!asked.isEmpty()) d.say(asked.stream().map(r -> "Voucher " + r.code() + " còn " + num(r.remaining()) + " lượt dùng, đã dùng " + num(r.used()) + " lượt. "
                + (r.active() ? "Đang hoạt động" + (r.end() == null ? ", không giới hạn thời gian." : ", hết hạn " + r.end().format(VN_TIME) + ".") : "Trạng thái: " + r.status().label().toLowerCase(Locale.ROOT) + " nên khách chưa dùng được.")).collect(Collectors.joining(" ")));
        else if (unknown != null) d.say("Không tìm thấy voucher mã " + unknown + ". Cửa hàng có " + s.rows().size() + " voucher, trong đó " + s.active().size() + " đang hoạt động.");
        else if (n.contains("het han") || (n.contains("sap het") && !n.contains("luot")) || n.contains("toi han") || n.contains("den han")) {
            VoucherSummaryService.Row next = s.active().stream().filter(r -> r.end() != null).min(Comparator.comparing(VoucherSummaryService.Row::end)).orElse(null);
            long expired = s.rows().stream().filter(r -> r.status() == VoucherSummaryService.Status.EXPIRED).count();
            d.say((s.soon() > 0 ? "Có " + s.soon() + " voucher hết hạn trong " + VoucherSummaryService.SOON_DAYS + " ngày tới: "
                    + s.rows().stream().filter(VoucherSummaryService.Row::soon).map(r -> r.code() + " (" + r.end().format(VN_TIME) + ")").collect(Collectors.joining(", ")) + "."
                    : "Không có voucher nào hết hạn trong " + VoucherSummaryService.SOON_DAYS + " ngày tới." + (next == null ? "" : " Hết hạn gần nhất là " + next.code() + ", ngày " + next.end().format(VN) + "."))
                    + (expired > 0 ? " Đã hết hạn từ trước: " + expired + " voucher." : ""));
        } else d.say("Cửa hàng có " + s.rows().size() + " voucher, trong đó " + s.active().size() + " đang hoạt động, còn tổng cộng " + num(s.remaining()) + " lượt dùng.");
        voucherFacts(d, s, show, q.limit());
        d.note(VOUCHER_NOTE);
        d.note("Lượt đã dùng tính theo đơn chưa hủy.");
        d.suggest("Tôi có nên tạo thêm voucher không?", "Voucher nào sắp hết hạn?", "Chương trình khuyến mãi nào đang hoạt động?");
        return d.build();
    }

    /** Trả lời thẳng "có nên tạo thêm voucher không" bằng số liệu; không hứa voucher làm tăng doanh thu. */
    private AssistantAnswer voucherStrategy(Query q, LocalDate today) {
        Period p = or(q.period(), Period.lastDays(today, 30));
        SalesSummaryDto s = sales.summarize(p.from(), p.to());
        InventorySummaryDto inv = inventory.summarize();
        VoucherSummaryService.Summary v = vouchers.summarize();
        boolean exact = s.getCostStatus() == CostStatus.EXACT && s.getGrossMarginPercent() != null;
        long active = v.active().size(), left = v.remaining();
        Draft d = new Draft(q.intent(), p, "VoucherService + SalesMetricsService + InventoryMetricsService");
        d.say((active == 0 ? "Có thể thử một voucher nhỏ, có giới hạn: hiện không có voucher nào đang hoạt động."
                : left > v.used() ? "Chưa nên tạo thêm voucher lúc này: đang có " + active + " voucher hoạt động, còn " + num(left) + " lượt và mới được dùng " + num(v.used()) + " lượt. Nên theo dõi voucher hiện có trước."
                : "Có thể cân nhắc một voucher thử nghiệm: " + active + " voucher đang hoạt động chỉ còn " + num(left) + " lượt, đã dùng " + num(v.used()) + " lượt.")
                + " Chưa đủ căn cứ để nói voucher giúp tăng doanh thu" + (exact ? "." : " hay vẫn có lãi, vì "
                + (s.getCostCoveragePercent() == null ? "chưa có số liệu lợi nhuận." : s.getCostStatus() == CostStatus.INCOMPLETE ? "mới " + percent(s.getCostCoveragePercent()) + " số máy bán ra có giá nhập." : "lợi nhuận mới là ước tính.")));
        voucherFacts(d, v, v.rows(), null);
        if (v.discount().signum() > 0) d.money("voucherDiscount", "Tiền đã giảm qua voucher", v.discount());
        if (s.getGrossMarginPercent() != null) d.metric("grossMargin", exact ? "Biên lợi nhuận gộp" : "Biên lợi nhuận gộp (phần có giá nhập)", s.getGrossMarginPercent(), "PERCENT", percent(s.getGrossMarginPercent()));
        if (s.getCostCoveragePercent() != null) d.metric("costCoverage", "Máy bán ra có giá nhập", s.getCostCoveragePercent(), "PERCENT", percent(s.getCostCoveragePercent()));

        VoucherSummaryService.Row top = v.active().stream().filter(r -> r.percent() && r.value() != null).max(Comparator.comparing(VoucherSummaryService.Row::value)).orElse(null);
        if (top != null && s.getGrossMarginPercent() != null && top.value().multiply(BigDecimal.valueOf(2)).compareTo(s.getGrossMarginPercent()) >= 0) {
            boolean loss = top.value().compareTo(s.getGrossMarginPercent()) >= 0;
            d.insight(loss ? "danger" : "warning", "Voucher " + top.code() + " giảm " + percent(top.value()) + (top.maxDiscount() == null ? ", không có mức giảm tối đa" : "") + ", trong khi biên lợi nhuận gộp"
                    + (exact ? "" : " của phần hàng có giá nhập") + " là " + percent(s.getGrossMarginPercent()) + ". " + (loss ? "Đơn dùng voucher có thể bị lỗ." : "Đơn dùng voucher có thể mất phần lớn lợi nhuận."));
        }
        if (inv.getOutOfStockCount() > 0) d.insight("info", inv.getOutOfStockCount() + " trên " + inv.getActiveProductCount() + " sản phẩm đang bán đã hết hàng; voucher chỉ dùng được cho mẫu còn máy.");
        if (!exact) d.insight("info", "Nên bổ sung giá nhập trước, để biết mỗi voucher còn lãi hay lỗ.");
        d.insight("success", "Nếu muốn thử: phát hành một voucher có giới hạn số lượt, thời gian, mức giảm tối đa và đơn tối thiểu. Theo dõi số đơn dùng voucher, tiền đã giảm và lợi nhuận rồi mới quyết định mở rộng.");
        d.note("Không khẳng định được voucher làm tăng doanh thu: không có nhóm đối chứng để biết khách có mua nếu không có voucher.");
        d.note(VOUCHER_NOTE);
        d.note("Trợ lý chỉ đọc số liệu, không tự tạo voucher.");
        costNote(d, s);
        d.suggest("Còn bao nhiêu voucher?", "Lợi nhuận tháng này thế nào?", "Những sản phẩm nào sắp hết hàng?");
        return d.build();
    }

    private static void voucherFacts(Draft d, VoucherSummaryService.Summary s, List<VoucherSummaryService.Row> rows, Integer limit) {
        d.count("vouchers", "Tổng số voucher", s.rows().size()).count("activeVouchers", "Đang hoạt động", s.active().size()).count("remainingUses", "Lượt còn lại", s.remaining())
                .count("usedVouchers", "Lượt đã dùng", s.used()).count("expiringVouchers", "Hết hạn trong " + VoucherSummaryService.SOON_DAYS + " ngày", s.soon());
        if (!rows.isEmpty()) {
            d.table("Danh sách voucher", List.of("Mã", "Mức giảm", "Đơn tối thiểu", "Hết hạn", "Còn lượt", "Đã dùng", "Trạng thái"), "0111110",
                    rows.stream().sorted(Comparator.comparing((VoucherSummaryService.Row r) -> !r.active())).limit(limit != null ? limit : 15).map(r -> List.of(r.code(),
                            r.value() == null ? "–" : r.percent() ? percent(r.value()) : vnd(r.value()), r.minOrder() == null ? "Không" : vnd(r.minOrder()), r.end() == null ? "Không giới hạn" : r.end().format(VN),
                            num(r.remaining()), num(r.used()), r.status().label() + (r.soon() ? " – sắp hết hạn" : ""))).toList());
        }
        d.link("Trang Quản lý Voucher", "/admin/vouchers");
    }

    // ───────────────────────── tóm tắt và gợi ý ─────────────────────────

    private AssistantAnswer summary(Query q, LocalDate today) {
        Period p = or(q.period(), Period.lastDays(today, 30)), prev = p.previous();
        SalesSummaryDto s = sales.summarize(p.from(), p.to()), before = sales.summarize(prev.from(), prev.to());
        InventorySummaryDto inv = inventory.summarize();
        long waiting = statusCountsNow(today).getOrDefault(OrderStatus.CHO_XAC_NHAN, 0L);
        Draft d = new Draft(q.intent(), p, "SalesMetricsService + InventoryMetricsService");
        BigDecimal change = percentChange(s.getNetRevenue(), before.getNetRevenue());
        d.say(p.label() + " (" + p.text() + "), cửa hàng nhận " + s.getTotalOrders() + " đơn, trong đó " + s.getRevenueOrders() + " đơn được tính doanh thu với tổng " + vnd(s.getNetRevenue()) + "."
                + (change == null ? "" : " So với " + prev.label().toLowerCase(Locale.ROOT) + " " + (change.signum() == 0 ? "không đổi" : (change.signum() > 0 ? "tăng " : "giảm ") + percent(change.abs())) + ".")
                + (s.getProducts().isEmpty() ? "" : " Bán chạy nhất là " + s.getProducts().get(0).getProductName() + " (" + s.getProducts().get(0).getUnitsSold() + " máy).")
                + " Hiện có " + waiting + " đơn chờ xác nhận và " + inv.getOutOfStockCount() + " sản phẩm hết hàng.");
        d.money("netRevenue", "Doanh thu thuần", s.getNetRevenue()).count("totalOrders", "Đơn đặt trong kỳ", s.getTotalOrders()).count("itemsSold", "Máy bán ra", s.getItemsSold());
        if (s.getGrossProfit() != null) d.money("grossProfit", "Lợi nhuận gộp", s.getGrossProfit());
        d.count("waiting", "Đơn chờ xác nhận", waiting).count("outOfStock", "Sản phẩm hết hàng", inv.getOutOfStockCount());
        if (!s.getProducts().isEmpty()) {
            List<List<String>> t = new ArrayList<>();
            for (ProductSales r : s.getProducts().stream().limit(3).toList()) t.add(List.of(String.valueOf(t.size() + 1), r.getProductName(), num(r.getUnitsSold()), vnd(r.getNetRevenue())));
            d.table("Ba sản phẩm bán chạy nhất", List.of("#", "Sản phẩm", "Số máy", "Doanh thu thuần"), "0011", t);
        }
        insights(d, s, change, prev, inv, today);
        revenueNotes(d, s);
        costNote(d, s);
        d.link("Đối chiếu trên Dashboard", dashboard(p)).link("Báo cáo BI", "/admin/analytics/overview");
        d.suggest("Tôi nên ưu tiên kiểm tra sản phẩm nào?", "So sánh doanh thu tháng này với tháng trước", "Có đơn nào đang chờ đối soát thanh toán không?");
        return d.build();
    }

    private AssistantAnswer priorities(LocalDate today) {
        Period p = Period.lastDays(today, 30), prev = p.previous();
        SalesSummaryDto s = sales.summarize(p.from(), p.to());
        InventorySummaryDto inv = inventory.summarize();
        Draft d = new Draft(AssistantIntent.PRIORITIES, p, "SalesMetricsService + InventoryMetricsService + ReconciliationQueryService");
        insights(d, s, percentChange(s.getNetRevenue(), sales.summarize(prev.from(), prev.to()).getNetRevenue()), prev, inv, today);
        long serious = d.insights.stream().filter(i -> i.level().equals("danger") || i.level().equals("warning")).count();
        d.say(serious == 0 ? "Chưa thấy vấn đề nổi bật theo các ngưỡng đang dùng." : "Có " + serious + " việc đáng chú ý, dựa trên số liệu 30 ngày gần nhất và tình trạng hiện tại:");
        List<ProductStock> rows = inv.getProducts().stream().filter(AssistantDataService::urgent).sorted(RESTOCK_FIRST).limit(8).toList();
        if (!rows.isEmpty()) {
            d.table("Sản phẩm nên kiểm tra trước", List.of("Sản phẩm", "Khả dụng", "Bán 30 ngày", "Tình trạng"), "0110",
                    rows.stream().map(r -> List.of(r.getProductName(), num(r.getAvailable()), num(r.getSold30d()), r.getStatusLabel())).toList());
        }
        d.link("Trang Đơn hàng", "/admin/orders").link("Trang Phân tích tồn kho", "/admin/analytics/inventory");
        d.suggest("Những sản phẩm nào sắp hết hàng?", "Có bao nhiêu đơn chờ xác nhận?", "Tóm tắt hoạt động kinh doanh 30 ngày gần nhất.");
        return d.build();
    }

    /** Nhận định theo ngưỡng cố định; câu nào cũng kèm con số làm căn cứ. */
    private void insights(Draft d, SalesSummaryDto s, BigDecimal change, Period prev, InventorySummaryDto inv, LocalDate today) {
        long waiting = statusCountsNow(today).getOrDefault(OrderStatus.CHO_XAC_NHAN, 0L);
        if (waiting > 0) d.insight("warning", waiting + " đơn đang chờ xác nhận. Xác nhận sớm để giao hàng và ghi nhận doanh thu.");
        long money = reconciliation.list(null, 0, 1).totalItems();
        if (money > 0) d.insight("danger", money + " đơn cần xử lý về tiền (thiếu, thừa hoặc chờ hoàn). Nên kiểm tra trước vì liên quan tới tiền của khách.");
        restockInsights(d, inv.getProducts().stream().filter(AssistantDataService::urgent).toList());
        if (s.getTotalOrders() >= 5 && s.getCancellationRatePercent() != null && s.getCancellationRatePercent().doubleValue() > CANCEL_ALERT_PERCENT) {
            d.insight("warning", "Tỷ lệ hủy đơn " + percent(s.getCancellationRatePercent()) + " (" + s.getCancelledOrders() + "/" + s.getTotalOrders() + " đơn), cao hơn ngưỡng " + (int) CANCEL_ALERT_PERCENT + "%. Nên xem lý do hủy.");
        }
        if (change != null && change.doubleValue() <= -20) d.insight("warning", "Doanh thu giảm " + percent(change.abs()) + " so với " + prev.label().toLowerCase(Locale.ROOT) + ".");
        List<PromotionView> soon = campaigns().stream().filter(this::endingSoon).toList();
        if (!soon.isEmpty()) d.insight("info", "Khuyến mãi sắp hết hạn: " + soon.stream().map(v -> v.name() + " (" + v.endAt().format(VN_TIME) + ")").collect(Collectors.joining("; ")) + ".");
        if (s.getUnitsMissingCost() > 0) d.insight("info", s.getUnitsMissingCost() + " máy đã bán chưa có giá nhập (" + String.join(", ", s.getProductsMissingCost()) + "). Bổ sung để tính đúng lợi nhuận.");
    }

    // ───────────────────────── soạn câu trả lời ─────────────────────────

    /** Bản nháp câu trả lời. */
    static final class Draft {
        private static final List<String> LEVELS = List.of("danger", "warning", "info", "success");
        private final AssistantIntent intent;
        private final Period period;
        private final String source;
        private String text = "";
        private final List<Metric> metrics = new ArrayList<>();
        private final List<Table> tables = new ArrayList<>();
        private final List<Insight> insights = new ArrayList<>();
        private final List<String> notes = new ArrayList<>(), suggestions = new ArrayList<>();
        private final List<Link> links = new ArrayList<>();

        Draft(AssistantIntent intent, Period period, String source) {
            this.intent = intent;
            this.period = period;
            this.source = source;
        }

        Draft say(String t) { text = t; return this; }
        Draft note(String n) { if (!notes.contains(n)) notes.add(n); return this; }
        Draft insight(String level, String t) { insights.add(new Insight(level, t)); return this; }
        Draft link(String label, String href) { links.add(new Link(label, href)); return this; }
        Draft suggest(String... s) { suggestions.addAll(List.of(s)); return this; }
        Draft metric(String key, String label, BigDecimal v, String unit, String display) { metrics.add(new Metric(key, label, v, unit, display)); return this; }
        Draft money(String key, String label, BigDecimal v) { return metric(key, label, v, "VND", vnd(v)); }
        Draft count(String key, String label, long v) { return metric(key, label, BigDecimal.valueOf(v), "COUNT", num(v)); }

        /** @param numeric "011" = cột 2 và 3 là số */
        Draft table(String title, List<String> columns, String numeric, List<List<String>> rows) {
            tables.add(new Table(title, columns, numeric.chars().mapToObj(c -> c == '1').toList(), rows));
            return this;
        }

        AssistantAnswer build() {
            insights.sort(Comparator.comparingInt(i -> LEVELS.indexOf(i.level())));
            return new AssistantAnswer(intent.name(), intent.label(), text,
                    period == null ? null : new AssistantAnswer.PeriodView(period.from().toString(), period.to().toString(), period.label(), period.text()),
                    LocalDateTime.now().withNano(0), metrics, tables, insights, notes, source, links, null, null, suggestions);
        }
    }

    private static String dashboard(Period p) { return "/admin?startDate=" + p.from() + "&endDate=" + p.to(); }
    private static Period or(Period p, Period fallback) { return p != null ? p : fallback; }
    private static String cap(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
    private static long sum(Map<OrderStatus, Long> c, List<OrderStatus> st) { return st.stream().mapToLong(x -> c.getOrDefault(x, 0L)).sum(); }

    private static BigDecimal percentOf(long part, long whole) {
        return BigDecimal.valueOf(part * 100).divide(BigDecimal.valueOf(whole), 1, RoundingMode.HALF_UP);
    }

    /** {@code null} khi mốc so sánh bằng 0 – không có tỷ lệ nào đúng. */
    static BigDecimal percentChange(BigDecimal now, BigDecimal base) {
        return base.signum() == 0 ? null : now.subtract(base).multiply(BigDecimal.valueOf(100)).divide(base, 1, RoundingMode.HALF_UP);
    }

    private static DecimalFormat format(String pattern) { return new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.forLanguageTag("vi-VN"))); }
    static String vnd(BigDecimal v) { return v == null ? "–" : format("#,##0").format(v) + " ₫"; }
    static String num(long v) { return format("#,##0").format(v); }
    static String percent(BigDecimal v) { return format("#,##0.##").format(v) + "%"; }
}
