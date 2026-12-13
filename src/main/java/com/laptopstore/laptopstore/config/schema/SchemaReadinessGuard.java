package com.laptopstore.laptopstore.config.schema;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.metamodel.mapping.SelectableMapping;
import org.hibernate.persister.collection.AbstractCollectionPersister;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;

/**
 * [DEMO-4E-B] Kiểm tra schema <b>chỉ đọc</b> trước khi ứng dụng nhận request.
 *
 * <p>So sánh mọi bảng/cột mà Hibernate ánh xạ (lấy từ metamodel, không liệt kê tay) với metadata JDBC của database
 * đang kết nối, và kiểm tra ràng buộc {@code UNIQUE(orders.order_code)}. Chỉ dùng {@code DatabaseMetaData}
 * (SELECT trên INFORMATION_SCHEMA) – <b>không bao giờ</b> chạy DDL/DML.</p>
 *
 * <p>Chế độ ({@code app.schema.guard.mode}):</p>
 * <ul>
 *   <li>{@code fail} (mặc định): thiếu bất kỳ mục nào → ném lỗi, ứng dụng không khởi động. Dùng cho MySQL khi
 *       {@code ddl-auto=none}: buộc sao lưu và chạy migration thủ công thay vì để Hibernate tự ALTER.</li>
 *   <li>{@code warn}: chỉ ghi log.</li>
 *   <li>{@code off}: bỏ qua.</li>
 * </ul>
 */
public class SchemaReadinessGuard {

    private static final Logger log = LoggerFactory.getLogger(SchemaReadinessGuard.class);

    public enum Mode { FAIL, WARN, OFF;
        public static Mode parse(String raw) {
            if (raw == null || raw.isBlank()) return FAIL;
            return Mode.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        }
    }

    public record Result(String databaseProduct, int tablesChecked, int columnsChecked,
                         List<String> missingTables, List<String> missingColumns, boolean orderCodeUnique,
                         boolean idempotencyKeyUnique, boolean promotionUsageUnique, boolean paymentTransactionUnique,
                         boolean userVoucherUnique) {
        /** Tương thích DEMO-4E: chỉ kiểm tra UNIQUE mã đơn. */
        public Result(String databaseProduct, int tablesChecked, int columnsChecked,
                      List<String> missingTables, List<String> missingColumns, boolean orderCodeUnique) {
            this(databaseProduct, tablesChecked, columnsChecked, missingTables, missingColumns, orderCodeUnique, true, true, true, true);
        }

        /** Tương thích DEMO-5A-E. */
        public Result(String databaseProduct, int tablesChecked, int columnsChecked,
                      List<String> missingTables, List<String> missingColumns, boolean orderCodeUnique,
                      boolean idempotencyKeyUnique, boolean promotionUsageUnique, boolean paymentTransactionUnique) {
            this(databaseProduct, tablesChecked, columnsChecked, missingTables, missingColumns, orderCodeUnique,
                    idempotencyKeyUnique, promotionUsageUnique, paymentTransactionUnique, true);
        }

        public boolean ok() {
            return missingTables.isEmpty() && missingColumns.isEmpty() && orderCodeUnique && idempotencyKeyUnique
                    && promotionUsageUnique && paymentTransactionUnique && userVoucherUnique;
        }

        public String describeProblems() {
            List<String> parts = new ArrayList<>();
            if (!missingTables.isEmpty()) parts.add("thiếu bảng " + missingTables);
            if (!missingColumns.isEmpty()) parts.add("thiếu cột " + missingColumns);
            if (!orderCodeUnique) parts.add("thiếu UNIQUE(orders.order_code)");
            if (!idempotencyKeyUnique) parts.add("thiếu UNIQUE(checkout_idempotency.user_id, idem_key)");
            if (!promotionUsageUnique) parts.add("thiếu UNIQUE(promotion_usage.campaign_id, order_id)");
            if (!paymentTransactionUnique) parts.add("thiếu UNIQUE(payment_transaction.transaction_id)");
            if (!userVoucherUnique) parts.add("thiếu UNIQUE(user_voucher.user_id, voucher_id)");
            return String.join("; ", parts);
        }
    }

    static final String IDEMPOTENCY_TABLE = "checkout_idempotency";
    static final List<String> IDEMPOTENCY_UNIQUE_COLUMNS = List.of("user_id", "idem_key");

    private final DataSource dataSource;
    private final EntityManagerFactory entityManagerFactory;

    public SchemaReadinessGuard(DataSource dataSource, EntityManagerFactory entityManagerFactory) {
        this.dataSource = dataSource;
        this.entityManagerFactory = entityManagerFactory;
    }

    /** Chạy kiểm tra và áp dụng chế độ. Trả về kết quả (null nếu mode=OFF). */
    public Result enforce(Mode mode) {
        if (mode == Mode.OFF) {
            log.warn("[SchemaGuard] Đã tắt (app.schema.guard.mode=off) – không kiểm tra schema");
            return null;
        }
        Result r = check();
        if (r.ok()) {
            log.info("[SchemaGuard] OK ({}): {} bảng, {} cột khớp entity; UNIQUE(orders.order_code) có mặt",
                    r.databaseProduct(), r.tablesChecked(), r.columnsChecked());
            return r;
        }
        String msg = "[SchemaGuard] Schema " + r.databaseProduct() + " chưa sẵn sàng: " + r.describeProblems()
                + ". KHÔNG tự sửa database. Sao lưu rồi chạy migration theo "
                + "GD2_Demo/18_DEMO4E_Database_Migration_Guide.md và 23_DEMO4F_Database_Migration_Guide.md, 29_DEMO5A_Database_Migration_Guide.md, 38_DEMO5AE_Database_Migration_Guide.md (hoặc đặt app.schema.guard.mode=warn nếu chấp nhận rủi ro).";
        if (mode == Mode.FAIL) {
            throw new IllegalStateException(msg);
        }
        log.error(msg);
        return r;
    }

