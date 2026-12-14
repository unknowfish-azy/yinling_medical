# =============================================================
# 银铃药守 · 生产式启动器（Windows / PowerShell 5.1+）
#
# 用法：
#   .\scripts\start-app.ps1                       # 读取 scripts\env 或根目录 .env
#   .\scripts\start-app.ps1 -EnvFile D:\cfg\prod.env
#   .\scripts\start-app.ps1 -Build                # 缺少 jar 时先打包
#   .\scripts\start-app.ps1 -SkipDbCheck          # 跳过数据库预检（不推荐）
#
# 退出码：0=成功 1=配置错误 2=依赖/端口错误 3=数据库校验失败 4=启动失败
# =============================================================

param(
    [string]$EnvFile = "",
    [string]$Env = "",
    [switch]$Build,
    [switch]$SkipDbCheck,
    [int]$StartupTimeout = 120
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$logDir = Join-Path $root 'logs'
$jarPath = Join-Path $root 'target\yinling-medguard-1.0.0-SNAPSHOT.jar'
$toolPath = Join-Path $PSScriptRoot 'tools\DbCheck.java'

function Write-Info([string]$m) { Write-Host "==> $m" -ForegroundColor Cyan }
function Write-Ok([string]$m) { Write-Host "    $m" -ForegroundColor Green }
function Write-Warn([string]$m) { Write-Host "    $m" -ForegroundColor Yellow }
function Fail([string]$m, [int]$code) { Write-Host "    [错误] $m" -ForegroundColor Red; exit $code }

function Import-EnvFile([string]$path) {
    if (-not (Test-Path $path)) { return $false }
    Get-Content $path -Encoding UTF8 | ForEach-Object {
        $line = $_.Trim()
        if (-not $line -or $line.StartsWith('#')) { return }
        $idx = $line.IndexOf('=')
        if ($idx -le 0) { return }
        $key = $line.Substring(0, $idx).Trim()
        $value = $line.Substring($idx + 1).Trim().Trim('"').Trim("'")
        # 已存在的环境变量优先，便于 CI/容器覆盖
        if (-not (Test-Path "Env:$key")) { Set-Item -Path "Env:$key" -Value $value }
    }
    return $true
}

function Test-Placeholder([string]$value) {
    if (-not $value) { return $true }
    return $value -match '^(change-?me|replace.*|your[-_ ].*|placeholder|<.*>|请.*|todo)$'
}

function Test-Tcp([string]$targetHost, [int]$targetPort, [int]$timeoutMs = 3000) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $async = $client.BeginConnect($targetHost, $targetPort, $null, $null)
        if (-not $async.AsyncWaitHandle.WaitOne($timeoutMs)) { return $false }
        $client.EndConnect($async)
        return $true
    } catch { return $false } finally { $client.Close() }
}

function Find-MySqlDriver {
    $repo = Join-Path $HOME '.m2\repository'
    if (-not (Test-Path $repo)) { return $null }
    $candidates = Get-ChildItem $repo -Recurse -Filter 'mysql-connector-j-*.jar' -ErrorAction SilentlyContinue
    if (-not $candidates) {
        $candidates = Get-ChildItem $repo -Recurse -Filter 'mysql-connector-java-*.jar' -ErrorAction SilentlyContinue
    }
    $jar = $candidates | Where-Object { $_.Name -notmatch 'sources|javadoc' } |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    return $jar.FullName
}

