-- =============================================================================
-- [DEMO-4E-B] V4E_2 – Bảo đảm UNIQUE(orders.order_code) (lớp bảo vệ cuối cùng của DEMO-4E-A)
--
-- * Đã có chỉ mục UNIQUE một cột trên order_code (Hibernate thường tạo tên UK...) → không làm gì.
-- * Đang có mã trùng → DỪNG, không tự sửa dữ liệu (GD2_Demo/18_DEMO4E_Database_Migration_Guide.md, "Xử lý mã trùng").
--
-- CHẠY BẰNG CÔNG CỤ:  python scripts/db_migrate.py apply V4E_2 ...   (GD2_Demo/29_DEMO5A_Database_Migration_Guide.md)
-- Công cụ tự sao lưu, TỰ THỬ KHÔI PHỤC bản sao lưu, rồi mới cấp phê duyệt một lần cho script này.
--
-- FAIL-CLOSED: toàn bộ thay đổi nằm trong MỘT thủ tục, gọi bằng MỘT câu CALL. Chốt chặn không đạt → thủ tục thoát trước
-- khi có thay đổi. Gọi trực tiếp bằng `source`, `mysql < file` hay `mysql --force` mà không có phê duyệt: KHÔNG đổi gì
-- (mysql tương tác chạy tiếp sau lỗi, nên chốt chặn không được dựa vào việc "lỗi sẽ dừng script").
-- =============================================================================
SET @ls_status := 'NOT_RUN';
DROP PROCEDURE IF EXISTS ls_migrate_V4E_2;
DELIMITER $$
CREATE PROCEDURE ls_migrate_V4E_2()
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
   WHERE run_id = @ls_run_id AND script = 'V4E_2' AND target_db = DATABASE() AND server_uuid = @@server_uuid
     AND used_at IS NULL AND expires_at > NOW(6)
     AND backup_sha256 IS NOT NULL AND restore_verified_at IS NOT NULL;
  IF ROW_COUNT() <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__khong_co_phe_duyet_hop_le__dung_db_migrate_py__';
  END IF;

  SELECT COUNT(*) INTO v_uq FROM (
    SELECT INDEX_NAME FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND NON_UNIQUE = 0
    GROUP BY INDEX_NAME HAVING COUNT(*) = 1 AND MAX(COLUMN_NAME) = 'order_code') u;
  IF v_uq > 0 THEN
    SET @ls_status := 'V4E_2 ALREADY_PRESENT: khong thay doi';
    LEAVE main;
  END IF;
  IF EXISTS (SELECT order_code FROM orders WHERE order_code IS NOT NULL GROUP BY order_code HAVING COUNT(*) > 1) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__orders_dang_co_order_code_trung_xem_00_check_schema_4e__';
  END IF;
  ALTER TABLE orders ADD CONSTRAINT uk_orders_order_code UNIQUE (order_code);
  SET @ls_status := 'V4E_2 APPLIED: da them uk_orders_order_code';
END$$
DELIMITER ;
CALL ls_migrate_V4E_2();
DROP PROCEDURE IF EXISTS ls_migrate_V4E_2;
SELECT @ls_status AS ls_status;
-- Báo lỗi cho chế độ batch (mã thoát khác 0). Không còn câu lệnh nào phía sau.
SET @ls_end := IF(@ls_status LIKE 'V4E_2 %', 'DO 0',
  CONCAT('SELECT * FROM `', IF(@ls_status LIKE '\_\_STOP\_\_%', LEFT(@ls_status, 64), '__FAILED__xem_ls_status_o_tren__'), '`'));
PREPARE ls_s FROM @ls_end;
EXECUTE ls_s;
DEALLOCATE PREPARE ls_s;
