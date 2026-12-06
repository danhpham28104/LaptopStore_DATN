package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.Service.FileUploadService;
import com.laptopstore.laptopstore.Service.UserService;
import com.laptopstore.laptopstore.entity.*;
import com.laptopstore.laptopstore.enums.OrderStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Bộ kiểm thử tích hợp trên H2 In-Memory xác minh toàn bộ các hạng mục sửa lỗi của GD2 DEMO-1.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "app.upload.dir=target/test-uploads"
})
@Transactional
class Demo1StabilizationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private FileUploadService fileUploadService;
    @Autowired private UserService userService;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private BrandRepository brandRepository;
    @Autowired private ProductRepository productRepository;
    @Autowired private ProductVariantRepository variantRepository;
    @Autowired private CartRepository cartRepository;
    @Autowired private CartItemRepository cartItemRepository;
    @Autowired private AddressRepository addressRepository;
    @Autowired private OrderRepository orderRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private Role roleAdmin;
    private Role roleUser;
    private User userA;
    private User userB;
    private Brand brandAsus;
    private Product productA;
    private ProductVariant variantA;

    @BeforeEach
    void setUp() {
        roleAdmin = roleRepository.findByName("ROLE_ADMIN")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_ADMIN")));
        roleUser = roleRepository.findByName("ROLE_USER")
                .orElseGet(() -> roleRepository.save(new Role(null, "ROLE_USER")));

        userA = createUser("demo1_user_a", "a@test.local", roleUser);
        userB = createUser("demo1_user_b", "b@test.local", roleUser);

        brandAsus = new Brand();
        brandAsus.setName("ASUS_DEMO1");
        brandAsus.setLogo("asus.png");
        brandAsus.setActive(true);
        brandAsus = brandRepository.save(brandAsus);

        productA = new Product();
        productA.setProductCode("DEMO1-ASUS-01");
        productA.setName("ASUS ROG Strix Demo1");
        productA.setModel("G614-DEMO1");
        productA.setPrice(new BigDecimal("30000000"));
        productA.setImportPrice(new BigDecimal("22000000"));
        productA.setStock(10);
        productA.setReservedStock(2);
        productA.setSalePercent(10);
        productA.setBrand(brandAsus);
        productA.setActive(true);
        productA = productRepository.save(productA);

        variantA = new ProductVariant(productA, "Black", "1TB SSD", 10);
        variantA.setImportPrice(new BigDecimal("22000000"));
        variantA.setReservedStock(2);
        variantA = variantRepository.save(variantA);
        productA.getVariants().add(variantA);
    }

    private User createUser(String username, String email, Role role) {
        User u = new User();
        u.setUsername(username);
        u.setEmail(email);
        u.setFullName("Test " + username);
        u.setPhone("0901234567");
        u.setPassword(passwordEncoder.encode("secret123"));
        u.setEnabled(true);
        u.setRoles(Set.of(role));
        return userRepository.save(u);
    }

    // ─── NHÓM 1A: BẢO MẬT & BẢO VỆ DỮ LIỆU ─────────────────────────────────────

    @Test
    void unauthenticatedCartItemsApiIsBlocked() throws Exception {
        mockMvc.perform(post("/api/cart-items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quantity\":1,\"unitPriceAtAdd\":1}"))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    void brandMutationApiRequiresAdminOrWarehouse() throws Exception {
        // GET công khai vẫn hoạt động
        mockMvc.perform(get("/api/brand"))
                .andExpect(status().isOk());

        // User thường không được POST/DELETE
        mockMvc.perform(post("/api/brand")
                        .with(user("demo1_user_a").roles("USER"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"HACKED\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void unsignedVnpayAndMomoWebhooksAreRejected() throws Exception {
        mockMvc.perform(post("/payment/webhook/vnpay")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"vnp_TxnRef\":\"DH001\",\"vnp_ResponseCode\":\"00\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/payment/webhook/momo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderInfo\":\"DH001\",\"resultCode\":0,\"amount\":1000}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void paymentCheckBlocksOtherUsersOrder() throws Exception {
        Order orderOfA = new Order();
        orderOfA.setOrderCode("DH-DEMO1-001");
        orderOfA.setUser(userA);
        orderOfA.setTotalAmount(new BigDecimal("27000000"));
        orderOfA.setOrderStatus(OrderStatus.CHO_THANH_TOAN);
        orderOfA = orderRepository.save(orderOfA);

        // Chưa đăng nhập -> bị chuyển hướng login
        mockMvc.perform(get("/payment/check").param("orderId", orderOfA.getId().toString()))
                .andExpect(status().is3xxRedirection());

        // User B không được kiểm tra đơn của User A
        mockMvc.perform(get("/payment/check")
                        .with(user(userB.getUsername()).roles("USER"))
                        .param("orderId", orderOfA.getId().toString()))
                .andExpect(status().isForbidden());
    }

    @Test
    void productJsonDoesNotExposeImportPriceOrReservedStock() throws Exception {
        String json = objectMapper.writeValueAsString(productA);
        assertFalse(json.contains("importPrice"), "importPrice không được lộ trong JSON công khai");
        assertFalse(json.contains("reservedStock"), "reservedStock không được lộ trong JSON công khai");
        assertFalse(json.contains("22000000"), "Giá vốn không được xuất hiện trong JSON công khai");
    }

    @Test
    void cartIdorBlockedForUpdateAndRemove() throws Exception {
        Cart cartA = new Cart();
        cartA.setUser(userA);
        cartA = cartRepository.save(cartA);

        CartItem itemA = new CartItem();
        itemA.setCart(cartA);
        itemA.setProduct(productA);
        itemA.setVariant(variantA);
        itemA.setQuantity(2);
        itemA.setUnitPriceAtAdd(productA.getFinalPrice());
        itemA.recalc();
        itemA = cartItemRepository.save(itemA);

        // User B cố tăng số lượng giỏ hàng của User A
        mockMvc.perform(post("/cart/update")
                        .with(user(userB.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("itemId", itemA.getId().toString())
                        .param("action", "increase"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("error"));

        assertEquals(2, cartItemRepository.findById(itemA.getId()).orElseThrow().getQuantity());

        // User B cố xóa sản phẩm trong giỏ của User A
        mockMvc.perform(post("/cart/remove")
                        .with(user(userB.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("itemId", itemA.getId().toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("error"));

        assertTrue(cartItemRepository.findById(itemA.getId()).isPresent());
    }

    @Test
    void checkoutIdorBlocksUsingAnotherUsersAddress() throws Exception {
        Address addrA = new Address();
        addrA.setUser(userA);
        addrA.setFullName("User A");
        addrA.setPhone("0901111111");
        addrA.setAddressLine("123 Nguyen Trai");
        addrA.setWard("P1");
        addrA.setDistrict("Q1");
        addrA.setCity("HCM");
        addrA = addressRepository.save(addrA);

        long beforeCount = orderRepository.count();

        mockMvc.perform(post("/checkout/place")
                        .with(user(userB.getUsername()).roles("USER"))
                        .with(csrf())
                        .param("addressId", addrA.getId().toString())
                        .param("paymentMethod", "COD")
                        .param("productId", productA.getId().toString())
                        .param("variantId", variantA.getId().toString())
                        .param("quantity", "1"))
                .andExpect(status().isBadRequest());

        assertEquals(beforeCount, orderRepository.count());
    }

    @Test
    void cannotDeleteLastAdminAccount() {
        // Xóa hết admin cũ (nếu có) và chỉ giữ đúng 1 admin duy nhất trong transaction test này
        List<User> existingAdmins = userRepository.findAll().stream()
                .filter(u -> u.getRoles().stream().anyMatch(r -> "ROLE_ADMIN".equalsIgnoreCase(r.getName())))
                .toList();
        for (User a : existingAdmins) {
            userRepository.delete(a);
        }
        userRepository.flush();

        User onlyAdmin = createUser("only_admin_demo1", "onlyadmin@test.local", roleAdmin);
        userRepository.flush();

        RuntimeException ex = assertThrows(RuntimeException.class, () -> userService.deleteUser(onlyAdmin.getId()));
        assertTrue(ex.getMessage().contains("ADMIN"));
        assertTrue(userRepository.findById(onlyAdmin.getId()).isPresent());
    }

    // ─── NHÓM 1B: SẢN PHẨM, BIẾN THỂ & UPLOAD ẢNH AN TOÀN ──────────────────────

    @Test
    void fileUploadBlocksInvalidExtensionAndPathTraversal() throws Exception {
        MockMultipartFile evilExe = new MockMultipartFile(
                "file", "../../evil.exe", "application/octet-stream", "MZ".getBytes());
        assertThrows(IllegalArgumentException.class, () -> fileUploadService.saveProductImage(evilExe));

        MockMultipartFile evilHtml = new MockMultipartFile(
                "file", "xss.html", "text/html", "<script>alert(1)</script>".getBytes());
        assertThrows(IllegalArgumentException.class, () -> fileUploadService.saveBrandLogo(evilHtml));

        MockMultipartFile validPng = new MockMultipartFile(
                "file", "../folder/laptop test.png", "image/png", new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        String savedProductUrl = fileUploadService.saveProductImage(validPng);
        assertNotNull(savedProductUrl);
        assertTrue(savedProductUrl.startsWith("/images/products/"));
        assertFalse(savedProductUrl.contains(".."));

        String savedBrandLogo = fileUploadService.saveBrandLogo(validPng);
        assertNotNull(savedBrandLogo);
        assertFalse(savedBrandLogo.contains("/"));
        assertTrue(savedBrandLogo.endsWith(".png"));
    }

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void adminProductRejectsNegativePriceAndInvalidSalePercent() throws Exception {
        mockMvc.perform(post("/admin/products/add")
                        .with(csrf())
                        .param("productCode", "NEG-01")
                        .param("name", "Invalid Laptop")
                        .param("modelName", "M1")
                        .param("price", "-500000")
                        .param("stock", "5")
                        .param("brandId", brandAsus.getId().toString())
                        .param("salePercent", "10"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMessage"));

        mockMvc.perform(post("/admin/products/add")
                        .with(csrf())
                        .param("productCode", "SALE-99")
                        .param("name", "Over Sale Laptop")
                        .param("modelName", "M2")
                        .param("price", "10000000")
                        .param("stock", "5")
                        .param("brandId", brandAsus.getId().toString())
                        .param("salePercent", "95"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMessage"));
    }

    // ─── NHÓM 1C: THƯƠNG HIỆU, KHO & ADMIN UI ───────────────────────────────────

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void adminBrandPreservesLogoOnEditWithoutFileAndBlocksDeleteWhenInUse() throws Exception {
        // Sửa brand mà KHÔNG gửi file logo mới -> giữ nguyên logo "asus.png"
        mockMvc.perform(multipart("/admin/brands/edit/" + brandAsus.getId())
                        .with(csrf())
                        .param("name", "ASUS_DEMO1_UPDATED")
                        .param("description", "Updated desc")
                        .param("active", "true"))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/brands?success=updated"));

        Brand reloaded = brandRepository.findById(brandAsus.getId()).orElseThrow();
        assertEquals("asus.png", reloaded.getLogo(), "Logo cũ phải được giữ nguyên khi không upload logo mới");

        // Xóa brand đang có sản phẩm liên kết -> redirect error=in_use thay vì 500
        mockMvc.perform(post("/admin/brands/delete/" + brandAsus.getId())
                        .with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/admin/brands?error=in_use"));
    }

    @Test
    @WithMockUser(username = "warehouse", roles = {"WAREHOUSE"})
    void adminStockBlocksNegativeResultingStockAndServesVariantsJson() throws Exception {
        // API lấy biến thể theo sản phẩm cho modal nhập kho
        mockMvc.perform(get("/admin/stock/variants/" + productA.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(variantA.getId()))
                .andExpect(jsonPath("$[0].color").value("Black"));

        // Chặn điều chỉnh gây tồn âm
        mockMvc.perform(post("/admin/stock/import")
                        .with(csrf())
                        .param("productId", productA.getId().toString())
                        .param("variantId", variantA.getId().toString())
                        .param("type", "ADJUSTMENT")
                        .param("quantity", "-999"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attributeExists("errorMessage"));

        assertEquals(10, variantRepository.findById(variantA.getId()).orElseThrow().getStock());
    }

    @Test
    void multiRoleAdminAndSaleStaysOnAdminDashboard() throws Exception {
        mockMvc.perform(get("/admin")
                        .with(user("superadmin").roles("ADMIN", "SALE")))
                .andExpect(status().isOk())
                .andExpect(view().name("admin/dashboard"));
    }

    // ─── NHÓM 1D & RENDER TOÀN BỘ TEMPLATE ĐÃ SỬA ──────────────────────────────

    @Test
    @WithMockUser(username = "admin", roles = {"ADMIN"})
    void fixedAdminAndStorefrontTemplatesRenderCleanlyWithoutErrors() throws Exception {
        mockMvc.perform(get("/home"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/compare").param("ids", productA.getId().toString()))
                .andExpect(status().isOk())
                .andExpect(model().attributeExists("products", "ratings", "reviewCounts"));

        mockMvc.perform(get("/admin/products"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-product-id=")))
                .andExpect(content().string(not(containsString("[[${p.id}]]"))));

        mockMvc.perform(get("/admin/brands"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("enctype=\"multipart/form-data\"")));

        mockMvc.perform(get("/admin/stock"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("id=\"variantSelect\"")))
                .andExpect(content().string(containsString("function onProductSelectChange")));

        mockMvc.perform(get("/admin/users"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("return confirm([["))));

        mockMvc.perform(get("/admin/orders"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/admin/vouchers"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/admin/reviews"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/admin/analytics/overview"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/admin/analytics/inventory"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/admin/analytics/vouchers"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/admin/analytics/products"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("≥ 10")))
                .andExpect(content().string(not(containsString("$\\ge 10$"))));

        mockMvc.perform(get("/admin/customers/rfm"))
                .andExpect(status().isOk())
                .andExpect(content().string(not(containsString("col-lg-2.4"))));

        mockMvc.perform(get("/cart").with(user(userA.getUsername()).roles("USER")))
                .andExpect(status().isOk());
    }
}
