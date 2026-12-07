-- =============================================================================
-- [DEMO-4F-B] U4F – HOÀN TÁC V4F_1 (KHÔNG khuyến nghị – ưu tiên KHÔI PHỤC BẢN SAO LƯU)
--
-- RỦI RO: XÓA toàn bộ khóa chống trùng Mua ngay (form cũ gửi lại có thể tạo thêm đơn). Sau đó chỉ chạy được mã trước DEMO-4F.
--
-- CHẠY BẰNG CÔNG CỤ:  python scripts/db_migrate.py rollback U4F ...   (GD2_Demo/29_DEMO5A_Database_Migration_Guide.md)
-- Công cụ tự sao lưu, TỰ THỬ KHÔI PHỤC bản sao lưu, rồi mới cấp phê duyệt một lần cho script này.
--
-- FAIL-CLOSED: toàn bộ thay đổi nằm trong MỘT thủ tục, gọi bằng MỘT câu CALL. Chốt chặn không đạt → thủ tục thoát trước
-- khi có thay đổi. Gọi trực tiếp bằng `source`, `mysql < file` hay `mysql --force` mà không có phê duyệt: KHÔNG đổi gì
-- (mysql tương tác chạy tiếp sau lỗi, nên chốt chặn không được dựa vào việc "lỗi sẽ dừng script").
-- =============================================================================
SET @ls_status := 'NOT_RUN';
DROP PROCEDURE IF EXISTS ls_migrate_U4F;
DELIMITER $$
CREATE PROCEDURE ls_migrate_U4F()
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
   WHERE run_id = @ls_run_id AND script = 'U4F' AND target_db = DATABASE() AND server_uuid = @@server_uuid
     AND used_at IS NULL AND expires_at > NOW(6)
     AND backup_sha256 IS NOT NULL AND restore_verified_at IS NOT NULL
     AND accept_data_loss = 1;
  IF ROW_COUNT() <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__i_understand_data_loss__khong_co_phe_duyet_rollback__';
  END IF;

  DROP TABLE IF EXISTS checkout_idempotency;
  SET @ls_status := 'U4F DONE: da xoa checkout_idempotency';
END$$
DELIMITER ;
CALL ls_migrate_U4F();
DROP PROCEDURE IF EXISTS ls_migrate_U4F;
SELECT @ls_status AS ls_status;
-- Báo lỗi cho chế độ batch (mã thoát khác 0). Không còn câu lệnh nào phía sau.
SET @ls_end := IF(@ls_status LIKE 'U4F %', 'DO 0',
  CONCAT('SELECT * FROM `', IF(@ls_status LIKE '\_\_STOP\_\_%', LEFT(@ls_status, 64), '__FAILED__xem_ls_status_o_tren__'), '`'));
PREPARE ls_s FROM @ls_end;
EXECUTE ls_s;
DEALLOCATE PREPARE ls_s;
