[CmdletBinding()]
param(
    [string]$Container = "yinling-mysql",
    [string]$SqlFile = (Join-Path $PSScriptRoot "db-least-privilege.sql"),
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"
$required = @("MYSQL_ROOT_PASSWORD", "DB_APP_PASSWORD", "DB_FLYWAY_PASSWORD", "DB_BACKUP_PASSWORD")
if (-not $DryRun) {
    foreach ($name in $required) {
        if ([string]::IsNullOrWhiteSpace([Environment]::GetEnvironmentVariable($name))) {
            throw "缺少环境变量：$name"
        }
    }
}

if (-not (Test-Path $SqlFile)) {
    throw "找不到 SQL 文件：$SqlFile"
}

$sql = Get-Content -Raw -Encoding UTF8 $SqlFile
$sql = $sql.Replace('${APP_PASSWORD}', [Environment]::GetEnvironmentVariable("DB_APP_PASSWORD"))
$sql = $sql.Replace('${FLYWAY_PASSWORD}', [Environment]::GetEnvironmentVariable("DB_FLYWAY_PASSWORD"))
$sql = $sql.Replace('${BACKUP_PASSWORD}', [Environment]::GetEnvironmentVariable("DB_BACKUP_PASSWORD"))

if ($DryRun) {
    $masked = $sql -replace "IDENTIFIED BY '[^']*'", "IDENTIFIED BY '***'"
    Write-Output "=== DryRun：以下 SQL 不会执行 ==="
    Write-Output $masked
    Write-Output "=== DryRun 结束 ==="
    exit 0
}

$temp = [System.IO.Path]::GetTempFileName()
try {
    [System.IO.File]::WriteAllText($temp, $sql, [System.Text.UTF8Encoding]::new($false))
    $OutputEncoding = [System.Text.UTF8Encoding]::new($false)
    Get-Content -Raw -Encoding UTF8 $temp |
        docker exec -i -e "MYSQL_PWD=$env:MYSQL_ROOT_PASSWORD" $Container `
            mysql -uroot --default-character-set=utf8mb4
    if ($LASTEXITCODE -ne 0) {
        throw "数据库权限配置失败，退出码：$LASTEXITCODE"
    }
    Write-Output "数据库最小权限配置完成。请执行 scripts/verify-db-privileges.sql 复核。"
} finally {
    Remove-Item $temp -Force -ErrorAction SilentlyContinue
}