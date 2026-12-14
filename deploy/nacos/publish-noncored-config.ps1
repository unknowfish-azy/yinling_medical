# ============================================================================
# Stage 1: publish non-core configuration to Nacos
# Usage:
#   .\publish-noncored-config.ps1                       # local 127.0.0.1:8848
#   .\publish-noncored-config.ps1 -ServerAddr 10.0.0.5:8848 -Namespace prod
#   .\publish-noncored-config.ps1 -File .\other.yml -DataId other.yml
# Nacos must be running. Re-running overwrites the same dataId (config change).
# ============================================================================
param(
    [string]$ServerAddr = "127.0.0.1:8848",
    [string]$Namespace = "",
    [string]$Group = "DEFAULT_GROUP",
    [string]$DataId = "yinling-medguard-noncored.yml",
    [string]$File = "$PSScriptRoot/yinling-medguard-noncored.yml"
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path -LiteralPath $File)) {
    throw "config file not found: $File"
}

$curl = Get-Command curl.exe -ErrorAction SilentlyContinue
if (-not $curl) {
    throw "curl.exe not found"
}

$base = "http://" + $ServerAddr + "/nacos"
Write-Host "publish $File -> $base  dataId=$DataId group=$Group tenant=$Namespace"

# --data-urlencode "content@file" reads the file verbatim and form-encodes it,
# so newlines and non-ASCII content are preserved.
$curlArgs = @(
    "-s", "-X", "POST", ($base + "/v1/cs/configs"),
    "--data-urlencode", ("dataId=" + $DataId),
    "--data-urlencode", ("group=" + $Group),
    "--data-urlencode", "type=yaml",
    "--data-urlencode", ("tenant=" + $Namespace),
    "--data-urlencode", ("content@" + $File)
)
$resp = & $curl.Source @curlArgs
Write-Host "publish result: $resp"
if ($resp -ne "true") {
    throw "publish failed, Nacos did not return true"
}

# Read back to confirm the server stored the content
$query = ($base + "/v1/cs/configs?dataId=" + $DataId + "&group=" + $Group + "&tenant=" + $Namespace)
$readBack = (& $curl.Source -s $query) -join "`n"
$local = (Get-Content -LiteralPath $File) -join "`n"
if ($readBack.TrimEnd() -ne $local.TrimEnd()) {
    Write-Warning "read-back content differs from local file, please verify Nacos side"
} else {
    Write-Host "read-back OK: Nacos content matches local file"
}
