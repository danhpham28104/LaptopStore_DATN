-- =============================================================================
-- [DEMO-4E-B] KIỂM TRA SCHEMA MySQL – CHỈ ĐỌC (chỉ SELECT trên information_schema và COUNT)
-- Không thay đổi bất kỳ dữ liệu hay cấu trúc nào. An toàn để chạy trên mọi database.
--
-- Cách chạy (PowerShell, đứng ở D:\LaptopStore):
--   mysql -h 127.0.0.1 -u <user> -p <ten_db> -e "source database/migrations/mysql/00_check_schema_4e.sql"
-- =============================================================================
SELECT DATABASE() AS current_database, VERSION() AS mysql_version, @@transaction_isolation AS isolation;

-- 1. Cột orderitem.unit_cost (kỳ vọng: decimal(19,2), IS_NULLABLE=YES)
SELECT COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'unit_cost';

SELECT IF(COUNT(*) = 1, 'OK  orderitem.unit_cost co mat', 'THIEU orderitem.unit_cost -> chay V4E_1') AS check_unit_cost
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orderitem' AND COLUMN_NAME = 'unit_cost';

-- 2. Chỉ mục UNIQUE một cột trên orders.order_code
SELECT INDEX_NAME, NON_UNIQUE, GROUP_CONCAT(COLUMN_NAME ORDER BY SEQ_IN_INDEX) AS columns_in_index
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders'
GROUP BY INDEX_NAME, NON_UNIQUE;

SELECT IF(COUNT(*) >= 1, 'OK  UNIQUE(orders.order_code) co mat', 'THIEU UNIQUE(orders.order_code) -> chay V4E_2') AS check_order_code_unique
FROM (
  SELECT INDEX_NAME
  FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND NON_UNIQUE = 0
  GROUP BY INDEX_NAME
  HAVING COUNT(*) = 1 AND MAX(COLUMN_NAME) = 'order_code'
) u;

-- 3. Mã đơn trùng (phải rỗng trước khi chạy V4E_2)
SELECT order_code, COUNT(*) AS so_lan
FROM orders
WHERE order_code IS NOT NULL
GROUP BY order_code
HAVING COUNT(*) > 1;

-- 4. Mã đơn sai định dạng DHyyyyMMdd-NNNN (SePay chỉ nhận đúng 4 chữ số) – chỉ để biết, không chặn migration
SELECT COUNT(*) AS ma_sai_dinh_dang
FROM orders
WHERE order_code IS NOT NULL AND order_code NOT REGEXP '^DH[0-9]{8}-[0-9]{4}$';

-- 5. Số liệu đối chiếu trước/sau migration (ghi lại kết quả này)
SELECT (SELECT COUNT(*) FROM orders)    AS orders_count,
       (SELECT COUNT(*) FROM orderitem) AS orderitem_count,
       (SELECT COUNT(*) FROM payment)   AS payment_count,
       (SELECT COALESCE(SUM(total_amount), 0) FROM orders)  AS orders_total_sum,
       (SELECT COALESCE(SUM(line_total), 0) FROM orderitem) AS orderitem_line_sum;
