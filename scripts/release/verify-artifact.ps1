#Requires -Version 7.0
<#
.SYNOPSIS
    发布制品哈希校验（Windows / 本地构建与预发布环境）。

.DESCRIPTION
    与 verify-artifact.sh 行为保持一致：
      1. 运行制品与发布包制品必须一致；
      2. 必须与发布单登记的基线 SHA256 一致（未提供基线直接失败）；
      3. 容器内 /app/app.jar 与宿主机一致（无 docker 时降级为提示）；
      4. 可选校验前端 index.html 哈希。

.PARAMETER AppJar
    实际运行的 jar；本地默认 target\yinling-medguard-1.0.0-SNAPSHOT.jar。

.PARAMETER RelJar
    发布包中的 jar；本地默认与 AppJar 相同（便于单机校验）。

.PARAMETER WebIndex
    前端入口文件；留空跳过。

.PARAMETER ExpectedSha256
    发布单基线哈希，必填。

.PARAMETER EvidenceDir
    证据目录；留空时依次取环境变量 EVID、.\evidence\<时间戳>。

.EXAMPLE
    pwsh ./scripts/release/verify-artifact.ps1 -ExpectedSha256 (Get-FileHash target\yinling-medguard-1.0.0-SNAPSHOT.jar -Algorithm SHA256).Hash

.NOTES
    退出码：0=一致，1=不一致或缺少基线，2=证据目录不可写。
#>
[CmdletBinding()]
param(
    [string]$AppJar = 'target/yinling-medguard-1.0.0-SNAPSHOT.jar',
    [string]$RelJar = '',
    [string]$WebIndex = '',
    [string]$ExpectedSha256 = '',
    [string]$EvidenceDir = '',
    [string]$Container = 'yinling-api'
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($RelJar)) { $RelJar = $AppJar }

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

$logPath = Join-Path $EvidenceDir '03-artifact-sha256.txt'
$script:logLines = [System.Collections.Generic.List[string]]::new()

function Write-Log {
    param([string]$Message)
    Write-Host $Message
    $script:logLines.Add($Message)
}

function Get-Sha256 {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path)) { return $null }
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

$rc = 0
Write-Log ('校验时间：' + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'))
Write-Log "证据目录：$EvidenceDir"

if (-not (Test-Path -LiteralPath $AppJar)) {
    Write-Log "[FAIL] 缺少运行制品：$AppJar"
    Set-Content -Path $logPath -Value ($script:logLines -join "`r`n") -Encoding utf8
    exit 1
}
if (-not (Test-Path -LiteralPath $RelJar)) {
    Write-Log "[FAIL] 缺少发布包制品：$RelJar"
    Set-Content -Path $logPath -Value ($script:logLines -join "`r`n") -Encoding utf8
    exit 1
}

$appSha = Get-Sha256 $AppJar
$relSha = Get-Sha256 $RelJar
$appItem = Get-Item -LiteralPath $AppJar

Write-Log "APP_JAR=$AppJar"
Write-Log "APP_SHA256=$appSha"
Write-Log "REL_SHA256=$relSha"
Write-Log "SIZE_BYTES=$($appItem.Length)"
Write-Log "MTIME=$($appItem.LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss'))"

# 1. 运行制品与发布包一致
if ($appSha -and $appSha -eq $relSha) {
    Write-Log '[PASS] 运行制品与发布包一致'
} else {
    Write-Log '[FAIL] 运行制品与发布包不一致'
    $rc = 1
}

# 2. 与发布单基线一致
if ([string]::IsNullOrWhiteSpace($ExpectedSha256)) {
    Write-Log '[FAIL] 未提供 ExpectedSha256 基线，无法确认制品来源'
    $rc = 1
} elseif ($appSha -eq $ExpectedSha256.Trim().ToLowerInvariant()) {
    Write-Log '[PASS] 与发布单基线哈希一致'
} else {
    Write-Log "[FAIL] 与发布单基线哈希不一致：expected=$($ExpectedSha256.Trim().ToLowerInvariant())"
    $rc = 1
}

# 3. 容器内制品一致
#    未安装 docker 或守护进程不可用时降级为提示；
#    docker 可用但容器内读不到制品，视为不一致。
if (Get-Command docker -ErrorAction SilentlyContinue) {
    docker info *> $null
    if ($LASTEXITCODE -eq 0) {
        $inSha = $null
        try {
            $raw = ((docker exec $Container sha256sum /app/app.jar 2>$null) | Out-String).Trim()
            if (-not [string]::IsNullOrWhiteSpace($raw)) { $inSha = $raw.Split(' ')[0] }
        } catch {
            $inSha = $null
        }
        if ([string]::IsNullOrWhiteSpace($inSha)) {
            Write-Log "[FAIL] 无法读取容器 $Container 内的 /app/app.jar，请确认容器已启动且挂载正确"
            $rc = 1
        } elseif ($inSha.ToLowerInvariant() -eq $appSha) {
            Write-Log '[PASS] 容器内制品与宿主机一致'
        } else {
            Write-Log "[FAIL] 容器内制品不一致：in=$inSha host=$appSha"
            $rc = 1
        }
    } else {
        Write-Log '[WARN] Docker 守护进程不可用，跳过容器内制品校验'
    }
} else {
    Write-Log '[WARN] 未找到 docker 命令，跳过容器内制品校验'
}

# 4. 前端入口哈希（可选）
if (-not [string]::IsNullOrWhiteSpace($WebIndex)) {
    $idxSha = Get-Sha256 $WebIndex
    if ($idxSha) {
        Write-Log "WEB_INDEX=$WebIndex"
        Write-Log "WEB_INDEX_SHA256=$idxSha"
    } else {
        Write-Log "[FAIL] 缺少前端入口：$WebIndex"
        $rc = 1
    }
}

Write-Log ("最终结论：" + $(if ($rc -eq 0) { 'PASS' } else { 'FAIL' }))
Set-Content -Path $logPath -Value ($script:logLines -join "`r`n") -Encoding utf8
Write-Host "证据已写入：$logPath"
exit $rc