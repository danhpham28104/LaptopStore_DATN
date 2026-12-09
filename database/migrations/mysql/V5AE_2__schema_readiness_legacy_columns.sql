-- =============================================================================
-- [DEMO-5A-E] V5AE_2 – Sáu cột cũ mà SchemaReadinessGuard yêu cầu (entity đã ánh xạ từ trước, schema MySQL còn thiếu)
--
--   orders.inventory_reserved        TINYINT(1)    NULL
--   orders.voucher_refunded          TINYINT(1)    NULL
--   otp_verification.order_id        BIGINT        NULL
--   payment.received_amount          DECIMAL(19,2) NULL
--   payment.reconciliation_note      VARCHAR(500)  NULL
--   payment.simulated_demo           TINYINT(1)    NULL
--
-- * Chỉ THÊM cột còn thiếu, cho phép NULL. KHÔNG backfill, KHÔNG xóa/sửa dữ liệu: dòng cũ giữ NULL
--   (entity đọc NULL như false / "chưa có tiền"). Không tạo bảng: thiếu orders/otp_verification/payment → DỪNG.
-- * Cột đã có mà KHÁC kiểu trên (hoặc NOT NULL, hoặc là cột sinh) → DỪNG TRƯỚC MỌI ALTER, không tự đổi kiểu.
--   Cả sáu cột được kiểm tra xong rồi mới thêm cột đầu tiên.
-- * Đã đủ sáu cột đúng kiểu → ALREADY_PRESENT, không đổi gì. Chạy lại bao nhiêu lần cũng vậy.
-- * Không có script hoàn tác: bỏ các cột này làm ứng dụng không khởi động; cần quay lại thì khôi phục bản sao lưu.
-- * Chạy SAU V5AE_1.
--
-- CHẠY BẰNG CÔNG CỤ:  python scripts/db_migrate.py apply V5AE_2 ...   (GD2_Demo/29_DEMO5A_Database_Migration_Guide.md)
-- Công cụ tự sao lưu, TỰ THỬ KHÔI PHỤC bản sao lưu, rồi mới cấp phê duyệt một lần cho script này.
--
-- FAIL-CLOSED: toàn bộ thay đổi nằm trong MỘT thủ tục, gọi bằng MỘT câu CALL. Chốt chặn không đạt → thủ tục thoát trước
-- khi có thay đổi. Gọi trực tiếp bằng `source`, `mysql < file` hay `mysql --force` mà không có phê duyệt: KHÔNG đổi gì
-- (mysql tương tác chạy tiếp sau lỗi, nên chốt chặn không được dựa vào việc "lỗi sẽ dừng script").
-- =============================================================================
SET @ls_status := 'NOT_RUN';
DROP PROCEDURE IF EXISTS ls_migrate_V5AE_2;
DELIMITER $$
CREATE PROCEDURE ls_migrate_V5AE_2()
main: BEGIN
  DECLARE v_added INT DEFAULT 0;
  DECLARE v_bad VARCHAR(200) DEFAULT NULL;
  DECLARE v_msg VARCHAR(64);
  DECLARE EXIT HANDLER FOR SQLEXCEPTION
  BEGIN
    GET DIAGNOSTICS CONDITION 1 @ls_status = MESSAGE_TEXT;
  END;

  -- CHỐT 1: đúng database mà người chạy chủ ý
  IF @target_db IS NULL OR DATABASE() IS NULL OR BINARY @target_db <> BINARY DATABASE() THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__hay_SET_target_db_bang_dung_ten_database_dang_ket_noi__';
  END IF;

  -- CHỐT 2: phê duyệt MỘT LẦN do db_migrate.py ghi sau khi đã sao lưu và thử khôi phục thật. Không có schema
  -- ls_migration_guard (chưa từng chạy công cụ) → câu này lỗi → thủ tục thoát.
  UPDATE ls_migration_guard.approval SET used_at = NOW(6)
   WHERE run_id = @ls_run_id AND script = 'V5AE_2' AND target_db = DATABASE() AND server_uuid = @@server_uuid
     AND used_at IS NULL AND expires_at > NOW(6)
     AND backup_sha256 IS NOT NULL AND restore_verified_at IS NOT NULL;
  IF ROW_COUNT() <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__khong_co_phe_duyet_hop_le__dung_db_migrate_py__';
  END IF;

  -- CHỐT 3: đủ ba bảng chứa cột. Script này không bao giờ tạo bảng.
  IF (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE'
        AND TABLE_NAME IN ('orders', 'otp_verification', 'payment')) <> 3 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__V5AE_2_thieu_bang_orders_otp_verification_payment__';
  END IF;

  -- CHỐT 4: mọi cột ĐÃ CÓ trong sáu cột phải đúng kiểu, cho phép NULL và không phải cột sinh. Kiểm tra hết TRƯỚC khi ALTER.
  --   tinyint(1): MySQL 5.7 và 8.0 đều hiển thị đúng chuỗi này. bigint: 8.0.19+ hiển thị 'bigint', bản cũ 'bigint(20)'.
  SET v_bad = (
    SELECT CONCAT(TABLE_NAME, '__', COLUMN_NAME) FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND (   (TABLE_NAME = 'orders'           AND COLUMN_NAME IN ('inventory_reserved', 'voucher_refunded'))
            OR (TABLE_NAME = 'otp_verification' AND COLUMN_NAME = 'order_id')
            OR (TABLE_NAME = 'payment'          AND COLUMN_NAME IN ('received_amount', 'reconciliation_note', 'simulated_demo')))
       AND NOT (    IS_NULLABLE = 'YES'
                AND EXTRA NOT LIKE '%VIRTUAL GENERATED%' AND EXTRA NOT LIKE '%STORED GENERATED%'
                AND (   (COLUMN_NAME IN ('inventory_reserved', 'voucher_refunded', 'simulated_demo') AND COLUMN_TYPE = 'tinyint(1)')
                     OR (COLUMN_NAME = 'order_id'            AND COLUMN_TYPE IN ('bigint', 'bigint(20)'))
                     OR (COLUMN_NAME = 'received_amount'     AND COLUMN_TYPE = 'decimal(19,2)')
                     OR (COLUMN_NAME = 'reconciliation_note' AND COLUMN_TYPE = 'varchar(500)')))
     ORDER BY TABLE_NAME, COLUMN_NAME LIMIT 1);
  IF v_bad IS NOT NULL THEN
    SET v_msg = LEFT(CONCAT('__STOP__V5AE_2_sai_kieu_', v_bad), 64);
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = v_msg;
  END IF;

  -- Từ đây chỉ THÊM cột còn thiếu. Câu ALTER lỗi giữa chừng → thủ tục thoát, công cụ đọc lại database để phân loại.
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND COLUMN_NAME = 'inventory_reserved') THEN
    ALTER TABLE orders ADD COLUMN inventory_reserved TINYINT(1) NULL;
    SET v_added = v_added + 1;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND COLUMN_NAME = 'voucher_refunded') THEN
    ALTER TABLE orders ADD COLUMN voucher_refunded TINYINT(1) NULL;
    SET v_added = v_added + 1;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'otp_verification' AND COLUMN_NAME = 'order_id') THEN
    ALTER TABLE otp_verification ADD COLUMN order_id BIGINT NULL;
    SET v_added = v_added + 1;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'received_amount') THEN
    ALTER TABLE payment ADD COLUMN received_amount DECIMAL(19,2) NULL;
    SET v_added = v_added + 1;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'reconciliation_note') THEN
    ALTER TABLE payment ADD COLUMN reconciliation_note VARCHAR(500) NULL;
    SET v_added = v_added + 1;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment' AND COLUMN_NAME = 'simulated_demo') THEN
    ALTER TABLE payment ADD COLUMN simulated_demo TINYINT(1) NULL;
    SET v_added = v_added + 1;
  END IF;

  -- Tự hậu kiểm: đủ sáu cột đúng kiểu. Không đạt mà đã thêm cột → __FAILED__ (công cụ báo mã 3 kèm bản sao lưu).
  IF (SELECT COUNT(*) FROM information_schema.COLUMNS
       WHERE TABLE_SCHEMA = DATABASE() AND IS_NULLABLE = 'YES'
         AND (   (TABLE_NAME = 'orders'           AND COLUMN_NAME IN ('inventory_reserved', 'voucher_refunded') AND COLUMN_TYPE = 'tinyint(1)')
              OR (TABLE_NAME = 'otp_verification' AND COLUMN_NAME = 'order_id' AND COLUMN_TYPE IN ('bigint', 'bigint(20)'))
              OR (TABLE_NAME = 'payment'          AND COLUMN_NAME = 'received_amount' AND COLUMN_TYPE = 'decimal(19,2)')
              OR (TABLE_NAME = 'payment'          AND COLUMN_NAME = 'reconciliation_note' AND COLUMN_TYPE = 'varchar(500)')
              OR (TABLE_NAME = 'payment'          AND COLUMN_NAME = 'simulated_demo' AND COLUMN_TYPE = 'tinyint(1)'))) <> 6 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__FAILED__V5AE_2_hau_kiem_sau_cot_khong_dat__';
  END IF;
  SET @ls_status := IF(v_added = 0, 'V5AE_2 ALREADY_PRESENT: khong thay doi', CONCAT('V5AE_2 APPLIED: them cot=', v_added));
END$$
DELIMITER ;
CALL ls_migrate_V5AE_2();
DROP PROCEDURE IF EXISTS ls_migrate_V5AE_2;
SELECT @ls_status AS ls_status;
-- Báo lỗi cho chế độ batch (mã thoát khác 0). Không còn câu lệnh nào phía sau.
SET @ls_end := IF(@ls_status LIKE 'V5AE\_2 %', 'DO 0',
  CONCAT('SELECT * FROM `', IF(@ls_status LIKE '\_\_STOP\_\_%', LEFT(@ls_status, 64), '__FAILED__xem_ls_status_o_tren__'), '`'));
PREPARE ls_s FROM @ls_end;
EXECUTE ls_s;
DEALLOCATE PREPARE ls_s;
