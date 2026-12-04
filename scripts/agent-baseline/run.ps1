# 智能体基线评测入口
# 依赖：JDK 17+、Maven 3.9+（项目已自带 mvnw 时可用 mvnw 代替 mvn）
# 运行：pwsh -File scripts/agent-baseline/run.ps1
# 产物：docs/evaluation/baseline-report.json / .md / .svg
# 说明：只跑离线规则通道与知识检索，不启动 Spring、不连库、不调大模型，断网可复现。

param(
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
Push-Location $root
try {
    if (-not $SkipTests) {
        Write-Host '[baseline] 运行基线评测 ...' -ForegroundColor Cyan
    }
    mvn -q -Dtest=BaselineEvaluationTest -DfailIfNoTests=false test
    if ($LASTEXITCODE -ne 0) {
        throw "基线评测失败，退出码 $LASTEXITCODE"
    }
    Write-Host ''
    Write-Host '[baseline] 产物：' -ForegroundColor Green
    Get-ChildItem (Join-Path $root 'docs\evaluation') -Filter 'baseline-report.*' |
        ForEach-Object { Write-Host ("  - " + $_.FullName) }
}
finally {
    Pop-Location
}