# Migration schema (DEMO-4E-B)

Hướng dẫn đầy đủ: `GD2_Demo/18_DEMO4E_Database_Migration_Guide.md`.

| Thư mục / file | Dùng cho | Ghi gì vào DB? |
|---|---|---|
| `h2/check_demo_schema.sql` | File H2 demo (`scripts/check-demo-schema.ps1`) | Không – mở H2 với `ACCESS_MODE_DATA=r` |
| `mysql/00_check_schema_4e.sql` | MySQL bất kỳ | Không – chỉ SELECT |
| `mysql/V4E_1__orderitem_unit_cost.sql` | MySQL **thử nghiệm**, sau đó (khi được duyệt) `laptopstore_db` | Thêm cột `orderitem.unit_cost DECIMAL(19,2) NULL` |
| `mysql/V4E_2__orders_order_code_unique.sql` | như trên | Thêm `UNIQUE(orders.order_code)` nếu chưa có; dừng nếu có mã trùng |
| `mysql/U4E__rollback_4e.sql` | Hoàn tác cấu trúc (ưu tiên khôi phục bản sao lưu) | Xóa cột/ràng buộc – **mất giá vốn đã chốt** |

Mọi script ghi đều yêu cầu `SET @target_db = '<tên DB đang kết nối>';` và với `laptopstore_db`
thêm `SET @backup_verified = 'YES';`, nếu thiếu sẽ dừng ngay ở câu lệnh đầu tiên.

File H2 demo **không** cần chạy script tay: profile `demo-test` tự chạy `DemoH2SchemaMigrator`
(chỉ trên H2, tự sao lưu trước khi đổi schema).
