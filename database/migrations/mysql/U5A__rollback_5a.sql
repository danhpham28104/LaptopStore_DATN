-- =============================================================================
-- [DEMO-5A] U5A – HOÀN TÁC V5A_1 + V5A_2 (KHÔNG khuyến nghị – ưu tiên KHÔI PHỤC BẢN SAO LƯU)
--
-- RỦI RO: XÓA toàn bộ chương trình khuyến mãi, sổ lượt dùng và căn cứ đơn giá của các đơn đã đặt từ DEMO-5A.
-- orderitem.price, orders, payment KHÔNG đổi (số tiền của đơn cũ vẫn đúng).
-- Sau khi hoàn tác chỉ chạy được mã nguồn TRƯỚC DEMO-5A (ví dụ 513baf6).
--
-- Biến xác nhận:  SET @target_db = '...'; SET @i_understand_data_loss = 'YES';
--   (laptopstore_db: thêm SET @backup_verified = 'YES';)
-- =============================================================================
SET @db := DATABASE();

SET @stop := IF(@target_db IS NULL OR @target_db <> @db,
  'SELECT * FROM `__STOP__hay_SET_target_db_bang_dung_ten_database_dang_ket_noi__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @stop := IF(@i_understand_data_loss IS NULL OR @i_understand_data_loss <> 'YES',
  'SELECT * FROM `__STOP__can_SET_i_understand_data_loss_YES__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @stop := IF(@db = 'laptopstore_db' AND (@backup_verified IS NULL OR @backup_verified <> 'YES'),
  'SELECT * FROM `__STOP__laptopstore_db_can_SET_backup_verified_YES__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

DROP TABLE IF EXISTS promotion_usage;
DROP TABLE IF EXISTS promotion_target;
DROP TABLE IF EXISTS promotion_campaign;

SET @c1 := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'list_unit_price');
SET @c2 := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'regular_unit_price');
SET @c3 := (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'promotion_id');
SET @ddl := IF(@c1 = 1, 'ALTER TABLE orderitem DROP COLUMN list_unit_price', 'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
SET @ddl := IF(@c2 = 1, 'ALTER TABLE orderitem DROP COLUMN regular_unit_price', 'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;
SET @ddl := IF(@c3 = 1, 'ALTER TABLE orderitem DROP COLUMN promotion_id', 'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SELECT 'U5A: da go bang promotion_* va 3 cot orderitem' AS result;
