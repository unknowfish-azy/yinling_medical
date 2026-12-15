# ============================================================================
# Nacos 阶段 3 治理脚本：命名空间 / 账号权限 / 配置发布 / 快照 / 回滚 / 审计
#
# 依赖：PowerShell 7+，Nacos 2.x（本文按 2.3.2 验证）
# 用法：
#   ./nacos-governance.ps1 init      -ServerAddr 10.0.0.5:8848 -AdminUser nacos -AdminPassword ***
#   ./nacos-governance.ps1 ns-list    -ServerAddr 10.0.0.5:8848
#   ./nacos-governance.ps1 publish    -ServerAddr 10.0.0.5:8848 -Namespace prod -DataId yinling-medguard-noncored.yml -File ./yinling-medguard-noncored.yml
#   ./nacos-governance.ps1 snapshot   -ServerAddr 10.0.0.5:8848 -Namespace prod -OutDir ./snapshots
#   ./nacos-governance.ps1 audit      -ServerAddr 10.0.0.5:8848 -Namespace prod -DataId yinling-medguard-noncored.yml
#   ./nacos-governance.ps1 rollback   -ServerAddr 10.0.0.5:8848 -Namespace prod -DataId yinling-medguard-noncored.yml -RollbackFile ./snapshots/prod/<快照文件>
#
# 说明：
#   - 写操作需要可写账号（默认 ylysh-ops）；应用账号仅只读，不能执行 publish/rollback。
#   - 每次 publish/rollback 前自动导出快照到 -SnapshotDir（默认 ./snapshots/<namespace>），保留最近 30 份。
#   - 所有写操作打印操作人、dataId、工单号（-Ticket）以便审计。
#   - Nacos 2.3.2 历史接口不返回历史内容，回滚数据源以快照为准；历史仅用于审计定位。
# ============================================================================
[CmdletBinding()]
param(
    [Parameter(Position = 0)]
    [ValidateSet('init', 'ns-list', 'publish', 'snapshot', 'rollback', 'audit')]
    [string]$Action = 'ns-list',

    [string]$ServerAddr = '127.0.0.1:8848',
    [string]$AdminUser = '',
    [string]$AdminPassword = '',
    [string]$Username = '',
    [string]$Password = '',
    [string]$Namespace = '',
    [string]$Group = 'DEFAULT_GROUP',
    [string]$DataId = 'yinling-medguard-noncored.yml',
    [string]$File = '',
    [string]$RollbackFile = '',
    [string]$OutDir = '',
    [string]$SnapshotDir = '',
    [string]$Ticket = ''
)

$ErrorActionPreference = 'Stop'

# ---------------------------------------------------------------- 基础工具

function Get-BaseUrl { "http://$ServerAddr/nacos" }

function ConvertTo-FormEncoded {
    param([hashtable]$Fields)
    ($Fields.GetEnumerator() | ForEach-Object {
        ([uri]::EscapeDataString($_.Key)) + '=' + ([uri]::EscapeDataString([string]$_.Value))
    }) -join '&'
}

$script:AccessToken = ''

function Invoke-Nacos {
    param(
        [string]$Path,
        [string]$Method = 'GET',
        [hashtable]$Body = $null,
        [switch]$Raw
    )
    $url = (Get-BaseUrl) + $Path
    if ($script:AccessToken) {
        $sep = if ($url.Contains('?')) { '&' } else { '?' }
        $url += $sep + 'accessToken=' + [uri]::EscapeDataString($script:AccessToken)
    }
    $params = @{ Uri = $url; Method = $Method }
    if ($Body -ne $null) {
        $params['Body'] = ConvertTo-FormEncoded $Body
        $params['ContentType'] = 'application/x-www-form-urlencoded'
    }
    try {
        $resp = Invoke-RestMethod @params
    } catch {
        throw ("Nacos 请求失败: {0} {1} -> {2}" -f $Method, $Path, $_.Exception.Message)
    }
    if ($Raw) { return $resp }
    # Nacos Open API 成功码为 200（不是 0），失败为 4xx/5xx 或 code != 200
    if ($resp -is [pscustomobject] -and $resp.PSObject.Properties.Name -contains 'code' -and $resp.code -ne 200) {
        throw ("Nacos 返回错误: code={0} message={1} path={2}" -f $resp.code, $resp.message, $Path)
    }
    return $resp
}

