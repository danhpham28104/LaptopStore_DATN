-- =============================================================================
-- [DEMO-5C-1A] U5C1A – HOÀN TÁC V5C1A_1 (KHÔNG khuyến nghị – ưu tiên KHÔI PHỤC BẢN SAO LƯU)
-- =============================================================================
SET @ls_status := 'NOT_RUN';
DROP PROCEDURE IF EXISTS ls_migrate_U5C1A;
DELIMITER $$
CREATE PROCEDURE ls_migrate_U5C1A()
main: BEGIN
  DECLARE EXIT HANDLER FOR SQLEXCEPTION
  BEGIN
    GET DIAGNOSTICS CONDITION 1 @ls_status = MESSAGE_TEXT;
  END;

  IF @target_db IS NULL OR DATABASE() IS NULL OR BINARY @target_db <> BINARY DATABASE() THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__hay_SET_target_db_bang_dung_ten_database_dang_ket_noi__';
  END IF;

  UPDATE ls_migration_guard.approval SET used_at = NOW(6)
   WHERE run_id = @ls_run_id AND script = 'U5C1A' AND target_db = DATABASE() AND server_uuid = @@server_uuid
     AND used_at IS NULL AND expires_at > NOW(6)
     AND backup_sha256 IS NOT NULL AND restore_verified_at IS NOT NULL
     AND accept_data_loss = 1;
  IF ROW_COUNT() <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__i_understand_data_loss__khong_co_phe_duyet_rollback__';
  END IF;

  DROP TABLE IF EXISTS user_voucher;
  IF EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'voucher' AND COLUMN_NAME = 'visibility') THEN
    ALTER TABLE voucher DROP COLUMN visibility;
  END IF;
  SET @ls_status := 'U5C1A DONE: da xoa user_voucher va voucher.visibility';
END$$
DELIMITER ;
CALL ls_migrate_U5C1A();
DROP PROCEDURE IF EXISTS ls_migrate_U5C1A;
SELECT @ls_status AS ls_status;
SET @ls_end := IF(@ls_status LIKE 'U5C1A %', 'DO 0',
  CONCAT('SELECT * FROM `', IF(@ls_status LIKE '\_\_STOP\_\_%', LEFT(@ls_status, 64), '__FAILED__xem_ls_status_o_tren__'), '`'));
PREPARE ls_s FROM @ls_end;
EXECUTE ls_s;
DEALLOCATE PREPARE ls_s;
