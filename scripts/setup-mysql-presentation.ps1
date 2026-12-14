param(
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$AdminUser = "root",
    [string]$SourceDb = "laptopstore_db",
    [string]$TargetDb = "laptopstore_presentation",
    [string]$TestDb = "laptopstore_presentation_test",
    [string]$AppUser = "laptopstore_pres_user",
    [string]$DumpFile = "",
    [string]$BackupDir = "D:\Backups\laptopstore_mysql",
    [string]$EnvFile = "D:\LaptopStore\local_demo_data\mysql_presentation.env",
    [switch]$ForceOverwrite
)

$ErrorActionPreference = "Stop"

# --- Guardrails: never touch or overwrite laptopstore_db ---
$allowedTargets = @("laptopstore_presentation", "laptopstore_presentation_test")
if ($TargetDb.ToLowerInvariant() -eq "laptopstore_db" -or ($allowedTargets -notcontains $TargetDb.ToLowerInvariant())) {
    Write-Error "[CHAN] Schema dich '$TargetDb' khong hop le. Chi cho phep: $($allowedTargets -join ', ')."
    exit 1
}
if ($TestDb.ToLowerInvariant() -eq "laptopstore_db" -or ($allowedTargets -notcontains $TestDb.ToLowerInvariant())) {
    Write-Error "[CHAN] Schema kiem thu '$TestDb' khong hop le."
    exit 1
}
if ($AppUser.ToLowerInvariant() -eq "laptopstore_user" -or $AppUser.ToLowerInvariant() -eq "root") {
    Write-Error "[CHAN] Tai khoan ung dung trinh bay phai tach rieng, khong dung '$AppUser'."
    exit 1
}

function Find-MySqlBin([string]$ExeName) {
    $candidates = @(
        "C:\Program Files\MySQL\MySQL Server 8.0\bin\$ExeName",
        "C:\Program Files\MySQL\MySQL Workbench 8.0\$ExeName"
    )
    foreach ($p in $candidates) {
        if (Test-Path $p) { return $p }
    }
    $cmd = Get-Command $ExeName -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "Khong tim thay $ExeName. Hay kiem tra cai dat MySQL 8."
}

