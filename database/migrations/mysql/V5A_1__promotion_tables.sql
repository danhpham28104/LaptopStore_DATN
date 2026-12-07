-- =============================================================================
-- [DEMO-5A] V5A_1 – Bảng promotion_campaign, promotion_target, promotion_usage (chương trình khuyến mãi)
--
-- * Chỉ TẠO bảng mới, không đụng bảng/dữ liệu khác. Chạy lại an toàn (bảng đã có thì bỏ qua).
-- * Ứng dụng từ DEMO-5A ÁNH XẠ các bảng này; thiếu → SchemaReadinessGuard dừng khởi động (ddl-auto=none).
-- * Không có khóa ngoại tới orders/product/category: đơn đã hủy có thể bị xóa, sản phẩm xóa mềm.
-- * Chạy SAU V4E_1, V4E_2, V4F_1.
-- * Biến xác nhận:  SET @target_db = '...';   (laptopstore_db: thêm SET @backup_verified = 'YES';)
--   Xem GD2_Demo/29_DEMO5A_Database_Migration_Guide.md trước khi chạy.
-- =============================================================================
SET @db := DATABASE();

SET @stop := IF(@target_db IS NULL OR @target_db <> @db,
  'SELECT * FROM `__STOP__hay_SET_target_db_bang_dung_ten_database_dang_ket_noi__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @stop := IF(@db = 'laptopstore_db' AND (@backup_verified IS NULL OR @backup_verified <> 'YES'),
  'SELECT * FROM `__STOP__laptopstore_db_can_SET_backup_verified_YES__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @before := (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = @db
                AND TABLE_NAME IN ('promotion_campaign', 'promotion_target', 'promotion_usage'));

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

-- Bảng promotion_usage có sẵn nhưng thiếu UNIQUE: thêm. Nếu đang có cặp trùng, MySQL báo lỗi và KHÔNG dữ liệu nào bị sửa.
SET @has_uq := (SELECT COUNT(*) FROM (
                  SELECT INDEX_NAME FROM information_schema.STATISTICS
                  WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'promotion_usage' AND NON_UNIQUE = 0
                  GROUP BY INDEX_NAME
                  HAVING COUNT(*) = 2 AND SUM(COLUMN_NAME = 'campaign_id') = 1 AND SUM(COLUMN_NAME = 'order_id') = 1) u);
SET @ddl := IF(@has_uq = 0,
  'ALTER TABLE promotion_usage ADD CONSTRAINT uk_promotion_usage_campaign_order UNIQUE (campaign_id, order_id)', 'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SELECT IF(@before = 3 AND @has_uq > 0, 'V5A_1 ALREADY_PRESENT: khong thay doi',
          CONCAT('V5A_1 APPLIED: bang moi=', 3 - @before, ', them UNIQUE=', @has_uq = 0)) AS result;
