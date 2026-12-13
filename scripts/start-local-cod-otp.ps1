param(
    [int]$Port = 8080,
    [string]$H2DbBase = "",
    [switch]$EnableRag
)

$ErrorActionPreference = "Stop"
$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Set-Location $ProjectRoot

$env:LOCAL_OTP_ENABLED = "true"
$ragSync = if ($EnableRag) { "true" } else { "false" }

$springArgs = @(
    "--server.address=127.0.0.1",
    "--server.port=$Port",
    "--app.local.otp.enabled=true",
    "--app.demo.isolated=false",
    "--app.demo.otp.enabled=false",
    "--app.demo.payment.enabled=false",
    "--payment.sepay.webhook.mode=disabled",
    "--app.rag.sync-on-startup=$ragSync"
)

if (-not [string]::IsNullOrWhiteSpace($H2DbBase)) {
    $norm = ($H2DbBase -replace '\\', '/')
    $springArgs += @(
        "--spring.datasource.url=jdbc:h2:file:${norm};MODE=MySQL;DATABASE_TO_UPPER=false",
        "--spring.datasource.username=sa",
        "--spring.datasource.password=",
        "--spring.datasource.driver-class-name=org.h2.Driver",
        "--spring.jpa.properties.hibernate.dialect=com.laptopstore.laptopstore.config.schema.H2MixedCaseDialect",
        "--app.seed.demo=false"
    )
    $sourceLabel = "H2 file: $norm (che do thuong, khong co lap)"
} else {
    $sourceLabel = "Profile thuong mac dinh (MySQL theo application.properties / DB_URL)"
}

Write-Host "=== KHOI DONG LAPTOPSTORE – CHE DO 1: PROFILE THUONG + OTP CUC BO (D-12) ===" -ForegroundColor Cyan
Write-Host "URL:        http://127.0.0.1:$Port (rang buoc loopback)"
Write-Host "Nguon DB:   $sourceLabel"
Write-Host "Thanh toan: SePay DONG (OnlinePaymentGate = CLOSED), chi dat don COD"
Write-Host "SePay that: BLOCKED FOR REAL PAYMENT"
Write-Host "=============================================================================="

& .\mvnw.cmd spring-boot:run "-Dspring-boot.run.arguments=$($springArgs -join ' ')"
