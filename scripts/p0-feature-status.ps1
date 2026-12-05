[CmdletBinding()]
param(
    [switch]$Check,
    [string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
)

$ErrorActionPreference = "Stop"

$registryPath = Join-Path $RepoRoot "docs/p0-baseline/features.json"
$inventoryPath = Join-Path $RepoRoot "docs/p0-baseline/FEATURE-INVENTORY.md"
$statusPath = Join-Path $RepoRoot "docs/p0-baseline/FEATURE-STATUS.md"
$jsonPath = Join-Path $RepoRoot "docs/p0-baseline/feature-status.json"

if (-not (Test-Path $registryPath)) {
    throw "找不到功能注册表：$registryPath"
}

$registry = Get-Content -Raw -Encoding UTF8 $registryPath | ConvertFrom-Json
$features = @($registry.features)

function Test-Evidence {
    param($paths)
    if ($null -eq $paths) { return $false }
    $list = @($paths)
    if ($list.Count -eq 0) { return $false }
    foreach ($p in $list) {
        if ([string]::IsNullOrWhiteSpace($p)) { return $false }
        if (-not (Test-Path (Join-Path $RepoRoot $p))) { return $false }
    }
    return $true
}

function Resolve-FeatureStatus {
    param($feature)
    if (-not [string]::IsNullOrWhiteSpace($feature.manualStatus)) {
        return [string]$feature.manualStatus
    }
    if (-not (Test-Evidence $feature.code)) { return "PLANNED" }
    if (-not (Test-Evidence $feature.tests)) { return "IMPLEMENTED" }
    if (-not (Test-Evidence $feature.docs)) { return "UNIT_TESTED" }
    if (-not [string]::IsNullOrWhiteSpace($feature.productionEvidence) -and
        (Test-Path (Join-Path $RepoRoot $feature.productionEvidence))) {
        return "PRODUCTION_VERIFIED"
    }
    return "DOCUMENTED"
}

function Esc {
    param($value)
    if ($null -eq $value) { return "" }
    return ([string]$value).Replace("|", "\|").Replace("`r", " ").Replace("`n", " ")
}

function Join-List {
    param($items)
    $list = @($items)
    if ($list.Count -eq 0) { return "-" }
    return (($list | ForEach-Object { Esc $_ }) -join "；")
}

function Evidence {
    param($items)
    $list = @($items)
    if ($list.Count -eq 0) { return "-" }
    return (($list | ForEach-Object { "``" + (Esc $_) + "``" }) -join "<br>")
}

$results = foreach ($f in $features) {
    [PSCustomObject]@{
        Id = [string]$f.id
        Name = [string]$f.name
        Description = [string]$f.description
        Owner = [string]$f.owner
        TargetDate = [string]$f.targetDate
        Acceptance = [string]$f.acceptance
        Dependencies = @($f.dependencies)
        Blockers = @($f.blockers)
        Code = @($f.code)
        Tests = @($f.tests)
        Docs = @($f.docs)
        Status = Resolve-FeatureStatus $f
    }
}

$counts = $results | Group-Object Status | Sort-Object Name
$countText = (($counts | ForEach-Object { "$($_.Name): $($_.Count)" }) -join "，")
$generatedAt = if ([string]::IsNullOrWhiteSpace([string]$registry.generatedAt)) {
    "unknown"
} else {
    [string]$registry.generatedAt
}

$inventory = [System.Text.StringBuilder]::new()
[void]$inventory.AppendLine("# 功能清单")
[void]$inventory.AppendLine("")
[void]$inventory.AppendLine("> 自动生成，请勿手工修改。源文件：``docs/p0-baseline/features.json``；生成脚本：``scripts/p0-feature-status.ps1``。")
[void]$inventory.AppendLine("")
[void]$inventory.AppendLine("- 生成时间：$generatedAt")
[void]$inventory.AppendLine("- 功能总数：$($results.Count)")
[void]$inventory.AppendLine("")
[void]$inventory.AppendLine("| 功能ID | 功能 | 描述 | 负责人 | 交付节点 | 验收条件 | 依赖 |")
[void]$inventory.AppendLine("| --- | --- | --- | --- | --- | --- | --- |")
foreach ($r in $results) {
    [void]$inventory.AppendLine("| $($r.Id) | $(Esc $r.Name) | $(Esc $r.Description) | $(Esc $r.Owner) | $(Esc $r.TargetDate) | $(Esc $r.Acceptance) | $(Join-List $r.Dependencies) |")
}

$status = [System.Text.StringBuilder]::new()
[void]$status.AppendLine("# 功能状态矩阵")
[void]$status.AppendLine("")
[void]$status.AppendLine("> 自动生成，请勿手工修改。源文件：``docs/p0-baseline/features.json``；生成脚本：``scripts/p0-feature-status.ps1``。")
[void]$status.AppendLine("")
[void]$status.AppendLine("- 生成时间：$generatedAt")
[void]$status.AppendLine("- 状态统计：$countText")
[void]$status.AppendLine("")
[void]$status.AppendLine("状态说明：``PLANNED`` 未开发；``IN_PROGRESS`` 开发中；``IMPLEMENTED`` 代码存在；``UNIT_TESTED`` 单测证据存在；``DOCUMENTED`` 文档证据存在；``PRODUCTION_VERIFIED`` 生产证据存在；``BLOCKED`` 有阻断项。")
[void]$status.AppendLine("")
[void]$status.AppendLine("| 功能ID | 功能 | 状态 | 依赖 | 阻塞项 | 代码证据 | 测试证据 | 文档证据 | 验收条件 |")
[void]$status.AppendLine("| --- | --- | --- | --- | --- | --- | --- | --- | --- |")
foreach ($r in $results) {
    [void]$status.AppendLine("| $($r.Id) | $(Esc $r.Name) | **$($r.Status)** | $(Join-List $r.Dependencies) | $(Join-List $r.Blockers) | $(Evidence $r.Code) | $(Evidence $r.Tests) | $(Evidence $r.Docs) | $(Esc $r.Acceptance) |")
}

$json = [ordered]@{
    generatedAt = $generatedAt
    registryVersion = [string]$registry.version
    counts = @($counts | ForEach-Object {
        [ordered]@{ status = [string]$_.Name; count = [int]$_.Count }
    })
    features = @($results | ForEach-Object {
        [ordered]@{
            id = $_.Id
            name = $_.Name
            status = $_.Status
            owner = $_.Owner
            targetDate = $_.TargetDate
            dependencies = @($_.Dependencies)
            blockers = @($_.Blockers)
            code = @($_.Code)
            tests = @($_.Tests)
            docs = @($_.Docs)
            acceptance = $_.Acceptance
        }
    })
}
$jsonText = $json | ConvertTo-Json -Depth 8

function Normalize-Text {
    param([string]$Text)
    if ($null -eq $Text) { return "" }
    return ($Text -replace "`r`n", "`n").TrimEnd("`n")
}

function Write-Or-Check {
    param([string]$Path, [string]$Content)
    if ($Check) {
        if (-not (Test-Path $Path)) {
            throw "缺少生成文件：$Path；请运行 scripts/p0-feature-status.ps1"
        }
        $existing = [System.IO.File]::ReadAllText($Path, [System.Text.Encoding]::UTF8)
        if ((Normalize-Text $existing) -ne (Normalize-Text $Content)) {
            throw "生成文件已过期：$Path；请运行 scripts/p0-feature-status.ps1"
        }
        return
    }
    [System.IO.File]::WriteAllText($Path, $Content, [System.Text.UTF8Encoding]::new($false))
}

Write-Or-Check $inventoryPath $inventory.ToString()
Write-Or-Check $statusPath $status.ToString()
Write-Or-Check $jsonPath $jsonText

if ($Check) {
    Write-Output "P0 功能状态已同步：$($results.Count) 项；$countText"
} else {
    Write-Output "已生成：$inventoryPath"
    Write-Output "已生成：$statusPath"
    Write-Output "已生成：$jsonPath"
    Write-Output "状态统计：$countText"
}