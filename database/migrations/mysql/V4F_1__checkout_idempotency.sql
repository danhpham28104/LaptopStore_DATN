-- =============================================================================
-- [DEMO-4F-B] V4F_1 – Bảng checkout_idempotency + UNIQUE(user_id, idem_key) (chống trùng "Mua ngay")
--
-- * Ứng dụng từ DEMO-4F ÁNH XẠ bảng này. Thiếu bảng → SchemaReadinessGuard dừng khởi động (ddl-auto=none:
--   Hibernate KHÔNG tự tạo bảng trên MySQL).
-- * Chỉ TẠO bảng mới (không đụng bảng/dữ liệu khác). Bảng đã có đủ UNIQUE → không làm gì.
-- * Bảng đã có nhưng thiếu UNIQUE: còn cặp (user_id, idem_key) trùng → DỪNG, không tự sửa dữ liệu.
-- * Không có khóa ngoại tới orders/users (đơn hủy có thể bị xóa; bản ghi phải ở lại để chặn tạo lại đơn).
-- * Biến xác nhận:  SET @target_db = '...';   (laptopstore_db: thêm SET @backup_verified = 'YES';)
--   Xem GD2_Demo/23_DEMO4F_Database_Migration_Guide.md trước khi chạy.
-- =============================================================================
SET @db := DATABASE();

SET @stop := IF(@target_db IS NULL OR @target_db <> @db,
  'SELECT * FROM `__STOP__hay_SET_target_db_bang_dung_ten_database_dang_ket_noi__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @stop := IF(@db = 'laptopstore_db' AND (@backup_verified IS NULL OR @backup_verified <> 'YES'),
  'SELECT * FROM `__STOP__laptopstore_db_can_SET_backup_verified_YES__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @has_table := (SELECT COUNT(*) FROM information_schema.TABLES
                   WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'checkout_idempotency');

SET @has_uq := (SELECT COUNT(*) FROM (
                  SELECT INDEX_NAME FROM information_schema.STATISTICS
                  WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'checkout_idempotency' AND NON_UNIQUE = 0
                  GROUP BY INDEX_NAME
                  HAVING COUNT(*) = 2
                     AND SUM(COLUMN_NAME = 'user_id') = 1
                     AND SUM(COLUMN_NAME = 'idem_key') = 1) u);

-- Đếm cặp trùng chỉ khi bảng đã tồn tại (câu lệnh động để không lỗi khi bảng chưa có)
SET @dups := 0;
SET @q := IF(@has_table = 1 AND @has_uq = 0,
  'SELECT COUNT(*) INTO @dups FROM (SELECT user_id, idem_key FROM checkout_idempotency GROUP BY user_id, idem_key HAVING COUNT(*) > 1) d',
  'DO 0');
PREPARE s FROM @q; EXECUTE s; DEALLOCATE PREPARE s;

SET @stop := IF(@dups > 0,
  'SELECT * FROM `__STOP__checkout_idempotency_co_cap_trung_xem_tai_lieu_23__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl := IF(@has_table = 0,
  'CREATE TABLE checkout_idempotency (
     id           BIGINT      NOT NULL AUTO_INCREMENT,
     user_id      BIGINT      NOT NULL,
     idem_key     VARCHAR(64) NOT NULL,
     request_hash VARCHAR(64) NOT NULL,
     order_id     BIGINT      NULL,
     created_at   DATETIME(6) NOT NULL,
     PRIMARY KEY (id),
     CONSTRAINT uk_checkout_idem_user_key UNIQUE (user_id, idem_key)
   ) ENGINE=InnoDB',
  IF(@has_uq = 0,
     'ALTER TABLE checkout_idempotency ADD CONSTRAINT uk_checkout_idem_user_key UNIQUE (user_id, idem_key)',
     'DO 0'));
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SELECT CASE
         WHEN @has_table = 0 THEN 'V4F_1 APPLIED: da tao bang checkout_idempotency'
         WHEN @has_uq = 0     THEN 'V4F_1 APPLIED: da them uk_checkout_idem_user_key'
         ELSE 'V4F_1 ALREADY_PRESENT: khong thay doi'
       END AS result;
