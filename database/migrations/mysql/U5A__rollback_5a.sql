-- =============================================================================
-- [DEMO-5A] U5A – HOÀN TÁC V5A_1 + V5A_2 (KHÔNG khuyến nghị – ưu tiên KHÔI PHỤC BẢN SAO LƯU)
--
-- RỦI RO: XÓA toàn bộ chương trình khuyến mãi, sổ lượt dùng và căn cứ đơn giá. orderitem.price, orders, payment KHÔNG đổi.
-- Sau đó chỉ chạy được mã nguồn trước DEMO-5A (ví dụ 513baf6).
--
-- CHẠY BẰNG CÔNG CỤ:  python scripts/db_migrate.py rollback U5A ...   (GD2_Demo/29_DEMO5A_Database_Migration_Guide.md)
-- Công cụ tự sao lưu, TỰ THỬ KHÔI PHỤC bản sao lưu, rồi mới cấp phê duyệt một lần cho script này.
--
-- FAIL-CLOSED: toàn bộ thay đổi nằm trong MỘT thủ tục, gọi bằng MỘT câu CALL. Chốt chặn không đạt → thủ tục thoát trước
-- khi có thay đổi. Gọi trực tiếp bằng `source`, `mysql < file` hay `mysql --force` mà không có phê duyệt: KHÔNG đổi gì
-- (mysql tương tác chạy tiếp sau lỗi, nên chốt chặn không được dựa vào việc "lỗi sẽ dừng script").
-- =============================================================================
SET @ls_status := 'NOT_RUN';
DROP PROCEDURE IF EXISTS ls_migrate_U5A;
DELIMITER $$
CREATE PROCEDURE ls_migrate_U5A()
main: BEGIN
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
   WHERE run_id = @ls_run_id AND script = 'U5A' AND target_db = DATABASE() AND server_uuid = @@server_uuid
     AND used_at IS NULL AND expires_at > NOW(6)
     AND backup_sha256 IS NOT NULL AND restore_verified_at IS NOT NULL
     AND accept_data_loss = 1;
  IF ROW_COUNT() <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__i_understand_data_loss__khong_co_phe_duyet_rollback__';
  END IF;

  DROP TABLE IF EXISTS promotion_usage;
  DROP TABLE IF EXISTS promotion_target;
  DROP TABLE IF EXISTS promotion_campaign;
  IF (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'list_unit_price') > 0 THEN
    ALTER TABLE orderitem DROP COLUMN list_unit_price;
  END IF;
  IF (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'regular_unit_price') > 0 THEN
    ALTER TABLE orderitem DROP COLUMN regular_unit_price;
  END IF;
  IF (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'promotion_id') > 0 THEN
    ALTER TABLE orderitem DROP COLUMN promotion_id;
  END IF;
  SET @ls_status := 'U5A DONE: da go bang promotion_* va 3 cot orderitem';
END$$
DELIMITER ;
CALL ls_migrate_U5A();
DROP PROCEDURE IF EXISTS ls_migrate_U5A;
SELECT @ls_status AS ls_status;
-- Báo lỗi cho chế độ batch (mã thoát khác 0). Không còn câu lệnh nào phía sau.
SET @ls_end := IF(@ls_status LIKE 'U5A %', 'DO 0',
  CONCAT('SELECT * FROM `', IF(@ls_status LIKE '\_\_STOP\_\_%', LEFT(@ls_status, 64), '__FAILED__xem_ls_status_o_tren__'), '`'));
PREPARE ls_s FROM @ls_end;
EXECUTE ls_s;
DEALLOCATE PREPARE ls_s;
