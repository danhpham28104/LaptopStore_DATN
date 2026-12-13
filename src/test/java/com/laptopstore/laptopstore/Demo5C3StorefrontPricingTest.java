package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.dto.PromotionView;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.support.Demo5ASupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * [DEMO-5C-3] Kiểm thử hiển thị giá khuyến mãi trên trang bán hàng (/, /products, /product, /product/{id},
 * fragments tìm kiếm/lọc/sắp xếp, API autocomplete/quick-select) và khớp tuyệt đối với giỏ hàng / Checkout / Mua ngay.
 */
class Demo5C3StorefrontPricingTest extends Demo5ASupport {

    @Autowired
    private ObjectMapper json;

    private static com.laptopstore.laptopstore.dto.PromotionRequest.Target brandTarget(Brand b) {
        return new com.laptopstore.laptopstore.dto.PromotionRequest.Target("BRAND", b.getId());
    }

    private String html(String url) throws Exception {
        MvcResult r = mockMvc.perform(get(url)).andReturn();
        assertEquals(200, r.getResponse().getStatus(), url);
        return r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private String htmlAsUser(String url, User u) throws Exception {
        MvcResult r = mockMvc.perform(get(url).with(user(u.getUsername()).roles("USER"))).andReturn();
        assertEquals(200, r.getResponse().getStatus(), url);
        return r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    void c3_01_report49ScenarioStorefrontCartCheckoutVoucherAndPauseFallback() throws Exception {
        // ASUS TUF Gaming A15 tương đương: 28.990.000 đ, salePercent 10% (26.091.000 đ), chiến dịch hãng 18% (23.771.800 đ)
        Product tuf = newProduct("TUF5C3", 28_990_000L, 10, category, 20);
        ProductVariant tufVar = newVariant(tuf, 20);
        PromotionView brand18 = running("PERCENT", "18", 50, brandTarget(brand));
        long usageCountBeforeBrowse = usageRepository.count();

        // 1. Trang bán hàng (/, /products, /product, /product/{id}, fragments & APIs) đều hiện 23.771.800 ₫ + gạch 28.990.000 ₫ + -18%
        long visibleCount = productRepository.findByActiveTrue().size();
        long homePageOfTuf = Math.max(0, (visibleCount - 1) / 12);
        assertFalse(html("/").isEmpty());
        for (String url : new String[]{
                "/?page=" + homePageOfTuf,
                "/products?q=" + tuf.getName(),
                "/product?q=" + tuf.getName(),
                "/product/" + tuf.getId(),
                "/fragments/products/search?q=" + tuf.getName(),
                "/fragments/products/filter?q=" + tuf.getName(),
                "/fragments/products/sort?sort=default",
                "/fragments/products/by-brand/" + brand.getId()
        }) {
            String page = html(url);
            assertTrue(page.contains(tuf.getName()), "Thiếu tên SP ở " + url);
            assertTrue(page.contains("23.771.800 ₫"), "Thiếu giá hiệu lực 23.771.800 ₫ ở " + url);
            assertTrue(page.contains("28.990.000 ₫"), "Thiếu giá niêm yết gạch ngang 28.990.000 ₫ ở " + url);
            assertTrue(page.contains("-18%"), "Thiếu nhãn -18% ở " + url);
            assertTrue(page.contains("5.218.200 ₫"), "Thiếu mức tiết kiệm 5.218.200 ₫ ở " + url);
        }

        // Autocomplete API & Quick-Select API khớp cùng giá
        JsonNode suggest = json.readTree(html("/api/products/suggest?q=" + tuf.getName()));
        assertEquals(1, suggest.size());
        money("23771800", suggest.get(0).get("effectivePrice").decimalValue());
        money("23771800", suggest.get(0).get("finalPrice").decimalValue());
        assertEquals(18, suggest.get(0).get("savingsPercent").asInt());

        JsonNode detailApi = json.readTree(html("/api/products/" + tuf.getId()));
        money("23771800", detailApi.get("effectivePrice").decimalValue());
        money("28990000", detailApi.get("price").decimalValue());
        assertEquals(18, detailApi.get("savingsPercent").asInt());

        // 2. Xem/tải lại trang không làm tiêu lượt khuyến mãi
        assertEquals(0, used(brand18));
        assertEquals(usageCountBeforeBrowse, usageRepository.count());

        // 3. Cart & Buy Now & Checkout 1 máy với Voucher 10% (WELCOME10): giảm 2.377.180 ₫, tổng 21.394.620 ₫
        BuyNowPage buyNow = openBuyNow(buyer, tuf, tufVar);
        money("23771800", new BigDecimal(buyNow.unitPrice()));

        Voucher welcome10 = newVoucher("PERCENT", 10, null, 20);
        addToCart(buyer, tuf, tufVar, 1);
        String cartHtml = htmlAsUser("/cart", buyer);
        assertTrue(cartHtml.contains("23.771.800 ₫"));

        MockHttpSession s = new MockHttpSession();
        String token = openCheckout(s, buyer);
        Order placed = orderOf(perform(placeCart(s, buyer, address, token)
                .param("voucherCode", welcome10.getCode())
                .param("expectedDiscount", "2377180")));
        money("2377180", placed.getDiscount());
        money("21394620", placed.getTotalAmount());
        assertEquals(1, used(brand18));

        // 4. Tạm dừng chiến dịch hãng -> tải lại trang bán hàng trở về 26.091.000 ₫ (-10%), đơn đã tạo giữ nguyên 21.394.620 ₫
        promotions.pause(brand18.id(), "admin5c3");
        for (String url : new String[]{"/products?q=" + tuf.getName(), "/product/" + tuf.getId()}) {
            String reloaded = html(url);
            assertTrue(reloaded.contains("26.091.000 ₫"), "Sau pause phải quay về 26.091.000 ₫ ở " + url);
            assertTrue(reloaded.contains("28.990.000 ₫"), url);
            assertTrue(reloaded.contains("-10%"), url);
            assertFalse(reloaded.contains("23.771.800 ₫"), "Không còn giá 23.771.800 ₫ sau khi pause ở " + url);
        }
        money("21394620", orderRepository.findById(placed.getId()).orElseThrow().getTotalAmount());
    }

    @Test
    void c3_02_categoryProductAndOverlappingCampaignsChooseBestPrice() throws Exception {
        Category catA = newCategory("CATA");
        Category catB = newCategory("CATB");
        Product pInCat = newProduct("INCAT", 20_000_000L, 0, catA, 10);
        Product pOutCat = newProduct("OUTCAT", 20_000_000L, 0, catB, 10);

        // Chiến dịch danh mục A 12% (17.600.000)
        running("PERCENT", "12", null, categoryTarget(catA));
        String catDetailIn = html("/product/" + pInCat.getId());
        assertTrue(catDetailIn.contains("17.600.000 ₫"));
        assertTrue(catDetailIn.contains("20.000.000 ₫"));
        assertTrue(catDetailIn.contains("-12%"));

        // Sản phẩm ngoài danh mục không giảm -> chỉ hiện 1 giá, không gạch ngang, không badge giảm giá
        String catDetailOut = html("/product/" + pOutCat.getId());
        assertTrue(catDetailOut.contains("20.000.000 ₫"));
        assertFalse(catDetailOut.contains("original-price text-muted text-decoration-line-through"));
        assertFalse(catDetailOut.contains("Tiết kiệm"));

        // Chồng thêm chiến dịch PRODUCT 25% trên pInCat (15.000.000) và BRAND 18% (16.400.000) -> 25% thắng (15.000.000)
        running("PERCENT", "18", null, brandTarget(brand));
        running("PERCENT", "25", null, productTarget(pInCat));
        String overlapped = html("/product/" + pInCat.getId());
        assertTrue(overlapped.contains("15.000.000 ₫"));
        assertTrue(overlapped.contains("-25%"));
        assertTrue(overlapped.contains("5.000.000 ₫"));
    }

    @Test
    void c3_03_noVariantsAndInactiveCampaignStatesFallBackToValidRemainingPrice() throws Exception {
        // Sản phẩm không có biến thể
        Product noVar = newProduct("NOVAR5C3", 10_000_000L, 5, category, 8); // regular 9.500.000 ₫
        PromotionView activeCat = running("PERCENT", "20", 1, categoryTarget(category)); // 8.000.000 ₫

        String listPage = html("/products?q=" + noVar.getName());
        assertTrue(listPage.contains("8.000.000 ₫"));
        String detailPage = html("/product/" + noVar.getId());
        assertTrue(detailPage.contains("8.000.000 ₫"));
        BuyNowPage bn = openBuyNow(buyer, noVar, null);
        money("8000000", new BigDecimal(bn.unitPrice()));

        // Chưa bắt đầu (SCHEDULED) -> rơi về giá thường 9.500.000 ₫
        shiftClock(Duration.ofHours(-2));
        String scheduledHtml = html("/product/" + noVar.getId());
        assertTrue(scheduledHtml.contains("9.500.000 ₫"));
        assertFalse(scheduledHtml.contains("8.000.000 ₫"));

        // Hết hạn (EXPIRED) -> rơi về giá thường 9.500.000 ₫
        shiftClock(Duration.ofDays(3));
        String expiredHtml = html("/product/" + noVar.getId());
        assertTrue(expiredHtml.contains("9.500.000 ₫"));

        // Quay lại giờ hiện tại và mua 1 đơn để tiêu hết lượt (usageLimit=1) -> EXHAUSTED -> quay về 9.500.000 ₫
        shiftClock(Duration.ZERO);
        orderOf(perform(placeBuyNow(buyer, address, noVar, null, openBuyNow(buyer, noVar, null))));
        assertEquals(1, used(activeCat));
        String exhaustedHtml = html("/product/" + noVar.getId());
        assertTrue(exhaustedHtml.contains("9.500.000 ₫"));
        assertFalse(exhaustedHtml.contains("8.000.000 ₫"));
    }

    @Test
    void c3_04_filterByEffectivePriceAndSortByEffectivePriceAndPaginationWork() throws Exception {
        // laptop = 20.000.000 -> giảm 40% còn 12.000.000 (rẻ hơn 15.000.000 dù giá niêm yết 20tr!)
        Product pricierRegular = newProduct("PRICIER", 15_000_000L, 0, category, 5);
        running("PERCENT", "40", null, productTarget(laptop));

        // Lọc khoảng 0-15tr phải tìm thấy laptop (12tr <= 15tr)
        String filtered = html("/products?q=" + laptop.getName() + "&minPrice=0&maxPrice=15000000");
        assertTrue(filtered.contains(laptop.getName()));
        assertTrue(filtered.contains("12.000.000 ₫"));

        // Sắp xếp giá tăng dần -> laptop (12tr) đứng trước pricierRegular (15tr)
        String sortedAsc = html("/fragments/products/sort?sort=priceAsc");
        int idxLaptop = sortedAsc.indexOf(laptop.getName());
        int idxOther = sortedAsc.indexOf(pricierRegular.getName());
        assertTrue(idxLaptop >= 0 && idxOther >= 0 && idxLaptop < idxOther,
                "Laptop giá hiệu lực 12tr phải đứng trước SP 15tr khi sort priceAsc");
    }
}
