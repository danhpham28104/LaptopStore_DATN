package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.enums.OrderStatus;
import com.laptopstore.laptopstore.Service.OrderService;
import com.laptopstore.laptopstore.Service.ProductService;
import com.laptopstore.laptopstore.Service.UserService;
import com.laptopstore.laptopstore.dto.BestSellerDTO;
import com.laptopstore.laptopstore.entity.Order;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Controller
@RequestMapping("/admin")
@RequiredArgsConstructor
public class AdminDashboardController {

    private final OrderService orderService;
    private final ProductService productService;
    private final UserService userService;
    private final com.laptopstore.laptopstore.Service.AnalyticsService analyticsService;
    private final com.laptopstore.laptopstore.Repository.OrderRepository orderRepository;
    private final com.laptopstore.laptopstore.Repository.ProductRepository productRepository;
    private final com.laptopstore.laptopstore.Service.SalesMetricsService salesMetricsService;
    private final com.laptopstore.laptopstore.Service.InventoryMetricsService inventoryMetricsService;

    // ===================== DASHBOARD =====================
    @GetMapping
    public String dashboard(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            Authentication authentication,
            Model model
    ) {
        if (authentication != null) {
            boolean isAdmin = authentication.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
            if (!isAdmin) {
                boolean isSale = authentication.getAuthorities().stream()
                        .anyMatch(a -> "ROLE_SALE".equals(a.getAuthority()));
                if (isSale) {
                    return "redirect:/admin/orders";
                }
                boolean isWarehouse = authentication.getAuthorities().stream()
                        .anyMatch(a -> "ROLE_WAREHOUSE".equals(a.getAuthority()));
                if (isWarehouse) {
                    return "redirect:/admin/products";
                }
            }
        }
        LocalDate now = LocalDate.now();

        // Mặc định 7 ngày gần nhất nếu chưa chọn
        if (endDate == null) {
            endDate = now;
        }
        if (startDate == null) {
            startDate = endDate.minusDays(6);
        }

        // Đảm bảo startDate <= endDate
        if (startDate.isAfter(endDate)) {
            LocalDate temp = startDate;
            startDate = endDate;
            endDate = temp;
        }

        // 🔵 1. [DEMO-4B] Toàn bộ chỉ số doanh thu/lợi nhuận lấy từ SalesMetricsService (chung với Analytics)
        com.laptopstore.laptopstore.dto.SalesSummaryDto summary = salesMetricsService.summarize(startDate, endDate);
        BigDecimal rangeRevenue = summary.getNetRevenue();
        long totalOrders = summary.getTotalOrders();
        long successOrders = summary.getRevenueOrders();
        long pendingOrders = summary.getPendingOrders();
        long cancelledOrders = summary.getCancelledOrders();
        long returnedOrders = summary.getReturnedOrders();
        BigDecimal aov = summary.getAverageOrderValue() != null ? summary.getAverageOrderValue() : BigDecimal.ZERO;

        // 🔵 2. [DEMO-4C] Người dùng & tồn kho chuẩn hóa (vật lý / đang giữ / khả dụng) từ InventoryMetricsService
        long userCount = userService.countUsers();
        com.laptopstore.laptopstore.dto.InventorySummaryDto inventory = inventoryMetricsService.summarize();
        long stockCount = inventory.getPhysicalStock();
        // Sắp hết = sản phẩm ĐANG BÁN có tồn KHẢ DỤNG ≤ 5 (kể cả đã hết) – cùng định nghĩa với trang Phân tích tồn kho
        long lowStockCount = inventory.getLowStockCount() + inventory.getOutOfStockCount();
        List<com.laptopstore.laptopstore.dto.InventorySummaryDto.ProductStock> lowStockRows = inventory.getProducts().stream()
                .filter(r -> r.isActive() && (r.getStatus() == com.laptopstore.laptopstore.dto.InventorySummaryDto.StockStatus.LOW_STOCK
                        || r.getStatus() == com.laptopstore.laptopstore.dto.InventorySummaryDto.StockStatus.OUT_OF_STOCK))
                .sorted(java.util.Comparator.comparingLong(com.laptopstore.laptopstore.dto.InventorySummaryDto.ProductStock::getAvailable))
                .limit(5)
                .toList();

        // 🔵 3. Doanh thu hôm nay (cùng định nghĩa doanh thu thuần) & số đơn mới hôm nay
        BigDecimal todayRevenue = salesMetricsService.summarize(now, now).getNetRevenue();
        int newOrders = orderService.countOrdersByDate(now);

        // 🔵 4. Biểu đồ doanh thu thuần theo ngày
        DateTimeFormatter labelFmt = DateTimeFormatter.ofPattern("dd/MM");
        List<String> dailyLabels = new ArrayList<>();
        List<BigDecimal> dailyRevenue = new ArrayList<>();
        for (com.laptopstore.laptopstore.dto.SalesSummaryDto.TrendPoint p : summary.getDaily()) {
            dailyLabels.add(LocalDate.parse(p.getPeriod()).format(labelFmt));
            dailyRevenue.add(p.getNetRevenue());
        }

        // 🔵 5. Top 5 bán chạy TRONG KỲ (chỉ đơn tính doanh thu) & 5 đơn gần đây & 5 sản phẩm tồn kho thấp
        List<BestSellerDTO> bestSellers = summary.getProducts().stream()
                .limit(5)
                .map(ps -> new BestSellerDTO(ps.getProductName(), ps.getUnitsSold()))
                .toList();
        List<Order> recentOrders = orderService.getRecentOrders(5);
        // Giữ thuộc tính cũ (List<Product>) cho template hiện tại; dữ liệu chuẩn nằm ở lowStockRows
        java.util.Map<Long, com.laptopstore.laptopstore.entity.Product> byId = new java.util.HashMap<>();
        productRepository.findAllById(lowStockRows.stream()
                .map(com.laptopstore.laptopstore.dto.InventorySummaryDto.ProductStock::getProductId).toList())
                .forEach(p -> byId.put(p.getId(), p));
        List<com.laptopstore.laptopstore.entity.Product> lowStockProducts = lowStockRows.stream()
                .map(r -> byId.get(r.getProductId())).filter(java.util.Objects::nonNull).toList();

        // 🟢 6. Lợi nhuận gộp: chỉ trên phần có giá vốn, KHÔNG trừ voucher lần 2 (doanh thu thuần đã trừ voucher).
        //      null = chưa đủ dữ liệu giá vốn -> giao diện hiển thị "Chưa đủ dữ liệu", không hiển thị 0.
        BigDecimal totalCogs = summary.getCogs();
        BigDecimal totalDiscount = summary.getTotalDiscount();
        BigDecimal grossProfit = summary.getGrossProfit();
        BigDecimal grossProfitMargin = summary.getGrossMarginPercent();

        // Truyền model attributes
        model.addAttribute("startDate", startDate.toString());
        model.addAttribute("endDate", endDate.toString());

        model.addAttribute("rangeRevenue", rangeRevenue);
        model.addAttribute("totalOrders", totalOrders);
        model.addAttribute("successOrders", successOrders);
        model.addAttribute("pendingOrders", pendingOrders);
        model.addAttribute("cancelledOrders", cancelledOrders);
        model.addAttribute("aov", aov);

        model.addAttribute("todayRevenue", todayRevenue);
        model.addAttribute("newOrders", newOrders);
        model.addAttribute("userCount", userCount);
        model.addAttribute("stockCount", stockCount);
        model.addAttribute("lowStockCount", lowStockCount);

        model.addAttribute("dailyLabels", dailyLabels);
        model.addAttribute("dailyRevenue", dailyRevenue);
        model.addAttribute("returnedOrders", returnedOrders);

        model.addAttribute("bestSellers", bestSellers);
        model.addAttribute("recentOrders", recentOrders);
        model.addAttribute("lowStockProducts", lowStockProducts);
        model.addAttribute("lowStockRows", lowStockRows);
        model.addAttribute("availableStock", inventory.getAvailableStock());
        model.addAttribute("reservedStock", inventory.getReservedStock());
        model.addAttribute("outOfStockCount", inventory.getOutOfStockCount());
        model.addAttribute("inventorySummary", inventory);

        // 🟢 Gross Profit
        model.addAttribute("grossProfit", grossProfit);
        model.addAttribute("totalCogs", totalCogs);
        model.addAttribute("totalDiscount", totalDiscount);
        model.addAttribute("grossProfitMargin", grossProfitMargin);
        model.addAttribute("costStatus", summary.getCostStatus().name());
        model.addAttribute("costCoveragePercent", summary.getCostCoveragePercent());
        model.addAttribute("profitExact", summary.isProfitExact());
        // Toàn bộ bộ chỉ số (doanh thu đã giao/đang xử lý/có rủi ro, đã thu, COD chưa thu, mô phỏng demo, theo tháng…)
        model.addAttribute("salesSummary", summary);

        // 🔴 CẢNH BÁO DASHBOARD (ALERTS)
        // Cảnh báo SP sắp hết (threshold = 5)
        model.addAttribute("lowStockCount", lowStockCount);
        model.addAttribute("hasLowStockAlert", lowStockCount > 0);

        // Đơn QR stale (quá 30 phút chưa thanh toán)
        java.time.LocalDateTime cutoff = java.time.LocalDateTime.now().minusMinutes(30);
        long stalePending = orderRepository.countStalePendingOrders(cutoff);
        model.addAttribute("stalePendingCount", stalePending);

        // Tỉ lệ hủy 7 ngày
        java.time.LocalDateTime since7Days = java.time.LocalDateTime.now().minusDays(7);
        long total7Days = orderRepository.countOrdersSince(since7Days);
        long cancelled7Days = orderRepository.countCancelledOrdersSince(since7Days);
        double cancelRate = total7Days > 0 ? (double) cancelled7Days / total7Days * 100 : 0;
        model.addAttribute("cancelRate", Math.round(cancelRate));
        model.addAttribute("hasCancelAlert", cancelRate > 20);

        // Active menu
        model.addAttribute("active", "dashboard");
        model.addAttribute("pageTitle", "Dashboard Quản Lý & Phân Tích - LaptopStore Admin");

        return "admin/dashboard";
    }
}
