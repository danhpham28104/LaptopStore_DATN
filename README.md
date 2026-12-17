# 💻 LaptopStore – Hệ Thống Thương Mại Điện Tử Bán Laptop & Trợ Lý AI (ĐATN 2026)

[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.6-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](https://www.oracle.com/java/)
[![MySQL](https://img.shields.io/badge/MySQL-8.0-4479A1.svg)](https://www.mysql.com/)
[![Python RAG](https://img.shields.io/badge/AI%20Microservice-FastAPI%20%7C%20ChromaDB-blue.svg)](https://fastapi.tiangolo.com/)
[![Docker](https://img.shields.io/badge/Docker-Ready-2496ED.svg)](https://www.docker.com/)

> **LaptopStore** là nền tảng thương mại điện tử bán lẻ laptop được xây dựng trên **Java 17 / Spring Boot 3.5.6**, **MySQL 8.0** và **Microservice AI RAG (FastAPI + ChromaDB + Google Gemini)**. Hệ thống tập trung vào tính toàn vẹn giao dịch (giữ/trừ tồn kho, idempotency, đối soát thanh toán, snapshot giá), chính sách giá khuyến mãi & ví voucher thông minh, cùng trợ lý AI tư vấn mua sắm và trợ lý kinh doanh cho quản trị viên.

---

## 🌟 Tính Năng Chính

### 1. Phía Khách Hàng (Storefront & Checkout)
- **Tìm kiếm, Lọc & So sánh sản phẩm:** Lọc theo hãng, danh mục, khoảng giá, nhu cầu, thông số phần cứng (CPU, RAM, GPU, SSD); chọn biến thể màu sắc/cấu hình; so sánh thông số trực quan và quản lý danh sách yêu thích (`Wishlist`), đánh giá sản phẩm (`Reviews`).
- **Chính sách giá khuyến mãi đồng nhất (`PricingService`):** Tính giá hiệu lực `min(giá sau salePercent, giá khuyến mãi tốt nhất)` từ giá niêm yết (không cộng dồn), đồng bộ xuyên suốt Trang chủ, Danh sách, Chi tiết sản phẩm, Giỏ hàng, Checkout và Chatbot AI.
- **Kho Voucher & Ví cá nhân (`/vouchers`):**
  - Hỗ trợ 3 loại phạm vi hiển thị: `PUBLIC`, `CLAIM_REQUIRED` (khách tự bấm nhận vào ví) và `PRIVATE` (Admin phát riêng cho từng tài khoản, cô lập tuyệt đối).
  - Chống nhận trùng đồng thời qua `UNIQUE(user_id, voucher_id)` + giao dịch `REQUIRES_NEW`; không tiêu lượt khi lưu vào ví.
- **Smart Voucher & Toàn vẹn Checkout (`/checkout`, `/checkout/buy-now`):**
  - Tự động chọn voucher tiết kiệm thực tế tốt nhất từ 2 nguồn (*Đã sở hữu* + *Công khai*), giữ lựa chọn thủ công / *Không dùng voucher* qua F5.
  - Khóa giỏ hàng & xác thực thay đổi giá (`CheckoutSnapshotService`), chống đặt đơn trùng lặp (`checkout_idempotency`), giữ tồn kho tạm (`reserved_stock`) và xác thực **OTP 6 chữ số** gắn chặt `(số điện thoại, đơn hàng)`.
- **Thanh toán COD & QR Mô Phỏng (`/checkout/sepay`, `/orders/{id}`):**
  - Hỗ trợ đặt đơn **COD** và **Thanh toán trực tuyến qua mã QR** (ở chế độ trình bày cục bộ: sinh mã QR SVG tham chiếu đơn hàng chuẩn ISO/IEC 18004 nội bộ, không liên kết tài khoản ngân hàng thật; cổng webhook tiền thật mặc định **ĐÓNG**).
  - Cho phép theo dõi tiến trình đơn hàng, hủy đơn trước khi xác nhận (tự động giải phóng `reserved_stock` và hoàn lượt voucher).
- **Chatbot AI Tư Vấn Mua Sắm (`/api/ai/chat`):** Kết nối microservice **Product-Comparison-RAG** (FastAPI + ChromaDB + Gemini), tư vấn theo ngân sách, nhu cầu, so sánh máy và phản ánh đúng giá khuyến mãi hiệu lực; tự động fallback an toàn khi dịch vụ AI tắt.

### 2. Phía Quản Trị Viên (Admin & Analytics)
- **Quản lý Khuyến mãi (`/admin/promotions`):** Tạo/kích hoạt/tạm dừng chiến dịch giảm giá theo `PRODUCT`, `CATEGORY` hoặc `BRAND`, xem trước sản phẩm chịu tác động và xung đột giá trước khi lưu.
- **Quản lý & Phát Voucher (`/admin/vouchers`):** Tạo mã giảm giá, tìm/chọn nhiều tài khoản để phát mã vào ví (`POST /admin/api/vouchers/{id}/distribute`), xem trước điều kiện và theo dõi danh sách chủ sở hữu.
- **Quản lý Đơn hàng & Tồn kho (`/admin/orders`, `/admin/stock-log`, `/admin/returns`):** Quy trình trạng thái `CHO_THANH_TOAN` → `CHO_XAC_NHAN` → `DA_XAC_NHAN` → `CHUAN_BI_HANG` → `DANG_GIAO_HANG` → `DA_GIAO_HANG` → `HOAN_THANH` / `DA_HUY`; ghi nhận lịch sử trạng thái và nhật ký biến động kho (`stock_log`).
- **Đối soát Thanh toán (`/admin/reconciliation`):** Theo dõi sổ giao dịch `payment_transaction`, tra cứu từng đơn, xử lý đơn thiếu/thừa tiền (chỉ `ROLE_ADMIN` được chấp nhận đơn thừa tiền) và giao dịch chưa khớp (`UNMATCHED`).
- **Báo cáo BI & Trợ lý AI Kinh Doanh (`/admin/analytics/**`, `/admin/assistant`):** Thống kê doanh thu thuần, lợi nhuận gộp theo giá vốn (`unit_cost`), tồn kho khả dụng, RFM khách hàng, xuất CSV/dữ liệu báo cáo và hỏi đáp số liệu kinh doanh với AI (Java tính toàn bộ số liệu, Gemini hỗ trợ hiểu câu hỏi và phân tích khi Admin đồng ý).

---

## 📸 Hình Ảnh Minh Họa Tính Năng Nổi Bật

| 1. Chatbot AI Tư Vấn Mua Sắm (`/api/ai/chat`) | 2. Quản Lý Khuyến Mãi (`/admin/promotions`) |
| :---: | :---: |
| ![Chatbot AI Tư Vấn Mua Sắm](docs/screenshots/01_ai_rag_chatbot_promo_pricing.png) | ![Quản Lý Khuyến Mãi](docs/screenshots/04_admin_promotions.png) |
| *Kết nối FastAPI + ChromaDB + Gemini, phản ánh đúng giá khuyến mãi hiệu lực và tự động fallback an toàn khi dịch vụ AI tắt.* | *Tạo/kích hoạt/tạm dừng chiến dịch theo `PRODUCT`, `CATEGORY`, `BRAND`; xem trước sản phẩm chịu tác động và xung đột giá.* |

| 3. Báo Cáo BI & Trợ Lý AI Kinh Doanh (`/admin/assistant`) | 4. Đối Soát Thanh Toán (`/admin/reconciliation`) |
| :---: | :---: |
| ![Trợ Lý AI Kinh Doanh](docs/screenshots/06_admin_ai_business_assistant.png) | ![Đối Soát Thanh Toán](docs/screenshots/07_admin_reconciliation.png) |
| *Java tính toàn bộ số liệu doanh thu thuần, lợi nhuận gộp (`unit_cost`), tồn kho & RFM; Gemini hỗ trợ hiểu câu hỏi và phân tích khi Admin đồng ý.* | *Theo dõi `payment_transaction`, tra cứu từng đơn, xử lý thiếu/thừa tiền (chỉ `ROLE_ADMIN` chấp nhận thừa tiền) và giao dịch `UNMATCHED`.* |

| 5. Kho & Ví Voucher Khách Hàng (`/vouchers`) | 6. Thanh Toán QR Tham Chiếu (`/checkout/sepay`) |
| :---: | :---: |
| ![Kho & Ví Voucher Khách Hàng](docs/screenshots/02_customer_voucher_wallet.png) | ![Thanh Toán QR Tham Chiếu](docs/screenshots/03_reference_qr_payment.png) |
| *Nhận mã `CLAIM_REQUIRED`, nhận mã `PRIVATE` Admin phát và tự động áp dụng mức giảm tốt nhất tại Checkout.* | *Hỗ trợ COD và thanh toán QR tham chiếu nội bộ chuẩn ISO/IEC 18004, bảo vệ chủ đơn, CSRF và chống ghi trùng.* |

---

## 🏗️ Kiến Trúc Hệ Thống

```text
                    ┌──────────────────────────────┐
                    │   Khách Hàng / Admin (Web)   │
                    └──────────────┬───────────────┘
                                   │ HTTP / Thymeleaf / REST + CSRF
                                   ▼
┌──────────────────────────────────────────────────────────────────────┐
│                   Spring Boot 3.5.6 (127.0.0.1:8080)                 │
│  Security 6 • PricingService • VoucherWallet • OrderService          │
│  PresentationModeGuard • SchemaReadinessGuard • ReferenceQrGenerator │
└───────────────┬──────────────────────────────────┬───────────────────┘
                │ JDBC (MySQL 8 / H2)              │ HTTP REST (JSON)
                ▼                                  ▼
┌───────────────────────────────┐    ┌─────────────────────────────────┐
│         MySQL 8.0.42          │    │  FastAPI AI RAG (127.0.0.1:8000)│
│  • laptopstore_db (nguồn)     │    │  • ChromaDB (vector sản phẩm)   │
│  • laptopstore_presentation   │    │  • Gemini / SentenceTransformer │
└───────────────────────────────┘    └─────────────────────────────────┘
```

---

## 🛠️ Công Nghệ Sử Dụng

| Tầng | Công nghệ |
|---|---|
| **Backend** | Java 17 (LTS), Spring Boot 3.5.6 (Web, Data JPA, Security 6, Validation, Mail), Hibernate 6, Lombok, Guava, SpringDoc OpenAPI |
| **Database** | MySQL 8.0.42 (`TRANSACTION_READ_COMMITTED`, `ddl-auto=none` + `SchemaReadinessGuard`), H2 (cho test và chế độ demo H2 cô lập) |
| **Frontend** | Thymeleaf (`thymeleaf-extras-springsecurity6`), Bootstrap 5.3, Bootstrap Icons, Vanilla JS (ES6+) |
| **AI Microservice** | Python FastAPI, ChromaDB, Google Gemini (`gemini-3.1-flash-lite`), `sentence-transformers/all-MiniLM-L6-v2` *(repo riêng `Product-Comparison-RAG`)* |
| **Kiểm thử** | JUnit 5, Spring Boot Test / MockMvc, MySQL 8 InnoDB opt-in integration tests |

---

## 📂 Cấu Trúc Thư Mục

```text
LaptopStore/
├── database/migrations/mysql/        # Bộ migration SQL có kiểm soát (V4E..V5C1A), rollback & MANIFEST.sha256
├── docs/                             # Tài liệu đặc tả & hướng dẫn kỹ thuật bổ sung
├── scripts/                          # Script vận hành PowerShell & Python
│   ├── db_migrate.py                 # Công cụ kiểm tra & chạy migration MySQL an toàn
│   ├── setup-mysql-presentation.ps1  # Tạo schema bản sao laptopstore_presentation & tài khoản riêng
│   ├── start-mysql-presentation.ps1  # Chạy bản trình bày MySQL (cổng 8080, COD + QR mô phỏng)
│   ├── start-rag-presentation.ps1    # Chạy FastAPI AI RAG (cổng 8000, ChromaDB cô lập)
│   ├── backup-mysql-presentation.ps1 # Sao lưu schema trình bày
│   ├── restore-mysql-presentation.ps1# Khôi phục schema trình bày (tự tạo bản pre_restore)
│   ├── start-local-cod-otp.ps1       # Chạy profile thường + OTP cục bộ (chỉ COD)
│   └── start-presentation.ps1        # Chạy chế độ demo-test trên H2 trình diễn (cổng 8088)
├── src/
│   ├── main/java/com/laptopstore/laptopstore/
│   │   ├── assistant/                # Trợ lý AI kinh doanh cho Admin
│   │   ├── config/                   # Security, Guards (PresentationModeGuard, SchemaReadinessGuard, LocalOtpGate), Seeders
│   │   ├── Controller/               # MVC & REST Controllers (Client, Checkout, OTP, Webhook, Admin, RAG)
│   │   ├── dto/                      # Data Transfer Objects
│   │   ├── entity/                   # JPA Entities (31 bảng)
│   │   ├── enums/                    # OrderStatus, PaymentMethod, PaymentStatus, VoucherVisibility...
│   │   ├── Repository/               # Spring Data JPA Repositories
│   │   ├── security/                 # Custom UserDetailsService & AuthenticationProvider
│   │   ├── Service/                  # Nghiệp vụ lõi (Order, Pricing, VoucherWallet, Payment, RAG Sync...)
│   │   └── util/                     # Tiện ích
│   └── main/resources/
│       ├── application.properties                    # Cấu hình MySQL chuẩn (mặc định tắt thanh toán thật)
│       ├── application-mysql-presentation.properties # Profile trình bày MySQL cô lập
│       ├── application-demo-test.properties          # Profile demo-test dùng H2
│       ├── static/                                   # CSS, JS, hình ảnh
│       └── templates/                                # Giao diện Thymeleaf (Client & Admin)
├── src/test/java/                    # Bộ kiểm thử tự động H2 & MySQL opt-in
├── Dockerfile                        # Đóng gói container ứng dụng Spring Boot
└── pom.xml                           # Cấu hình Maven
```

---

## ⚙️ Hướng Dẫn Cài Đặt & Chạy Dự Án (Windows PowerShell)

### Yêu cầu môi trường
- **JDK 17+** (khuyến nghị JDK 17 LTS)
- **MySQL Server 8.0+** (cùng `mysql.exe` / `mysqldump.exe`)
- **Python 3.10+** (nếu chạy kèm microservice `Product-Comparison-RAG`)
- Không cần cài Maven sẵn (dùng wrapper `.\mvnw.cmd` đi kèm).

---

### Chế độ A: Bản Trình Bày MySQL Đầy Đủ Dữ Liệu (Khuyến nghị)
Chạy trên bản sao cô lập `laptopstore_presentation` (`127.0.0.1:8080`), hỗ trợ **COD** + **Thanh toán QR tham chiếu mô phỏng**, tách biệt hoàn toàn với `laptopstore_db` gốc (có `PresentationModeGuard` chặn ở Backend nếu trỏ nhầm `laptopstore_db`).

#### 1. Khởi tạo schema bản sao (chạy 1 lần đầu với tài khoản MySQL có quyền `root`)
```powershell
cd D:\LaptopStore
powershell -ExecutionPolicy Bypass -File ".\scripts\setup-mysql-presentation.ps1" -AdminUser root    
```
*(Script tạo schema `laptopstore_presentation`, schema test `laptopstore_presentation_test`, tài khoản ứng dụng riêng `laptopstore_pres_user` và lưu thông tin đăng nhập cục bộ ngoài Git tại `local_demo_data\mysql_presentation.env`.)*

#### 2. Khởi động dịch vụ (2 cửa sổ PowerShell)
- **Cửa sổ 1 – AI RAG FastAPI (`http://127.0.0.1:8000`, ChromaDB cô lập):**
  ```powershell
  cd D:\LaptopStore
  powershell -ExecutionPolicy Bypass -File ".\scripts\start-rag-presentation.ps1" -Port 8000
  ```
- **Cửa sổ 2 – Website Spring Boot (`http://127.0.0.1:8080/`):**
  ```powershell
  cd D:\LaptopStore
  powershell -ExecutionPolicy Bypass -File ".\scripts\start-mysql-presentation.ps1" -Port 8080 -EnableRag
  ```

#### 3. Sao lưu & Khôi phục bản trình bày
```powershell
# Sao lưu trạng thái hiện tại:
powershell -ExecutionPolicy Bypass -File ".\scripts\backup-mysql-presentation.ps1" -Label before_rehearsal

# Khôi phục về mốc sạch ban đầu (phải tắt Website cổng 8080 trước):
powershell -ExecutionPolicy Bypass -File ".\scripts\restore-mysql-presentation.ps1" -CleanBaseline
```

---

### Chế độ B: Profile Thường + OTP Cục Bộ (Chỉ COD trên `laptopstore_db`)
Dùng khi muốn chạy trực tiếp trên `laptopstore_db` mà vẫn khóa thanh toán trực tuyến (`OnlinePaymentGate = CLOSED`):
```powershell
cd D:\LaptopStore
powershell -ExecutionPolicy Bypass -File ".\scripts\start-local-cod-otp.ps1" -Port 8080
```

### Chế độ C: H2 Cô Lập (`demo-test`, cổng `8088`)
Không chạm vào MySQL, dùng file H2 trình diễn riêng:
```powershell
cd D:\LaptopStore
powershell -ExecutionPolicy Bypass -File ".\scripts\start-presentation.ps1" -Port 8088
```

### Chế độ D: Chạy bằng Docker
```bash
docker build -t laptopstore-app .
docker run -p 8080:8080 \
  -e DB_URL="jdbc:mysql://host.docker.internal:3306/laptopstore_db?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Ho_Chi_Minh&allowPublicKeyRetrieval=true&useSSL=false" \
  -e DB_USER=your_db_user \
  -e DB_PASS=your_db_password \
  laptopstore-app
```

---

## 🔒 An Toàn Dữ Liệu & Quản Lý Schema

- **Migration có kiểm soát:** Không dùng `hibernate.ddl-auto=update` trên MySQL (`application.properties` đặt `none` + `app.schema.guard.mode=fail`). Các thay đổi schema được thực hiện qua `scripts/db_migrate.py` kèm sao lưu và `MANIFEST.sha256`.
- **An toàn thanh toán:** `payment.sepay.webhook.mode` mặc định là `disabled` và `payment.sepay.real-payment-verified=false`. Không lưu khóa bí mật webhook hay mật khẩu DB vào mã nguồn/Git.

---

## 🧪 Kiểm Thử Tự Động

- **Chạy toàn bộ hồi quy H2 (không cần MySQL):**
  ```powershell
  cd D:\LaptopStore
  .\mvnw.cmd test
  ```
- **Chạy kiểm thử MySQL 8 InnoDB cô lập (trên `laptopstore_presentation_test`):**
  ```powershell
  .\mvnw.cmd test "-Dtest=MySqlPresentationIsolatedOptInTest" `
    "-Dit.presentation.mysql.url=jdbc:mysql://127.0.0.1:3306/laptopstore_presentation_test" `
    "-Dit.presentation.mysql.user=laptopstore_pres_user" `
    "-Dit.presentation.mysql.password=<MAT_KHAU_CUC_BO>"
  ```

---

## 🌐 Một Số Đường Dẫn Chính

| Nhóm | Đường dẫn | Mô tả |
|---|---|---|
| **Khách hàng** | `/`, `/products`, `/product/{id}`, `/compare` | Trang chủ, tìm kiếm/lọc, chi tiết biến thể, so sánh |
| **Ví & Mua hàng** | `/vouchers`, `/cart`, `/checkout`, `/checkout/buy-now` | Kho/ví voucher, giỏ hàng, Smart Voucher, đặt hàng |
| **OTP & Thanh toán** | `/otp/verify`, `/checkout/sepay`, `/orders/{id}` | Xác thực OTP, trang QR thanh toán, chi tiết & hủy đơn |
| **AI Chatbot** | `POST /api/ai/chat` | Hỏi đáp & gợi ý sản phẩm qua RAG Microservice |
| **Quản trị** | `/admin`, `/admin/orders`, `/admin/promotions`, `/admin/vouchers`, `/admin/reconciliation`, `/admin/analytics/overview`, `/admin/assistant` | Dashboard, đơn hàng, khuyến mãi, phát voucher, đối soát, BI & trợ lý AI |

---

## ✍️ Tác Giả

- **Tác giả:** Phạm Danh
- **GitHub:** [@danhpham28104](https://github.com/danhpham28104)
- **Repository:** [LaptopStore_DATN](https://github.com/danhpham28104/LaptopStore_DATN)

