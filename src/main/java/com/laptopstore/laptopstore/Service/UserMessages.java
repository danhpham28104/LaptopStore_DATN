package com.laptopstore.laptopstore.Service;

import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

import java.sql.SQLException;

/** [DEMO-5A hardening, R8/R9] Thông báo lỗi cho người dùng: không bao giờ lộ câu SQL, luôn nói rõ thao tác CHƯA được thực hiện. */
public final class UserMessages {

    public static final String BUSY = "Hệ thống đang bận xử lý dữ liệu này nên thao tác CHƯA được thực hiện. Vui lòng tải lại trang và thử lại.";

    private UserMessages() {}

    /** Thông báo của lỗi nghiệp vụ giữ nguyên; lỗi database/giao dịch (đã rollback) đổi thành câu dễ hiểu. */
    public static String of(Exception e) {
        if (e instanceof DataAccessException || e instanceof TransactionException || e instanceof jakarta.persistence.PersistenceException) {
            return BUSY;
        }
        return e.getMessage() != null ? e.getMessage() : "Đã xảy ra lỗi. Vui lòng thử lại.";
    }

    /**
     * Lỗi tranh chấp mà thử lại NGAY có ích (deadlock, dữ liệu vừa đổi). Hết giờ chờ khóa (MySQL 1205, H2 50200) thì không: ai đó đang
     * giữ khóa lâu, thử lại chỉ bắt khách chờ thêm một vòng nữa.
     */
    static boolean isRetryable(ConcurrencyFailureException e) {
        for (Throwable t = e; t != null && t.getCause() != t; t = t.getCause()) {
            if (t instanceof SQLException sql && (sql.getErrorCode() == 1205 || sql.getErrorCode() == 50200)) return false;
        }
        return true;
    }
}
