package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.Repository.*;
import com.laptopstore.laptopstore.entity.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * [DEMO-5C-0, P0-4] Khởi động lại KHÔNG được ghi đè dữ liệu đã có: chạy lại đúng bộ seed lúc khởi động sau khi cửa hàng đã chỉnh sửa.
 * Database H2 riêng để không lẫn dữ liệu với test khác.
 */
@SpringBootTest(properties = {"app.seed.demo=true", "spring.datasource.url=jdbc:h2:mem:seed5c;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
        "spring.datasource.username=sa", "spring.datasource.password=", "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
class Demo5CSeederTest {

    @Autowired @Qualifier("seedDemoData") private CommandLineRunner seeder;
    @Autowired private VoucherRepository vouchers;
    @Autowired private BrandRepository brands;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;

    private void restart() throws Exception { seeder.run(); }

    private List<Map<String, Object>> rows(String table) { return jdbc.queryForList("SELECT * FROM " + table + " ORDER BY id"); }

    private void reset() throws Exception {
        for (String t : List.of("voucher_usage", "voucher", "product_variant", "product")) jdbc.update("DELETE FROM " + t);
        restart();
    }

    @Test
    void s01_database_moi_van_co_du_lieu_mau() throws Exception {
        reset();
        Voucher v = vouchers.findByCode("WELCOME10").orElseThrow();
        assertTrue(v.getActive() && v.getQuantity() == 100);
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM product", Integer.class) > 5);
        assertTrue(users.findByUsername("admin").isPresent());
    }

    @Test
    void s02_voucher_da_sua_hoac_da_tat_khong_bi_ghi_de() throws Exception {
        reset();
        Voucher v = vouchers.findByCode("WELCOME10").orElseThrow();
        v.setActive(false);
        v.setQuantity(7);
        v.setDiscountType("AMOUNT");
        v.setDiscountValue(new BigDecimal("123000"));
        v.setMinOrderValue(new BigDecimal("9000000"));
        v.setStartDate(LocalDateTime.of(2026, 1, 1, 0, 0));
        v.setEndDate(LocalDateTime.of(2026, 2, 1, 0, 0));
        v.setDescription("Cửa hàng đã sửa");
        vouchers.saveAndFlush(v);
        List<Map<String, Object>> before = rows("voucher");
        restart();
        restart();
        assertEquals(before, rows("voucher"));
    }

    @Test
    void s03_luot_da_dung_va_lich_su_khong_bi_hoan_lai() throws Exception {
        reset();
        Long id = vouchers.findByCode("WELCOME10").orElseThrow().getId();
        jdbc.update("UPDATE voucher SET quantity = 0 WHERE id = ?", id); // đã dùng hết
        List<Map<String, Object>> before = rows("voucher"), usage = rows("voucher_usage");
        restart();
        assertEquals(before, rows("voucher"));
        assertEquals(usage, rows("voucher_usage"));
    }

    @Test
    void s04_voucher_da_xoa_khong_song_lai() throws Exception {
        reset();
        Voucher other = new Voucher();
        other.setCode("KHAC");
        other.setDiscountType("AMOUNT");
        other.setDiscountValue(BigDecimal.TEN);
        other.setQuantity(1);
        vouchers.save(other);
        vouchers.delete(vouchers.findByCode("WELCOME10").orElseThrow());
        restart();
        assertTrue(vouchers.findByCode("WELCOME10").isEmpty(), "cửa hàng đã xóa");
        vouchers.deleteAll();
        restart();
        assertEquals(0, vouchers.count(), "kể cả khi đó là voucher cuối cùng");
    }

    @Test
    void s05_hang_san_pham_tai_khoan_da_sua_cung_khong_bi_ghi_de() throws Exception {
        reset();
        Brand dell = brands.findByName("Dell").orElseThrow();
        dell.setActive(false);
        dell.setDescription("Cửa hàng đã sửa");
        brands.saveAndFlush(dell);
        User admin = users.findByUsername("admin").orElseThrow();
        admin.setEnabled(false);
        admin.setFullName("Đã khóa");
        users.saveAndFlush(admin);
        jdbc.update("UPDATE product SET price = 1, stock = 0 WHERE model = 'DELL-INSP14-5430'");
        List<String> tables = List.of("brand", "users", "product", "product_variant", "roles");
        List<List<Map<String, Object>>> before = tables.stream().map(this::rows).toList();
        restart();
        assertEquals(before.toString(), tables.stream().map(this::rows).toList().toString());
        jdbc.update("UPDATE users SET enabled = true WHERE username = 'admin'");
        jdbc.update("UPDATE brand SET active = true WHERE name = 'Dell'");
    }
}
