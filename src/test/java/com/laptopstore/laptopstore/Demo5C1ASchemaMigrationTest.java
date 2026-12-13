package com.laptopstore.laptopstore;

import com.laptopstore.laptopstore.config.schema.DemoH2SchemaMigrator;
import com.laptopstore.laptopstore.config.schema.DemoH2SchemaMigrator.Outcome;
import com.laptopstore.laptopstore.config.schema.H2MixedCaseDialect;
import com.laptopstore.laptopstore.config.schema.SchemaReadinessGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** [DEMO-5C-1A] Nâng cấp file H2 demo lên 5C1A.1 (thêm voucher.visibility + user_voucher) trên file tạm cô lập. */
class Demo5C1ASchemaMigrationTest {

    @TempDir Path tmp;

    private String url() {
        return "jdbc:h2:file:" + tmp.resolve("db/demo").toAbsolutePath() + ";MODE=MySQL;DATABASE_TO_UPPER=false";
    }

    private ConfigurableApplicationContext boot(String ddl, boolean migrate) {
        return new SpringApplicationBuilder(LaptopstoreApplication.class).run(
                "--spring.datasource.url=" + url(), "--spring.datasource.username=sa", "--spring.datasource.password=",
                "--spring.datasource.driver-class-name=org.h2.Driver", "--spring.jpa.hibernate.ddl-auto=" + ddl,
                "--spring.jpa.properties.hibernate.dialect=" + H2MixedCaseDialect.class.getName(),
                "--app.schema.h2-migrations.enabled=" + migrate, "--app.schema.h2-migrations.backup-dir=" + tmp.resolve("backups"),
                "--app.schema.guard.mode=fail", "--app.seed.demo=false", "--demo.admin.enabled=false", "--app.rag.sync-on-startup=false",
                "--app.upload.dir=" + tmp.resolve("uploads"), "--spring.main.banner-mode=off", "--server.port=0");
    }

    private void sql(String... statements) throws SQLException {
        try (Connection c = DriverManager.getConnection(url(), "sa", ""); Statement st = c.createStatement()) {
            for (String s : statements) st.execute(s);
        }
    }

    private static Outcome outcome(ConfigurableApplicationContext ctx) {
        return ctx.getBean(DemoH2SchemaMigrator.class).getLastReport().steps().stream()
                .filter(s -> s.version().equals("5C1A.1")).findFirst().orElseThrow().outcome();
    }

    @Test
    void m01_legacyH2DbWithout5C1AColumns_isBackedUpUpgradedAndRerunIsNoop() throws Exception {
        boot("update", true).close();
        sql(
                "INSERT INTO voucher (code, discount_type, discount_value, quantity, active) VALUES ('LEGACY5C1A', 'AMOUNT', 100000, 10, true)",
                "DROP TABLE user_voucher",
                "ALTER TABLE voucher DROP COLUMN visibility",
                "DELETE FROM demo_schema_history WHERE version = '5C1A.1'"
        );

        // Không bật migration -> SchemaGuard fail-closed
        Exception refused = assertThrows(Exception.class, () -> boot("none", false).close());
        assertTrue(Stream.iterate((Throwable) refused, Objects::nonNull, Throwable::getCause)
                .anyMatch(t -> String.valueOf(t.getMessage()).contains("user_voucher")
                        || String.valueOf(t.getMessage()).contains("voucher.visibility")));

        // Bật migration -> sao lưu + nâng cấp sạch, voucher cũ giữ nguyên
        try (ConfigurableApplicationContext ctx = boot("none", true)) {
            assertEquals(Outcome.APPLIED, outcome(ctx));
            assertTrue(Files.size(ctx.getBean(DemoH2SchemaMigrator.class).getLastReport().backupFile()) > 0);
            assertTrue(ctx.getBean(SchemaReadinessGuard.class).check().ok());
            String vis = ctx.getBean(org.springframework.jdbc.core.JdbcTemplate.class)
                    .queryForObject("SELECT visibility FROM voucher WHERE code = 'LEGACY5C1A'", String.class);
            assertNull(vis, "Voucher cũ giữ visibility=NULL, không tự backfill");
        }

        // Chạy lại lần 2 -> ALREADY_PRESENT, không đổi dữ liệu
        try (ConfigurableApplicationContext ctx = boot("update", true)) {
            assertEquals(Outcome.ALREADY_PRESENT, outcome(ctx));
            assertEquals(1, ctx.getBean(org.springframework.jdbc.core.JdbcTemplate.class)
                    .queryForObject("SELECT COUNT(*) FROM voucher WHERE code = 'LEGACY5C1A'", Integer.class));
        }
    }
}
