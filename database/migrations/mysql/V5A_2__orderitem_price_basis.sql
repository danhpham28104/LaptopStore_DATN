-- =============================================================================
-- [DEMO-5A] V5A_2 – orderitem.list_unit_price, regular_unit_price, promotion_id (căn cứ của đơn giá đã chốt)
--
-- * Chỉ THÊM cột cho phép NULL. KHÔNG backfill: đơn cũ giữ NULL = không có dữ liệu, không suy diễn giá khuyến mãi cũ.
-- * Không đổi orderitem.price / line_total – doanh thu, hoàn tiền và lợi nhuận vẫn chỉ dùng các cột đó.
-- * Chạy lại an toàn. Biến xác nhận như V5A_1.
-- =============================================================================
SET @db := DATABASE();

SET @stop := IF(@target_db IS NULL OR @target_db <> @db,
  'SELECT * FROM `__STOP__hay_SET_target_db_bang_dung_ten_database_dang_ket_noi__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @stop := IF(@db = 'laptopstore_db' AND (@backup_verified IS NULL OR @backup_verified <> 'YES'),
  'SELECT * FROM `__STOP__laptopstore_db_can_SET_backup_verified_YES__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @c1 := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'list_unit_price');
SET @c2 := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'regular_unit_price');
SET @c3 := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'promotion_id');

SET @ddl := IF(@c1 = 0, 'ALTER TABLE orderitem ADD COLUMN list_unit_price DECIMAL(19,2) NULL', 'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
SET @ddl := IF(@c2 = 0, 'ALTER TABLE orderitem ADD COLUMN regular_unit_price DECIMAL(19,2) NULL', 'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
SET @ddl := IF(@c3 = 0, 'ALTER TABLE orderitem ADD COLUMN promotion_id BIGINT NULL', 'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SELECT IF(@c1 + @c2 + @c3 = 3, 'V5A_2 ALREADY_PRESENT: khong thay doi',
          CONCAT('V5A_2 APPLIED: them cot=', 3 - (@c1 + @c2 + @c3))) AS result;
