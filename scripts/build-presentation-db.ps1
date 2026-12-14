param(
    [string]$DbDir = "D:\LaptopStore\local_demo_data\presentation_db",
    [string]$DbName = "laptopstore_presentation",
    [switch]$Force
)

$ErrorActionPreference = "Stop"
$ProjectRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Set-Location $ProjectRoot

$BackupDir = Join-Path $DbDir "backups"
$DbBase = Join-Path $DbDir $DbName
$MvFile = "$DbBase.mv.db"
$TraceFile = "$DbBase.trace.db"

New-Item -ItemType Directory -Force -Path $DbDir | Out-Null
New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null

# 1. Overwrite protection
if (Test-Path $MvFile) {
    if (-not $Force) {
        Write-Error "[BAO VE DU LIEU] DB trinh dien da ton tai tai: $MvFile`nKhong ghi de de tranh mat cac don hang vua demo. Hay sao luu hoac truyen tham so -Force neu muon tao moi lai."
        exit 1
    }
    $tsOld = Get-Date -Format "yyyyMMdd_HHmmss"
    $preBackup = Join-Path $BackupDir ("${DbName}_before_rebuild_${tsOld}.mv.db")
    try {
        Copy-Item -Force $MvFile $preBackup
        Write-Host "[Backup] Da tu dong sao luu ban DB cu truoc khi tao lai: $preBackup" -ForegroundColor Yellow
    } catch {
        Write-Error "[LOI] Khong sao luu/ghi de duoc $MvFile (co the ung dung dang mo ket noi DB). Hay tat server truoc."
        exit 1
    }
    Remove-Item -Force $MvFile -ErrorAction Stop
    if (Test-Path $TraceFile) { Remove-Item -Force $TraceFile -ErrorAction SilentlyContinue }
}

# 2. Load local MySQL connection settings without printing secrets
$envVars = @{}
$dotEnv = Join-Path $ProjectRoot ".env"
if (Test-Path $dotEnv) {
    Get-Content $dotEnv | ForEach-Object {
        if ($_ -match '^\s*([^#\s][^=]*)=(.*)$') {
            $envVars[$matches[1].Trim()] = $matches[2].Trim().Trim('"').Trim("'")
        }
    }
}
$appProps = @{}
Get-Content (Join-Path $ProjectRoot "src\main\resources\application.properties") | ForEach-Object {
    if ($_ -match '^([^#\s][^=]*)=(.*)$') {
        $appProps[$matches[1].Trim()] = $matches[2].Trim()
    }
}

function Pick-Setting($envKey1, $envKey2, $defaultVal) {
    if ($envKey1 -and (Test-Path "Env:$envKey1") -and (Get-Item "Env:$envKey1").Value) { return (Get-Item "Env:$envKey1").Value }
    if ($envKey2 -and (Test-Path "Env:$envKey2") -and (Get-Item "Env:$envKey2").Value) { return (Get-Item "Env:$envKey2").Value }
    if ($envKey1 -and $envVars[$envKey1]) { return $envVars[$envKey1] }
    if ($envKey2 -and $envVars[$envKey2]) { return $envVars[$envKey2] }
    return $defaultVal
}

$defaultPassMatch = [regex]::Match($appProps["spring.datasource.password"], '^\$\{DB_PASSWORD:\$\{DB_PASS:(.+?)\}\}$')
$defaultPass = if ($defaultPassMatch.Success) { $defaultPassMatch.Groups[1].Value } else { "" }

$dbHost = Pick-Setting "DB_HOST" $null "localhost"
$dbPort = Pick-Setting "DB_PORT" $null "3306"
$dbSchema = Pick-Setting "DB_NAME" $null "laptopstore_db"
$dbUser = Pick-Setting "DB_USERNAME" "DB_USER" "laptopstore_user"
$dbPass = Pick-Setting "DB_PASSWORD" "DB_PASS" $defaultPass

$mysqlUrl = "jdbc:mysql://${dbHost}:${dbPort}/${dbSchema}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Ho_Chi_Minh&allowPublicKeyRetrieval=true&useSSL=false"
$h2UrlNormalized = ($DbBase -replace '\\', '/')
$h2JdbcUrl = "jdbc:h2:file:${h2UrlNormalized};MODE=MySQL;DATABASE_TO_UPPER=false"
$backupUrlNormalized = ($BackupDir -replace '\\', '/')

# 3. Ensure compiled classes exist cleanly
if (-not (Test-Path (Join-Path $ProjectRoot "target\classes\com\laptopstore\laptopstore\LaptopstoreApplication.class"))) {
    Write-Host "[1/4] Bien dich ung dung (khong dung mvn clean)..." -ForegroundColor Cyan
    & .\mvnw.cmd compile -DskipTests
    if ($LASTEXITCODE -ne 0) { throw "mvnw compile that bai" }
}

