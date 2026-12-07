package com.laptopstore.laptopstore.config;

import com.laptopstore.laptopstore.Service.PricingPolicy;
import com.laptopstore.laptopstore.Service.PricingService;
import com.laptopstore.laptopstore.dto.PriceQuote;
import com.laptopstore.laptopstore.entity.Product;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.List;

/**
 * [DEMO-5A] Cầu nối cho template Thymeleaf (DEMO-5C): {@code th:with="q=${@pricing.of(p)}"} rồi dùng
 * {@code q.effectivePrice}, {@code q.regularPrice}, {@code q.promoted()}, {@code q.promotion.name}. Danh sách chương trình
 * đang chạy chỉ đọc một lần mỗi request nên dùng được trong vòng lặp sản phẩm.
 */
@Component("pricing")
public class PricingViewHelper {

    private static final String ATTR = PricingViewHelper.class.getName() + ".RUNNING";

    private final PricingService pricingService;

    public PricingViewHelper(PricingService pricingService) {
        this.pricingService = pricingService;
    }

    public PriceQuote of(Product product) {
        return PricingService.quote(product, running());
    }

    @SuppressWarnings("unchecked")
    private List<PricingPolicy.Campaign> running() {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        if (request == null) return pricingService.runningCampaigns();
        Object cached = request.getAttribute(ATTR, RequestAttributes.SCOPE_REQUEST);
        if (cached == null) {
            cached = pricingService.runningCampaigns();
            request.setAttribute(ATTR, cached, RequestAttributes.SCOPE_REQUEST);
        }
        return (List<PricingPolicy.Campaign>) cached;
    }
}
