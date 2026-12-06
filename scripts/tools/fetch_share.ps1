$ErrorActionPreference = 'Stop'
$url = 'https://chatgpt.com/share/6b152c4d-52c4-83ec-b7d4-060b8d58aa68'
$ua = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36'
try {
    $resp = Invoke-WebRequest -Uri $url -TimeoutSec 40 -UseBasicParsing -UserAgent $ua
} catch {
    Write-Output ('FETCH_ERROR: ' + $_.Exception.Message)
    exit 1
}
$html = $resp.Content
Set-Content -Path 'E:\ICT\Medical\scripts\tools\share_page.html' -Value $html -Encoding UTF8
Write-Output ('HTML_LENGTH: ' + $html.Length)
$marker = '银铃'
$pos = $html.IndexOf($marker)
Write-Output ('IDX: ' + $pos)
if ($pos -ge 0) {
    $start = [Math]::Max(0, $pos - 500)
    $len = [Math]::Min(3000, $html.Length - $start)
    Write-Output '---SNIPPET---'
    Write-Output $html.Substring($start, $len)
}
