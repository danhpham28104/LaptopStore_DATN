param(
    [string]$DbDir = "D:\LaptopStore\local_demo_data\presentation_db",
    [string]$DbName = "laptopstore_presentation",
    [string]$Label = "manual"
)

$ErrorActionPreference = "Stop"
$MvFile = Join-Path $DbDir "$DbName.mv.db"
if (-not (Test-Path $MvFile)) {
    Write-Error "[LOI] Khong tim thay DB trinh dien: $MvFile"
    exit 1
}

$BackupDir = Join-Path $DbDir "backups"
New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null
$safeLabel = ($Label -replace '[^a-zA-Z0-9_-]', '_')
$ts = Get-Date -Format "yyyyMMdd_HHmmss"
$dest = Join-Path $BackupDir "${DbName}_${safeLabel}_${ts}.mv.db"

try {
    # Kiem tra nhanh lock file truoc khi copy de tranh snapshot ban dang ghi do
    $fs = [System.IO.File]::Open($MvFile, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
    $fs.Close()
} catch {
    Write-Error "[LOI] DB trinh dien dang duoc su dung (co the server dang chay). Hay tat server truoc khi sao luu."
    exit 1
}

Copy-Item -Force $MvFile $dest
$hash = (Get-FileHash $dest -Algorithm SHA256).Hash
Write-Host "[SAO LUU THANH CONG] $dest (SHA256=$hash)" -ForegroundColor Green
