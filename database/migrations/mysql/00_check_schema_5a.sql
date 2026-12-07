-- =============================================================================
-- [DEMO-5A] KIỂM TRA SCHEMA MySQL cho DEMO-5A – CHỈ ĐỌC. Chạy SAU 00_check_schema_4e.sql và 00_check_schema_4f.sql.
--   mysql> source database/migrations/mysql/00_check_schema_5a.sql
-- =============================================================================
SELECT DATABASE() AS current_database, VERSION() AS mysql_version;

SELECT IF(COUNT(*) = 3, 'OK  3 bang promotion_* co mat', CONCAT('THIEU bang promotion_* (co ', COUNT(*), '/3) -> chay V5A_1')) AS check_tables
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME IN ('promotion_campaign', 'promotion_target', 'promotion_usage');

SELECT IF(COUNT(*) >= 1, 'OK  UNIQUE(promotion_usage.campaign_id, order_id) co mat',
          'THIEU UNIQUE(promotion_usage.campaign_id, order_id) -> chay V5A_1') AS check_usage_unique
FROM (
  SELECT INDEX_NAME FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'promotion_usage' AND NON_UNIQUE = 0
  GROUP BY INDEX_NAME
  HAVING COUNT(*) = 2 AND SUM(COLUMN_NAME = 'campaign_id') = 1 AND SUM(COLUMN_NAME = 'order_id') = 1
) u;

SELECT IF(COUNT(*) = 3, 'OK  3 cot can cu don gia o orderitem co mat',
          CONCAT('THIEU cot orderitem (co ', COUNT(*), '/3) -> chay V5A_2')) AS check_orderitem
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orderitem'
  AND COLUMN_NAME IN ('list_unit_price', 'regular_unit_price', 'promotion_id');

SELECT (SELECT COUNT(*) FROM orders) AS orders_count, (SELECT COUNT(*) FROM orderitem) AS orderitem_count;
