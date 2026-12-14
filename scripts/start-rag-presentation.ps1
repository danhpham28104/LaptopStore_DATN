param(
    [int]$Port = 8000,
    [int]$WebPort = 8080,
    [string]$RagRepoDir = "D:\Code\Product-Comparison-RAG",
    [string]$ChromaDir = "D:\LaptopStore\local_demo_data\chroma_db_mysql_presentation"
)

$ErrorActionPreference = "Stop"
$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path

if (-not (Test-Path $RagRepoDir)) {
    Write-Error "[LOI] Khong tim thay thu muc AI RAG: $RagRepoDir"
    exit 1
}

$pythonExe = Join-Path $RagRepoDir ".venv\Scripts\python.exe"
if (-not (Test-Path $pythonExe)) {
    Write-Error "[LOI] Khong tim thay Python virtualenv tai: $pythonExe"
    exit 1
}

# Bao ve ChromaDB goc cua repo RAG
$origChroma = (Resolve-Path (Join-Path $RagRepoDir "chroma_db") -ErrorAction SilentlyContinue)
$resolvedChroma = [System.IO.Path]::GetFullPath($ChromaDir)
if ($origChroma -and ($resolvedChroma.TrimEnd('\').ToLowerInvariant() -eq $origChroma.Path.TrimEnd('\').ToLowerInvariant())) {
    Write-Error "[CHAN] Khong duoc tro CHROMA_DB_PATH vao chroma_db goc cua repo RAG!"
    exit 1
}

$stateDir = Join-Path $ProjectRoot "local_demo_data"
New-Item -ItemType Directory -Force -Path $stateDir | Out-Null
New-Item -ItemType Directory -Force -Path $resolvedChroma | Out-Null
$pidFile = Join-Path $stateDir "rag_presentation.pid"

# Kiem tra cong 8000: chi dung tien trinh do phien nay khoi dong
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
        if ($recordedPid -ne $null -and $ownerPid -eq $recordedPid -and ($procName -match '^python')) {
            Write-Host "[Info] Dang dung tien trinh FastAPI trinh bay truoc do (PID=$ownerPid) tren cong $Port..." -ForegroundColor Yellow
            Stop-Process -Id $ownerPid -Force -ErrorAction SilentlyContinue
            Start-Sleep -Seconds 2
        } else {
            Write-Host "[LOI CONG $Port DANG BI CHIEM]" -ForegroundColor Red
            Write-Host "  PID:        $ownerPid ($procName)" -ForegroundColor Red
            Write-Host "  Cach xu ly: Stop-Process -Id $ownerPid  hoac dung -Port khac (va truyen -RagUrl cho website)." -ForegroundColor Yellow
            exit 1
        }
    }
}

$env:HOST = "127.0.0.1"
$env:PORT = "$Port"
$env:CHROMA_DB_PATH = $resolvedChroma
$env:ALLOWED_ORIGINS = "http://127.0.0.1:${WebPort},http://localhost:${WebPort}"

Write-Host "=== KHOI DONG AI RAG (FASTAPI) CHO BAN TRINH BAY MYSQL ===" -ForegroundColor Cyan
Write-Host "Endpoint:   http://127.0.0.1:$Port"
Write-Host "ChromaDB:   $resolvedChroma (co lap, bao toan chroma_db goc)"
Write-Host "CORS:       $env:ALLOWED_ORIGINS"
Write-Host "==========================================================="

Set-Location $RagRepoDir
$watcherJob = Start-Job -ScriptBlock {
    param($targetPort, $targetPidFile)
    for ($i = 0; $i -lt 60; $i++) {
        Start-Sleep -Seconds 1
        $p = Get-NetTCPConnection -LocalPort $targetPort -State Listen -ErrorAction SilentlyContinue | Select-Object -ExpandProperty OwningProcess -First 1
        if ($p) {
            Set-Content -Path $targetPidFile -Value "$p" -Encoding ASCII
            break
        }
    }
} -ArgumentList $Port, $pidFile

try {
    & $pythonExe -m uvicorn main:app --host 127.0.0.1 --port $Port
}
finally {
    Stop-Job $watcherJob -ErrorAction SilentlyContinue | Out-Null
    Remove-Job $watcherJob -Force -ErrorAction SilentlyContinue | Out-Null
    Remove-Item $pidFile -Force -ErrorAction SilentlyContinue
}
