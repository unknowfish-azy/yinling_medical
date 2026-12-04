# 启动脚本调用示例说明

本文给出 Shell、Python、Node.js 三种语言的调用方式，配套可运行文件位于 `scripts/examples/`：

| 文件 | 语言 | 适用平台 |
| --- | --- | --- |
| `call-start.sh` | Bash 4+ | Linux / macOS / Git Bash |
| `call_start.py` | Python 3.8+ | Windows / Linux / macOS |
| `call_start.mjs` | Node.js 18+ | Windows / Linux / macOS |

## 1. 运行前提

1. 已生成 `target/yinling-medguard-1.0.0-SNAPSHOT.jar`（缺失时加 `--build`）。
2. JDK 17+ 且 `JAVA_HOME` 正确。
3. 已复制 `scripts/env.example` 为 `scripts/env` 并填入真实数据库密码与 `JWT_SECRET`。
4. 目标端口（默认 8080）空闲。

## 2. 启动器参数对照

| 目的 | PowerShell | Shell | 说明 |
| --- | --- | --- | --- |
| 指定配置 | `-EnvFile D:\cfg\prod.env` | `--env-file /etc/ylysh/prod.env` | 缺省读 `scripts/env` 或根 `.env` |
| 自动打包 | `-Build` | `--build` | jar 缺失时执行 `mvn -DskipTests package` |
| 跳过预检 | `-SkipDbCheck` | `--skip-db-check` | 不推荐，生产禁用 |
| 等待秒数 | `-StartupTimeout 180` | `--timeout 180` | 默认 120 秒 |

## 3. Shell

### 3.1 基础调用

```bash
chmod +x scripts/start-app.sh scripts/examples/call-start.sh
./scripts/examples/call-start.sh
```

### 3.2 带参数调用

```bash
ENV_FILE=/etc/ylysh/prod.env STARTUP_TIMEOUT=180 ./scripts/examples/call-start.sh
./scripts/examples/call-start.sh --build --skip-db-check
```

### 3.3 异步调用

```bash
./scripts/examples/call-start.sh --async
# 输出启动器 PID 与日志路径，立即返回；后续用 tail 或 curl 复核
tail -n 20 logs/call-start-*.log
curl -s http://127.0.0.1:8080/actuator/health
```

### 3.4 错误捕获

```bash
./scripts/examples/call-start.sh
case $? in
  0) echo "启动成功" ;;
  1) echo "配置错误：检查 scripts/env" ;;
  2) echo "依赖错误：JDK/jar/端口" ;;
  3) echo "数据库凭据错误" ;;
  4) echo "启动失败：查看 logs/app-*.out.log" ;;
esac
```

## 4. Python

### 4.1 基础调用

```bash
python scripts/examples/call_start.py
```

### 4.2 带参数调用

```bash
python scripts/examples/call_start.py \
  --env-file /etc/ylysh/prod.env \
  --timeout 180 \
  --build
```

### 4.3 异步调用

```bash
python scripts/examples/call_start.py --async
```

`--async` 使用 `asyncio.create_subprocess_exec`，流式打印 `[app] ...` 日志；总超时为 `timeout + 60` 秒，超时会终止子进程。

### 4.4 在代码中调用（同步 + 异常分支）

```python
import subprocess, sys
from pathlib import Path

root = Path("/opt/ylysh")
cmd = ["bash", str(root / "scripts/start-app.sh"),
       "--env-file", "/etc/ylysh/prod.env", "--timeout", "180"]
proc = subprocess.run(cmd, cwd=root, text=True, capture_output=True, timeout=240)
print(proc.stdout)
if proc.returncode != 0:
    print(f"启动失败，退出码 {proc.returncode}：{proc.stderr}", file=sys.stderr)
    sys.exit(proc.returncode)
```

## 5. Node.js

### 5.1 基础调用

```bash
node scripts/examples/call_start.mjs
```

### 5.2 带参数调用

```bash
node scripts/examples/call_start.mjs --env-file ./scripts/env --timeout 180 --build
```

### 5.3 异步调用

```bash
node scripts/examples/call_start.mjs --async
```

### 5.4 在代码中调用（Promise + 错误捕获）

```js
import { spawn } from 'node:child_process';

const child = spawn('bash', ['scripts/start-app.sh', '--env-file', 'scripts/env'], {
  cwd: '/opt/ylysh',
  stdio: 'inherit',
});
child.on('error', (err) => { console.error('无法启动：', err.message); process.exit(2); });
child.on('close', (code) => {
  if (code !== 0) { console.error('启动失败，退出码', code); process.exit(code); }
  console.log('启动成功');
});
```

## 6. 预期输出（成功路径）

```
==> 1/8 加载环境变量
    已加载 scripts/env
==> 2/8 校验配置（profile=prod port=8080）
==> 3/8 检查 Java 运行时
    Java 17（.../bin/java.exe）
==> 6/8 数据库连通性与凭据校验
    DB_OK MySQL 8.0.x / ylysh_db
==> 7/8 启动应用
    PID=12345，日志：logs/app-20261202-180000.out.log
==> 8/8 等待健康检查（最多 120 秒）
    服务已就绪：http://127.0.0.1:8080
[ok] 健康检查通过：http://127.0.0.1:8080/actuator/health
```

错误路径示例：

```
[错误] JWT_SECRET 必须是 ≥32 位且非占位符的随机字符串（prod 必填）   # 退出码 1
[错误] 数据库凭据校验失败：DB_FAIL 1045 Access denied for user ...  # 退出码 3
```

## 7. 退出码约定

| 退出码 | 含义 | 建议处理 |
| --- | --- | --- |
| 0 | 成功且健康检查 UP | 继续后续发布步骤 |
| 1 | 配置缺失/占位符/JWT 不合规 | 修正 env 文件，不重试 |
| 2 | JDK、jar、端口问题 | 安装依赖或停旧实例后重试 |
| 3 | 数据库连接/凭据失败 | 检查网络与账号，禁止盲目重试 |
| 4 | 启动后健康检查失败 | 查看 `logs/app-*.out.log` 尾部 |
| 130 | 人工中断（Python 捕获 Ctrl+C） | 确认进程是否已终止 |

## 8. 注意事项

1. **Windows 上 Shell 示例**需在 Git Bash 或 WSL 中运行；纯 PowerShell 请直接用 `start-app.ps1`。
2. **Node/Python 在 Windows** 优先调用 `pwsh`（PowerShell 7），找不到时回退 `powershell`（5.1）。
   `start-app.ps1` 已保存为 UTF-8 BOM，两种 PowerShell 均可正确解析中文；若系统策略限制脚本执行，使用：
   `powershell -NoProfile -ExecutionPolicy Bypass -File scripts/start-app.ps1`。
3. **异步不等于后台常驻**：`--async` 只是不阻塞调用方，启动器本身仍在前台等待健康检查。
   服务进程由启动器拉起，停止请用 `logs/app.pid` 或 `stop-app.ps1`。
4. **不要在 Web 请求线程中同步调用**启动器（最长阻塞 120 秒），应放入任务队列或部署流水线。
5. 重复调用会被端口检测拦截（退出码 2），属于预期行为，不要用循环重试掩盖。