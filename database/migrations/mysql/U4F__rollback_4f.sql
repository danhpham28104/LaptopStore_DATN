-- =============================================================================
-- [DEMO-4F-B] U4F – HOÀN TÁC V4F_1 (KHÔNG khuyến nghị – ưu tiên KHÔI PHỤC BẢN SAO LƯU)
--
-- RỦI RO:
-- * DROP TABLE checkout_idempotency XÓA toàn bộ khóa chống trùng Mua ngay: một form Mua ngay cũ được gửi lại
--   sau khi hoàn tác có thể tạo thêm đơn.
-- * Mã nguồn DEMO-4F trở đi ÁNH XẠ bảng này: sau khi hoàn tác chỉ chạy được mã nguồn TRƯỚC DEMO-4F
--   (ví dụ commit 678eb82); nếu không, SchemaReadinessGuard dừng khởi động.
-- * Không đụng tới orders/payment/... (bảng không có khóa ngoại).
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

SET @has_table := (SELECT COUNT(*) FROM information_schema.TABLES
                   WHERE TABLE_SCHEMA = @db AND TABLE_NAME = 'checkout_idempotency');
SET @ddl := IF(@has_table > 0, 'DROP TABLE checkout_idempotency', 'DO 0');
PREPARE s FROM @ddl; EXECUTE s; DEALLOCATE PREPARE s;

SELECT CONCAT('U4F: drop checkout_idempotency=', @has_table > 0) AS result;
