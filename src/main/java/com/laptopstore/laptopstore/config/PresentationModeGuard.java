package com.laptopstore.laptopstore.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chốt chặn khởi động bắt buộc cho chế độ trình bày MySQL (hoặc bất kỳ cờ mô phỏng nào bật trên MySQL).
 *
 * <p>Được nối trước {@code EntityManagerFactory} thông qua {@link com.laptopstore.laptopstore.config.schema.SchemaManagementConfig}
 * (chạy trước Hibernate, {@code SchemaReadinessGuard} và {@code DataInitializer}) để bảo đảm mọi cấu hình sai
 * (trỏ vào {@code laptopstore_db}, database ngoài danh sách cho phép, bind không phải loopback hoặc mở webhook tiền thật)
 * đều bị chặn trước bất kỳ thao tác ghi nào.</p>
 */
public class PresentationModeGuard {

    private static final Logger log = LoggerFactory.getLogger(PresentationModeGuard.class);

    public static final String FORBIDDEN_SOURCE_DB = "laptopstore_db";
    public static final String DEFAULT_ALLOWED_DATABASES = "laptopstore_presentation,laptopstore_presentation_test";
    private static final Pattern JDBC_SCHEMA_PATTERN =
            Pattern.compile("^jdbc:(?:mysql|mariadb)://[^/]+/([^?;#\\s]+)", Pattern.CASE_INSENSITIVE);

    private final Environment environment;
    private final DataSource dataSource;

    public PresentationModeGuard(Environment environment, DataSource dataSource) {
        this.environment = environment;
        this.dataSource = dataSource;
    }

    public void runAtStartup() {
        validateEffectiveStartup(dataSource);
    }

