param(
    [int]$Port = 8080,
    [switch]$EnableRag,
    [string]$RagUrl = "http://127.0.0.1:8000",
    [string]$DbHost = "127.0.0.1",
    [int]$DbPort = 3306,
    [string]$DbName = "laptopstore_presentation",
    [string]$EnvFile = "D:\LaptopStore\local_demo_data\mysql_presentation.env"
)

$ErrorActionPreference = "Stop"
$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Set-Location $ProjectRoot

# --- 1. Chot chan ten database ngay tu script (ket hop PresentationModeGuard o Backend Java) ---
$allowedDbs = @("laptopstore_presentation", "laptopstore_presentation_test")
if ([string]::IsNullOrWhiteSpace($DbName) -or $DbName.ToLowerInvariant() -eq "laptopstore_db" -or ($allowedDbs -notcontains $DbName.ToLowerInvariant())) {
    Write-Error "[CHAN KHOI DONG] Database '$DbName' khong duoc phep cho che do trinh bay MySQL. Chi cho phep: $($allowedDbs -join ', ')."
    exit 1
}

# --- 2. Doc thong tin dang nhap tu bien moi truong hoac file env cuc bo ngoai Git ---
$localCfg = @{}
if (Test-Path $EnvFile) {
    foreach ($line in Get-Content $EnvFile) {
        $trimmed = $line.Trim()
        if ($trimmed -eq "" -or $trimmed.StartsWith("#")) { continue }
        $idx = $trimmed.IndexOf('=')
        if ($idx -gt 0) {
            $k = $trimmed.Substring(0, $idx).Trim()
            $v = $trimmed.Substring($idx + 1).Trim()
            $localCfg[$k] = $v
        }
    }
}

$dbUser = if ($env:PRESENTATION_DB_USER) { $env:PRESENTATION_DB_USER } elseif ($localCfg.ContainsKey("PRESENTATION_DB_USER")) { $localCfg["PRESENTATION_DB_USER"] } else { "laptopstore_pres_user" }
$dbPass = if ($env:PRESENTATION_DB_PASS) { $env:PRESENTATION_DB_PASS } elseif ($localCfg.ContainsKey("PRESENTATION_DB_PASS")) { $localCfg["PRESENTATION_DB_PASS"] } else { "" }