    /** Lấy danh sách bảng/cột bắt buộc từ metamodel Hibernate: tên bảng (chữ thường) → các cột (chữ thường). */
    public Map<String, Set<String>> requiredColumns() {
        SessionFactoryImplementor sf = entityManagerFactory.unwrap(SessionFactoryImplementor.class);
        Map<String, Set<String>> required = new TreeMap<>();
        sf.getMappingMetamodel().forEachEntityDescriptor(persister -> {
            persister.getIdentifierMapping().forEachSelectable((i, s) -> add(required, s));
            persister.forEachSelectable((i, s) -> add(required, s));
        });
        sf.getMappingMetamodel().forEachCollectionDescriptor(cp -> {
            if (cp instanceof AbstractCollectionPersister acp && !acp.isOneToMany()) {
                String table = normalize(acp.getTableName());
                Set<String> cols = required.computeIfAbsent(table, k -> new TreeSet<>());
                addAll(cols, acp.getKeyColumnNames());
                addAll(cols, acp.getElementColumnNames());
                if (acp.hasIndex()) addAll(cols, acp.getIndexColumnNames());
            }
        });
        return required;
    }

    public Result check() {
        Map<String, Set<String>> required = requiredColumns();
        try (Connection c = dataSource.getConnection()) {
            DatabaseMetaData md = c.getMetaData();
            String product = md.getDatabaseProductName();
            Map<String, String> actualTableNames = new HashMap<>();   // lower → tên thật
            try (ResultSet rs = md.getTables(c.getCatalog(), c.getSchema(), "%", new String[]{"TABLE", "BASE TABLE"})) {
                while (rs.next()) {
                    String n = rs.getString("TABLE_NAME");
                    actualTableNames.put(n.toLowerCase(Locale.ROOT), n);
                }
            }
            List<String> missingTables = new ArrayList<>();
            List<String> missingColumns = new ArrayList<>();
            int columns = 0;
            for (Map.Entry<String, Set<String>> e : required.entrySet()) {
                String actual = actualTableNames.get(e.getKey());
                if (actual == null) {
                    missingTables.add(e.getKey());
                    continue;
                }
                Set<String> present = new HashSet<>();
                try (ResultSet rs = md.getColumns(c.getCatalog(), c.getSchema(), actual, "%")) {
                    while (rs.next()) present.add(rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
                }
                for (String col : e.getValue()) {
                    columns++;
                    if (!present.contains(col)) missingColumns.add(e.getKey() + "." + col);
                }
            }
            boolean unique = false;
            String ordersTable = actualTableNames.get("orders");
            if (ordersTable != null) {
                unique = DemoH2SchemaMigrator.hasSingleColumnUniqueIndex(c, ordersTable, "order_code");
            }
            // [DEMO-4F-B] Chống trùng Mua ngay dựa hoàn toàn vào ràng buộc này. Thiếu bảng đã báo ở missingTables.
            boolean idemUnique = true;
            String idemTable = actualTableNames.get(IDEMPOTENCY_TABLE);
            if (idemTable != null) {
                idemUnique = DemoH2SchemaMigrator.hasUniqueIndexOn(c, idemTable, IDEMPOTENCY_UNIQUE_COLUMNS);
            }
            // [DEMO-5A] Bảo đảm cuối cùng: một đơn không bao giờ bị ghi hai lượt cho cùng chương trình
            String usageTable = actualTableNames.get("promotion_usage");
            boolean promoUnique = usageTable == null
                    || DemoH2SchemaMigrator.hasUniqueIndexOn(c, usageTable, DemoH2SchemaMigrator.PROMOTION_USAGE_UNIQUE);
            // [DEMO-5A-E] Một giao dịch ngân hàng chỉ được tính tiền một lần
            String txnTable = actualTableNames.get("payment_transaction");
            boolean txnUnique = txnTable == null || DemoH2SchemaMigrator.hasSingleColumnUniqueIndex(c, txnTable, "transaction_id");
            // [DEMO-5C-1A] Mỗi user chỉ sở hữu tối đa một dòng cho mỗi voucher
            String uvTable = actualTableNames.get("user_voucher");
            boolean uvUnique = uvTable == null
                    || DemoH2SchemaMigrator.hasUniqueIndexOn(c, uvTable, DemoH2SchemaMigrator.USER_VOUCHER_UNIQUE);
            return new Result(product, required.size(), columns, missingTables, missingColumns, unique, idemUnique, promoUnique, txnUnique, uvUnique);
        } catch (SQLException ex) {
            throw new IllegalStateException("[SchemaGuard] Không đọc được metadata database: " + ex.getMessage(), ex);
        }
    }

    private static void add(Map<String, Set<String>> required, SelectableMapping s) {
        if (s.isFormula()) return;
        String table = normalize(s.getContainingTableExpression());
        required.computeIfAbsent(table, k -> new TreeSet<>()).add(normalize(s.getSelectionExpression()));
    }

    private static void addAll(Set<String> target, String[] names) {
        if (names == null) return;
        for (String n : names) if (n != null) target.add(normalize(n));
    }

    /** Bỏ dấu trích dẫn và tiền tố schema/catalog, đưa về chữ thường để so khớp không phân biệt hoa/thường. */
    static String normalize(String identifier) {
        String s = identifier.trim();
        int dot = s.lastIndexOf('.');
        if (dot >= 0) s = s.substring(dot + 1);
        s = s.replace("`", "").replace("\"", "");
        return s.toLowerCase(Locale.ROOT);
    }
}