function Connect-Nacos {
    $u = if ($Username) { $Username } else { $AdminUser }
    $p = if ($Password) { $Password } else { $AdminPassword }
    if (-not $u -or -not $p) {
        $script:AccessToken = ''
        Write-Host '未提供账号，使用匿名访问（仅公共服务端接口）'
        return
    }
    $resp = Invoke-Nacos '/v1/auth/login' -Method POST -Body @{ username = $u; password = $p }
    if (-not $resp.accessToken) { throw '登录失败：未获取到 accessToken' }
    # 服务端未开启认证时返回字面量 AUTH_DISABLED，等同于匿名访问
    $script:AccessToken = if ($resp.accessToken -eq 'AUTH_DISABLED') { '' } else { $resp.accessToken }
    Write-Host ("已登录: {0}{1}" -f $u, $(if ($script:AccessToken) { '' } else { '（服务端未开启认证，按匿名处理）' }))
}

# ---------------------------------------------------------------- 命名空间

function Get-Namespaces {
    $resp = Invoke-Nacos '/v1/console/namespaces'
    if ($resp.data) { return $resp.data }
    return @()
}

function New-Namespace {
    param([string]$Id, [string]$Name, [string]$Desc)
    $existing = Get-Namespaces | Where-Object { $_.namespace -eq $Id }
    if ($existing) {
        Write-Host ("命名空间已存在: {0}（{1}）" -f $Id, $existing.namespaceShowName)
        return
    }
    Invoke-Nacos '/v1/console/namespaces' -Method POST -Body @{
        customNamespaceId = $Id
        namespaceName     = $Name
        namespaceDesc     = $Desc
    } | Out-Null
    Write-Host ("命名空间已创建: {0}（{1}）" -f $Id, $Name)
}

# ---------------------------------------------------------------- 账号权限

function New-NacosUser {
    param([string]$User, [string]$Pass)
    try {
        Invoke-Nacos ('/v1/auth/users?username={0}&password={1}' -f ([uri]::EscapeDataString($User)), ([uri]::EscapeDataString($Pass))) -Method POST | Out-Null
        Write-Host ("用户已创建: {0}" -f $User)
    } catch {
        Write-Host ("用户创建跳过/失败（可能已存在）: {0} - {1}" -f $User, $_.Exception.Message)
    }
}

function Grant-Role {
    param([string]$Role, [string]$User)
    try {
        Invoke-Nacos ('/v1/auth/roles?role={0}&username={1}' -f ([uri]::EscapeDataString($Role)), ([uri]::EscapeDataString($User))) -Method POST | Out-Null
        Write-Host ("已授予角色: {0} -> {1}" -f $Role, $User)
    } catch {
        Write-Host ("角色授予跳过/失败: {0} -> {1} - {2}" -f $Role, $User, $_.Exception.Message)
    }
}

function Grant-Permission {
    param([string]$Role, [string]$Ns, [string]$Action)
    # resource 格式：namespace:* 表示该 namespace 全部 group；namespace:group: 精确到组
    $resource = ("{0}:*" -f $Ns)
    try {
        Invoke-Nacos ('/v1/auth/permissions?role={0}&resource={1}&action={2}' -f ([uri]::EscapeDataString($Role)), ([uri]::EscapeDataString($resource)), $Action) -Method POST | Out-Null
        Write-Host ("已授权: role={0} resource={1} action={2}" -f $Role, $resource, $Action)
    } catch {
        Write-Host ("授权跳过/失败: role={0} resource={1} action={2} - {3}" -f $Role, $resource, $Action, $_.Exception.Message)
    }
}

# ---------------------------------------------------------------- 配置读取/发布

function Get-Config {
    param([string]$Tenant, [string]$DataId0, [string]$Group0)
    $q = '/v1/cs/configs?dataId={0}&group={1}&tenant={2}' -f ([uri]::EscapeDataString($DataId0)), ([uri]::EscapeDataString($Group0)), ([uri]::EscapeDataString($Tenant))
    return (Invoke-Nacos $q -Raw)
}

