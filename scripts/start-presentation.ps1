param(
    [string]$DbDir = "D:\LaptopStore\local_demo_data\presentation_db",
    [string]$DbName = "laptopstore_presentation",
    [int]$Port = 8088,
    [switch]$EnableRag
)

$ErrorActionPreference = "Stop"
$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Set-Location $ProjectRoot

$DbBase = Join-Path $DbDir $DbName
$MvFile = "$DbBase.mv.db"
if (-not (Test-Path $MvFile)) {
    Write-Error "[LOI] Chua co DB trinh dien tai: $MvFile`nHay chay .\scripts\build-presentation-db.ps1 truoc."
    exit 1
}

$UploadDir = Join-Path $ProjectRoot "local_demo_data\presentation_uploads"
New-Item -ItemType Directory -Force -Path $UploadDir | Out-Null
$BackupDir = Join-Path $DbDir "backups"
New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null

$h2Url = "jdbc:h2:file:$($DbBase -replace '\\','/');MODE=MySQL;DATABASE_TO_UPPER=false"
$backupUrl = ($BackupDir -replace '\\', '/')
$uploadUrl = ($UploadDir -replace '\\', '/')
$ragSync = if ($EnableRag) { "true" } else { "false" }

if (-not $env:SEPAY_WEBHOOK_SECRET) {
    # Khoa tam trong phien cho webhook SePay mo phong cuc bo (khong luu ra file / Git)
    $env:SEPAY_WEBHOOK_SECRET = "local_presentation_demo_secret_" + (Get-Date -Format "yyyyMMddHHmmss")
}

# Co lap tuyet doi voi phien COD cuc bo truoc do (tranh env LOCAL_OTP_ENABLED=true anh huong trinh dien)
$env:LOCAL_OTP_ENABLED = "false"

Write-Host "=== KHOI DONG LAPTOPSTORE TRINH DIEN (demo-test + H2 rieng) ===" -ForegroundColor Cyan
Write-Host "URL:        http://127.0.0.1:$Port"
Write-Host "DB:         $MvFile"
Write-Host "Che do:     demo-test (OTP Demo + SePay mo phong, Local OTP TAT)"
Write-Host "SePay that: BLOCKED FOR REAL PAYMENT (chi dung SePay mo phong / webhook cuc bo)"
Write-Host "==================================================================="

$springArgs = @(
    "--server.address=127.0.0.1",
    "--server.port=$Port",
    "--spring.datasource.url=$h2Url",
    "--app.schema.h2-migrations.backup-dir=$backupUrl",
    "--app.upload.dir=$uploadUrl",
    "--app.seed.demo=false",
    "--app.rag.sync-on-startup=$ragSync",
    "--app.local.otp.enabled=false",
    "--app.demo.isolated=true",
    "--app.demo.otp.enabled=true",
    "--app.demo.payment.enabled=true",
    "--payment.sepay.webhook.mode=demo"
)

& .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=demo-test" "-Dspring-boot.run.arguments=$($springArgs -join ' ')"
