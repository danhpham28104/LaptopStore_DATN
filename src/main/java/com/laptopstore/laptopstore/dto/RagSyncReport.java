package com.laptopstore.laptopstore.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * [DEMO-3A] Báo cáo đồng bộ toàn phần MySQL/H2 -> ChromaDB.
 * success chỉ true khi RAG xác nhận: không lỗi upsert, không thiếu ID, không lệch hash sau đồng bộ.
 */
@Data
public class RagSyncReport {
    private boolean success;
    private String message;
    /** Tổng sản phẩm chưa xóa trong DB */
    private int dbProductCount;
    /** Sản phẩm đủ điều kiện tư vấn (active, chưa xóa, giá > 0) */
    private int eligibleCount;
    /** Sản phẩm bị loại (ẩn/giá 0) — vector của chúng sẽ bị xóa */
    private int excludedCount;
    private int upserted;
    private int unchanged;
    private List<Long> failedIds = new ArrayList<>();
    private List<Long> deletedIds = new ArrayList<>();
    private List<String> invalidVectorIds = new ArrayList<>();
    private int vectorCountBefore;
    private int vectorCountAfter;
    private List<Long> missingAfter = new ArrayList<>();
    private List<Long> hashMismatchAfter = new ArrayList<>();
    private long elapsedMs;

    /** Tóm tắt một dòng để hiển thị cho Admin */
    public String toSummary() {
        return String.format(
                "%s — DB: %d sản phẩm, đủ điều kiện: %d, loại trừ (ẩn/giá 0): %d | cập nhật: %d, không đổi: %d, "
                        + "xóa vector mồ côi: %s, vector rác: %s | vector trước/sau: %d/%d | %d ms",
                message, dbProductCount, eligibleCount, excludedCount, upserted, unchanged,
                deletedIds, invalidVectorIds, vectorCountBefore, vectorCountAfter, elapsedMs);
    }
}
