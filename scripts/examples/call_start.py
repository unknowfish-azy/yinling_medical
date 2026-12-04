#!/usr/bin/env python3
"""启动器调用示例（Python 3.8+，跨平台）。

覆盖：基础调用、带参数调用、异步调用、错误捕获、结果校验。

运行前提：
  1. JDK 17+，JAVA_HOME 正确
  2. 已构建 target/yinling-medguard-1.0.0-SNAPSHOT.jar
  3. 已按 scripts/env.example 配置真实凭据

用法：
  python scripts/examples/call_start.py
  python scripts/examples/call_start.py --env-file /etc/ylysh/prod.env --timeout 180
  python scripts/examples/call_start.py --async
  python scripts/examples/call_start.py --skip-db-check
"""
from __future__ import annotations

import argparse
import asyncio
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
JAR = ROOT / "target" / "yinling-medguard-1.0.0-SNAPSHOT.jar"
START_PS1 = ROOT / "scripts" / "start-app.ps1"
START_SH = ROOT / "scripts" / "start-app.sh"
DEFAULT_ENV = ROOT / "scripts" / "env"

EXIT_MEANING = {
    1: "配置缺失或占位符未替换（检查 env 文件）",
    2: "JDK / jar / 端口等依赖问题",
    3: "数据库连接或账号密码错误",
    4: "进程启动失败（查看 logs/app-*.out.log）",
}


def build_command(env_file: str, timeout: int, build: bool, skip_db: bool) -> list[str]:
    """按操作系统选择启动脚本与对应参数（ps1 用 -Xxx，sh 用 --xxx）。"""
    if os.name == "nt":
        shell = shutil.which("pwsh") or shutil.which("powershell")
        if not shell:
            raise RuntimeError("未找到 pwsh/powershell")
        cmd = [shell, "-NoProfile", "-File", str(START_PS1), "-EnvFile", env_file,
               "-StartupTimeout", str(timeout)]
        if build:
            cmd.append("-Build")
        if skip_db:
            cmd.append("-SkipDbCheck")
        return cmd
    if not START_SH.exists():
        raise RuntimeError(f"缺少脚本 {START_SH}")
    cmd = ["bash", str(START_SH), "--env-file", env_file, "--timeout", str(timeout)]
    if build:
        cmd.append("--build")
    if skip_db:
        cmd.append("--skip-db-check")
    return cmd


def preflight(env_file: Path) -> None:
    """调用前检查：产物、配置、JDK 版本。"""
    if not env_file.exists():
        raise FileNotFoundError(f"配置文件不存在：{env_file}")
    if not JAR.exists():
        print("[warn] 未找到 jar，将依赖 --build 现场打包")
    java = shutil.which("java")
    if not java:
        raise RuntimeError("未找到 java，请安装 JDK 17 并设置 JAVA_HOME")
    out = subprocess.run([java, "-version"], capture_output=True, text=True).stderr
    match = re.search(r'"(\d+)', out)
    major = int(match.group(1)) if match else 0
    if major < 17:
        raise RuntimeError(f"需要 JDK 17+，当前：{out.splitlines()[0] if out else '未知'}")
    print(f"[check] Java {major}（{java}），配置：{env_file}")


def check_health(url: str, retries: int = 10) -> bool:
    """调用结果校验：轮询 /actuator/health，要求 status=UP。"""
    for _ in range(retries):
        try:
            with urllib.request.urlopen(url, timeout=2) as resp:
                payload = json.loads(resp.read().decode("utf-8"))
                if payload.get("status") == "UP":
                    print(f"[ok] 健康检查通过：{url}")
                    return True
        except (urllib.error.URLError, TimeoutError, json.JSONDecodeError):
            pass
        time.sleep(1)
    print(f"[错误] 健康检查未通过：{url}", file=sys.stderr)
    return False


def run_sync(args: argparse.Namespace) -> int:
    """同步调用：阻塞等待启动脚本返回，再校验健康状态。"""
    cmd = build_command(str(Path(args.env_file)), args.timeout, args.build, args.skip_db_check)
    print("[run] " + " ".join(cmd))
    try:
        proc = subprocess.run(cmd, cwd=ROOT, text=True, capture_output=True,
                              timeout=args.timeout + 60)  # 兜底超时，防止挂死
    except subprocess.TimeoutExpired:
        print("[错误] 启动脚本执行超时", file=sys.stderr)
        return 4
    if proc.stdout:
        print(proc.stdout.rstrip())
    if proc.stderr:
        print(proc.stderr.rstrip(), file=sys.stderr)

    if proc.returncode != 0:
        reason = EXIT_MEANING.get(proc.returncode, "未知错误")
        print(f"[错误] 退出码 {proc.returncode}：{reason}", file=sys.stderr)
        return proc.returncode

    # 二次校验：启动器已等待健康检查，这里再确认一次，防止误报成功
    return 0 if check_health(args.health_url) else 4


async def run_async(args: argparse.Namespace) -> int:
    """异步调用：流式转发启动器输出，适合在协程/任务队列中使用。"""
    cmd = build_command(str(Path(args.env_file)), args.timeout, args.build, args.skip_db_check)
    print("[async] " + " ".join(cmd))
    proc = await asyncio.create_subprocess_exec(
        *cmd, cwd=str(ROOT),
        stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.STDOUT,
    )
    try:
        async def pump() -> None:
            assert proc.stdout is not None
            while True:
                line = await proc.stdout.readline()
                if not line:
                    break
                print("[app] " + line.decode("utf-8", errors="replace").rstrip())

        await asyncio.wait_for(asyncio.gather(pump(), proc.wait()), timeout=args.timeout + 60)
    except asyncio.TimeoutError:
        proc.kill()
        print("[错误] 异步启动超时，已终止", file=sys.stderr)
        return 4

    if proc.returncode != 0:
        reason = EXIT_MEANING.get(proc.returncode, "未知错误")
        print(f"[错误] 退出码 {proc.returncode}：{reason}", file=sys.stderr)
        return proc.returncode
    return 0 if check_health(args.health_url) else 4


def main() -> int:
    parser = argparse.ArgumentParser(description="调用银铃药守启动脚本")
    parser.add_argument("--env-file", default=str(DEFAULT_ENV), help="配置文件路径（默认 scripts/env）")
    parser.add_argument("--timeout", type=int, default=120, help="等待健康检查的秒数")
    parser.add_argument("--build", action="store_true", help="缺少 jar 时自动打包")
    parser.add_argument("--skip-db-check", action="store_true", help="跳过数据库预检")
    parser.add_argument("--async", dest="async_mode", action="store_true", help="异步调用")
    parser.add_argument("--health-url", default="http://127.0.0.1:8080/actuator/health")
    args = parser.parse_args()

    try:
        preflight(Path(args.env_file))
        if args.async_mode:
            return asyncio.run(run_async(args))
        return run_sync(args)
    except (FileNotFoundError, RuntimeError) as exc:
        print(f"[错误] {exc}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("\n[中止] 收到中断信号", file=sys.stderr)
        return 130


if __name__ == "__main__":
    sys.exit(main())

# 预期输出（成功）：
# [check] Java 17（...），配置：.../scripts/env
# [run] powershell -NoProfile -File .../start-app.ps1 ...
# ==> 1/8 加载环境变量
#     DB_OK MySQL 8.0.x / ylysh_db
#     服务已就绪：http://127.0.0.1:8080
# [ok] 健康检查通过：http://127.0.0.1:8080/actuator/health