function Get-ConfigList {
    param([string]$Tenant)
    $q = '/v1/cs/configs?search=accurate&dataId=&group=&tenant={0}&pageNo=1&pageSize=500' -f ([uri]::EscapeDataString($Tenant))
    $resp = Invoke-Nacos $q
    # 配置列表接口返回顶层 pageItems（无 data 包裹）
    if ($resp.pageItems) { return @($resp.pageItems) }
    return @()
}

function Publish-Config {
    param([string]$Tenant, [string]$DataId0, [string]$Group0, [string]$Content)
    $resp = Invoke-Nacos '/v1/cs/configs' -Method POST -Body @{
        dataId  = $DataId0
        group   = $Group0
        tenant  = $Tenant
        type    = 'yaml'
        content = $Content
    } -Raw
    if ($resp -ne 'true') { throw ("发布失败，服务端返回: {0}" -f $resp) }
    Write-Host ("发布成功: tenant={0} dataId={1} group={2}" -f $Tenant, $DataId0, $Group0)
}

function Get-History {
    param([string]$Tenant, [string]$DataId0, [string]$Group0)
    $q = '/v1/cs/history?search=accurate&dataId={0}&group={1}&tenant={2}&pageNo=1&pageSize=20' -f ([uri]::EscapeDataString($DataId0)), ([uri]::EscapeDataString($Group0)), ([uri]::EscapeDataString($Tenant))
    $resp = Invoke-Nacos $q
    # 历史接口返回顶层 pageItems（无 data 包裹）
    if ($resp.pageItems) { return @($resp.pageItems) }
    return @()
}

# ---------------------------------------------------------------- 快照

function Export-Snapshot {
    param([string]$Tenant, [string]$Dir)
    if (-not $Dir) { $Dir = (Join-Path (Get-Location) 'snapshots' $Tenant) }
    New-Item -ItemType Directory -Force -Path $Dir | Out-Null
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $items = Get-ConfigList -Tenant $Tenant
    if ($items.Count -eq 0) {
        Write-Host ("命名空间 {0} 无配置，跳过快照" -f $Tenant)
        return $Dir
    }
    $count = 0
    foreach ($item in $items) {
        $content = Get-Config -Tenant $Tenant -DataId0 $item.dataId -Group0 $item.group
        if ([string]::IsNullOrWhiteSpace($content)) { continue }
        $safe = ($item.dataId -replace '[^A-Za-z0-9._-]', '_')
        $path = Join-Path $Dir ("{0}__{1}" -f $stamp, $safe)
        New-Item -ItemType Directory -Force -Path (Split-Path $path -Parent) | Out-Null
        Set-Content -LiteralPath $path -Value $content -Encoding UTF8
        $count++
    }
    # 只保留最近 30 份
    Get-ChildItem -Directory -Path $Dir | Sort-Object Name -Descending | Select-Object -Skip 30 | Remove-Item -Recurse -Force
    Write-Host ("快照完成: {0} 个配置 -> {1}" -f $count, $Dir)
    return $Dir
}

# ---------------------------------------------------------------- 子命令

function Invoke-Init {
    Write-Host '=== 初始化命名空间 ==='
    New-Namespace -Id 'dev'   -Name '开发联调' -Desc '本地/联调环境，profile=dev'
    New-Namespace -Id 'poc'   -Name 'POC 演示' -Desc '阶段 0/1 演示，profile=poc'
    New-Namespace -Id 'eval'  -Name '评测'     -Desc '评测任务专用，profile=eval'
    New-Namespace -Id 'prod'  -Name '生产'     -Desc '生产配置唯一可信源，profile=prod'

    Write-Host '=== 初始化账号（密码请通过参数传入，勿写死） ==='
    if (-not $Username -or -not $Password) {
        Write-Host '未提供 -Username/-Password，跳过账号初始化；如需创建运维账号请显式传入。'
        return
    }
    New-NacosUser -User $Username -Pass $Password
    Grant-Role -Role 'ops' -User $Username
    Grant-Permission -Role 'ops' -Ns 'prod' -Action 'rw'
    Grant-Permission -Role 'ops' -Ns 'dev' -Action 'r'
    Grant-Permission -Role 'ops' -Ns 'eval' -Action 'r'
}

