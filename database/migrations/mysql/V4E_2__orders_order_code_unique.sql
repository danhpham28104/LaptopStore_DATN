-- =============================================================================
-- [DEMO-4E-B] V4E_2 – Bảo đảm UNIQUE(orders.order_code) (lớp bảo vệ cuối cùng của DEMO-4E-A)
--
-- * Nếu đã có chỉ mục UNIQUE một cột trên order_code (Hibernate thường tạo tên dạng UK...) thì không làm gì.
-- * Nếu đang có mã trùng: DỪNG, không tự sửa dữ liệu. Xem mục "Xử lý mã trùng" trong
--   GD2_Demo/18_DEMO4E_Database_Migration_Guide.md.
-- * Trên bảng lớn, ADD UNIQUE INDEX là thao tác online của InnoDB nhưng vẫn khóa metadata ngắn – chạy lúc ít đơn.
-- * Biến xác nhận giống V4E_1:  SET @target_db = '...';  (laptopstore_db: thêm SET @backup_verified = 'YES';)
-- =============================================================================
SET @db := DATABASE();

SET @stop := IF(@target_db IS NULL OR @target_db <> @db,
  'SELECT * FROM `__STOP__hay_SET_target_db_bang_dung_ten_database_dang_ket_noi__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @stop := IF(@db = 'laptopstore_db' AND (@backup_verified IS NULL OR @backup_verified <> 'YES'),
  'SELECT * FROM `__STOP__laptopstore_db_can_SET_backup_verified_YES__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @has_uq := (SELECT COUNT(*) FROM (
                  SELECT INDEX_NAME FROM information_schema.STATISTICS
                  WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orders' AND NON_UNIQUE = 0
                  GROUP BY INDEX_NAME
                  HAVING COUNT(*) = 1 AND MAX(COLUMN_NAME) = 'order_code') u);

SET @dups := (SELECT COUNT(*) FROM (
                SELECT order_code FROM orders WHERE order_code IS NOT NULL
                GROUP BY order_code HAVING COUNT(*) > 1) d);

-- Chặn 3: còn mã trùng thì không được thêm UNIQUE
SET @stop := IF(@has_uq = 0 AND @dups > 0,
  'SELECT * FROM `__STOP__orders_dang_co_order_code_trung_xem_00_check_schema_4e__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @ddl := IF(@has_uq = 0,
  'ALTER TABLE orders ADD CONSTRAINT uk_orders_order_code UNIQUE (order_code)',
  'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SELECT IF(@has_uq = 0, 'V4E_2 APPLIED: da them uk_orders_order_code', 'V4E_2 ALREADY_PRESENT: khong thay doi') AS result;
