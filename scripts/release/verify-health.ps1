#Requires -Version 7.0
<#
.SYNOPSIS
    发布后健康检查（Windows / 本地联调与预发布环境）。

.DESCRIPTION
    与 verify-health.sh 行为保持一致：
      1. 后端直连 / 反向代理两条链路均需返回 UP；
      2. 单独校验 components.db 状态，避免「进程活着但库连不上」；
      3. 校验容器 healthcheck（无 docker 时降级为提示）；
      4. 可选校验前端首页；
      5. 原始响应与判定结果写入证据目录。

.PARAMETER BaseUrl
    后端直连地址，默认 http://127.0.0.1:8080。

.PARAMETER ProxyUrl
    经 Nginx 的地址，例如 http://127.0.0.1/backend；留空跳过。

.PARAMETER FrontendUrl
    前端首页地址，例如 http://127.0.0.1/；留空跳过。

.PARAMETER EvidenceDir
    证据目录；留空时依次取环境变量 EVID、.\evidence\<时间戳>。

.EXAMPLE
    pwsh ./scripts/release/verify-health.ps1

.EXAMPLE
    pwsh ./scripts/release/verify-health.ps1 -ProxyUrl http://127.0.0.1/backend -FrontendUrl http://127.0.0.1/

.NOTES
    退出码：0=通过，1=存在失败项，2=证据目录不可写。
#>
[CmdletBinding()]
param(
    [string]$BaseUrl = 'http://127.0.0.1:8080',
    [string]$ProxyUrl = '',
    [string]$FrontendUrl = '',
    [int]$TimeoutSec = 5,
    [int]$Retries = 12,
    [int]$IntervalSec = 5,
    [string]$EvidenceDir = '',
    [string]$Container = 'yinling-api'
)

$ErrorActionPreference = 'Stop'

