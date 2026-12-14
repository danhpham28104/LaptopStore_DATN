param(
    [string]$BackupFile = "",
    [switch]$Latest,
    [switch]$CleanBaseline,
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$DbName = "laptopstore_presentation",
    [int]$AppPort = 8080,
    [string]$BackupDir = "D:\Backups\laptopstore_mysql\presentation",
    [string]$EnvFile = "D:\LaptopStore\local_demo_data\mysql_presentation.env"
)

$ErrorActionPreference = "Stop"
$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path

# --- 1. Bao ve schema: TUYET DOI cam laptopstore_db ---
$allowedDbs = @("laptopstore_presentation", "laptopstore_presentation_test")
if ([string]::IsNullOrWhiteSpace($DbName) -or $DbName.ToLowerInvariant() -eq "laptopstore_db" -or ($allowedDbs -notcontains $DbName.ToLowerInvariant())) {
    Write-Error "[CHAN KHOI PHUC] Chi cho phep khoi phuc vao: $($allowedDbs -join ', '). Cam chay tren '$DbName'."
    exit 1
}

# --- 2. Yeu cau ung dung ngung ghi truoc khi khoi phuc ---
$pidFile = Join-Path $ProjectRoot "local_demo_data\mysql_presentation_app.pid"
$appListening = Get-NetTCPConnection -LocalPort $AppPort -State Listen -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -Unique
if ($appListening) {
    Write-Error "[CHAN KHOI PHUC] Cong $AppPort dang co ung dung chay (PID=$($appListening -join ', ')). Hay tat ung dung trinh bay de ngung ghi truoc khi khoi phuc '$DbName'."
    exit 1
}
if (Test-Path $pidFile) {
    $recPid = (Get-Content $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($recPid -match '^\d+$' -and (Get-Process -Id ([int]$recPid) -ErrorAction SilentlyContinue)) {
        Write-Error "[CHAN KHOI PHUC] Tien trinh ung dung trinh bay (PID=$recPid) van dang chay. Hay tat ung dung truoc khi khoi phuc."
        exit 1
    }
}

# --- 3. Chon file sao luu ---
if ($CleanBaseline) {
    $obj = Get-ChildItem $BackupDir -Filter "${DbName}_clean_baseline_*.sql" -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $obj) { Write-Error "[LOI] Khong tim thay ban sao luu moc sach (${DbName}_clean_baseline_*.sql) trong $BackupDir"; exit 1 }
    $BackupFile = $obj.FullName
} elseif ($Latest) {
    $obj = Get-ChildItem $BackupDir -Filter "${DbName}_*.sql" -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notlike "*_pre_restore_*" } |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $obj) { Write-Error "[LOI] Khong tim thay file sao luu trong $BackupDir"; exit 1 }
    $BackupFile = $obj.FullName
}

if ([string]::IsNullOrWhiteSpace($BackupFile) -or -not (Test-Path $BackupFile)) {
    Write-Error "Hay chi dinh -BackupFile <duong dan>, -CleanBaseline hoac -Latest."
    exit 1
}

function Find-MySqlBin([string]$ExeName) {
    $candidates = @(
        "C:\Program Files\MySQL\MySQL Server 8.0\bin\$ExeName",
        "C:\Program Files\MySQL\MySQL Workbench 8.0\$ExeName"
    )
    foreach ($p in $candidates) { if (Test-Path $p) { return $p } }
    $cmd = Get-Command $ExeName -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "Khong tim thay $ExeName."
}

$localCfg = @{}
if (Test-Path $EnvFile) {
    foreach ($line in Get-Content $EnvFile) {
        $t = $line.Trim()
        if ($t -eq "" -or $t.StartsWith("#")) { continue }
        $i = $t.IndexOf('=')
        if ($i -gt 0) { $localCfg[$t.Substring(0, $i).Trim()] = $t.Substring($i + 1).Trim() }
    }
}

