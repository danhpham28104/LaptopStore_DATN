param(
    [string]$BackupFile = "",
    [switch]$Latest,
    [string]$DbDir = "D:\LaptopStore\local_demo_data\presentation_db",
    [string]$DbName = "laptopstore_presentation"
)

$ErrorActionPreference = "Stop"
$BackupDir = Join-Path $DbDir "backups"
$TargetFile = Join-Path $DbDir "$DbName.mv.db"

if ($Latest -or [string]::IsNullOrWhiteSpace($BackupFile)) {
    if (-not $Latest -and [string]::IsNullOrWhiteSpace($BackupFile)) {
        Write-Error "Hay chi dinh -BackupFile <duong dan> hoac -Latest de khoi phuc ban sao luu gan nhat."
        exit 1
    }
    $latestObj = Get-ChildItem $BackupDir -Filter "${DbName}_*.mv.db" -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notlike "*_pre_restore_*" } |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if (-not $latestObj) {
        Write-Error "[LOI] Khong tim thay file sao luu nao trong $BackupDir"
        exit 1
    }
    $BackupFile = $latestObj.FullName
}

if (-not (Test-Path $BackupFile)) {
    Write-Error "[LOI] Khong tim thay file sao luu: $BackupFile"
    exit 1
}

if (Test-Path $TargetFile) {
    try {
        $fs = [System.IO.File]::Open($TargetFile, [System.IO.FileMode]::Open, [System.IO.FileAccess]::ReadWrite, [System.IO.FileShare]::None)
        $fs.Close()
    } catch {
        Write-Error "[LOI] Khong the khoi phuc vi DB trinh dien dang bi khoa (hay tat server dang chay truoc)."
        exit 1
    }
    $ts = Get-Date -Format "yyyyMMdd_HHmmss"
    $safetyCopy = Join-Path $BackupDir "${DbName}_pre_restore_${ts}.mv.db"
    Copy-Item -Force $TargetFile $safetyCopy
    Write-Host "[Bao ve] Da luu ban an toan truoc khi khoi phuc: $safetyCopy" -ForegroundColor Yellow
}

Copy-Item -Force $BackupFile $TargetFile
$hash = (Get-FileHash $TargetFile -Algorithm SHA256).Hash
Write-Host "[KHOI PHUC THANH CONG] $BackupFile -> $TargetFile (SHA256=$hash)" -ForegroundColor Green
