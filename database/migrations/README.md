# Migration schema

Hướng dẫn đầy đủ: `GD2_Demo/18_DEMO4E_Database_Migration_Guide.md`.

| Thư mục / file | Dùng cho | Ghi gì vào DB? |
|---|---|---|
| `h2/check_demo_schema.sql` | File H2 demo (`scripts/check-demo-schema.ps1`) | Không – mở H2 với `ACCESS_MODE_DATA=r` |
| `mysql/00_check_schema_4e.sql` | MySQL bất kỳ | Không – chỉ SELECT |
| `mysql/V4E_1__orderitem_unit_cost.sql` | MySQL **thử nghiệm**, sau đó (khi được duyệt) `laptopstore_db` | Thêm cột `orderitem.unit_cost DECIMAL(19,2) NULL` |
| `mysql/V4E_2__orders_order_code_unique.sql` | như trên | Thêm `UNIQUE(orders.order_code)` nếu chưa có; dừng nếu có mã trùng |
| `mysql/U4E__rollback_4e.sql` | Hoàn tác cấu trúc (ưu tiên khôi phục bản sao lưu) | Xóa cột/ràng buộc – **mất giá vốn đã chốt** |
| `mysql/V4F_1__…`, `U4F__…`, `00_check_schema_4f.sql` | DEMO-4F (`GD2_Demo/23_…`) | Bảng `checkout_idempotency` |
| `mysql/V5A_1__promotion_tables.sql` | DEMO-5A (`GD2_Demo/29_…`) | Bảng `promotion_campaign`, `promotion_target`, `promotion_usage` |
| `mysql/V5A_2__orderitem_price_basis.sql` | DEMO-5A | 3 cột NULL ở `orderitem` (không backfill) |
| `mysql/00_check_schema_5a.sql` / `U5A__rollback_5a.sql` | DEMO-5A | Chỉ đọc / hoàn tác – **mất dữ liệu khuyến mãi** |
| `mysql/V5AE_1__payment_transaction.sql` | DEMO-5A-E (`GD2_Demo/38_…`) | Bảng `payment_transaction` – sổ giao dịch tiền vào (không backfill) |
| `mysql/00_check_schema_5ae.sql` / `U5AE__rollback_5ae.sql` | DEMO-5A-E | Chỉ đọc / hoàn tác – **mất sổ giao dịch** |
| `mysql/V5AE_2__schema_readiness_legacy_columns.sql` | DEMO-5A-E, sau V5AE_1 | Thêm 6 cột NULL còn thiếu cho SchemaReadinessGuard (`orders.inventory_reserved`, `orders.voucher_refunded`, `otp_verification.order_id`, `payment.received_amount`, `payment.reconciliation_note`, `payment.simulated_demo`); không backfill; cột đã có sai kiểu → dừng trước mọi ALTER. **Không có script hoàn tác** – quay lại bằng bản sao lưu |

**Mọi script ghi (V*/U*) chỉ chạy qua `python scripts/db_migrate.py`** – công cụ tự sao lưu, tự thử khôi phục, cấp phê duyệt
một lần rồi mới chạy (`GD2_Demo/29_…`). Chạy thẳng file `.sql` bằng `source`, `mysql < file` hay `mysql --force` sẽ bị script từ chối
và không đổi gì; các biến cũ `@backup_verified`, `@i_understand_data_loss` không còn tác dụng. Sửa script thì phải cập nhật
`mysql/MANIFEST.sha256`. Kiểm thử bằng mysql client thật: `scripts/test_db_migrate.py` (chỉ MySQL sandbox).

File H2 demo **không** cần chạy script tay: profile `demo-test` tự chạy `DemoH2SchemaMigrator`
(chỉ trên H2, tự sao lưu trước khi đổi schema).
