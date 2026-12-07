-- =============================================================================
-- [DEMO-5A-E] V5AE_1 – Bảng payment_transaction (sổ giao dịch tiền vào) + UNIQUE(transaction_id)
--
-- * Chỉ TẠO bảng mới. Đã có đủ UNIQUE → không làm gì. Thiếu UNIQUE mà có mã trùng → DỪNG, không tự sửa dữ liệu.
-- * KHÔNG backfill: đơn cũ không có dòng nào ở đây (bằng chứng cũ vẫn ở payment.received_amount / reconciliation_note).
-- * Không có khóa ngoại tới orders. transaction_id so sánh nhị phân: hai mã chỉ khác hoa/thường là hai giao dịch.
-- * Hướng dẫn: GD2_Demo/38_DEMO5AE_Database_Migration_Guide.md. Chạy SAU V5A_2.
--
-- CHẠY BẰNG CÔNG CỤ:  python scripts/db_migrate.py apply V5AE_1 ...   (GD2_Demo/29_DEMO5A_Database_Migration_Guide.md)
-- Công cụ tự sao lưu, TỰ THỬ KHÔI PHỤC bản sao lưu, rồi mới cấp phê duyệt một lần cho script này.
--
-- FAIL-CLOSED: toàn bộ thay đổi nằm trong MỘT thủ tục, gọi bằng MỘT câu CALL. Chốt chặn không đạt → thủ tục thoát trước
-- khi có thay đổi. Gọi trực tiếp bằng `source`, `mysql < file` hay `mysql --force` mà không có phê duyệt: KHÔNG đổi gì
-- (mysql tương tác chạy tiếp sau lỗi, nên chốt chặn không được dựa vào việc "lỗi sẽ dừng script").
-- =============================================================================
SET @ls_status := 'NOT_RUN';
DROP PROCEDURE IF EXISTS ls_migrate_V5AE_1;
DELIMITER $$
CREATE PROCEDURE ls_migrate_V5AE_1()
main: BEGIN
  DECLARE v_uq INT DEFAULT 0;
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
   WHERE run_id = @ls_run_id AND script = 'V5AE_1' AND target_db = DATABASE() AND server_uuid = @@server_uuid
     AND used_at IS NULL AND expires_at > NOW(6)
     AND backup_sha256 IS NOT NULL AND restore_verified_at IS NOT NULL;
  IF ROW_COUNT() <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__khong_co_phe_duyet_hop_le__dung_db_migrate_py__';
  END IF;

  IF (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment_transaction') = 0 THEN
    CREATE TABLE payment_transaction (
      id                  BIGINT        NOT NULL AUTO_INCREMENT,
      transaction_id      VARCHAR(100)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
      source              VARCHAR(20)   NOT NULL,
      amount              DECIMAL(19,2) NOT NULL,
      order_code_received VARCHAR(255)  NULL,
      order_id            BIGINT        NULL,
      outcome             VARCHAR(30)   NOT NULL,
      order_status        VARCHAR(30)   NULL,
      received_total      DECIMAL(19,2) NULL,
      received_at         DATETIME(6)   NOT NULL,
      PRIMARY KEY (id),
      CONSTRAINT uk_payment_transaction_txn UNIQUE (transaction_id),
      KEY idx_payment_transaction_order (order_id)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
    SET @ls_status := 'V5AE_1 APPLIED: da tao bang payment_transaction';
    LEAVE main;
  END IF;
  SELECT COUNT(*) INTO v_uq FROM (
    SELECT INDEX_NAME FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment_transaction' AND NON_UNIQUE = 0
    GROUP BY INDEX_NAME HAVING COUNT(*) = 1 AND SUM(COLUMN_NAME = 'transaction_id') = 1) u;
  IF v_uq > 0 THEN
    SET @ls_status := 'V5AE_1 ALREADY_PRESENT: khong thay doi';
    LEAVE main;
  END IF;
  IF EXISTS (SELECT transaction_id FROM payment_transaction GROUP BY transaction_id HAVING COUNT(*) > 1) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__payment_transaction_co_ma_trung_xem_tai_lieu_38__';
  END IF;
  ALTER TABLE payment_transaction ADD CONSTRAINT uk_payment_transaction_txn UNIQUE (transaction_id);
  SET @ls_status := 'V5AE_1 APPLIED: da them uk_payment_transaction_txn';
END$$
DELIMITER ;
CALL ls_migrate_V5AE_1();
DROP PROCEDURE IF EXISTS ls_migrate_V5AE_1;
SELECT @ls_status AS ls_status;
-- Báo lỗi cho chế độ batch (mã thoát khác 0). Không còn câu lệnh nào phía sau.
SET @ls_end := IF(@ls_status LIKE 'V5AE_1 %', 'DO 0',
  CONCAT('SELECT * FROM `', IF(@ls_status LIKE '\_\_STOP\_\_%', LEFT(@ls_status, 64), '__FAILED__xem_ls_status_o_tren__'), '`'));
PREPARE ls_s FROM @ls_end;
EXECUTE ls_s;
DEALLOCATE PREPARE ls_s;
