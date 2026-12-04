﻿# =============================================================
# 银铃药守 · 一键演示启动脚本
# 用法：双击根目录 start-demo.bat，或在 PowerShell 中执行本脚本
# 作用：检查环境 → 启动后端 8080 → 启动前端 5173 → 打开浏览器
# =============================================================

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root
$web = Join-Path $root 'ylysh-web'

function Write-Step([string]$message) { Write-Host "`n==> $message" -ForegroundColor Cyan }
function Write-Ok([string]$message) { Write-Host "    $message" -ForegroundColor Green }
function Write-Warn([string]$message) { Write-Host "    $message" -ForegroundColor Yellow }

function Test-Port([int]$port) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $async = $client.BeginConnect('127.0.0.1', $port, $null, $null)
        if (-not $async.AsyncWaitHandle.WaitOne(600)) { return $false }
        $client.EndConnect($async)
        return $true
    } catch {
        return $false
    } finally {
        $client.Close()
    }
}

function Wait-Port([int]$port, [int]$seconds) {
    $deadline = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $deadline) {
        if (Test-Port $port) { return $true }
        Start-Sleep -Milliseconds 800
    }
    return $false
}

# ---------------- 1. 环境检查 ----------------
Write-Step '检查运行环境'

if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    if (Test-Path 'D:\JAVA\JDK\bin\java.exe') {
        $env:JAVA_HOME = 'D:\JAVA\JDK'
        Write-Ok "JAVA_HOME = $env:JAVA_HOME"
    } else {
        Write-Warn '未找到 JAVA_HOME，请安装 JDK 17 并设置 JAVA_HOME'
    }
} else {
    Write-Ok "JAVA_HOME = $env:JAVA_HOME"
}

# ---------------- 1.1 加载可选的大模型配置 ----------------
# 想让智能体走真实大模型时，在本文件同目录放 agent-llm.env（不建议提交到仓库），内容示例：
#   AGENT_LLM_ENABLED=true
#   AGENT_LLM_PROVIDER=modelarts
#   AGENT_LLM_ENDPOINT=https://api.modelarts-maas.com/v1
#   AGENT_LLM_MODEL=deepseek-v3
#   AGENT_LLM_API_KEY=你的Key
# 不配置时智能体使用本地规则引擎，演示不受影响。
$llmEnv = Join-Path $PSScriptRoot 'agent-llm.env'
if (Test-Path $llmEnv) {
    Get-Content $llmEnv -Encoding UTF8 | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith('#') -and $line.Contains('=')) {
            $idx = $line.IndexOf('=')
            $key = $line.Substring(0, $idx).Trim()
            $value = $line.Substring($idx + 1).Trim()
            if ($key) { Set-Item -Path "Env:$key" -Value $value }
        }
    }
    Write-Ok "已加载大模型配置：$llmEnv"
}
if ($env:AGENT_LLM_ENABLED -eq 'true' -and $env:AGENT_LLM_API_KEY) {
    Write-Ok "大模型通道已启用（$($env:AGENT_LLM_PROVIDER)，模型 $($env:AGENT_LLM_MODEL)）"
} else {
    Write-Warn '未配置大模型，智能体使用本地规则引擎（配置方式见 scripts\start-demo.ps1 顶部注释）'
}

$mvn = $null
$mvnCommand = Get-Command mvn.cmd -ErrorAction SilentlyContinue
if ($mvnCommand) { $mvn = $mvnCommand.Source }
if (-not $mvn -and (Test-Path 'D:\idea\plugins\maven-plugin\lib\maven3\bin\mvn.cmd')) {
    $mvn = 'D:\idea\plugins\maven-plugin\lib\maven3\bin\mvn.cmd'
}
if (-not $mvn) {
    Write-Warn '未找到 Maven，请将 mvn 加入 PATH 或修改本脚本中的备用路径'
    exit 1
}
Write-Ok "Maven = $mvn"

$npm = $null
$npmCommand = Get-Command npm.cmd -ErrorAction SilentlyContinue
if ($npmCommand) { $npm = $npmCommand.Source }
if (-not $npm) {
    Write-Warn '未找到 npm，请安装 Node.js 18+'
    exit 1
}
Write-Ok "npm = $npm"