if ([string]::IsNullOrWhiteSpace($dbPass)) {
    $sec = Read-Host "Nhap mat khau MySQL cho '$dbUser' (database $DbName)" -AsSecureString
    $bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try { $dbPass = [System.Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}
if ([string]::IsNullOrWhiteSpace($dbPass)) {
    Write-Error "[LOI] Thieu mat khau cho tai khoan '$dbUser'. Hay chay .\scripts\setup-mysql-presentation.ps1 hoac dat bien moi truong PRESENTATION_DB_PASS."
    exit 1
}

# --- 3. Kiem tra tien trinh chiem cong: CHI dung tien trinh do chinh phien nay khoi dong ---
$stateDir = Join-Path $ProjectRoot "local_demo_data"
New-Item -ItemType Directory -Force -Path $stateDir | Out-Null
$pidFile = Join-Path $stateDir "mysql_presentation_app.pid"

$listeners = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -Unique
if ($listeners) {
    $recordedPid = $null
    if (Test-Path $pidFile) {
        $rawPid = (Get-Content $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
        if ($rawPid -match '^\d+$') { $recordedPid = [int]$rawPid }
    }
    foreach ($ownerPid in $listeners) {
        $proc = Get-Process -Id $ownerPid -ErrorAction SilentlyContinue
        $procName = if ($proc) { $proc.ProcessName } else { "unknown" }
        $isOurSession = ($recordedPid -ne $null -and $ownerPid -eq $recordedPid -and ($procName -match '^(java|javaw)$'))
        if ($isOurSession) {
            Write-Host "[Info] Dang dung tien trinh LaptopStore trinh bay truoc do (PID=$ownerPid) tren cong $Port..." -ForegroundColor Yellow
            Stop-Process -Id $ownerPid -Force -ErrorAction SilentlyContinue
            Start-Sleep -Seconds 2
        } else {
            Write-Host "[LOI CONG $Port DANG BI CHIEM]" -ForegroundColor Red
            Write-Host "  PID:      $ownerPid" -ForegroundColor Red
            Write-Host "  Tien trinh: $procName" -ForegroundColor Red
            Write-Host "  Script CHI tu dong dung tien trinh do chinh phien trinh bay khoi dong." -ForegroundColor Yellow
            Write-Host "  Cach xu ly:" -ForegroundColor Cyan
            Write-Host "    1) Neu dung la tien trinh cu cua ban: Stop-Process -Id $ownerPid" -ForegroundColor White
            Write-Host "    2) Hoac chay o cong khac: .\scripts\start-mysql-presentation.ps1 -Port 8081" -ForegroundColor White
            exit 1
        }
    }
}

# --- 4. Cach ly tuyet doi bien moi truong khoi cac che do khac ---
$jdbcUrl = "jdbc:mysql://${DbHost}:${DbPort}/${DbName}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Ho_Chi_Minh&allowPublicKeyRetrieval=true&useSSL=false"
$ragSync = if ($EnableRag) { "true" } else { "false" }
$uploadDir = (Join-Path $ProjectRoot "local_demo_data\mysql_presentation_uploads")
New-Item -ItemType Directory -Force -Path $uploadDir | Out-Null
$uploadNorm = ($uploadDir -replace '\\', '/')

$env:PRESENTATION_DB_HOST = $DbHost
$env:PRESENTATION_DB_PORT = "$DbPort"
$env:PRESENTATION_DB_NAME = $DbName
$env:PRESENTATION_DB_URL = $jdbcUrl
$env:PRESENTATION_DB_USER = $dbUser
$env:PRESENTATION_DB_PASS = $dbPass
$env:DB_NAME = $DbName
$env:DB_URL = $jdbcUrl
$env:DB_USER = $dbUser
$env:DB_USERNAME = $dbUser
$env:DB_PASS = $dbPass
$env:DB_PASSWORD = $dbPass
$env:LOCAL_OTP_ENABLED = "false"
$env:SEPAY_WEBHOOK_MODE = "disabled"
$env:SEPAY_REAL_PAYMENT_VERIFIED = "false"
$env:SEPAY_WEBHOOK_SECRET = ""
$env:JPA_DDL_AUTO = "none"
$env:SCHEMA_GUARD_MODE = "fail"
$env:RAG_SERVICE_URL = $RagUrl
$env:APP_RAG_SYNC_ON_STARTUP = $ragSync

$springArgs = @(
    "--server.address=127.0.0.1",
    "--server.port=$Port",
    "--app.presentation.mysql.enabled=true",
    "--app.presentation.allowed-databases=laptopstore_presentation,laptopstore_presentation_test",
    "--spring.datasource.url=$jdbcUrl",
    "--spring.jpa.hibernate.ddl-auto=none",
    "--app.schema.guard.mode=fail",
    "--app.seed.demo=false",
    "--demo.admin.enabled=false",
    "--app.demo.isolated=true",
    "--app.demo.otp.enabled=true",
    "--app.demo.payment.enabled=true",
    "--app.local.otp.enabled=false",
    "--payment.sepay.webhook.mode=disabled",
    "--payment.sepay.real-payment-verified=false",
    "--payment.sepay.webhook-secret=",
    "--payment.sepay.va-account=",
    "--payment.sepay.bank-code=",
    "--payment.sepay.qr-base-url=",
    "--app.upload.dir=$uploadNorm",
    "--rag.service.url=$RagUrl",
    "--app.rag.sync-on-startup=$ragSync"
)

Write-Host "=== KHOI DONG LAPTOPSTORE – BAN TRINH BAY MYSQL DAY DU DU LIEU ===" -ForegroundColor Cyan
Write-Host "URL:        http://127.0.0.1:$Port/ (rang buoc loopback)"
Write-Host "Database:   ${DbHost}:${DbPort}/${DbName} (tai khoan: $dbUser)"
Write-Host "Thanh toan: COD + Thanh toan QR mo phong (khong lien ket ngan hang that)"
Write-Host "OTP:        OTP hien thi tren man hinh (che do co lap, khong gui SMS that)"
Write-Host "Webhook:    DISABLED (thanh toan ngan hang that BLOCKED FOR REAL PAYMENT)"
Write-Host "AI RAG:     $RagUrl (dong bo khi khoi dong: $ragSync)"
Write-Host "==================================================================="

# Ghi nhan PID tien trinh Spring Boot Java khi mo cong de ho tro dung an toan o lan chay sau
$watcherJob = Start-Job -ScriptBlock {
    param($targetPort, $targetPidFile)
    for ($i = 0; $i -lt 90; $i++) {
        Start-Sleep -Seconds 1
        $p = Get-NetTCPConnection -LocalPort $targetPort -State Listen -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -First 1
        if ($p) {
            Set-Content -Path $targetPidFile -Value "$p" -Encoding ASCII
            break
        }
    }
} -ArgumentList $Port, $pidFile

try {
    & .\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=mysql-presentation" "-Dspring-boot.run.arguments=$($springArgs -join ' ')"
}
finally {
    Stop-Job $watcherJob -ErrorAction SilentlyContinue | Out-Null
    Remove-Job $watcherJob -Force -ErrorAction SilentlyContinue | Out-Null
    Remove-Item $pidFile -Force -ErrorAction SilentlyContinue
}
