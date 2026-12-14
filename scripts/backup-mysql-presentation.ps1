param(
    [string]$Label = "manual",
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 3306,
    [string]$DbName = "laptopstore_presentation",
    [string]$BackupDir = "D:\Backups\laptopstore_mysql\presentation",
    [string]$EnvFile = "D:\LaptopStore\local_demo_data\mysql_presentation.env"
)

$ErrorActionPreference = "Stop"

$allowedDbs = @("laptopstore_presentation", "laptopstore_presentation_test")
if ([string]::IsNullOrWhiteSpace($DbName) -or $DbName.ToLowerInvariant() -eq "laptopstore_db" -or ($allowedDbs -notcontains $DbName.ToLowerInvariant())) {
    Write-Error "[CHAN] Script nay chi sao luu ban trinh bay ($($allowedDbs -join ', ')), khong chay tren '$DbName'."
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

$mysqldump = Find-MySqlBin "mysqldump.exe"
New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null
$safeLabel = ($Label -replace '[^a-zA-Z0-9_-]', '_')
$ts = Get-Date -Format "yyyyMMdd_HHmmss"
$dest = Join-Path $BackupDir "${DbName}_${safeLabel}_${ts}.sql"

try {
    $env:MYSQL_PWD = $dbPass
    & $mysqldump -h $MysqlHost -P $MysqlPort -u $dbUser --single-transaction --no-tablespaces --routines --triggers --events --set-gtid-purged=OFF --default-character-set=utf8mb4 --result-file="$dest" $DbName
    if ($LASTEXITCODE -ne 0) { throw "mysqldump that bai (exit=$LASTEXITCODE)." }
}
finally {
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
}

$tail = (Get-Content $dest -Tail 3) -join " "
if ($tail -notmatch "Dump completed") {
    throw "File dump khong co dau 'Dump completed': $dest"
}
$size = (Get-Item $dest).Length
$hash = (Get-FileHash $dest -Algorithm SHA256).Hash
Write-Host "[SAO LUU THANH CONG] $dest" -ForegroundColor Green
Write-Host "  Schema: $DbName | Size: $size bytes | SHA256: $hash" -ForegroundColor Cyan
