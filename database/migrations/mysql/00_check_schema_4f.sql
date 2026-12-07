-- =============================================================================
-- [DEMO-4F-B] KIỂM TRA SCHEMA MySQL cho DEMO-4F – CHỈ ĐỌC (SELECT trên information_schema và COUNT)
-- Không thay đổi dữ liệu hay cấu trúc. Chạy SAU 00_check_schema_4e.sql.
--
-- Cách chạy (PowerShell, đứng ở D:\LaptopStore):
--   mysql -h 127.0.0.1 -u <user> -p <ten_db>
--   mysql> source database/migrations/mysql/00_check_schema_4f.sql
-- =============================================================================
SELECT DATABASE() AS current_database, VERSION() AS mysql_version;

-- 1. Bảng checkout_idempotency
SELECT IF(COUNT(*) = 1, 'OK  bang checkout_idempotency co mat', 'THIEU bang checkout_idempotency -> chay V4F_1') AS check_idem_table
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'checkout_idempotency';

-- 2. Cột (kỳ vọng: id, user_id, idem_key, request_hash, order_id, created_at)
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'checkout_idempotency'
ORDER BY ORDINAL_POSITION;

-- 3. UNIQUE(user_id, idem_key) – nền tảng chống trùng, bắt buộc
SELECT IF(COUNT(*) >= 1, 'OK  UNIQUE(checkout_idempotency.user_id, idem_key) co mat',
          'THIEU UNIQUE(checkout_idempotency.user_id, idem_key) -> chay V4F_1') AS check_idem_unique
FROM (
  SELECT INDEX_NAME
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'checkout_idempotency' AND NON_UNIQUE = 0
  GROUP BY INDEX_NAME
  HAVING COUNT(*) = 2 AND SUM(COLUMN_NAME = 'user_id') = 1 AND SUM(COLUMN_NAME = 'idem_key') = 1
) u;

-- 4. Số liệu (bảng rỗng ngay sau V4F_1 là bình thường)
SELECT (SELECT COUNT(*) FROM information_schema.TABLES
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'checkout_idempotency') AS idem_table_present,
       (SELECT COUNT(*) FROM orders) AS orders_count;
