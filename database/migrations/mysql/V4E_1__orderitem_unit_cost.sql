-- =============================================================================
-- [DEMO-4E-B] V4E_1 – Thêm cột orderitem.unit_cost DECIMAL(19,2) NULL (giá vốn chốt, DEMO-4B)
--
-- * Chỉ THÊM cột cho phép NULL. Không sửa/xóa dòng nào. Dòng cũ có unit_cost = NULL và được ứng dụng
--   tính lợi nhuận ở trạng thái ESTIMATED (không bịa giá vốn).
-- * Lặp lại an toàn: nếu cột đã có thì không làm gì.
-- * BẮT BUỘC đặt biến xác nhận trước khi chạy (cùng một phiên mysql):
--       SET @target_db = '<ten_db_dang_ket_noi>';
--   Với laptopstore_db còn phải có:   SET @backup_verified = 'YES';   (sau khi đã sao lưu VÀ thử khôi phục bản sao lưu)
--
-- Ví dụ (MySQL thử nghiệm) – chạy trong phiên mysql tương tác (lệnh source phải nằm trên dòng riêng):
--   mysql -h 127.0.0.1 -u <user> -p laptopstore_test4e
--   mysql> SET @target_db = 'laptopstore_test4e';
--   mysql> source D:/LaptopStore/database/migrations/mysql/V4E_1__orderitem_unit_cost.sql
-- =============================================================================
SET @db := DATABASE();

-- Chặn 1: phải xác nhận đúng database đang kết nối
SET @stop := IF(@target_db IS NULL OR @target_db <> @db,
  'SELECT * FROM `__STOP__hay_SET_target_db_bang_dung_ten_database_dang_ket_noi__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

-- Chặn 2: database gốc cần xác nhận đã sao lưu
SET @stop := IF(@db = 'laptopstore_db' AND (@backup_verified IS NULL OR @backup_verified <> 'YES'),
  'SELECT * FROM `__STOP__laptopstore_db_can_SET_backup_verified_YES__`', 'DO 0');
PREPARE s FROM @stop; EXECUTE s; DEALLOCATE PREPARE s;

SET @has_col := (SELECT COUNT(*) FROM information_schema.COLUMNS
                 WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'unit_cost');
SET @ddl := IF(@has_col = 0,
  'ALTER TABLE orderitem ADD COLUMN unit_cost DECIMAL(19,2) NULL',
  'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SELECT IF(@has_col = 0, 'V4E_1 APPLIED: da them orderitem.unit_cost', 'V4E_1 ALREADY_PRESENT: khong thay doi') AS result;
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'unit_cost';