    /**
     * Kiểm tra toàn bộ cấu hình hiệu lực (sau khi Spring đã gộp properties, biến môi trường và tham số dòng lệnh)
     * cùng metadata catalog thực tế của kết nối JDBC (chỉ đọc).
     */
    public void validateEffectiveStartup(DataSource dataSource) {
        boolean presentationMysql = environment.getProperty("app.presentation.mysql.enabled", Boolean.class, false);
        boolean demoIsolated = environment.getProperty("app.demo.isolated", Boolean.class, false);
        boolean demoOtp = environment.getProperty("app.demo.otp.enabled", Boolean.class, false);
        boolean demoPayment = environment.getProperty("app.demo.payment.enabled", Boolean.class, false);
        String jdbcUrl = environment.getProperty("spring.datasource.url", "");
        String serverAddress = environment.getProperty("server.address", "");
        String webhookMode = environment.getProperty("payment.sepay.webhook.mode", "disabled");
        boolean realPaymentVerified = environment.getProperty("payment.sepay.real-payment-verified", Boolean.class, false);
        String allowedRaw = environment.getProperty("app.presentation.allowed-databases", DEFAULT_ALLOWED_DATABASES);

        if (!requiresGuard(presentationMysql, demoIsolated, demoOtp, demoPayment, jdbcUrl)) {
            return;
        }

        // Kiểm tra cấu hình hiệu lực từ URL trước khi mở kết nối
        validateConfig(
                presentationMysql, demoIsolated, demoOtp, demoPayment,
                jdbcUrl, null, serverAddress, webhookMode, realPaymentVerified, allowedRaw
        );

        // Đối chiếu thêm catalog thực tế trên kết nối JDBC (chỉ đọc)
        String liveCatalog = null;
        String liveUrl = jdbcUrl;
        if (dataSource != null) {
            try (Connection c = dataSource.getConnection()) {
                liveCatalog = c.getCatalog();
                DatabaseMetaData md = c.getMetaData();
                if (md != null && md.getURL() != null && !md.getURL().isBlank()) {
                    liveUrl = md.getURL();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(
                        "[PresentationGuard] Không thể xác minh database đích trước khi khởi động: " + ex.getMessage(), ex);
            }
        }

        validateConfig(
                presentationMysql, demoIsolated, demoOtp, demoPayment,
                liveUrl, liveCatalog, serverAddress, webhookMode, realPaymentVerified, allowedRaw
        );

        String effectiveSchema = (liveCatalog != null && !liveCatalog.isBlank())
                ? liveCatalog.trim() : extractMySqlSchemaName(liveUrl);
        log.info("[PresentationGuard] OK: MySQL presentation mode validated (schema={}, bind={}, webhookMode={}, demoOtp={}, demoPayment={})",
                effectiveSchema, serverAddress.trim(), webhookMode.trim(), demoOtp, demoPayment);
    }

    public static boolean requiresGuard(boolean presentationMysql,
                                        boolean demoIsolated,
                                        boolean demoOtp,
                                        boolean demoPayment,
                                        String jdbcUrl) {
        if (presentationMysql) {
            return true;
        }
        return isMySqlJdbcUrl(jdbcUrl) && (demoIsolated || demoOtp || demoPayment);
    }

    public static void validateConfig(boolean presentationMysql,
                                      boolean demoIsolated,
                                      boolean demoOtp,
                                      boolean demoPayment,
                                      String jdbcUrl,
                                      String liveCatalog,
                                      String serverAddress,
                                      String webhookMode,
                                      boolean realPaymentVerified,
                                      String allowedDatabasesCsv) {
        if (!requiresGuard(presentationMysql, demoIsolated, demoOtp, demoPayment, jdbcUrl)) {
            return;
        }

        if (!isMySqlJdbcUrl(jdbcUrl)) {
            throw new IllegalStateException(
                    "[PresentationGuard] app.presentation.mysql.enabled=true yêu cầu datasource MySQL hợp lệ (hiện tại='"
                            + sanitizeUrl(jdbcUrl) + "').");
        }

        String normalizedWebhook = webhookMode == null ? "disabled" : webhookMode.trim().toLowerCase(Locale.ROOT);
        if ("sepay".equals(normalizedWebhook) || realPaymentVerified) {
            throw new IllegalStateException(
                    "[PresentationGuard] Không được phép mở webhook tiền thật hoặc real-payment-verified=true trong chế độ trình bày MySQL.");
        }
        if (presentationMysql && !"disabled".equals(normalizedWebhook)) {
            throw new IllegalStateException(
                    "[PresentationGuard] Chế độ trình bày MySQL bắt buộc payment.sepay.webhook.mode=disabled (hiện tại='"
                            + normalizedWebhook + "').");
        }

        if (!LocalOtpGate.isLoopbackBindAddress(serverAddress)) {
            throw new IllegalStateException(
                    "[PresentationGuard] Chế độ trình bày/mô phỏng trên MySQL bắt buộc bind server.address về loopback (127.0.0.1, ::1 hoặc localhost), hiện tại='"
                            + (serverAddress == null ? "" : serverAddress.trim()) + "'.");
        }

        Set<String> allowed = parseAllowedDatabases(allowedDatabasesCsv);
        String urlSchema = extractMySqlSchemaName(jdbcUrl);
        checkSchemaAllowed(urlSchema, allowed, "spring.datasource.url");

        if (liveCatalog != null && !liveCatalog.isBlank()) {
            checkSchemaAllowed(liveCatalog.trim(), allowed, "JDBC catalog");
        }
    }

    private static void checkSchemaAllowed(String schema, Set<String> allowed, String source) {
        if (schema == null || schema.isBlank()) {
            throw new IllegalStateException(
                    "[PresentationGuard] Không xác định được tên schema MySQL từ " + source + ". Chặn khởi động để bảo vệ dữ liệu.");
        }
        String lower = schema.trim().toLowerCase(Locale.ROOT);
        if (FORBIDDEN_SOURCE_DB.equals(lower)) {
            throw new IllegalStateException(
                    "[PresentationGuard] CHẶN KHỞI ĐỘNG: Không được phép chạy chế độ trình bày/mô phỏng trên database nguồn '"
                            + FORBIDDEN_SOURCE_DB + "' (" + source + ").");
        }
        if (!allowed.contains(lower)) {
            throw new IllegalStateException(
                    "[PresentationGuard] CHẶN KHỞI ĐỘNG: Database '" + schema + "' (" + source
                            + ") nằm ngoài danh sách cho phép " + allowed + ".");
        }
    }

    public static boolean isMySqlJdbcUrl(String url) {
        if (url == null) return false;
        String lower = url.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("jdbc:mysql:") || lower.startsWith("jdbc:mariadb:");
    }

    public static String extractMySqlSchemaName(String url) {
        if (url == null) return null;
        Matcher m = JDBC_SCHEMA_PATTERN.matcher(url.trim());
        if (!m.find()) return null;
        String raw = m.group(1);
        return (raw == null || raw.isBlank()) ? null : raw.trim();
    }

    public static Set<String> parseAllowedDatabases(String csv) {
        Set<String> result = new LinkedHashSet<>();
        if (csv != null && !csv.isBlank()) {
            Arrays.stream(csv.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .map(s -> s.toLowerCase(Locale.ROOT))
                    .filter(s -> !FORBIDDEN_SOURCE_DB.equals(s))
                    .forEach(result::add);
        }
        return result;
    }

    private static String sanitizeUrl(String url) {
        if (url == null) return "";
        int q = url.indexOf('?');
        return q >= 0 ? url.substring(0, q) : url;
    }
}
