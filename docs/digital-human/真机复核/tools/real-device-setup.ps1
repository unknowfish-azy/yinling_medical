# 真机复核环境准备与就绪检查（第三阶段 S6 · R9）
# 用法：以管理员或普通权限执行均可；需先 USB 连接 Android 设备并开启「开发者选项 → USB 调试」
# 执行后如全部输出 OK，即可运行 guardian-real-device-audit.cjs
param(
  [string]$Adb = 'E:\rea-tools\platform-tools\platform-tools\adb.exe',
  [int]$WebPort = 5174,
  [int]$ApiPort = 8080,
  [int]$CdpPort = 9222
)

$ErrorActionPreference = 'Stop'
function Ok($m) { Write-Host "OK   $m" -ForegroundColor Green }
function Bad($m) { Write-Host "FAIL $m" -ForegroundColor Red }
function Info($m) { Write-Host "INFO $m" -ForegroundColor Gray }

Write-Host '=== 真机复核环境准备 ===' -ForegroundColor Cyan

# 1. adb 可用性
if (-not (Test-Path $Adb)) { Bad "adb 不存在：$Adb"; exit 1 }
Ok "adb：$((& $Adb version | Select-Object -First 1))"

# 2. 设备连接
& $Adb kill-server | Out-Null
$devs = & $Adb devices | Select-Object -Skip 1 | Where-Object { $_.Trim() -ne '' }
if (-not $devs) { Bad '未检测到任何设备。请 USB 连接 Android 设备并开启「USB 调试」'; exit 1 }
$serial = ($devs[0] -split "\s+")[0]
Ok "设备已连接：$serial（共 $($devs.Count) 台，本脚本使用第 1 台）"
if ($devs.Count -gt 1) { Info "存在多台设备，如需指定请设置 ANDROID_SERIAL" }

# 3. 设备信息（写入记录）
$props = @{}
foreach ($k in @('ro.product.manufacturer','ro.product.model','ro.build.version.release','ro.build.version.sdk','ro.product.cpu.abi')) {
  $props[$k] = (& $Adb -s $serial shell getprop $k).Trim()
}
$size = (& $Adb -s $serial shell wm size).Trim()
$dens = (& $Adb -s $serial shell wm density).Trim()
Ok "机型：$($props['ro.product.manufacturer']) $($props['ro.product.model']) / Android $($props['ro.build.version.release']) (SDK $($props['ro.build.version.sdk'])) / ABI $($props['ro.product.cpu.abi'])"
Ok "屏幕：$size / 密度：$dens"

# 4. 服务连通（主机侧）
foreach ($p in @($WebPort, $ApiPort)) {
  $t = Test-NetConnection -ComputerName 127.0.0.1 -Port $p -WarningAction SilentlyContinue
  if ($t.TcpTestSucceeded) { Ok "主机服务端口 $p 监听中" } else { Bad "主机服务端口 $p 不可用，请先启动前端/后端" }
}

# 5. 端口反向映射（真机 localhost -> 主机）
& $adb -s $serial reverse tcp:$WebPort tcp:$WebPort | Out-Null
& $adb -s $serial reverse tcp:$ApiPort tcp:$ApiPort | Out-Null
$rev = (& $adb -s $serial reverse --list).Trim()
Ok "adb reverse：$rev"

# 6. 浏览器：优先 Chrome，其次系统浏览器
$chromePkg = (& $adb -s $serial shell pm list packages | Select-String 'com.android.chrome$').ToString().Split(':')[-1]
$launchPkg = if ($chromePkg) { $chromePkg } else { 'com.android.browser' }
Ok "浏览器包：$launchPkg"
& $adb -s $serial shell am start -a android.intent.action.VIEW -d "http://127.0.0.1:$WebPort/" $launchPkg | Out-Null
Info "已在设备上打开页面，请确认设备已登录/已联网"

# 7. 远程调试端口
& $adb -s $serial forward tcp:$CdpPort localabstract:chrome_devtools_remote | Out-Null
Start-Sleep -Seconds 3
try {
  $v = Invoke-RestMethod -Uri "http://127.0.0.1:$CdpPort/json/version" -TimeoutSec 5
  Ok "CDP 就绪：$($v.Browser) @ $($v.'webSocketDebuggerUrl'.Split('@')[-1])"
} catch {
  Bad "CDP 端口 $CdpPort 不可用（Chrome 需处于前台且已允许远程调试）。错误：$($_.Exception.Message)"
  Info "处置：在设备上打开 Chrome → 地址栏访问 chrome://inspect 确认可被发现；或重启 Chrome 后重试"
}

Write-Host '=== 准备完成 ===' -ForegroundColor Cyan