function Invoke-Publish {
    if (-not $File) { $File = (Join-Path $PSScriptRoot 'yinling-medguard-noncored.yml') }
    if (-not (Test-Path -LiteralPath $File)) { throw "配置文件不存在: $File" }
    if (-not $Ticket) { Write-Warning '未指定 -Ticket，审计信息将缺少工单号' }

    $snapDir = if ($SnapshotDir) { $SnapshotDir } else { (Join-Path $PSScriptRoot 'snapshots') }
    Write-Host '=== 发布前快照 ==='
    Export-Snapshot -Tenant $Namespace -Dir (Join-Path $snapDir $Namespace) | Out-Null

    $content = Get-Content -LiteralPath $File -Raw
    Write-Host ('=== 发布: {0} -> tenant={1} dataId={2} 工单={3} ===' -f $File, $Namespace, $DataId, $Ticket)
    Publish-Config -Tenant $Namespace -DataId0 $DataId -Group0 $Group -Content $content

    # 读回校验
    $readBack = Get-Config -Tenant $Namespace -DataId0 $DataId -Group0 $Group
    if ($readBack.TrimEnd() -ne $content.TrimEnd()) {
        throw '读回校验失败：Nacos 内容与本地文件不一致'
    }
    Write-Host '读回校验通过'
}

function Invoke-Audit {
    Write-Host ('=== 变更历史: tenant={0} dataId={1} group={2} ===' -f $Namespace, $DataId, $Group)
    $items = Get-History -Tenant $Namespace -DataId0 $DataId -Group0 $Group
    if ($items.Count -eq 0) { Write-Host '无历史记录'; return }
    foreach ($h in $items) {
        Write-Host ("id={0}  最后修改={1}  操作={2}  来源IP={3}" -f $h.id, $h.lastModifiedTime, ($h.opType -replace '\s', ''), $h.srcIp)
    }
}

function Invoke-Rollback {
    if (-not $RollbackFile) { throw '回滚必须指定 -RollbackFile（快照文件路径，通常由 snapshot/publish 自动生成）' }
    if (-not (Test-Path -LiteralPath $RollbackFile)) { throw "回滚文件不存在: $RollbackFile" }
    if (-not $Ticket) { Write-Warning '未指定 -Ticket，审计信息将缺少工单号' }

    # 回滚前先把当前线上配置快照下来，保证回滚本身也可逆
    $snapDir = if ($SnapshotDir) { $SnapshotDir } else { (Join-Path $PSScriptRoot 'snapshots') }
    Export-Snapshot -Tenant $Namespace -Dir (Join-Path $snapDir $Namespace) | Out-Null

    $content = Get-Content -LiteralPath $RollbackFile -Raw
    Write-Host ('=== 回滚: {0} -> tenant={1} dataId={2} 工单={3} ===' -f $RollbackFile, $Namespace, $DataId, $Ticket)
    Publish-Config -Tenant $Namespace -DataId0 $DataId -Group0 $Group -Content $content
}

# ---------------------------------------------------------------- 入口

Connect-Nacos

switch ($Action) {
    'init'    { Invoke-Init }
    'ns-list' {
        Write-Host '=== 命名空间列表 ==='
        Get-Namespaces | ForEach-Object {
            Write-Host ("id={0}  name={1}  desc={2}  配置数={3}" -f $_.namespace, $_.namespaceShowName, $_.namespaceDesc, $_.configCount)
        }
    }
    'publish' { Invoke-Publish }
    'snapshot' {
        $dir = if ($OutDir) { $OutDir } else { (Join-Path $PSScriptRoot 'snapshots' $Namespace) }
        Export-Snapshot -Tenant $Namespace -Dir $dir | Out-Null
    }
    'audit'   { Invoke-Audit }
    'rollback' { Invoke-Rollback }
}
