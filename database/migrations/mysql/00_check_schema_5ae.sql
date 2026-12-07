-- =============================================================================
-- [DEMO-5A-E] KIỂM TRA SCHEMA MySQL cho DEMO-5A-E – CHỈ ĐỌC. Chạy SAU 00_check_schema_5a.sql.
--   mysql> source database/migrations/mysql/00_check_schema_5ae.sql
-- =============================================================================
SELECT DATABASE() AS current_database, VERSION() AS mysql_version;

SELECT IF(COUNT(*) >= 1, 'OK  payment_transaction + UNIQUE(transaction_id) co mat',
          'THIEU payment_transaction hoac UNIQUE(transaction_id) -> chay V5AE_1') AS check_payment_transaction
FROM (
  SELECT INDEX_NAME FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'payment_transaction' AND NON_UNIQUE = 0
  GROUP BY INDEX_NAME
  HAVING COUNT(*) = 1 AND SUM(COLUMN_NAME = 'transaction_id') = 1
) u;

SELECT (SELECT COUNT(*) FROM orders) AS orders_count, (SELECT COUNT(*) FROM payment) AS payment_count;
