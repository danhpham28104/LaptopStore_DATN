package com.laptopstore.laptopstore.Controller;

import com.laptopstore.laptopstore.Service.*;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.Repository.UserRepository;
import com.laptopstore.laptopstore.enums.PaymentMethod;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.List;

@Controller
@RequestMapping("/checkout")
public class CheckoutController {

    @Autowired private CartService cartService;
    @Autowired private OrderService orderService;
    /** [DEMO-4E-A] Tạo đơn qua facade có thử lại an toàn khi trùng order_code. */
    @Autowired private com.laptopstore.laptopstore.Service.OrderPlacementService orderPlacementService;
    /** [DEMO-4F-A] Snapshot nội dung Checkout khách đã xác nhận (lưu ở session, client chỉ giữ token). */
    @Autowired private com.laptopstore.laptopstore.Service.CheckoutSnapshotService checkoutSnapshotService;
    @Autowired private ProductService productService;
    /** [DEMO-5A] Giá bán hiệu lực (đã xét khuyến mãi). */
    @Autowired private com.laptopstore.laptopstore.Service.PricingService pricingService;
    @Autowired private UserRepository userRepository;
    @Autowired private AddressService addressService;
    @Autowired private PaymentService paymentService;
    @Autowired private ReferenceQrGenerator referenceQrGenerator;
    @Autowired private com.laptopstore.laptopstore.Service.OnlinePaymentGate onlinePaymentGate;
    @Autowired private com.laptopstore.laptopstore.Service.AnalyticsEventService analyticsEventService;
    @Autowired private VoucherService voucherService;
    @Autowired private CheckoutVoucherPreferenceService checkoutVoucherPreferenceService;

    /**  Trang checkout chính — thanh toán toàn giỏ hàng */
    @GetMapping
    public String showCheckout(Model model, HttpServletRequest request, Principal principal, RedirectAttributes redirectAttributes) {
        if (principal == null) return "redirect:/login";

        CsrfToken csrfToken = (CsrfToken) request.getAttribute("_csrf");
        model.addAttribute("_csrf", csrfToken);

        String username = principal.getName();
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy user"));

        Cart cart = cartService.getOrCreateCart(user);
        if (cart.getItems() == null || cart.getItems().isEmpty()) {
            redirectAttributes.addFlashAttribute("warning", "Giỏ hàng của bạn đang trống.");
            return "redirect:/cart";
        }

        // Đồng bộ giá mới nhất từ Backend & cảnh báo nếu giá đã thay đổi
        List<String> priceChanges = cartService.syncCartPrices(cart);
        if (!priceChanges.isEmpty()) {
            model.addAttribute("priceChangeWarning", String.join(" ", priceChanges));
            model.addAttribute("priceChanged", true);
        }

        Address defaultAddress = addressService.getDefaultAddress(user.getId());

        model.addAttribute("addresses", addressService.getAddressesByUser(user.getId()));
        model.addAttribute("defaultAddress", defaultAddress);

        model.addAttribute("user", user);
        model.addAttribute("cart", cart);
        model.addAttribute("expectedSubtotal", cart.getSubtotal());

        // [DEMO-5C-1A] Đánh giá voucher tối ưu từ 2 nguồn (Đã sở hữu + Công khai) và giữ lựa chọn thủ công nếu có
        java.util.List<VoucherService.ProductLine> voucherLines = buildCartVoucherLines(cart);
        String cartCtxKey = CheckoutVoucherPreferenceService.cartContextKey(cart.getId());
        CheckoutVoucherPreferenceService.Preference pref =
                checkoutVoucherPreferenceService.get(request.getSession(false), user.getId(), cartCtxKey);
        VoucherService.CheckoutVoucherSummary voucherSummary =
                voucherService.evaluateForCheckout(user, voucherLines, pref);
        BigDecimal initialVoucherDiscount = voucherSummary.activeOption() != null
                ? voucherSummary.activeOption().actualDiscount() : BigDecimal.ZERO;
        BigDecimal initialFinalTotal = voucherSummary.activeOption() != null
                ? voucherSummary.activeOption().finalTotal() : cart.getSubtotal();
        model.addAttribute("voucherSummary", voucherSummary);
        model.addAttribute("initialVoucherDiscount", initialVoucherDiscount);
        model.addAttribute("initialFinalTotal", initialFinalTotal);

        // [DEMO-4F-A] Ảnh chụp đúng nội dung đang hiển thị; form gửi lại token này khi đặt hàng
        com.laptopstore.laptopstore.dto.CheckoutSnapshot snapshot =
                checkoutSnapshotService.create(request.getSession(), user, cart);
        model.addAttribute("checkoutToken", snapshot.getToken());
        model.addAttribute("checkoutSnapshot", snapshot);
        model.addAttribute("onlinePaymentMode", onlinePaymentGate.mode().name());
        model.addAttribute("pageTitle", "Thanh toán – LaptopStore");

        // 🔹 Track BEGIN_CHECKOUT
        analyticsEventService.trackBeginCheckout(
                com.laptopstore.laptopstore.Service.AnalyticsEventService.extractSessionId(request),
                user.getId(),
                com.laptopstore.laptopstore.Service.AnalyticsEventService.extractClientIp(request)
        );

        return "checkout";
    }