# 4. Initialize fresh H2 schema (all 31 tables + H2 migrations + SchemaGuard) without touching MySQL or original demo_test_db
Write-Host "[2/4] Khoi tao schema H2 sach ngoai target/ tai $DbBase ..." -ForegroundColor Cyan
$initLog = Join-Path $BackupDir "schema_init_last.log"
$initErr = Join-Path $BackupDir "schema_init_last.err.log"
$springArgs = @(
    "--spring.profiles.active=demo-test",
    "--server.address=127.0.0.1",
    "--server.port=0",
    "--spring.datasource.url=$h2JdbcUrl",
    "--app.schema.h2-migrations.backup-dir=$backupUrlNormalized",
    "--app.seed.demo=false",
    "--app.rag.sync-on-startup=false",
    "--spring.task.scheduling.enabled=false"
)
$argLine = "spring-boot:run `"-Dspring-boot.run.arguments=$($springArgs -join ' ')`""
$proc = Start-Process -FilePath (Join-Path $ProjectRoot "mvnw.cmd") -ArgumentList $argLine -WorkingDirectory $ProjectRoot -RedirectStandardOutput $initLog -RedirectStandardError $initErr -NoNewWindow -PassThru

$started = $false
$appPid = $null
for ($i = 0; $i -lt 90; $i++) {
    Start-Sleep -Seconds 1
    if (Test-Path $initLog) {
        $txt = Get-Content $initLog -Raw -ErrorAction SilentlyContinue
        if ($txt -match 'with PID (\d+)') { $appPid = [int]$matches[1] }
        if ($txt -match 'Started LaptopstoreApplication') {
            $started = $true
            break
        }
    }
    if ($proc.HasExited) { break }
}
if ($appPid) { Stop-Process -Id $appPid -Force -ErrorAction SilentlyContinue }
if (-not $proc.HasExited) { Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue }
Start-Sleep -Seconds 2

if (-not $started) {
    Write-Error "[LOI] Khong khoi tao duoc schema H2. Xem log tai: $initLog"
    exit 1
}
Write-Host "  -> Da tao xong schema 31 bang tren H2." -ForegroundColor Green

# 5. Copy read-only catalog from MySQL laptopstore_db and seed presentation accounts/vouchers/promo
Write-Host "[3/4] Nhap du lieu san pham CHI-DOC tu MySQL (${dbHost}:${dbPort}/${dbSchema}) -> H2 trinh dien..." -ForegroundColor Cyan
$mysqlJar = Get-ChildItem "$env:USERPROFILE\.m2\repository\com\mysql\mysql-connector-j" -Recurse -Filter "mysql-connector-j-*.jar" | Select-Object -First 1 -ExpandProperty FullName
$h2Jar = Get-ChildItem "$env:USERPROFILE\.m2\repository\com\h2database\h2" -Recurse -Filter "h2-*.jar" | Select-Object -First 1 -ExpandProperty FullName
$secJar = Get-ChildItem "$env:USERPROFILE\.m2\repository\org\springframework\security\spring-security-crypto" -Recurse -Filter "spring-security-crypto-*.jar" | Select-Object -First 1 -ExpandProperty FullName
if (-not $mysqlJar -or -not $h2Jar -or -not $secJar) {
    throw "Thieu thu vien JDBC/BCrypt trong ~/.m2/repository"
}

$rawDefaultPass = if ($env:PRESENTATION_DEFAULT_PASSWORD) { $env:PRESENTATION_DEFAULT_PASSWORD } else { "admin123" }
$cp = "$mysqlJar;$h2Jar;$secJar"
& java -cp $cp (Join-Path $PSScriptRoot "PresentationDbImporter.java") $mysqlUrl $dbUser $dbPass $h2JdbcUrl $rawDefaultPass
if ($LASTEXITCODE -ne 0) {
    throw "PresentationDbImporter that bai voi exit code $LASTEXITCODE"
}

# 6. Initial clean snapshot backup
Write-Host "[4/4] Tao ban sao luu sach ban dau..." -ForegroundColor Cyan
$tsInit = Get-Date -Format "yyyyMMdd_HHmmss"
$cleanBak = Join-Path $BackupDir "${DbName}_clean_initial_${tsInit}.mv.db"
Copy-Item -Force $MvFile $cleanBak
Write-Host "[HOAN TAT] DB trinh dien san sang tai: $MvFile" -ForegroundColor Green
Write-Host "[SAO LUU]  Ban sach ban dau:        $cleanBak" -ForegroundColor Green
