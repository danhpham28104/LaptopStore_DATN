-- =============================================================================
-- [DEMO-5C-1A] V5C1A_1 – Cột voucher.visibility (NULL) và bảng user_voucher + UNIQUE(user_id, voucher_id)
--
-- * Trước khi áp dụng trên MySQL thật, người vận hành PHẢI kiểm tra bảng voucher hiện có không chứa mã riêng tư chưa gắn user.
-- * CHẠY BẰNG CÔNG CỤ:  python scripts/db_migrate.py apply V5C1A_1 ...
-- * FAIL-CLOSED: toàn bộ thay đổi nằm trong MỘT thủ tục, gọi bằng MỘT câu CALL.
-- =============================================================================
SET @ls_status := 'NOT_RUN';
DROP PROCEDURE IF EXISTS ls_migrate_V5C1A_1;
DELIMITER $$
CREATE PROCEDURE ls_migrate_V5C1A_1()
main: BEGIN
  DECLARE v_uq INT DEFAULT 0;
  DECLARE v_added INT DEFAULT 0;
  DECLARE EXIT HANDLER FOR SQLEXCEPTION
  BEGIN
    GET DIAGNOSTICS CONDITION 1 @ls_status = MESSAGE_TEXT;
  END;

  -- CHỐT 1: đúng database mà người chạy chủ ý
  IF @target_db IS NULL OR DATABASE() IS NULL OR BINARY @target_db <> BINARY DATABASE() THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__hay_SET_target_db_bang_dung_ten_database_dang_ket_noi__';
  END IF;

  -- CHỐT 2: phê duyệt MỘT LẦN do db_migrate.py ghi sau khi đã sao lưu và thử khôi phục thật.
  UPDATE ls_migration_guard.approval SET used_at = NOW(6)
   WHERE run_id = @ls_run_id AND script = 'V5C1A_1' AND target_db = DATABASE() AND server_uuid = @@server_uuid
     AND used_at IS NULL AND expires_at > NOW(6)
     AND backup_sha256 IS NOT NULL AND restore_verified_at IS NOT NULL;
  IF ROW_COUNT() <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__khong_co_phe_duyet_hop_le__dung_db_migrate_py__';
  END IF;

  IF (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'voucher') = 0 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__V5C1A_1_thieu_bang_voucher__';
  END IF;

  IF NOT EXISTS (SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'voucher' AND COLUMN_NAME = 'visibility') THEN
    ALTER TABLE voucher ADD COLUMN visibility VARCHAR(20) NULL;
    SET v_added = v_added + 1;
  END IF;

  IF (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_voucher') = 0 THEN
    CREATE TABLE user_voucher (
      id          BIGINT      NOT NULL AUTO_INCREMENT,
      user_id     BIGINT      NOT NULL,
      voucher_id  BIGINT      NOT NULL,
      assigned_at DATETIME(6) NOT NULL,
      PRIMARY KEY (id),
      CONSTRAINT uk_user_voucher_user_voucher UNIQUE (user_id, voucher_id),
      KEY idx_user_voucher_user (user_id)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
    SET v_added = v_added + 1;
  ELSE
    SELECT COUNT(*) INTO v_uq FROM (
      SELECT INDEX_NAME FROM information_schema.STATISTICS
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_voucher' AND NON_UNIQUE = 0
      GROUP BY INDEX_NAME HAVING COUNT(*) = 2 AND SUM(COLUMN_NAME IN ('user_id', 'voucher_id')) = 2) u;
    IF v_uq = 0 THEN
      IF EXISTS (SELECT user_id, voucher_id FROM user_voucher GROUP BY user_id, voucher_id HAVING COUNT(*) > 1) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__user_voucher_co_cap_trung__';
      END IF;
      ALTER TABLE user_voucher ADD CONSTRAINT uk_user_voucher_user_voucher UNIQUE (user_id, voucher_id);
      SET v_added = v_added + 1;
    END IF;
  END IF;

  SET @ls_status := IF(v_added = 0, 'V5C1A_1 ALREADY_PRESENT: khong thay doi', CONCAT('V5C1A_1 APPLIED: thay doi=', v_added));
END$$
DELIMITER ;
CALL ls_migrate_V5C1A_1();
DROP PROCEDURE IF EXISTS ls_migrate_V5C1A_1;
SELECT @ls_status AS ls_status;
SET @ls_end := IF(@ls_status LIKE 'V5C1A_1 %', 'DO 0',
  CONCAT('SELECT * FROM `', IF(@ls_status LIKE '\_\_STOP\_\_%', LEFT(@ls_status, 64), '__FAILED__xem_ls_status_o_tren__'), '`'));
PREPARE ls_s FROM @ls_end;
EXECUTE ls_s;
DEALLOCATE PREPARE ls_s;