function Read-PlainFromSecure([System.Security.SecureString]$Sec) {
    $bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($Sec)
    try { return [System.Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
}

function New-StrongPassword([int]$Length = 24) {
    $chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789@#%_-+="
    $bytes = New-Object byte[] $Length
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $sb = New-Object System.Text.StringBuilder
    foreach ($b in $bytes) { [void]$sb.Append($chars[$b % $chars.Length]) }
    return $sb.ToString()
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

Write-Host "=== KHOI TAO BAN SAO MYSQL TRINH BAY ($TargetDb) ===" -ForegroundColor Cyan
Write-Host "Nguon:    ${MysqlHost}:${MysqlPort}/${SourceDb} (chi doc de dump/doi chieu)"
Write-Host "Dich:     ${MysqlHost}:${MysqlPort}/${TargetDb}"
Write-Host "Schema IT:${MysqlHost}:${MysqlPort}/${TestDb} (kiem thu MySQL co lap)"
Write-Host "App User: $AppUser (chi co quyen tren $TargetDb va $TestDb, KHONG co quyen tren $SourceDb)"
Write-Host "====================================================="

# 1. Nhap mat khau quan tri MySQL cuc bo (khong luu, khong in ra man hinh)
$adminSec = Read-Host "Nhap mat khau MySQL cua tai khoan quan tri '$AdminUser'" -AsSecureString
$adminPass = Read-PlainFromSecure $adminSec

# 2. Nhap hoac tu sinh mat khau cuc bo cho tai khoan trinh bay
$appSec = Read-Host "Nhap mat khau moi cho '$AppUser' (de trong de tu sinh ngau nhien va luu vao file env cuc bo ngoai Git)" -AsSecureString
$appPass = Read-PlainFromSecure $appSec
if ([string]::IsNullOrWhiteSpace($appPass)) {
    $appPass = New-StrongPassword 24
    Write-Host "[Info] Da tu sinh mat khau manh cho '$AppUser' (khong hien thi ra man hinh)." -ForegroundColor Gray
}

try {
    $env:MYSQL_PWD = $adminPass

    # Kiem tra ket noi quan tri
    $ver = & $mysql -N -h $MysqlHost -P $MysqlPort -u $AdminUser -e "SELECT VERSION();"
    if ($LASTEXITCODE -ne 0) { throw "Ket noi MySQL that bai voi tai khoan '$AdminUser'." }
    Write-Host "[OK] Ket noi MySQL $ver thanh cong." -ForegroundColor Green

    # 3. Bao ve schema dich neu da ton tai va co bang
    $existingTables = [int](& $mysql -N -h $MysqlHost -P $MysqlPort -u $AdminUser -e "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = '$TargetDb';")
    $presBackupDir = Join-Path $BackupDir "presentation"
    New-Item -ItemType Directory -Force -Path $presBackupDir | Out-Null

    if ($existingTables -gt 0) {
        if (-not $ForceOverwrite) {
            Write-Error "[BAO VE DU LIEU] Schema '$TargetDb' da ton tai voi $existingTables bang. Khong ghi de ngoai y muon. Neu ban chac chan muon tao lai, hay sao luu truoc va chay lai voi tham so -ForceOverwrite."
            exit 1
        }
        $tsPre = Get-Date -Format "yyyyMMdd_HHmmss"
        $safetyDump = Join-Path $presBackupDir "${TargetDb}_before_reinit_${tsPre}.sql"
        Write-Host "[Bao ve] Dang sao luu trang thai hien tai cua '$TargetDb' truoc khi ghi de..." -ForegroundColor Yellow
        & $mysqldump -h $MysqlHost -P $MysqlPort -u $AdminUser --single-transaction --no-tablespaces --routines --triggers --events --set-gtid-purged=OFF --default-character-set=utf8mb4 --result-file="$safetyDump" $TargetDb
        if ($LASTEXITCODE -ne 0) { throw "Sao luu an toan truoc khi ghi de that bai." }
        $safeHash = (Get-FileHash $safetyDump -Algorithm SHA256).Hash
        Write-Host "[Bao ve] Da luu ban an toan: $safetyDump (SHA256=$safeHash)" -ForegroundColor Yellow
    }

    # 4. Chuan bi file dump nhat quan tu laptopstore_db
    if ([string]::IsNullOrWhiteSpace($DumpFile)) {
        $latestDump = Get-ChildItem $BackupDir -Filter "${SourceDb}_source_for_presentation_*.sql" -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($latestDump) {
            $DumpFile = $latestDump.FullName
            Write-Host "[Info] Su dung ban dump nhat quan san co: $DumpFile" -ForegroundColor Cyan
        } else {
            New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null
            $tsDump = Get-Date -Format "yyyyMMdd_HHmmss"
            $DumpFile = Join-Path $BackupDir "${SourceDb}_source_for_presentation_${tsDump}.sql"
            Write-Host "[Info] Dang tao ban dump nhat quan tu '$SourceDb' -> $DumpFile ..." -ForegroundColor Cyan
            & $mysqldump -h $MysqlHost -P $MysqlPort -u $AdminUser --single-transaction --no-tablespaces --routines --triggers --events --set-gtid-purged=OFF --default-character-set=utf8mb4 --result-file="$DumpFile" $SourceDb
            if ($LASTEXITCODE -ne 0) { throw "mysqldump '$SourceDb' that bai." }
        }
    }
    if (-not (Test-Path $DumpFile)) { throw "Khong tim thay file dump: $DumpFile" }
    $dumpHash = (Get-FileHash $DumpFile -Algorithm SHA256).Hash
    Write-Host "[OK] Dump nguon: $DumpFile (SHA256=$dumpHash)" -ForegroundColor Green

    # 5. Tao schema dich, schema test co lap va tai khoan ung dung rieng
    $escapedPass = $appPass.Replace("\", "\\").Replace("'", "''")
    $initSql = @"
CREATE DATABASE IF NOT EXISTS ``$TargetDb`` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS ``$TestDb`` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER IF NOT EXISTS '$AppUser'@'127.0.0.1' IDENTIFIED BY '$escapedPass';
ALTER USER '$AppUser'@'127.0.0.1' IDENTIFIED BY '$escapedPass';
CREATE USER IF NOT EXISTS '$AppUser'@'localhost' IDENTIFIED BY '$escapedPass';
ALTER USER '$AppUser'@'localhost' IDENTIFIED BY '$escapedPass';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM '$AppUser'@'127.0.0.1';
REVOKE ALL PRIVILEGES, GRANT OPTION FROM '$AppUser'@'localhost';
GRANT ALL PRIVILEGES ON ``$TargetDb``.* TO '$AppUser'@'127.0.0.1';
GRANT ALL PRIVILEGES ON ``$TargetDb``.* TO '$AppUser'@'localhost';
GRANT ALL PRIVILEGES ON ``$TestDb``.* TO '$AppUser'@'127.0.0.1';
GRANT ALL PRIVILEGES ON ``$TestDb``.* TO '$AppUser'@'localhost';
FLUSH PRIVILEGES;
"@
    if ($existingTables -gt 0 -and $ForceOverwrite) {
        $initSql = "DROP DATABASE IF EXISTS ``$TargetDb``;`n" + $initSql
    }
    $initSql | & $mysql -h $MysqlHost -P $MysqlPort -u $AdminUser
    if ($LASTEXITCODE -ne 0) { throw "Khoi tao schema / tai khoan ung dung that bai." }
    Write-Host "[OK] Da tao schema '$TargetDb', '$TestDb' va cap quyen rieng cho '$AppUser'." -ForegroundColor Green

    # 6. Khoi phuc dump vao schema dich (truyen truc tiep byte UTF-8, tranh loi encoding PowerShell 5.1)
    Write-Host "[Info] Dang khoi phuc dump vao '$TargetDb'..." -ForegroundColor Cyan
    Invoke-MySqlRestoreFile -MysqlExe $mysql -HostName $MysqlHost -PortNum $MysqlPort -UserName $AdminUser -Db $TargetDb -SqlPath $DumpFile
    Write-Host "[OK] Da khoi phuc du lieu vao '$TargetDb'." -ForegroundColor Green

    # 7. Luu thong tin ket noi vao file env cuc bo ngoai Git + khoa quyen ACL chi chu tai khoan Windows
    $envDir = Split-Path -Parent $EnvFile
    New-Item -ItemType Directory -Force -Path $envDir | Out-Null
    $envLines = @(
        "# Local MySQL presentation credentials (gitignored - NEVER commit)",
        "PRESENTATION_DB_HOST=$MysqlHost",
        "PRESENTATION_DB_PORT=$MysqlPort",
        "PRESENTATION_DB_NAME=$TargetDb",
        "PRESENTATION_TEST_DB_NAME=$TestDb",
        "PRESENTATION_DB_USER=$AppUser",
        "PRESENTATION_DB_PASS=$appPass"
    )
    [System.IO.File]::WriteAllLines($EnvFile, $envLines, [System.Text.UTF8Encoding]::new($false))
    try {
        $me = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name
        & icacls $EnvFile /inheritance:r /grant:r "${me}:(R,W)" | Out-Null
    } catch {}
    Write-Host "[OK] Da luu cau hinh ket noi cuc bo (ngoai Git) tai: $EnvFile" -ForegroundColor Green

    # 8. Doi chieu so bang & chi so chinh giua nguon va dich
    Write-Host "`n--- DOI CHIEU NGUON ($SourceDb) <-> DICH ($TargetDb) ---" -ForegroundColor Cyan
    $srcTbls = & $mysql -N -h $MysqlHost -P $MysqlPort -u $AdminUser $SourceDb -e "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA='$SourceDb' ORDER BY TABLE_NAME;"
    $dstTbls = & $mysql -N -h $MysqlHost -P $MysqlPort -u $AdminUser $TargetDb -e "SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA='$TargetDb' ORDER BY TABLE_NAME;"
    Write-Host ("So bang: nguon={0}, dich={1}" -f $srcTbls.Count, $dstTbls.Count)
    if ($srcTbls.Count -ne $dstTbls.Count) { throw "So luong bang khong khop!" }

    $mismatches = 0
    foreach ($t in $srcTbls) {
        $c1 = & $mysql -N -h $MysqlHost -P $MysqlPort -u $AdminUser -e "SELECT COUNT(*) FROM ``$SourceDb``.``$t``;"
        $c2 = & $mysql -N -h $MysqlHost -P $MysqlPort -u $AdminUser -e "SELECT COUNT(*) FROM ``$TargetDb``.``$t``;"
        if ($c1 -ne $c2) {
            Write-Host ("[LECH] {0}: nguon={1}, dich={2}" -f $t, $c1, $c2) -ForegroundColor Red
            $mismatches++
        }
    }
    if ($mismatches -gt 0) { throw "Phat hien $mismatches bang lech so dong!" }
    Write-Host "[OK] 100% ($($srcTbls.Count)/$($srcTbls.Count)) bang khop chinh xac so dong!" -ForegroundColor Green

    # 9. Tao ngay ban sao luu moc sach ban dau cho laptopstore_presentation
    $tsClean = Get-Date -Format "yyyyMMdd_HHmmss"
    $cleanBackup = Join-Path $presBackupDir "${TargetDb}_clean_baseline_${tsClean}.sql"
    & $mysqldump -h $MysqlHost -P $MysqlPort -u $AdminUser --single-transaction --no-tablespaces --routines --triggers --events --set-gtid-purged=OFF --default-character-set=utf8mb4 --result-file="$cleanBackup" $TargetDb
    if ($LASTEXITCODE -ne 0) { throw "Khong tao duoc ban sao luu moc sach cho '$TargetDb'." }
    $cleanHash = (Get-FileHash $cleanBackup -Algorithm SHA256).Hash
    Write-Host "[OK] Ban sao luu trang thai trinh bay sach: $cleanBackup (SHA256=$cleanHash)" -ForegroundColor Green
}
finally {
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
    $adminPass = $null
    $appPass = $null
}

Write-Host "`n[HOAN TAT] San sang chay ban trinh bay MySQL:" -ForegroundColor Green
Write-Host "  powershell -ExecutionPolicy Bypass -File `".\scripts\start-mysql-presentation.ps1`" -Port 8080 -EnableRag"
