-- =============================================================================
-- [DEMO-4E-B] U4E – HOÀN TÁC cấu trúc của V4E_1/V4E_2 (KHÔNG khuyến nghị – ưu tiên KHÔI PHỤC BẢN SAO LƯU)
--
-- RỦI RO:
-- * DROP COLUMN unit_cost XÓA VĨNH VIỄN giá vốn đã chốt của mọi đơn xác nhận sau khi nâng cấp
--   → lợi nhuận các đơn đó quay về ESTIMATED. Không thể lấy lại nếu không có bản sao lưu.
-- * Phiên bản ứng dụng DEMO-4B trở đi ÁNH XẠ cột unit_cost: sau khi hoàn tác, chỉ chạy được mã nguồn cũ hơn
--   DEMO-4B (ví dụ commit 1bd4fca), nếu không ứng dụng sẽ lỗi khi đọc OrderItem / SchemaGuard dừng khởi động.
-- * Chỉ gỡ ràng buộc UNIQUE do V4E_2 tạo (tên uk_orders_order_code). Ràng buộc UK... do Hibernate tạo được giữ nguyên.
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

SET @has_uq := (SELECT COUNT(*) FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orders' AND INDEX_NAME = 'uk_orders_order_code');
SET @ddl := IF(@has_uq > 0, 'ALTER TABLE orders DROP INDEX uk_orders_order_code', 'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SET @has_col := (SELECT COUNT(*) FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'unit_cost');
SET @ddl := IF(@has_col > 0, 'ALTER TABLE orderitem DROP COLUMN unit_cost', 'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SELECT CONCAT('U4E: drop uk_orders_order_code=', @has_uq > 0, ', drop unit_cost=', @has_col > 0) AS result;