    /**  Trang checkout nhanh (Mua ngay) */
    @GetMapping("/buy-now")
    public String buyNow(@RequestParam Long productId,
                         @RequestParam(required = false) Long variantId,
                         @RequestParam(defaultValue = "1") int quantity,
                         Model model,
                         HttpServletRequest request,
                         Principal principal,
                         RedirectAttributes redirectAttributes) {

        //  Chưa đăng nhập
        if (principal == null) return "redirect:/login";

        if (quantity < 1) {
            redirectAttributes.addFlashAttribute("error", "Số lượng đặt mua phải lớn hơn hoặc bằng 1!");
            return "redirect:/product/" + productId;
        }

        // CSRF
        CsrfToken csrfToken = (CsrfToken) request.getAttribute("_csrf");
        if (csrfToken != null) model.addAttribute("_csrf", csrfToken);

        // Lấy user
        User user = userRepository.findByUsername(principal.getName())
                .orElseThrow(() -> new RuntimeException("Không tìm thấy người dùng"));

        // Lấy sản phẩm
        Product product = productService.getProductById(productId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy sản phẩm ID = " + productId));

        if (!product.isActive() || product.isDeleted()) {
            redirectAttributes.addFlashAttribute("error", "Sản phẩm '" + product.getName() + "' hiện đang ngừng kinh doanh!");
            return "redirect:/home";
        }

        // Lấy biến thể nếu có chọn & xác minh thuộc đúng sản phẩm
        ProductVariant selectedVariant = null;
        if (variantId != null) {
            final Long reqVariantId = variantId;
            selectedVariant = product.getVariants()
                    .stream()
                    .filter(v -> v.getId().equals(reqVariantId))
                    .findFirst()
                    .orElse(null);
            if (selectedVariant == null) {
                redirectAttributes.addFlashAttribute("error", "Biến thể đã chọn không thuộc sản phẩm này!");
                return "redirect:/product/" + productId;
            }
        } else if (product.getVariants() != null && !product.getVariants().isEmpty()) {
            selectedVariant = product.getVariants().stream()
                    .filter(v -> v.getAvailableStock() > 0)
                    .findFirst()
                    .orElse(product.getVariants().get(0));
            variantId = selectedVariant.getId();
        }

        int availableStock = (selectedVariant != null) ? selectedVariant.getAvailableStock() : product.getAvailableStock();
        if (availableStock < quantity) {
            redirectAttributes.addFlashAttribute("error",
                    "Sản phẩm '" + product.getName() + "' không đủ tồn kho khả dụng (còn " + availableStock + ")!");
            return "redirect:/product/" + productId;
        }

        // Lấy danh sách địa chỉ
        model.addAttribute("addresses", addressService.getAddressesByUser(user.getId()));
        model.addAttribute("defaultAddress", addressService.getDefaultAddress(user.getId()));

        // Gửi dữ liệu xuống view
        model.addAttribute("user", user);
        com.laptopstore.laptopstore.dto.PriceQuote quote = pricingService.quote(product);
        model.addAttribute("finalPrice", quote.effectivePrice());
        model.addAttribute("expectedUnitPrice", quote.effectivePrice());
        model.addAttribute("priceQuote", quote);
        // [DEMO-4F-B] Mỗi lần mở trang Mua ngay = một ý định mua mới -> một khóa chống trùng mới.
        // Gửi lại cùng form (double-click, F5, Back/bfcache, tab nhân bản, thử lại khi mạng chậm) dùng lại khóa này.
        model.addAttribute("idempotencyKey", java.util.UUID.randomUUID().toString());
        model.addAttribute("product", product);
        model.addAttribute("quantity", quantity);
        model.addAttribute("variantId", variantId);
        model.addAttribute("selectedVariant", selectedVariant); //  để hiển thị trong tóm tắt đơn hàng
        model.addAttribute("variants", product.getVariants());
        model.addAttribute("brand", product.getBrand());
        model.addAttribute("onlinePaymentMode", onlinePaymentGate.mode().name());
        model.addAttribute("pageTitle", "Mua ngay – " + product.getName());

        // [DEMO-5C-1A] Đánh giá voucher tối ưu cho phiên Mua ngay
        java.util.List<VoucherService.ProductLine> buyNowLines = List.of(
                new VoucherService.ProductLine(product, quantity, quote.effectivePrice()));
        String buyNowCtxKey = CheckoutVoucherPreferenceService.buyNowContextKey(productId, variantId, quantity);
        CheckoutVoucherPreferenceService.Preference pref =
                checkoutVoucherPreferenceService.get(request.getSession(false), user.getId(), buyNowCtxKey);
        VoucherService.CheckoutVoucherSummary voucherSummary =
                voucherService.evaluateForCheckout(user, buyNowLines, pref);
        BigDecimal initialVoucherDiscount = voucherSummary.activeOption() != null
                ? voucherSummary.activeOption().actualDiscount() : BigDecimal.ZERO;
        BigDecimal initialFinalTotal = voucherSummary.activeOption() != null
                ? voucherSummary.activeOption().finalTotal() : quote.effectivePrice().multiply(BigDecimal.valueOf(quantity));
        model.addAttribute("voucherSummary", voucherSummary);
        model.addAttribute("initialVoucherDiscount", initialVoucherDiscount);
        model.addAttribute("initialFinalTotal", initialFinalTotal);

        return "checkout_buynow";
    }

    @PostMapping("/place")
    public String placeOrder(@RequestParam(required = false) Long variantId,
                             @RequestParam Long addressId,
                             @RequestParam PaymentMethod paymentMethod,
                             @RequestParam(required = false) String voucherCode,
                             @RequestParam(required = false) Long productId,
                             @RequestParam(required = false, defaultValue = "1") int quantity,
                             @RequestParam(required = false) BigDecimal expectedSubtotal,
                             @RequestParam(required = false) BigDecimal expectedUnitPrice,
                             @RequestParam(required = false, defaultValue = "false") boolean confirmPriceChange,
                             @RequestParam(required = false) String checkoutToken,
                             @RequestParam(required = false) String expectedDiscount,
                             @RequestParam(required = false) String idempotencyKey,
                             Principal principal,
                             HttpServletRequest request,
                             RedirectAttributes redirectAttributes) {

        if (principal == null) return "redirect:/login";

        String username = principal.getName();
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy user"));

        // [DEMO-5A hardening, R4] Mua ngay: hỏi "yêu cầu này đã thành đơn chưa" TRƯỚC mọi kiểm tra có thể đổi theo thời gian
        // (giá/khuyến mãi – kể cả lượt cuối do chính đơn đó dùng –, sản phẩm ẩn, hết hàng, địa chỉ đã xóa).
        String requestHash = productId == null ? null : com.laptopstore.laptopstore.Service.OrderPlacementService.requestHash(
                user.getId(), productId, variantId, quantity, paymentMethod, addressId, voucherCode, expectedUnitPrice);
        if (productId != null) {
            String replayed = replayRedirect(user, productId, idempotencyKey, requestHash, redirectAttributes);
            if (replayed != null) return replayed;
        }

        // lấy address và kiểm tra quyền sở hữu (chống IDOR)
        Address address = addressService.getById(addressId);
        if (address == null || address.getUser() == null || !address.getUser().getId().equals(user.getId())) {
            throw new IllegalArgumentException("Địa chỉ giao hàng không hợp lệ hoặc không thuộc tài khoản của bạn!");
        }

        String fullAddress = String.join(", ",
                address.getAddressLine(),
                address.getWard(),
                address.getDistrict(),
                address.getCity()
        );
        String receiverName = address.getFullName();
        String receiverPhone = address.getPhone();

        Order order;
        boolean replayed = false;
        try {
            // Mua ngay
            if (productId != null) {
                Product product = productService.getProductById(productId)
                        .orElseThrow(() -> new IllegalStateException("Không tìm thấy sản phẩm!"));

                if (!product.isActive() || product.isDeleted()) {
                    String done = replayRedirect(user, productId, idempotencyKey, requestHash, redirectAttributes);
                    if (done != null) return done;
                    redirectAttributes.addFlashAttribute("error", "Sản phẩm '" + product.getName() + "' hiện đang ngừng kinh doanh!");
                    return "redirect:/home";
                }

                // Kiểm tra giá có thay đổi kể từ lúc khách mở trang Mua ngay không
                if (expectedUnitPrice != null && expectedUnitPrice.compareTo(pricingService.effectivePrice(product)) != 0 && !confirmPriceChange) {
                    // Bản song song của CÙNG yêu cầu có thể vừa commit giữa hai lần kiểm tra và chính nó làm giá đổi
                    String done = replayRedirect(user, productId, idempotencyKey, requestHash, redirectAttributes);
                    if (done != null) return done;
                    redirectAttributes.addFlashAttribute("priceChangeWarning",
                            "Giá sản phẩm '" + product.getName() + "' vừa được cập nhật mới. Vui lòng kiểm tra lại giá và xác nhận đặt hàng!");
                    redirectAttributes.addFlashAttribute("priceChanged", true);
                    String redirectUrl = "redirect:/checkout/buy-now?productId=" + productId + "&quantity=" + quantity;
                    if (variantId != null) redirectUrl += "&variantId=" + variantId;
                    return redirectUrl;
                }

                ProductVariant variant = null;
                if (variantId != null) {
                    variant = product.getVariants()
                            .stream()
                            .filter(v -> v.getId().equals(variantId))
                            .findFirst()
                            .orElse(null);
                    if (variant == null) {
                        redirectAttributes.addFlashAttribute("error", "Biến thể đã chọn không thuộc sản phẩm này!");
                        return "redirect:/product/" + productId;
                    }
                }

                // [DEMO-4F-B] Chống trùng phía server: cùng khóa -> tối đa một đơn (UNIQUE(user_id, idem_key) trong DB)
                com.laptopstore.laptopstore.Service.OrderPlacementService.PlacementResult placed =
                        orderPlacementService.placeInstantIdempotent(user, product, variant, quantity,
                                receiverName, fullAddress, receiverPhone, paymentMethod, voucherCode,
                                expectedUnitPrice, parseExpectedDiscount(expectedDiscount), idempotencyKey, requestHash);
                order = placed.order();
                replayed = placed.replayed();
            }
            // Giỏ hàng
            else {
                Cart cart = cartService.getOrCreateCart(user);
                List<String> priceChanges = cartService.syncCartPrices(cart);

                // Giá vừa đổi (khách chưa thấy giá mới) -> luồng xác nhận đổi giá có sẵn (DEMO-2)
                if (!priceChanges.isEmpty() && !confirmPriceChange) {
                    redirectAttributes.addFlashAttribute("priceChangeWarning",
                            String.join(" ", priceChanges) + " Vui lòng kiểm tra lại tổng tiền và xác nhận trước khi đặt hàng!");
                    redirectAttributes.addFlashAttribute("priceChanged", true);
                    return "redirect:/checkout";
                }

                // [DEMO-4F-A] Bắt buộc có snapshot hợp lệ của đúng user
                com.laptopstore.laptopstore.dto.CheckoutSnapshot snapshot =
                        checkoutSnapshotService.require(request.getSession(false), checkoutToken, user);
                // Kiểm tra sớm (ngoài khóa) để báo đúng khác biệt; kiểm tra quyết định nằm trong giao dịch, dưới khóa giỏ
                List<String> earlyDiffs = snapshot.differencesFrom(checkoutSnapshotService.currentLines(cart));
                if (!earlyDiffs.isEmpty()) {
                    throw new com.laptopstore.laptopstore.Service.CheckoutSnapshotService.CheckoutSnapshotMismatchException(earlyDiffs);
                }

                boolean subtotalDrifted = (expectedSubtotal != null && expectedSubtotal.compareTo(cart.getSubtotal()) != 0);
                if (subtotalDrifted && !confirmPriceChange) {
                    redirectAttributes.addFlashAttribute("priceChangeWarning",
                            "Giá sản phẩm trong giỏ hàng vừa được cập nhật mới. Vui lòng kiểm tra lại tổng tiền và xác nhận trước khi đặt hàng!");
                    redirectAttributes.addFlashAttribute("priceChanged", true);
                    return "redirect:/checkout";
                }

                order = orderPlacementService.placeFromCart(user,
                        receiverName, fullAddress, receiverPhone, paymentMethod, voucherCode,
                        snapshot, parseExpectedDiscount(expectedDiscount));
                checkoutSnapshotService.consume(request.getSession(false), checkoutToken);
            }
        } catch (IllegalStateException | org.springframework.dao.ConcurrencyFailureException ex) {
            redirectAttributes.addFlashAttribute("error", com.laptopstore.laptopstore.Service.UserMessages.of(ex));
            // [DEMO-4F-A] Cho giao diện biết cần xác nhận lại nội dung mới (danh sách khác biệt nếu có)
            if (ex instanceof com.laptopstore.laptopstore.Service.CheckoutSnapshotService.CheckoutSnapshotMismatchException m) {
                redirectAttributes.addFlashAttribute("checkoutChanged", true);
                redirectAttributes.addFlashAttribute("checkoutChanges", m.getDifferences());
            } else if (ex instanceof com.laptopstore.laptopstore.Service.CheckoutSnapshotService.CheckoutSnapshotInvalidException) {
                redirectAttributes.addFlashAttribute("checkoutChanged", true);
            }
            if (productId != null) {
                // [DEMO-5C-0] Chuyển khoản đang đóng: quay lại đúng trang Mua ngay để chọn COD
                if (ex instanceof com.laptopstore.laptopstore.Service.OnlinePaymentGate.OnlinePaymentClosedException) {
                    String url = "redirect:/checkout/buy-now?productId=" + productId + "&quantity=" + quantity;
                    return variantId != null ? url + "&variantId=" + variantId : url;
                }
                // [DEMO-4F-B] Giá đổi dưới khóa -> quay lại trang Mua ngay (khóa mới) với cảnh báo đổi giá như DEMO-2
                if (ex instanceof com.laptopstore.laptopstore.Service.CheckoutSnapshotService.CheckoutSnapshotMismatchException) {
                    redirectAttributes.addFlashAttribute("priceChangeWarning", ex.getMessage());
                    redirectAttributes.addFlashAttribute("priceChanged", true);
                    String url = "redirect:/checkout/buy-now?productId=" + productId + "&quantity=" + quantity;
                    return variantId != null ? url + "&variantId=" + variantId : url;
                }
                return "redirect:/product/" + productId;
            }
            return "redirect:/checkout";
        }

        if (replayed) {
            return replayedRedirect(order, redirectAttributes);
        }

        // [DEMO-5C-1A] Xóa lựa chọn voucher tạm của ngữ cảnh vừa đặt đơn thành công
        if (productId != null) {
            checkoutVoucherPreferenceService.clear(
                    request.getSession(false), user.getId(),
                    CheckoutVoucherPreferenceService.buyNowContextKey(productId, variantId, quantity));
        } else {
            Cart placedCart = cartService.getOrCreateCart(user);
            checkoutVoucherPreferenceService.clear(
                    request.getSession(false), user.getId(),
                    CheckoutVoucherPreferenceService.cartContextKey(placedCart.getId()));
        }

        // 🔹 Track ORDER_CREATED event
        String sessionId = com.laptopstore.laptopstore.Service.AnalyticsEventService.extractSessionId(request);
        analyticsEventService.trackOrderCreated(sessionId, user.getId(), order.getId(),
                com.laptopstore.laptopstore.Service.AnalyticsEventService.extractClientIp(request));

        if (voucherCode != null && !voucherCode.isBlank()) {
            boolean applied = order.getVoucher() != null;
            analyticsEventService.trackApplyVoucher(sessionId, user.getId(), voucherCode, applied);
        }

        // 🔹 ĐÃ TẠO ORDER, NHƯNG CHƯA HOÀN THÀNH
        // Bước tiếp theo: OTP Verification
        return "redirect:/otp/verify?orderId=" + order.getId();
    }


    private java.util.List<VoucherService.ProductLine> buildCartVoucherLines(Cart cart) {
        if (cart == null || cart.getItems() == null || cart.getItems().isEmpty()) {
            return List.of();
        }
        java.util.Map<Long, com.laptopstore.laptopstore.dto.PriceQuote> quotes =
                pricingService.quoteAll(cart.getItems().stream().map(CartItem::getProduct).toList());
        java.util.List<VoucherService.ProductLine> lines = new java.util.ArrayList<>();
        for (CartItem ci : cart.getItems()) {
            if (ci != null && ci.getProduct() != null && ci.getQuantity() > 0) {
                BigDecimal unitPrice = quotes.containsKey(ci.getProduct().getId())
                        ? quotes.get(ci.getProduct().getId()).effectivePrice()
                        : ci.getProduct().getFinalPrice();
                lines.add(new VoucherService.ProductLine(ci.getProduct(), ci.getQuantity(), unitPrice));
            }
        }
        return lines;
    }

    /** Trang của đơn đã tạo từ đúng yêu cầu này; {@code null} nếu chưa có. Khóa đã dùng cho nội dung khác → từ chối, không mời đặt thêm. */
    private String replayRedirect(User user, Long productId, String idempotencyKey, String requestHash, RedirectAttributes ra) {
        try {
            return orderPlacementService.findReplay(user, idempotencyKey, requestHash).map(o -> replayedRedirect(o, ra)).orElse(null);
        } catch (com.laptopstore.laptopstore.Service.OrderPlacementService.IdempotencyKeyReuseException reused) {
            ra.addFlashAttribute("error", reused.getMessage());
            return "redirect:/product/" + productId;
        }
    }

    /** [DEMO-4F-B] Yêu cầu lặp lại của cùng phiên Mua ngay: không tạo đơn mới, không ghi analytics lần hai. */
    private static String replayedRedirect(Order order, RedirectAttributes redirectAttributes) {
        redirectAttributes.addFlashAttribute("info",
                "Đơn hàng " + order.getOrderCode() + " đã được tạo từ yêu cầu trước đó – hệ thống không tạo thêm đơn.");
        redirectAttributes.addFlashAttribute("orderReplayed", true);
        return "redirect:/otp/verify?orderId=" + order.getId();
    }

    /** [DEMO-4F-A] Mức giảm đã xem trước: rỗng = không có; sai định dạng = coi như khác (yêu cầu xác nhận lại). */
    private static BigDecimal parseExpectedDiscount(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String v = raw.trim();
        if (!v.matches("^\\d{1,17}(\\.\\d{1,2})?$")) {
            throw new com.laptopstore.laptopstore.Service.CheckoutSnapshotService.CheckoutSnapshotMismatchException(
                    java.util.List.of("Mức giảm giá đã xem trước không hợp lệ"));
        }
        return new BigDecimal(v);
    }

    /** Trang thanh toán trực tuyến của một đơn. [DEMO-5C-0] Đơn không còn được thanh toán thì về trang chi tiết – nơi nói rõ lý do và số tiền. */
    @GetMapping("/sepay")
    public String sepayPayment(@RequestParam Long orderId, Model model, Principal principal) {
        if (principal == null) return "redirect:/login";

        // 🛡️ BẢO MẬT: Kiểm tra quyền sở hữu đơn hàng
        Order order = orderService.getOrderById(orderId).orElse(null);
        if (order == null || order.getUser() == null || !order.getUser().getUsername().equals(principal.getName())) {
            return "redirect:/orders?error=unauthorized";
        }

        // 🔹 Kiểm tra OTP đã xác thực hay chưa
        if (!Boolean.TRUE.equals(order.getOtpVerified())) {
            return "redirect:/otp/verify?orderId=" + orderId;
        }

        com.laptopstore.laptopstore.Service.OnlinePaymentGate.View view = onlinePaymentGate.view(order);
        if (!view.payable()) {
            return "redirect:/orders/" + orderId;
        }

        // Số tiền trong QR do Backend tính ngay lúc hiển thị; chế độ demo không có QR/tài khoản nào để chuyển tiền
        String qrUrl = view.qrAllowed() ? paymentService.generatePaymentQR(view.total().longValueExact(), order.getOrderCode()) : null;

        // 🔹 CHỈ khởi tạo paymentDeadline lần đầu khi còn null (KHÔNG gia hạn lại mỗi lần refresh/polling!)
        boolean needSave = false;
        if (order.getPaymentDeadline() == null) {
            order.setPaymentDeadline(java.time.LocalDateTime.now().plusMinutes(paymentService.getPaymentDeadlineMinutes()));
            needSave = true;
        }
        if (qrUrl != null && (order.getPayment().getQrCodeUrl() == null || order.getPayment().getQrCodeUrl().isBlank())) {
            order.getPayment().setQrCodeUrl(qrUrl);
            order.getPayment().setQrCodeData(paymentService.generateQrData(view.total().longValueExact(), order.getOrderCode()));
            needSave = true;
        }
        if (needSave) {
            orderService.saveOrder(order);
        }

        boolean demoEnabled = paymentService.isDemoPaymentEnabled();
        model.addAttribute("order", order);
        model.addAttribute("paymentView", view);
        model.addAttribute("qrUrl", qrUrl);
        model.addAttribute("remainingSeconds", Math.max(0L, java.time.Duration.between(java.time.LocalDateTime.now(), order.getPaymentDeadline()).getSeconds()));
        model.addAttribute("paymentDeadlineText", order.getPaymentDeadline() != null
                ? order.getPaymentDeadline().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))
                : "");
        model.addAttribute("demoPaymentEnabled", demoEnabled);
        if (qrUrl != null) {
            model.addAttribute("bankCode", paymentService.getBankCode());
            model.addAttribute("vaAccount", paymentService.getVaAccount());
        } else if (demoEnabled) {
            String refPayload = referenceQrGenerator.buildReferencePayload(order.getOrderCode(), view.total());
            model.addAttribute("simulatedQrPayload", refPayload);
            model.addAttribute("simulatedQrDataUri", referenceQrGenerator.generateSvgDataUri(refPayload));
        }
        model.addAttribute("pageTitle", "Thanh toán – " + order.getOrderCode());

        return "payment_sepay";
    }
}
