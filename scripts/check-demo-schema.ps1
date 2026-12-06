<#
.SYNOPSIS
  [DEMO-4E-B] Kiểm tra schema file H2 demo (profile demo-test) TRƯỚC khi chạy ứng dụng – CHỈ ĐỌC.

.DESCRIPTION
  Mở file H2 ở chế độ ACCESS_MODE_DATA=r (H2 từ chối mọi lệnh ghi) và chạy
  database\migrations\h2\check_demo_schema.sql:
    - orderitem.unit_cost có đúng DECIMAL/NUMERIC(19,2), cho phép NULL
    - UNIQUE(orders.order_code) có mặt
    - không có mã đơn trùng
    - số liệu đối chiếu Order / OrderItem / Payment
  Không kết nối MySQL. Phải TẮT ứng dụng demo-test trước (H2 khóa file khi app đang chạy).

.EXAMPLE
  cd D:\LaptopStore
  powershell -ExecutionPolicy Bypass -File .\scripts\check-demo-schema.ps1
#>
param(
    [string]$DbBase = (Join-Path $PSScriptRoot '..\target\demo_test_db\laptopstore_demo_test')
)
$ErrorActionPreference = 'Stop'

$DbBase = [System.IO.Path]::GetFullPath($DbBase)
$mvFile = "$DbBase.mv.db"
if (-not (Test-Path $mvFile)) {
    Write-Host "Chua co file H2 demo: $mvFile"
    Write-Host "Lan chay demo-test dau tien se tao moi (Hibernate tao bang, migration 4E bo qua vi DB moi)."
    exit 0
}

$h2Root = Join-Path $env:USERPROFILE '.m2\repository\com\h2database\h2'
$h2Jar = Get-ChildItem $h2Root -Recurse -Filter 'h2-*.jar' -ErrorAction SilentlyContinue |
         Where-Object { $_.Name -notlike '*sources*' } |
         Sort-Object FullName -Descending | Select-Object -First 1
if (-not $h2Jar) {
    throw "Khong tim thay h2-*.jar trong $h2Root. Hay chay '.\mvnw.cmd -q -DskipTests compile' mot lan de Maven tai thu vien."
}

$script = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\database\migrations\h2\check_demo_schema.sql'))
$url = "jdbc:h2:file:$($DbBase -replace '\\','/');MODE=MySQL;DATABASE_TO_UPPER=false;ACCESS_MODE_DATA=r;IFEXISTS=TRUE"

Write-Host "H2 jar : $($h2Jar.FullName)"
Write-Host "DB file: $mvFile (chi doc)"
# Khong truyen -password: mac dinh la chuoi rong (PowerShell 5 bo qua tham so rong khi goi chuong trinh ngoai)
& java -cp $h2Jar.FullName org.h2.tools.RunScript -url $url -user sa -script $script -showResults
if ($LASTEXITCODE -ne 0) {
    throw "Kiem tra that bai (ma $LASTEXITCODE). Neu bao 'Database may be already in use' thi hay tat ung dung demo-test truoc."
}
Write-Host ""
Write-Host "Doc ket qua: dong unit_cost phai la 'NUMERIC 19 2 YES'; phai co mot dong UNIQUE order_code; truy van ma trung phai rong."