$dbUser = if ($env:PRESENTATION_DB_USER) { $env:PRESENTATION_DB_USER } elseif ($localCfg.ContainsKey("PRESENTATION_DB_USER")) { $localCfg["PRESENTATION_DB_USER"] } else { "laptopstore_pres_user" }
$dbPass = if ($env:PRESENTATION_DB_PASS) { $env:PRESENTATION_DB_PASS } elseif ($localCfg.ContainsKey("PRESENTATION_DB_PASS")) { $localCfg["PRESENTATION_DB_PASS"] } else { "" }
if ([string]::IsNullOrWhiteSpace($dbPass)) {
    $sec = Read-Host "Nhap mat khau MySQL cho '$dbUser'" -AsSecureString
    $bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try { $dbPass = [System.Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

function Invoke-MySqlRestoreFile([string]$MysqlExe, [string]$HostName, [int]$PortNum, [string]$UserName, [string]$Db, [string]$SqlPath) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $MysqlExe
    $psi.Arguments = "-h $HostName -P $PortNum -u $UserName --default-character-set=utf8mb4 $Db"
    $psi.UseShellExecute = $false
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardError = $true
    $psi.RedirectStandardOutput = $true
    $proc = [System.Diagnostics.Process]::Start($psi)
    try {
        $fs = [System.IO.File]::OpenRead($SqlPath)
        try { $fs.CopyTo($proc.StandardInput.BaseStream) }
        finally { $fs.Dispose() }
        $proc.StandardInput.BaseStream.Flush()
        $proc.StandardInput.Close()
        $stderr = $proc.StandardError.ReadToEnd()
        $proc.WaitForExit()
        if ($proc.ExitCode -ne 0) {
            throw "mysql restore that bai (exit=$($proc.ExitCode)): $stderr"
        }
    } finally {
        $proc.Dispose()
    }
}

$mysql = Find-MySqlBin "mysql.exe"
$mysqldump = Find-MySqlBin "mysqldump.exe"

Write-Host "=== KHOI PHUC BAN TRINH BAY MYSQL ($DbName) ===" -ForegroundColor Yellow
Write-Host "LUU Y: Khoi phuc se dua du lieu '$DbName' ve dung thoi diem ban sao luu:" -ForegroundColor Yellow
Write-Host "       $BackupFile" -ForegroundColor White
Write-Host "       Moi thay doi phat sinh sau moc do se duoc sao luu an toan truoc khi thuc hien." -ForegroundColor Yellow

try {
    $env:MYSQL_PWD = $dbPass

    # 4. Sao luu trang thai hien tai truoc khi khoi phuc
    New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null
    $ts = Get-Date -Format "yyyyMMdd_HHmmss"
    $safetyFile = Join-Path $BackupDir "${DbName}_pre_restore_${ts}.sql"
    Write-Host "[1/3] Sao luu trang thai hien tai -> $safetyFile ..." -ForegroundColor Cyan
    & $mysqldump -h $MysqlHost -P $MysqlPort -u $dbUser --single-transaction --no-tablespaces --routines --triggers --events --set-gtid-purged=OFF --default-character-set=utf8mb4 --result-file="$safetyFile" $DbName
    if ($LASTEXITCODE -ne 0) { throw "Sao luu truoc khoi phuc that bai. Da huy thao tac khoi phuc." }
    $safetyHash = (Get-FileHash $safetyFile -Algorithm SHA256).Hash
    Write-Host "  [OK] Ban an toan: $safetyFile (SHA256=$safetyHash)" -ForegroundColor Green

    # 5. Xoa sach cac bang hien co trong schema dich roi nap lai dump (tranh bang du thua)
    Write-Host "[2/3] Dang khoi phuc dump vao '$DbName'..." -ForegroundColor Cyan
    $existingTables = & $mysql -N -h $MysqlHost -P $MysqlPort -u $dbUser $DbName -e "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA='$DbName';"
    if ($existingTables) {
        $dropStmts = @("SET FOREIGN_KEY_CHECKS=0;")
        foreach ($t in $existingTables) { $dropStmts += "DROP TABLE IF EXISTS ``$t``;" }
        $dropStmts += "SET FOREIGN_KEY_CHECKS=1;"
        ($dropStmts -join "`n") | & $mysql -h $MysqlHost -P $MysqlPort -u $dbUser $DbName
        if ($LASTEXITCODE -ne 0) { throw "Khong don duoc bang cu trong '$DbName'." }
    }

    Invoke-MySqlRestoreFile -MysqlExe $mysql -HostName $MysqlHost -PortNum $MysqlPort -UserName $dbUser -Db $DbName -SqlPath $BackupFile

    # 6. Kiem tra nhanh sau khoi phuc
    Write-Host "[3/3] Kiem tra nhanh sau khoi phuc:" -ForegroundColor Cyan
    & $mysql -h $MysqlHost -P $MysqlPort -u $dbUser $DbName -e "SELECT COUNT(*) AS tables_cnt FROM information_schema.TABLES WHERE TABLE_SCHEMA='$DbName'; SELECT COUNT(*) AS orders_cnt, COALESCE(SUM(total_amount),0) AS sum_total FROM orders; SELECT COUNT(*) AS products_cnt, COALESCE(SUM(stock),0) AS sum_stock, COALESCE(SUM(reserved_stock),0) AS sum_reserved FROM product; SELECT COUNT(*) AS vouchers_cnt FROM voucher; SELECT COUNT(*) AS user_voucher_cnt FROM user_voucher;"
}
finally {
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
}

Write-Host "`n[KHOI PHUC THANH CONG] Da dua '$DbName' ve moc: $BackupFile" -ForegroundColor Green
Write-Host "Buoc tiep theo (dong bo lai du lieu RAG sau khoi phuc):" -ForegroundColor Cyan
Write-Host "  1) Bat AI RAG:  powershell -ExecutionPolicy Bypass -File `".\scripts\start-rag-presentation.ps1`" -Port 8000"
Write-Host "  2) Bat Website: powershell -ExecutionPolicy Bypass -File `".\scripts\start-mysql-presentation.ps1`" -Port 8080 -EnableRag"
Write-Host "     (Co -EnableRag se tu dong goi RagStartupSync dong bo toan bo san pham & gia tu $DbName sang ChromaDB rieng.)"
