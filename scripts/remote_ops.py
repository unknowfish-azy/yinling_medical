# -*- coding: utf-8 -*-
"""银铃药守 · 阿里云服务器远程操作脚本

给队友用：连上服务器执行命令，默认执行一组「部署自检」命令。

用法示例：
    python remote_ops.py                                  # 默认自检：容器状态 + 健康检查 + 目录
    python remote_ops.py --cmd "docker ps"                 # 执行任意命令
    python remote_ops.py --cmd "docker logs --tail 100 yinling-api"
    python remote_ops.py --password u123456                # 用密码登录（需服务器已开启密码认证）
    python remote_ops.py --key C:\\keys\\id_ed25519          # 指定私钥文件

说明：
    1. 默认用私钥登录（把 id_ed25519 和本脚本放在一起，或用 --key 指定路径）。
    2. 密码登录需服务器 sshd 已开启 PasswordAuthentication；密码不要写在代码里提交到仓库。
    3. 依赖：pip install paramiko
"""
import argparse
import getpass
import os
import sys

import paramiko

DEFAULT_HOST = "47.110.73.0"
DEFAULT_USER = "root"
DEFAULT_KEY = os.path.join(os.path.dirname(os.path.abspath(__file__)), "id_ed25519")

# 默认执行的部署自检命令
DEFAULT_COMMANDS = [
    "docker ps --format '{{.Names}}\t{{.Status}}'",
    "curl -s -o /dev/null -w 'home=%{http_code}\\n' http://127.0.0.1/",
    "curl -s http://127.0.0.1/backend/actuator/health | head -c 200; echo",
    "ls -lh /opt/yinling/app/app.jar",
]


def build_client(args):
    client = paramiko.SSHClient()
    client.set_missing_host_key_policy(paramiko.AutoAddPolicy())
    connect_kwargs = {
        "hostname": args.host,
        "port": args.port,
        "username": args.user,
        "timeout": 20,
        "banner_timeout": 20,
        "auth_timeout": 20,
    }
    if args.password:
        connect_kwargs["password"] = args.password
        connect_kwargs["look_for_keys"] = False
        connect_kwargs["allow_agent"] = False
    else:
        key_path = os.path.expanduser(args.key)
        if not os.path.isfile(key_path):
            sys.exit(f"找不到私钥文件：{key_path}\n请用 --key 指定路径，或改用 --password 登录。")
        connect_kwargs["key_filename"] = key_path
        connect_kwargs["look_for_keys"] = False
        connect_kwargs["allow_agent"] = False
    client.connect(**connect_kwargs)
    return client


def run(client, command):
    print(f"\n$ {command}")
    stdin, stdout, stderr = client.exec_command(command, timeout=120)
    out = stdout.read().decode("utf-8", errors="replace").rstrip()
    err = stderr.read().decode("utf-8", errors="replace").rstrip()
    code = stdout.channel.recv_exit_status()
    if out:
        print(out)
    if err:
        print(f"[stderr] {err}")
    if code != 0:
        print(f"[exit] {code}")
    return code


def main():
    parser = argparse.ArgumentParser(description="银铃药守服务器远程操作")
    parser.add_argument("--host", default=DEFAULT_HOST, help="服务器地址")
    parser.add_argument("--port", type=int, default=22, help="SSH 端口")
    parser.add_argument("--user", default=DEFAULT_USER, help="登录用户")
    parser.add_argument("--key", default=DEFAULT_KEY, help="私钥文件路径")
    parser.add_argument("--password", help="登录密码（不填则用私钥）")
    parser.add_argument("--ask-password", action="store_true", help="交互式输入密码")
    parser.add_argument("--cmd", action="append", help="要执行的命令，可重复指定")
    args = parser.parse_args()

    if args.ask_password and not args.password:
        args.password = getpass.getpass("请输入服务器密码：")

    client = build_client(args)
    try:
        commands = args.cmd if args.cmd else DEFAULT_COMMANDS
        for command in commands:
            run(client, command)
    finally:
        client.close()


if __name__ == "__main__":
    main()