# ---- 证据目录解析：显式参数 > 环境变量 EVID > 当前目录 evidence/<时间戳> ----
if ([string]::IsNullOrWhiteSpace($EvidenceDir)) { $EvidenceDir = $env:EVID }
if ([string]::IsNullOrWhiteSpace($EvidenceDir)) {
    $EvidenceDir = Join-Path (Get-Location) ('evidence/' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
}
try {
    New-Item -ItemType Directory -Path $EvidenceDir -Force | Out-Null
} catch {
    Write-Host "[FAIL] 证据目录不可写：$EvidenceDir"
    exit 2
}

$logPath = Join-Path $EvidenceDir '02-health-summary.txt'
$script:logLines = [System.Collections.Generic.List[string]]::new()

function Write-Log {
    param([string]$Message)
    Write-Host $Message
    $script:logLines.Add($Message)
}

# 轮询探测：返回 $true 表示通过
function Invoke-HealthProbe {
    param([string]$Name, [string]$Url, [string]$OutFile)

    $code = '000'
    for ($i = 1; $i -le $Retries; $i++) {
        try {
            $resp = Invoke-WebRequest -Uri $Url -TimeoutSec $TimeoutSec -UseBasicParsing -ErrorAction Stop
            $code = [int]$resp.StatusCode
            # 部分 Spring 响应 Content-Type 会让 PowerShell 把正文解析为 byte[]，
            # 这里统一解码为字符串，避免正则匹配失效导致「HTTP 200 却判失败」。
            $body = $resp.Content
            if ($body -is [byte[]]) { $body = [System.Text.Encoding]::UTF8.GetString($body) }
            Set-Content -Path $OutFile -Value $body -Encoding utf8
            if ($code -eq 200 -and $body -match '"status"\s*:\s*"UP"') {
                Write-Log "[PASS] $Name HTTP=$code 第 $i 次探测成功 URL=$Url"
                return $true
            }
        } catch {
            $code = '000'
        }
        if ($i -lt $Retries) { Start-Sleep -Seconds $IntervalSec }
    }
    Write-Log "[FAIL] $Name HTTP=$code 连续 $Retries 次未通过 URL=$Url"
    return $false
}

$rc = 0
Write-Log ("检查时间：" + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'))
Write-Log "证据目录：$EvidenceDir"

# 1. 后端直连
$primaryFile = Join-Path $EvidenceDir '01-health.json'
if (-not (Invoke-HealthProbe -Name '后端直连' -Url "$BaseUrl/actuator/health" -OutFile $primaryFile)) { $rc = 1 }

# 2. 反向代理（可选）
if (-not [string]::IsNullOrWhiteSpace($ProxyUrl)) {
    $proxyFile = Join-Path $EvidenceDir '01-health-proxy.json'
    if (-not (Invoke-HealthProbe -Name 'Nginx 反向代理' -Url "$ProxyUrl/actuator/health" -OutFile $proxyFile)) { $rc = 1 }
} else {
    Write-Log '[SKIP] 未配置 ProxyUrl，跳过反向代理检查'
}

# 3. 数据库组件
if (Test-Path $primaryFile) {
    $content = (Get-Content -Path $primaryFile -Raw) -replace "`r?`n", ''
    if ($content -match '"db"\s*:\s*\{[^}]*"status"\s*:\s*"UP"') {
        Write-Log '[PASS] 数据库组件 UP'
    } else {
        Write-Log '[FAIL] 数据库组件非 UP，请检查 DB_URL / 账号 / 连接数'
        $rc = 1
    }
} else {
    Write-Log '[FAIL] 未取得健康响应，无法判定数据库组件'
    $rc = 1
}

# 4. 容器 healthcheck（无 docker 时仅提示）
if (Get-Command docker -ErrorAction SilentlyContinue) {
    $state = ''
    try {
        $raw = docker inspect --format '{{.State.Status}}|{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}}' $Container 2>$null
        # 退出码非 0（Docker 未运行/容器不存在）时不要误用提示文本作为状态
        if ($LASTEXITCODE -eq 0) { $state = ($raw | Out-String).Trim() }
    } catch {
        $state = ''
    }
    if ([string]::IsNullOrWhiteSpace($state)) {
        Write-Log "[WARN] 无法读取容器 $Container 状态（可能未创建），跳过该子项"
    } else {
        $parts = $state.Split('|')
        $running = $parts[0]
        $health = if ($parts.Count -gt 1) { $parts[1] } else { 'none' }
        if ($running -eq 'running' -and ($health -in @('healthy', 'none'))) {
            Write-Log "[PASS] 容器 $Container 运行中，健康状态=$health"
        } else {
            Write-Log "[FAIL] 容器 $Container 状态=$running，健康状态=$health"
            $rc = 1
        }
    }
} else {
    Write-Log '[WARN] 未找到 docker 命令，跳过容器健康状态检查'
}

# 5. 前端首页（可选）
if (-not [string]::IsNullOrWhiteSpace($FrontendUrl)) {
    $home = '000'
    try {
        $homeResp = Invoke-WebRequest -Uri $FrontendUrl -TimeoutSec $TimeoutSec -UseBasicParsing -ErrorAction Stop
        $home = [int]$homeResp.StatusCode
    } catch {
        $home = '000'
    }
    if ($home -eq 200) {
        Write-Log "[PASS] 前端首页 HTTP=$home URL=$FrontendUrl"
    } else {
        Write-Log "[FAIL] 前端首页 HTTP=$home URL=$FrontendUrl"
        $rc = 1
    }
} else {
    Write-Log '[SKIP] 未配置 FrontendUrl，跳过首页检查'
}

Write-Log ("最终结论：" + $(if ($rc -eq 0) { 'PASS' } else { 'FAIL' }))
Set-Content -Path $logPath -Value ($script:logLines -join "`r`n") -Encoding utf8
Write-Host "证据已写入：$primaryFile、$logPath"
exit $rc