-- =============================================================================
-- [DEMO-5C-1A] KIỂM TRA SCHEMA MySQL cho DEMO-5C-1A – CHỈ ĐỌC.
--   mysql> source database/migrations/mysql/00_check_schema_5c1a.sql
-- =============================================================================
SELECT DATABASE() AS current_database, VERSION() AS mysql_version;

SELECT IF(COUNT(*) = 1, 'OK  voucher.visibility co mat',
          'THIEU voucher.visibility -> chay V5C1A_1') AS check_voucher_visibility
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'voucher' AND COLUMN_NAME = 'visibility';

SELECT IF(COUNT(*) >= 1, 'OK  user_voucher + UNIQUE(user_id, voucher_id) co mat',
          'THIEU user_voucher hoac UNIQUE(user_id, voucher_id) -> chay V5C1A_1') AS check_user_voucher
FROM (
  SELECT INDEX_NAME FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'user_voucher' AND NON_UNIQUE = 0
  GROUP BY INDEX_NAME
  HAVING COUNT(*) = 2 AND SUM(COLUMN_NAME IN ('user_id', 'voucher_id')) = 2
) u;

SELECT id, code, discount_type, discount_value, active, quantity, visibility
FROM voucher
ORDER BY id;
