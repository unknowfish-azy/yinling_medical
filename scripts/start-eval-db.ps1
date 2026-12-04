<#
.SYNOPSIS
    初始化 / 启停评估用独立 MySQL 实例（默认 127.0.0.1:3307）。

.DESCRIPTION
    不读取、不修改本机已有的 MySQL80（3306），也不猜测其 root 密码。
    首次 init 会用 mysqld --initialize-insecure 创建独立数据目录，
    因此凭据固定为 root + 空密码，仅监听回环地址，适合本机 E2E 补跑。

.EXAMPLE
    pwsh -File scripts/start-eval-db.ps1 -Action init
    pwsh -File scripts/start-eval-db.ps1 -Action start
    pwsh -File scripts/start-eval-db.ps1 -Action status
    pwsh -File scripts/start-eval-db.ps1 -Action stop
#>
param(
    [ValidateSet('init', 'start', 'stop', 'status', 'seed')]
    [string]$Action = 'status',
    [int]$Port = 3307
)

$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $PSScriptRoot
$mysqlHome = 'C:\Program Files\MySQL\MySQL Server 8.0'
$mysqld = Join-Path $mysqlHome 'bin\mysqld.exe'
$mysql = Join-Path $mysqlHome 'bin\mysql.exe'
$mysqladmin = Join-Path $mysqlHome 'bin\mysqladmin.exe'

$evalDir = Join-Path $root '.tmp\mysql-eval'
$dataDir = Join-Path $evalDir 'data'
$outLog = Join-Path $evalDir 'mysqld.out.log'
$errLog = Join-Path $evalDir 'mysqld.err.log'
$pidFile = Join-Path $evalDir 'mysqld.pid'
$database = 'ylysh_db'

foreach ($binary in @($mysqld, $mysql, $mysqladmin)) {
    if (-not (Test-Path $binary)) {
        throw "未找到 MySQL 8.0 可执行文件：$binary。请先安装 MySQL Server 8.0，或参考 docs/test-environment-eval-2026-12-03.md 的备选方案。"
    }
}

function Test-PortListening {
    param([int]$TargetPort)
    $connection = Get-NetTCPConnection -LocalPort $TargetPort -State Listen -ErrorAction SilentlyContinue
    return $null -ne $connection
}

function Wait-DatabaseReady {
    param([int]$TimeoutSeconds = 60)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        & $mysql --protocol=TCP "--host=127.0.0.1" "--port=$Port" --user=root -e "SELECT 1" 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) {
            return $true
        }
        Start-Sleep -Milliseconds 500
    }
    return $false
}

function Initialize-DataDirectory {
    if (Test-Path (Join-Path $dataDir 'mysql')) {
        Write-Host "[eval-db] 数据目录已初始化，跳过：$dataDir"
        return
    }
    New-Item -ItemType Directory -Force -Path $evalDir | Out-Null
    New-Item -ItemType Directory -Force -Path $dataDir | Out-Null
    if ((Get-ChildItem -Force $dataDir | Measure-Object).Count -gt 0) {
        throw "数据目录非空但缺少 mysql 系统库，请清空后重试：$dataDir"
    }
    Write-Host "[eval-db] 初始化独立数据目录：$dataDir"
    & $mysqld --initialize-insecure --basedir="$mysqlHome" --datadir="$dataDir" 2>&1 |
        Tee-Object -FilePath $errLog
    if ($LASTEXITCODE -ne 0) {
        throw "mysqld --initialize-insecure 失败，详见 $errLog"
    }
}

function Start-EvalDatabase {
    if (Test-PortListening -TargetPort $Port) {
        Write-Host "[eval-db] 端口 $Port 已在监听，视为已启动"
    } else {
        Initialize-DataDirectory
        New-Item -ItemType Directory -Force -Path $evalDir | Out-Null
        Write-Host "[eval-db] 启动 mysqld：127.0.0.1:$Port"
        $process = Start-Process -FilePath $mysqld `
            -ArgumentList @(
                "--basedir=`"$mysqlHome`"",
                "--datadir=`"$dataDir`"",
                "--port=$Port",
                "--mysqlx=0",
                "--bind-address=127.0.0.1",
                "--console"
            ) `
            -RedirectStandardOutput $outLog `
            -RedirectStandardError $errLog `
            -WindowStyle Hidden `
            -PassThru
        $process.Id | Set-Content -Path $pidFile
    }
    if (-not (Wait-DatabaseReady)) {
        throw "MySQL 未在 60 秒内就绪，请检查 $errLog"
    }
    & $mysql --protocol=TCP "--host=127.0.0.1" "--port=$Port" --user=root -e "CREATE DATABASE IF NOT EXISTS $database DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
    if ($LASTEXITCODE -ne 0) {
        throw "创建数据库 $database 失败"
    }
    Write-Host "[eval-db] 就绪：jdbc:mysql://127.0.0.1:$Port/$database（root / 空密码）"
}

function Stop-EvalDatabase {
    if (-not (Test-PortListening -TargetPort $Port)) {
        Write-Host "[eval-db] 端口 $Port 未监听，无需停止"
        return
    }
    & $mysqladmin --protocol=TCP "--host=127.0.0.1" "--port=$Port" --user=root shutdown
    if ($LASTEXITCODE -ne 0) {
        throw "停止 MySQL 失败，请手动结束监听 $Port 的 mysqld 进程"
    }
    Write-Host "[eval-db] 已停止"
}

function Show-Status {
    if (-not (Test-PortListening -TargetPort $Port)) {
        Write-Host "[eval-db] 未运行（端口 $Port 未监听）"
        return
    }
    & $mysql --protocol=TCP "--host=127.0.0.1" "--port=$Port" --user=root -e "SELECT VERSION() AS version; SHOW DATABASES LIKE '$database'; SELECT COUNT(*) AS tables_in_ylysh FROM information_schema.tables WHERE table_schema='$database';"
}

function Import-SeedData {
    $seedFile = Join-Path $PSScriptRoot 'seed-eval-data.sql'
    if (-not (Test-Path $seedFile)) {
        throw "未找到演示数据脚本：$seedFile"
    }
    $tables = & $mysql --protocol=TCP "--host=127.0.0.1" "--port=$Port" --user=root -N -B -e `
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='$database' AND table_name='medication_plan';"
    if ([int]$tables -eq 0) {
        throw "数据库 $database 尚未完成 Flyway 迁移。请先启动应用（dev,eval），等 /actuator/health 为 UP 后再执行 -Action seed。"
    }
    Write-Host "[eval-db] 导入演示数据：$seedFile"
    Get-Content $seedFile -Raw | & $mysql --protocol=TCP "--host=127.0.0.1" "--port=$Port" --user=root $database
    if ($LASTEXITCODE -ne 0) {
        throw "演示数据导入失败"
    }
    Write-Host "[eval-db] 演示数据导入完成"
}

switch ($Action) {
    'init' {
        Initialize-DataDirectory
        Start-EvalDatabase
    }
    'start' { Start-EvalDatabase }
    'stop' { Stop-EvalDatabase }
    'status' { Show-Status }
    'seed' {
        Start-EvalDatabase
        Import-SeedData
    }
}