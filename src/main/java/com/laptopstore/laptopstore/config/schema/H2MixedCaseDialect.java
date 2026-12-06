package com.laptopstore.laptopstore.config.schema;

import org.hibernate.dialect.H2Dialect;
import org.hibernate.engine.jdbc.dialect.spi.DialectResolutionInfo;
import org.hibernate.engine.jdbc.env.spi.IdentifierCaseStrategy;
import org.hibernate.engine.jdbc.env.spi.IdentifierHelper;
import org.hibernate.engine.jdbc.env.spi.IdentifierHelperBuilder;

import java.sql.DatabaseMetaData;
import java.sql.SQLException;

/**
 * [DEMO-4E-B] H2Dialect cho file H2 chạy với {@code DATABASE_TO_UPPER=false} (profile {@code demo-test}).
 *
 * <h3>Nguyên nhân gốc lỗi "file H2 cũ không tự thêm cột unit_cost"</h3>
 * Với {@code DATABASE_TO_UPPER=false}, H2 2.3.232 giữ nguyên chữ thường của tên không trích dẫn
 * (bảng được lưu là {@code orderitem}) nhưng JDBC metadata trả {@code false} cho cả
 * {@code storesUpperCaseIdentifiers / storesLowerCaseIdentifiers / storesMixedCaseIdentifiers}.
 * Hibernate 6.6 khi đó giữ chiến lược mặc định {@link IdentifierCaseStrategy#UPPER} và tra metadata bằng
 * {@code ORDERITEM} → không thấy bảng nào → {@code ddl-auto=update} cố chạy {@code CREATE TABLE} cho
 * <b>mọi</b> bảng (thất bại "already exists", bị bỏ qua) và <b>không bao giờ</b> chạy {@code ALTER TABLE}.
 * Trace của file demo ghi lại đúng 7 lần khởi động như vậy.
 *
 * <p>Dialect này chỉ đổi chiến lược thành MIXED (so khớp đúng chữ hoa/thường) khi metadata không báo kiểu nào,
 * tức đúng trường hợp {@code DATABASE_TO_UPPER=false}. Với cấu hình H2 mặc định (lưu chữ hoa) hành vi không đổi.</p>
 */
public class H2MixedCaseDialect extends H2Dialect {

    public H2MixedCaseDialect() {
        super();
    }

    public H2MixedCaseDialect(DialectResolutionInfo info) {
        super(info);
    }

    @Override
    public IdentifierHelper buildIdentifierHelper(IdentifierHelperBuilder builder, DatabaseMetaData dbMetaData)
            throws SQLException {
        if (dbMetaData != null && reportsNoUnquotedCase(dbMetaData)) {
            builder.applyIdentifierCasing(dbMetaData);
            builder.applyReservedWords(getKeywords());
            builder.setNameQualifierSupport(getNameQualifierSupport());
            builder.setUnquotedCaseStrategy(IdentifierCaseStrategy.MIXED);
            builder.setQuotedCaseStrategy(IdentifierCaseStrategy.MIXED);
            return builder.build();
        }
        return super.buildIdentifierHelper(builder, dbMetaData);
    }

    static boolean reportsNoUnquotedCase(DatabaseMetaData md) throws SQLException {
        return !md.storesUpperCaseIdentifiers()
                && !md.storesLowerCaseIdentifiers()
                && !md.storesMixedCaseIdentifiers();
    }
}
