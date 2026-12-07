-- =============================================================================
-- [DEMO-5A] V5A_1 – Bảng promotion_campaign, promotion_target, promotion_usage (chương trình khuyến mãi)
--
-- * Chỉ TẠO bảng mới (bảng đã có thì giữ nguyên). promotion_usage thiếu UNIQUE mà có cặp trùng → DỪNG.
-- * Không có khóa ngoại tới orders/product/category. Chạy SAU V4E_1, V4E_2, V4F_1.
--
-- CHẠY BẰNG CÔNG CỤ:  python scripts/db_migrate.py apply V5A_1 ...   (GD2_Demo/29_DEMO5A_Database_Migration_Guide.md)
-- Công cụ tự sao lưu, TỰ THỬ KHÔI PHỤC bản sao lưu, rồi mới cấp phê duyệt một lần cho script này.
--
-- FAIL-CLOSED: toàn bộ thay đổi nằm trong MỘT thủ tục, gọi bằng MỘT câu CALL. Chốt chặn không đạt → thủ tục thoát trước
-- khi có thay đổi. Gọi trực tiếp bằng `source`, `mysql < file` hay `mysql --force` mà không có phê duyệt: KHÔNG đổi gì
-- (mysql tương tác chạy tiếp sau lỗi, nên chốt chặn không được dựa vào việc "lỗi sẽ dừng script").
-- =============================================================================
SET @ls_status := 'NOT_RUN';
DROP PROCEDURE IF EXISTS ls_migrate_V5A_1;
DELIMITER $$
CREATE PROCEDURE ls_migrate_V5A_1()
main: BEGIN
  DECLARE v_before, v_uq INT DEFAULT 0;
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
   WHERE run_id = @ls_run_id AND script = 'V5A_1' AND target_db = DATABASE() AND server_uuid = @@server_uuid
     AND used_at IS NULL AND expires_at > NOW(6)
     AND backup_sha256 IS NOT NULL AND restore_verified_at IS NOT NULL;
  IF ROW_COUNT() <> 1 THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__khong_co_phe_duyet_hop_le__dung_db_migrate_py__';
  END IF;

  SELECT COUNT(*) INTO v_before FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE()
    AND TABLE_NAME IN ('promotion_campaign', 'promotion_target', 'promotion_usage');
  SELECT COUNT(*) INTO v_uq FROM (
    SELECT INDEX_NAME FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'promotion_usage' AND NON_UNIQUE = 0
    GROUP BY INDEX_NAME
    HAVING COUNT(*) = 2 AND SUM(COLUMN_NAME = 'campaign_id') = 1 AND SUM(COLUMN_NAME = 'order_id') = 1) u;
  -- Kiểm tra TRƯỚC mọi thay đổi: promotion_usage có sẵn, thiếu UNIQUE, có cặp trùng
  IF v_uq = 0 AND EXISTS (SELECT 1 FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'promotion_usage') THEN
    IF EXISTS (SELECT campaign_id FROM promotion_usage GROUP BY campaign_id, order_id HAVING COUNT(*) > 1) THEN
      SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '__STOP__promotion_usage_co_cap_trung_xem_tai_lieu_29__';
    END IF;
    ALTER TABLE promotion_usage ADD CONSTRAINT uk_promotion_usage_campaign_order UNIQUE (campaign_id, order_id);
  END IF;

  CREATE TABLE IF NOT EXISTS promotion_campaign (
    id             BIGINT        NOT NULL AUTO_INCREMENT,
    name           VARCHAR(150)  NOT NULL,
    description    VARCHAR(500)  NULL,
    discount_type  VARCHAR(20)   NOT NULL,
    discount_value DECIMAL(19,2) NOT NULL,
    start_at       DATETIME(6)   NOT NULL,
    end_at         DATETIME(6)   NOT NULL,
    status         VARCHAR(20)   NOT NULL,
    priority       INT           NOT NULL,
    usage_limit    INT           NULL,
    used_count     INT           NOT NULL,
    version        BIGINT        NOT NULL,
    created_at     DATETIME(6)   NOT NULL,
    created_by     VARCHAR(100)  NULL,
    updated_at     DATETIME(6)   NOT NULL,
    updated_by     VARCHAR(100)  NULL,
    PRIMARY KEY (id),
    KEY idx_promotion_campaign_running (status, start_at, end_at)
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

  CREATE TABLE IF NOT EXISTS promotion_target (
    campaign_id BIGINT      NOT NULL,
    target_type VARCHAR(20) NOT NULL,
    target_id   BIGINT      NOT NULL,
    PRIMARY KEY (campaign_id, target_type, target_id),
    KEY idx_promotion_target_lookup (target_type, target_id),
    CONSTRAINT fk_promotion_target_campaign FOREIGN KEY (campaign_id) REFERENCES promotion_campaign (id)
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

  CREATE TABLE IF NOT EXISTS promotion_usage (
    id              BIGINT        NOT NULL AUTO_INCREMENT,
    campaign_id     BIGINT        NOT NULL,
    order_id        BIGINT        NOT NULL,
    user_id         BIGINT        NOT NULL,
    units           INT           NOT NULL,
    discount_amount DECIMAL(19,2) NOT NULL,
    created_at      DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_promotion_usage_campaign_order UNIQUE (campaign_id, order_id)
  ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

  SET @ls_status := IF(v_before = 3 AND v_uq > 0, 'V5A_1 ALREADY_PRESENT: khong thay doi',
                       CONCAT('V5A_1 APPLIED: bang moi=', 3 - v_before));
END$$
DELIMITER ;
CALL ls_migrate_V5A_1();
DROP PROCEDURE IF EXISTS ls_migrate_V5A_1;
SELECT @ls_status AS ls_status;
-- Báo lỗi cho chế độ batch (mã thoát khác 0). Không còn câu lệnh nào phía sau.
SET @ls_end := IF(@ls_status LIKE 'V5A_1 %', 'DO 0',
  CONCAT('SELECT * FROM `', IF(@ls_status LIKE '\_\_STOP\_\_%', LEFT(@ls_status, 64), '__FAILED__xem_ls_status_o_tren__'), '`'));
PREPARE ls_s FROM @ls_end;
EXECUTE ls_s;
DEALLOCATE PREPARE ls_s;