$mysql = Get-Command mysql -ErrorAction SilentlyContinue
if ($mysql) {
    & $mysql.Source -uroot -e 'SELECT 1' *> $null
    if ($LASTEXITCODE -eq 0) {
        Write-Ok 'MySQL 已连接（root 空密码）'
    } else {
        Write-Warn 'MySQL 连接失败，请确认已启动，或修改 application-dev.yml 中的数据源'
    }
} else {
    Write-Warn '未找到 mysql 客户端，跳过数据库连通性检查'
}

# ---------------- 1.5 写入高风险演示场景 ----------------
if ($mysql) {
    $seed = Join-Path $root 'sql\demo_risk_scenario.sql'
    if (Test-Path $seed) {
        Write-Step '写入高风险演示场景（李建国，幂等）'
        Get-Content -Raw -Encoding UTF8 $seed | & $mysql.Source -uroot --default-character-set=utf8mb4 *> $null
        if ($LASTEXITCODE -eq 0) {
            Write-Ok '演示数据已就绪（风险分约 55，可演示一键转工单）'
        } else {
            Write-Warn '演示数据写入失败，若数据库尚未初始化，请先执行 sql 目录下的建表脚本'
        }
    }
}

# ---------------- 2. 启动后端 ----------------
Write-Step '启动后端（端口 8080）'
if (Test-Port 8080) {
    Write-Warn '端口 8080 已被占用，跳过启动。若为旧版本进程，请先关闭再运行本脚本。'
} else {
    $backendCommand = "`$env:JAVA_HOME='$env:JAVA_HOME'; Set-Location '$root'; & '$mvn' spring-boot:run"
    Start-Process -FilePath 'powershell.exe' `
        -ArgumentList '-NoExit', '-NoProfile', '-Command', $backendCommand `
        -WindowStyle Normal
    Write-Ok '已在新窗口启动后端'
}

# ---------------- 3. 启动前端 ----------------
Write-Step '启动前端（端口 5173）'
if (Test-Port 5173) {
    Write-Warn '端口 5173 已被占用，跳过启动（前端可能已在运行）'
} else {
    if (-not (Test-Path (Join-Path $web 'node_modules'))) {
        Write-Warn '首次运行，正在安装前端依赖，请稍候...'
        & $npm --prefix $web install
        if ($LASTEXITCODE -ne 0) {
            Write-Warn '前端依赖安装失败，请进入 ylysh-web 手动执行 npm install'
            exit 1
        }
    }
    $frontendCommand = "Set-Location '$web'; & '$npm' run dev"
    Start-Process -FilePath 'powershell.exe' `
        -ArgumentList '-NoExit', '-NoProfile', '-Command', $frontendCommand `
        -WindowStyle Normal
    Write-Ok '已在新窗口启动前端'
}

# ---------------- 4. 等待就绪 ----------------
Write-Step '等待服务就绪（后端最多 120 秒）'
$backendReady = Wait-Port 8080 120
if ($backendReady) {
    Write-Ok '后端已就绪：http://localhost:8080'
} else {
    Write-Warn '后端启动较慢或失败，请查看后端窗口日志'
}
$frontendReady = Wait-Port 5173 60
if ($frontendReady) {
    Write-Ok '前端已就绪：http://localhost:5173'
} else {
    Write-Warn '前端启动较慢或失败，请查看前端窗口日志'
}

# ---------------- 5. 演示指引 ----------------
Write-Host @"

演示账号（密码均为 123456）
  家属端：li        绑定李建国（主演示账号，高风险场景）
  家属端：wang      绑定王秀兰（正常对照）
  老人端：elder1 / elder2 / elder3
  社区端：grid01（网格员）/ doctor01（社区医生）

重点演示路径
  1. 数据看板：AI 风险分、个体基线、未来 24 小时漏服预测、14 天趋势、一键转社区工单
  2. IoT 设备模拟器：药盒开盒核销、手环心率告警、跌倒、SOS（自动 HMAC 签名上报）
  3. 安全审计日志：照片查看、设备密钥下发、越权访问尝试全程留痕
  4. 华为云能力中心：SIS TTS / ASR、OCR、内容审核真实调用时延
  5. 社区协同工作台：工单自动派单、SLA 倒计时、超时升级

"@ -ForegroundColor Gray

if ($frontendReady) { Start-Process 'http://localhost:5173' }
