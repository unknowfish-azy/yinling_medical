#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""银铃药守 · 远程服务器运维脚本（Paramiko）

功能：
    1. 通过 SSH 连接云服务器（支持私钥与密码两种认证方式）；
    2. 依次执行三条预设的部署自检命令，并格式化输出结果；
    3. 对连接失败、认证失败、命令执行超时、命令异常退出等场景给出中文提示。

用法示例：
    python remote_ops.py                                   # 默认自检（三条命令）
    python remote_ops.py --key C:\\keys\\id_ed25519          # 指定私钥
    python remote_ops.py --ask-password                    # 交互输入密码
    python remote_ops.py --cmd "docker ps"                 # 只执行指定命令（可重复）
    python remote_ops.py --command-timeout 30              # 调整单条命令超时

依赖：
    pip install paramiko

安全提示：
    不要把密码或私钥写进代码提交到仓库；私钥建议放在仓库之外，
    或通过 --key / 环境变量 YLYSH_SSH_KEY 指定。
"""
import argparse
import getpass
import os
import socket
import sys
import time

try:
    import paramiko
except ImportError:  # 依赖缺失时给出明确提示，而不是抛栈
    sys.exit("缺少依赖 paramiko，请先执行：pip install paramiko")

SCRIPT_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_ROOT = os.path.dirname(SCRIPT_DIR)

DEFAULT_HOST = "47.110.73.0"
DEFAULT_USER = "root"
DEFAULT_CONNECT_TIMEOUT = 20      # 建立 SSH 连接的超时（秒）
DEFAULT_COMMAND_TIMEOUT = 60      # 单条命令执行的超时（秒）
MAX_OUTPUT_BYTES = 64 * 1024      # 单条命令最多保留 64KB 输出，避免刷屏

# 预设的三条部署自检命令：容器状态、首页可用性、后端健康检查
DEFAULT_COMMANDS = [
    "docker ps --format '{{.Names}}\\t{{.Status}}'",
    "curl -s -o /dev/null -w 'home_http=%{http_code}\\n' http://127.0.0.1/",
    "curl -s --max-time 10 http://127.0.0.1/backend/actuator/health | head -c 200; echo",
]


class RemoteOpsError(Exception):
    """面向用户的运维异常：message 为错误描述，hint 为排查建议。"""

    def __init__(self, message, hint=""):
        super().__init__(message)
        self.hint = hint


def _first_existing(*paths):
    """返回第一个存在的文件路径，都不存在则返回空字符串。"""
    for path in paths:
        if path and os.path.isfile(path):
            return path
    return ""


def default_key_path():
    """按优先级查找私钥：环境变量 -> 脚本目录 -> 仓库 .deploy -> ~/.ssh。"""
    return _first_existing(
        os.environ.get("YLYSH_SSH_KEY", ""),
        os.path.join(SCRIPT_DIR, "id_ed25519"),
        os.path.join(REPO_ROOT, ".deploy", "id_ed25519"),
        os.path.expanduser("~/.ssh/id_ed25519"),
    ) or os.path.join(SCRIPT_DIR, "id_ed25519")


def default_known_hosts():
    """查找 known_hosts；找不到时返回空字符串，由调用方决定降级策略。"""
    return _first_existing(
        os.environ.get("YLYSH_KNOWN_HOSTS", ""),
        os.path.join(SCRIPT_DIR, "known_hosts"),
        os.path.join(REPO_ROOT, ".deploy", "known_hosts"),
    )


def connect(args):
    """建立 SSH 连接，把各类失败转换为带建议的中文异常。"""
    client = paramiko.SSHClient()

    # 主机指纹校验：有 known_hosts 就严格校验，没有则临时信任并提示
    known_hosts = os.path.expanduser(args.known_hosts) if args.known_hosts else default_known_hosts()
    if known_hosts:
        try:
            client.load_host_keys(known_hosts)
            client.set_missing_host_key_policy(paramiko.RejectPolicy())
        except (OSError, paramiko.SSHException) as exc:
            client.close()
            raise RemoteOpsError(
                f"加载 known_hosts 失败：{exc}",
                "请用 --known-hosts 指定正确的 known_hosts 文件。",
            )
    else:
        client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
        print("[提示] 未找到 known_hosts，本次将临时信任服务器主机指纹。")

    connect_kwargs = {
        "hostname": args.host,
        "port": args.port,
        "username": args.user,
        "timeout": args.connect_timeout,
        "banner_timeout": args.connect_timeout,
        "auth_timeout": args.connect_timeout,
    }

    if args.password:
        # 密码登录：显式关闭密钥与 agent，避免误用本机密钥
        connect_kwargs.update(password=args.password, look_for_keys=False, allow_agent=False)
    else:
        key_path = os.path.expanduser(args.key)
        if not os.path.isfile(key_path):
            client.close()
            raise RemoteOpsError(
                f"找不到私钥文件：{key_path}",
                "请用 --key 指定私钥路径，或改用 --password / --ask-password 登录。",
            )
        connect_kwargs.update(key_filename=key_path, look_for_keys=False, allow_agent=False)

    print(f"[连接] {args.user}@{args.host}:{args.port} ...")
    started = time.time()
    try:
        client.connect(**connect_kwargs)
    except paramiko.AuthenticationException:
        client.close()
        raise RemoteOpsError(
            "SSH 认证失败：用户名、私钥或密码不正确。",
            "确认私钥已加入服务器 authorized_keys，或使用 --ask-password 重新输入密码。",
        )
    except paramiko.BadHostKeyException:
        client.close()
        raise RemoteOpsError(
            "服务器主机指纹校验失败，可能存在中间人风险。",
            "请核对 known_hosts 中的指纹是否与服务器一致。",
        )
    except (socket.timeout, TimeoutError):
        client.close()
        raise RemoteOpsError(
            f"连接超时（{args.connect_timeout}s）：{args.host}:{args.port}",
            "请检查网络、安全组是否放行 SSH 端口，以及主机地址是否正确。",
        )
    except paramiko.SSHException as exc:
        client.close()
        raise RemoteOpsError(
            f"SSH 协议协商失败：{exc}",
            "请确认服务器 sshd 正常运行，且客户端与服务端算法兼容。",
        )
    except OSError as exc:
        client.close()
        raise RemoteOpsError(
            f"无法连接服务器：{exc}",
            f"请确认 {args.host}:{args.port} 网络可达（ping / telnet 测试）。",
        )

    print(f"[连接] 成功，耗时 {time.time() - started:.1f}s")
    return client


def _read_output(channel, timeout):
    """轮询读取 stdout/stderr，避免 read() 在长任务上无限阻塞。

    超过 MAX_OUTPUT_BYTES 后继续排空缓冲区但不再保存，防止远端进程因管道写满而卡死。
    """
    out, err = b"", b""
    deadline = time.monotonic() + timeout
    while True:
        progressed = False

        while channel.recv_ready():
            chunk = channel.recv(8192)
            progressed = True
            if len(out) < MAX_OUTPUT_BYTES:
                out += chunk

        while channel.recv_stderr_ready():
            chunk = channel.recv_stderr(8192)
            progressed = True
            if len(err) < MAX_OUTPUT_BYTES:
                err += chunk

        if channel.exit_status_ready() and not channel.recv_ready() and not channel.recv_stderr_ready():
            break

        if time.monotonic() > deadline:
            raise socket.timeout(f"命令执行超过 {timeout}s 未结束")

        if not progressed:
            time.sleep(0.05)

    return out[:MAX_OUTPUT_BYTES], err[:MAX_OUTPUT_BYTES]


def run_command(client, command, index, total, timeout):
    """执行单条命令并格式化输出，返回是否成功（exit code 为 0）。"""
    print()
    print(f"[{index}/{total}] $ {command}")
    print("-" * 60)

    try:
        _, stdout, stderr = client.exec_command(command, timeout=timeout)
        channel = stdout.channel
        channel.settimeout(timeout)
        out_bytes, err_bytes = _read_output(channel, timeout)
        exit_code = channel.recv_exit_status()
    except (socket.timeout, TimeoutError):
        print(f"[超时] 命令在 {timeout}s 内未执行完成，已跳过。")
        return False
    except paramiko.SSHException as exc:
        print(f"[失败] 命令执行异常：{exc}")
        return False
    except OSError as exc:
        print(f"[失败] 与服务器的连接中断：{exc}")
        return False

    out = out_bytes.decode("utf-8", errors="replace").rstrip()
    err = err_bytes.decode("utf-8", errors="replace").rstrip()

    if out:
        print(out)
    if err:
        print(f"[stderr] {err}")

    if exit_code == 0:
        print("[结果] 成功 (exit=0)")
        return True

    print(f"[结果] 失败 (exit={exit_code})")
    return False


def parse_args(argv=None):
    parser = argparse.ArgumentParser(
        description="银铃药守远程运维：连接云服务器并执行部署自检命令",
        formatter_class=argparse.ArgumentDefaultsHelpFormatter,
    )
    parser.add_argument("--host", default=DEFAULT_HOST, help="服务器地址")
    parser.add_argument("--port", type=int, default=22, help="SSH 端口")
    parser.add_argument("--user", default=DEFAULT_USER, help="登录用户")
    parser.add_argument("--key", default=default_key_path(), help="私钥文件路径")
    parser.add_argument("--password", help="登录密码（不建议写在命令行历史中）")
    parser.add_argument("--ask-password", action="store_true", help="交互式输入密码")
    parser.add_argument("--known-hosts", help="known_hosts 文件路径（默认自动查找）")
    parser.add_argument("--connect-timeout", type=int, default=DEFAULT_CONNECT_TIMEOUT, help="连接超时（秒）")
    parser.add_argument("--command-timeout", type=int, default=DEFAULT_COMMAND_TIMEOUT, help="单条命令超时（秒）")
    parser.add_argument("--cmd", action="append", help="自定义命令，可重复指定；不填则执行三条预设命令")
    return parser.parse_args(argv)


def main(argv=None):
    # Windows 控制台默认编码可能不是 UTF-8，这里统一输出编码避免中文乱码
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except Exception:
            pass

    args = parse_args(argv)
    if args.ask_password and not args.password:
        args.password = getpass.getpass("请输入服务器密码：")

    commands = args.cmd if args.cmd else DEFAULT_COMMANDS
    client = None
    try:
        client = connect(args)
        success = 0
        for index, command in enumerate(commands, start=1):
            if run_command(client, command, index, len(commands), args.command_timeout):
                success += 1

        failed = len(commands) - success
        print()
        print("=" * 60)
        print(f"执行汇总：成功 {success}/{len(commands)}，失败 {failed}")
        return 0 if failed == 0 else 1
    except RemoteOpsError as exc:
        print(f"\n[错误] {exc}")
        if exc.hint:
            print(f"[建议] {exc.hint}")
        return 2
    except KeyboardInterrupt:
        print("\n[中断] 用户取消执行。")
        return 130
    finally:
        if client is not None:
            client.close()


if __name__ == "__main__":
    sys.exit(main())