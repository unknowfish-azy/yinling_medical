# =============================================================
# 银铃药守 · 停止占用端口的旧实例
# 用法：
#   .\scripts\stop-app.ps1              # 只停本项目进程（8080）
#   .\scripts\stop-app.ps1 -Port 5173   # 换端口
#   .\scripts\stop-app.ps1 -Force       # 端口被无关进程占用时也停
#   .\scripts\stop-app.ps1 -WhatIf      # 只看是谁占用，不停
#
# 作用：IDEA 里 Run 报 "Port 8080 was already in use" 时用，
#       或打包前清掉占住 target/*.jar 的 java 进程。
# =============================================================

param(
    [int]$Port = 8080,
    [switch]$Force,
    [switch]$WhatIf
)

$ErrorActionPreference = 'Stop'

function Write-Ok([string]$m) { Write-Host "    $m" -ForegroundColor Green }
function Write-Warn([string]$m) { Write-Host "    $m" -ForegroundColor Yellow }
function Write-Err([string]$m) { Write-Host "    $m" -ForegroundColor Red }

# 本项目进程的识别特征：jar 名、spring-boot:run、主类包名
$patterns = @(
    'yinling-medguard',
    'spring-boot:run',
    'com\.example\.ylysh',
    'ylysh-web|vite'
)

function Get-ListenerPids([int]$p) {
    $pids = @()
    try {
        $pids = @(Get-NetTCPConnection -LocalPort $p -State Listen -ErrorAction Stop |
            Select-Object -ExpandProperty OwningProcess -Unique)
    } catch {
        # 旧系统没有该 cmdlet，退回 netstat
        $pids = @(netstat -ano |
            Select-String -Pattern ":$p\s+.*LISTENING\s+(\d+)$" |
            ForEach-Object { [int]$_.Matches[0].Groups[1].Value } |
            Sort-Object -Unique)
    }
    return @($pids | Where-Object { $_ -gt 0 })
}

function Test-OurProcess([string]$cmdline) {
    if (-not $cmdline) { return $false }
    foreach ($p in $patterns) {
        if ($cmdline -match $p) { return $true }
    }
    return $false
}

Write-Host "`n==> 检查端口 $Port" -ForegroundColor Cyan

$pids = Get-ListenerPids $Port
if ($pids.Count -eq 0) {
    Write-Ok "端口 $Port 空闲，无需处理"
    exit 0
}

$targets = @()
foreach ($id in $pids) {
    $proc = Get-CimInstance Win32_Process -Filter "ProcessId = $id" -ErrorAction SilentlyContinue
    if (-not $proc) { continue }
    $name = $proc.Name
    $cmd = $proc.CommandLine
    $ours = Test-OurProcess $cmd
    $tag = if ($ours) { '本项目' } else { '其他程序' }
    Write-Host "    PID $id  $name  [$tag]"
    if ($cmd) { Write-Host "      $cmd" -ForegroundColor DarkGray }
    $targets += [pscustomobject]@{ Id = $id; Name = $name; Ours = $ours }
}

if ($WhatIf) {
    Write-Warn '只看不停（-WhatIf）'
    exit 0
}

$killable = @($targets | Where-Object { $_.Ours -or $Force })
$blocked = @($targets | Where-Object { -not $_.Ours -and -not $Force })

if ($blocked.Count -gt 0) {
    Write-Warn "以下进程不属于本项目，已跳过：$($blocked.Id -join ', ')"
    Write-Warn '确认要停请加 -Force'
}
if ($killable.Count -eq 0) {
    Write-Err "端口 $Port 仍被占用，未停止任何进程"
    exit 1
}

Write-Host "`n==> 停止进程" -ForegroundColor Cyan
foreach ($t in $killable) {
    try {
        Stop-Process -Id $t.Id -Force -ErrorAction Stop
        Write-Ok "已停止 PID $($t.Id) ($($t.Name))"
    } catch {
        Write-Err "停止 PID $($t.Id) 失败：$($_.Exception.Message)"
    }
}

# 等端口真正释放，避免刚停就启动仍报占用
$deadline = (Get-Date).AddSeconds(15)
while ((Get-Date) -lt $deadline) {
    if ((Get-ListenerPids $Port).Count -eq 0) { break }
    Start-Sleep -Milliseconds 300
}

if ((Get-ListenerPids $Port).Count -eq 0) {
    Write-Ok "端口 $Port 已释放，现在可以启动"
    exit 0
}

Write-Err "端口 $Port 仍未释放，可能有子进程或 TIME_WAIT，稍等几秒再试"
exit 1
