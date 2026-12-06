package com.laptopstore.laptopstore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopstore.laptopstore.Repository.BrandRepository;
import com.laptopstore.laptopstore.Repository.ProductRepository;
import com.laptopstore.laptopstore.entity.Brand;
import com.laptopstore.laptopstore.entity.Product;
import com.laptopstore.laptopstore.support.FakeRagServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * DEMO-3B – Comparison Mode qua Spring Boot: giữ đủ sản phẩm nhiều hãng theo đúng thứ tự,
 * bảng so sánh được ghi đè bằng dữ liệu DB, loại model không tồn tại.
 */
@SpringBootTest
@AutoConfigureMockMvc
class Demo3Group3BTest {

    static final FakeRagServer RAG = FakeRagServer.get();

    @DynamicPropertySource
    static void ragUrl(DynamicPropertyRegistry r) {
        r.add("rag.service.url", RAG::url);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private ProductRepository productRepository;
    @Autowired private BrandRepository brandRepository;

    private String suffix;

    @BeforeEach
    void setUp() {
        RAG.reset();
        suffix = UUID.randomUUID().toString().substring(0, 8);
    }

    private Product product(String brandName, String name, long price, String gpu) {
        Brand b = new Brand();
        b.setName(brandName + "_" + suffix);
        b.setActive(true);
        b = brandRepository.save(b);
        Product p = new Product();
        p.setProductCode("C3B_" + name.replace(' ', '_') + "_" + suffix);
        p.setName(name + " " + suffix);
        p.setModel("M3B-" + name + suffix);
        p.setPrice(BigDecimal.valueOf(price));
        p.setSalePercent(0);
        p.setStock(5);
        p.setActive(true);
        p.setRam("16GB DDR5 5600MHz");
        p.setCpu("CPU " + name);
        p.setGpu(gpu);
        p.setDisplay("15.6\" FHD 144Hz");
        p.setBrand(b);
        return productRepository.save(p);
    }

    @Test
    void multiBrandComparisonKeepsBothProductsAndUsesDbSpecs() throws Exception {
        Product asus = product("ASUS", "ASUS TUF Gaming A15", 26_091_000, "RTX 4060");
        Product dell = product("Dell", "Dell Inspiron 14 5430", 18_040_500, "Intel Iris Xe");

        String item = "{\"id\":%d,\"name\":\"%s\",\"price\":%d,\"url\":\"/product/%d\",\"imageUrl\":\"\",\"reason\":\"r\"}";
        String cmp = "{\"id\":%d,\"name\":\"%s\",\"price\":%d,\"gpu\":\"%s\",\"ram\":\"999GB\",\"url\":\"/product/%d\"}";
        String json = "{\"answer\":\"So sánh\",\"confidenceScore\":0.9,\"citations\":[],\"missingInformation\":[],\"mode\":\"comparison\","
                + "\"recommendedProducts\":[" + String.format(item, asus.getId(), "x", 1, asus.getId()) + ","
                + String.format(item, dell.getId(), "y", 1, dell.getId()) + "],"
                + "\"comparisonProducts\":[" + String.format(cmp, asus.getId(), "x", 1, "GTX 1050", asus.getId()) + ","
                + String.format(cmp, dell.getId(), "y", 1, "RTX 9090", dell.getId()) + ","
                + String.format(cmp, 987654300L, "Bịa", 1, "?", 987654300L) + "]}";
        RAG.chatHandler = body -> new FakeRagServer.Reply(200, json);

        String res = mockMvc.perform(post("/api/ai/chat").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"So sánh ASUS TUF Gaming A15 và Dell Inspiron 14 5430\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode body = objectMapper.readTree(res);

        assertEquals("comparison", body.get("mode").asText());
        JsonNode table = body.get("comparisonProducts");
        assertEquals(2, table.size(), "Sản phẩm không tồn tại bị loại khỏi bảng so sánh");
        assertEquals(asus.getId().longValue(), table.get(0).get("id").asLong());
        assertEquals(dell.getId().longValue(), table.get(1).get("id").asLong());
        assertEquals("RTX 4060", table.get(0).get("gpu").asText());       // ghi đè từ DB
        assertEquals("Intel Iris Xe", table.get(1).get("gpu").asText());
        assertEquals("16GB DDR5 5600MHz", table.get(0).get("ram").asText());
        assertEquals(18_040_500d, table.get(1).get("price").asDouble());
        assertEquals(2, body.get("recommendedProducts").size());
        assertTrue(body.get("missingInformation").toString().contains("không còn kinh doanh"));
    }
}
