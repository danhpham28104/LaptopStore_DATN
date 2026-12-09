-- V5AE_2: Add six legacy columns required by SchemaReadinessGuard.
-- MySQL 8.0.
-- Idempotent: existing columns are not added again.
-- No data backfill. Historical payment and inventory values remain unchanged.

DELIMITER $$

CREATE PROCEDURE ls_add_missing_column_5ae2(
    IN p_table VARCHAR(64),
    IN p_column VARCHAR(64),
    IN p_definition VARCHAR(255)
)
BEGIN
    DECLARE v_exists INT DEFAULT 0;

    SELECT COUNT(*) INTO v_exists
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = p_table
      AND COLUMN_NAME = p_column;

    IF v_exists = 0 THEN
        SET @ddl = CONCAT(
            'ALTER TABLE `', p_table,
            '` ADD COLUMN `', p_column, '` ',
            p_definition
        );
        PREPARE stmt FROM @ddl;
        EXECUTE stmt;
        DEALLOCATE PREPARE stmt;
    END IF;
END$$

DELIMITER ;

CALL ls_add_missing_column_5ae2(
    'orders', 'inventory_reserved',
    'TINYINT(1) NULL DEFAULT NULL'
);

CALL ls_add_missing_column_5ae2(
    'orders', 'voucher_refunded',
    'TINYINT(1) NULL DEFAULT NULL'
);

CALL ls_add_missing_column_5ae2(
    'otp_verification', 'order_id',
    'BIGINT NULL'
);

CALL ls_add_missing_column_5ae2(
    'payment', 'received_amount',
    'DECIMAL(19,2) NULL'
);

CALL ls_add_missing_column_5ae2(
    'payment', 'reconciliation_note',
    'VARCHAR(500) NULL'
);

CALL ls_add_missing_column_5ae2(
    'payment', 'simulated_demo',
    'TINYINT(1) NULL DEFAULT NULL'
);

DROP PROCEDURE ls_add_missing_column_5ae2;