try {
    Write-Info '1/8 加载环境变量'
    $loaded = $false
    if ($EnvFile) {
        if (-not (Test-Path $EnvFile)) { Fail "指定的环境文件不存在：$EnvFile" 1 }
        Import-EnvFile $EnvFile | Out-Null
        $loaded = $true
        Write-Ok "已加载 $EnvFile"
    } elseif ($Env) {
        # 按环境名自动加载：scripts/env.<env>
        $candidate = Join-Path $PSScriptRoot "env.$Env"
        if (-not (Test-Path $candidate)) {
            Fail "未找到 $candidate，请先执行 Copy-Item scripts\env.$Env.example scripts\env.$Env 并填写" 1
        }
        Import-EnvFile $candidate | Out-Null
        if (-not $env:DEPLOY_ENV) { $env:DEPLOY_ENV = $Env }
        $loaded = $true
        Write-Ok "已加载 $candidate（DEPLOY_ENV=$env:DEPLOY_ENV）"
    } else {
        foreach ($candidate in @((Join-Path $PSScriptRoot 'env'), (Join-Path $root '.env'))) {
            if (Import-EnvFile $candidate) { Write-Ok "已加载 $candidate"; $loaded = $true; break }
        }
        if (-not $loaded) { Write-Warn '未找到 scripts\env 或 .env，将仅使用当前进程环境变量' }
    }

    $profileName = if ($env:APP_PROFILE) { $env:APP_PROFILE } else { 'prod' }
    # dev/eval 默认 8081：与 application-dev.yml、application-eval.yml、前端 vite 代理同一口径
    $defaultPort = if ($profileName -match 'dev|eval') { 8081 } else { 8080 }
    $serverPort = if ($env:SERVER_PORT) { [int]$env:SERVER_PORT } else { $defaultPort }

    Write-Info "2/8 校验配置（profile=$profileName port=$serverPort）"
    $dbUrl = $env:DB_URL
    if (-not $dbUrl) {
        foreach ($key in @('DB_HOST', 'DB_NAME', 'DB_USERNAME', 'DB_PASSWORD')) {
            if (Test-Placeholder ([Environment]::GetEnvironmentVariable($key))) {
                Fail "缺少或未替换配置项 $key（参考 scripts\env.example）" 1
            }
        }
        $dbPort = if ($env:DB_PORT) { $env:DB_PORT } else { '3306' }
        $params = if ($env:DB_PARAMS) { $env:DB_PARAMS } else {
            'useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true'
        }
        $dbUrl = "jdbc:mysql://${env:DB_HOST}:${dbPort}/${env:DB_NAME}?$params"
    } else {
        if (Test-Placeholder $env:DB_USERNAME) { Fail '缺少 DB_USERNAME' 1 }
        if (Test-Placeholder $env:DB_PASSWORD) { Fail '缺少 DB_PASSWORD' 1 }
    }
    if ($profileName -eq 'prod') {
        if (-not $env:JWT_SECRET -or $env:JWT_SECRET.Length -lt 32 -or (Test-Placeholder $env:JWT_SECRET)) {
            Fail 'JWT_SECRET 必须是 ≥32 位且非占位符的随机字符串（prod 必填）' 1
        }
    }
    if (-not $env:LOG_FILE) { $env:LOG_FILE = Join-Path $logDir 'yinling-medguard.log' }
    Write-Ok "数据源：$($dbUrl -replace 'password=[^&]*', 'password=***')"

    Write-Info '3/8 检查 Java 运行时'
    $javaExe = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { (Get-Command java -ErrorAction SilentlyContinue).Source }
    if (-not $javaExe -or -not (Test-Path $javaExe)) { Fail '未找到 java，请安装 JDK 17 并设置 JAVA_HOME' 2 }
    # PS 5.1 下 java -version 走 stderr，ErrorActionPreference=Stop 会误判为异常
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $versionText = & $javaExe -version 2>&1 | Select-Object -First 1
    $ErrorActionPreference = $prevEap
    if ($versionText -notmatch '"(\d+)') { Fail "无法解析 Java 版本：$versionText" 2 }
    $major = [int]$Matches[1]
    if ($major -lt 17) { Fail "需要 JDK 17+，当前为 $versionText" 2 }
    Write-Ok "Java $major（$javaExe）"

    Write-Info '4/8 检查应用产物'
    if (-not (Test-Path $jarPath)) {
        if (-not $Build) { Fail "未找到 $jarPath，请先执行 mvn -DskipTests package 或加 -Build" 2 }
        $mvn = (Get-Command mvn.cmd -ErrorAction SilentlyContinue).Source
        if (-not $mvn) { Fail '未找到 Maven，无法自动打包' 2 }
        Write-Warn '正在打包（首次较慢）...'
        $prevEap = $ErrorActionPreference
        $ErrorActionPreference = 'Continue'
        & $mvn -q -B -DskipTests package | Out-Host
        $mvnCode = $LASTEXITCODE
        $ErrorActionPreference = $prevEap
        if ($mvnCode -ne 0 -or -not (Test-Path $jarPath)) { Fail 'Maven 打包失败' 2 }
    }
    Write-Ok "jar：$jarPath"

    Write-Info '5/8 检查端口'
    if (Test-Tcp '127.0.0.1' $serverPort 800) {
        Fail "端口 $serverPort 已被占用，请先执行 .\scripts\stop-app.ps1 -Port $serverPort" 2
    }
    Write-Ok "端口 $serverPort 空闲"

    Write-Info '6/8 数据库连通性与凭据校验'
    if ($SkipDbCheck) {
        Write-Warn '已跳过数据库预检（-SkipDbCheck）'
    } else {
        $dbHost = if ($env:DB_HOST) { $env:DB_HOST } else { $null }
        if (-not $dbHost -and $dbUrl -match 'jdbc:mysql://([^:/]+)') { $dbHost = $Matches[1] }
        $dbPort = if ($env:DB_PORT) { [int]$env:DB_PORT } else { 3306 }
        if ($dbHost -and -not (Test-Tcp $dbHost $dbPort)) {
            Fail "无法连接数据库 $dbHost`:$dbPort（请检查网络/防火墙/服务状态）" 3
        }
        $driver = Find-MySqlDriver
        if (-not $driver) {
            Write-Warn '未在 ~/.m2 找到 MySQL 驱动，跳过凭据校验（启动时由 Flyway 校验）'
        } else {
            $env:DB_CHECK_PASSWORD = $env:DB_PASSWORD
            $dbUser = $env:DB_USERNAME
            $prevEap = $ErrorActionPreference
            $ErrorActionPreference = 'Continue'
            $output = & $javaExe -cp $driver $toolPath $dbUrl $dbUser 2>&1
            $code = $LASTEXITCODE
            $ErrorActionPreference = $prevEap
            Remove-Item Env:DB_CHECK_PASSWORD -ErrorAction SilentlyContinue
            if ($code -ne 0) {
                $detail = ($output | Select-Object -Last 1)
                Fail "数据库凭据校验失败：$detail" 3
            }
            Write-Ok ($output | Select-Object -Last 1)
        }
    }

    Write-Info '7/8 启动应用'
    New-Item -ItemType Directory -Force -Path $logDir | Out-Null
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $outLog = Join-Path $logDir "app-$stamp.out.log"
    $errLog = Join-Path $logDir "app-$stamp.err.log"
    $args = @()
    if ($env:JAVA_OPTS) { $args += ($env:JAVA_OPTS -split '\s+' | Where-Object { $_ }) }
    $args += @('-jar', $jarPath, "--spring.profiles.active=$profileName", "--server.port=$serverPort")
    # 数据源凭据只从环境变量注入，避免 profile 文件里留空/硬编码
    if ($env:DB_USERNAME) { $args += "--spring.datasource.username=$($env:DB_USERNAME)" }
    if ($env:DB_PASSWORD) { $args += "--spring.datasource.password=$($env:DB_PASSWORD)" }
    $proc = Start-Process -FilePath $javaExe -ArgumentList $args -WorkingDirectory $root `
        -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru
    Set-Content -Path (Join-Path $logDir 'app.pid') -Value $proc.Id -Encoding ASCII
    Write-Ok "PID=$($proc.Id)，日志：$outLog"

    Write-Info "8/8 等待健康检查（最多 $StartupTimeout 秒）"
    $deadline = (Get-Date).AddSeconds($StartupTimeout)
    $healthy = $false
    while ((Get-Date) -lt $deadline) {
        if ($proc.HasExited) { break }
        try {
            $health = Invoke-RestMethod "http://127.0.0.1:$serverPort/actuator/health" -TimeoutSec 2
            if ($health.status -eq 'UP') { $healthy = $true; break }
        } catch { }
        Start-Sleep -Milliseconds 1500
    }

    if (-not $healthy) {
        Write-Warn '服务未在预期时间内就绪，最近日志：'
        if (Test-Path $outLog) { Get-Content $outLog -Tail 40 | ForEach-Object { Write-Host "    $_" -ForegroundColor DarkGray } }
        if (Test-Path $errLog) { Get-Content $errLog -Tail 20 | ForEach-Object { Write-Host "    $_" -ForegroundColor DarkGray } }
        if (-not $proc.HasExited) { Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue }
        Fail '启动失败，已终止进程' 4
    }

    Write-Ok "服务已就绪：http://127.0.0.1:$serverPort"
    Write-Ok "健康检查：http://127.0.0.1:$serverPort/actuator/health"
    Write-Ok "停止服务：.\scripts\stop-app.ps1 -Port $serverPort"
    exit 0
} catch {
    Fail "启动器异常：$($_.Exception.Message)（位置：$($_.InvocationInfo.ScriptLineNumber)）" 1
}