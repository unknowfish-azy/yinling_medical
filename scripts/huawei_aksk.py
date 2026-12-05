#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
华为云 AK/SK 安全录入与 SIS 连通性校验工具（跨平台，仅依赖 Python 3.8+ 标准库）。

说明：华为云不提供通过 API 读取已有 SK 的能力，SK 只在控制台创建时展示一次。
本脚本负责「安全录入 -> 真实调用校验 -> 写入配置文件」，不会、也无法从云端拉取密钥。

用法：
  python huawei_aksk.py                              # 交互录入，校验后写入 ./.env
  python huawei_aksk.py --csv credentials.csv        # 从控制台下载的 credentials.csv 读取
  python huawei_aksk.py --env-file /opt/yinling/.env --region cn-north-4
  python huawei_aksk.py --skip-verify --dry-run      # 只检查格式与目标文件，不联网、不落盘
  python huawei_aksk.py --show-secret                # 输出时完整显示 SK（默认脱敏）
"""

import argparse
import base64
import getpass
import hashlib
import hmac
import json
import os
import re
import subprocess
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone
from pathlib import Path

DEFAULT_REGION = "cn-north-4"
DEFAULT_ENDPOINT = "https://sis-ext.{region}.myhuaweicloud.com"
TTS_PATH = "/v1/{project_id}/tts"
AK_PATTERN = re.compile(r"^[A-Za-z0-9]{16,64}$")
SK_PATTERN = re.compile(r"^[A-Za-z0-9/+=]{32,128}$")
ENV_KEYS = ("HUAWEI_AK", "HUAWEI_SK", "HUAWEI_PROJECT_ID", "HUAWEI_REGION", "HUAWEI_SECURITY_TOKEN")


class VerifyError(Exception):
    """校验失败，message 面向用户，hint 为排查建议。"""

    def __init__(self, message, hint=""):
        super().__init__(message)
        self.hint = hint


def setup_console():
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8", errors="replace")
        except Exception:
            pass


def mask(value, show=False):
    if not value:
        return "(空)"
    if show or len(value) <= 8:
        return value
    return f"{value[:4]}****{value[-4:]}"


def sha256_hex(data):
    return hashlib.sha256(data).hexdigest()


def sign_headers(method, url, headers, body, ak, sk, region, service):
    """按华为云 SDK-HMAC-SHA256 规范对请求签名。"""
    parsed = urllib.parse.urlparse(url)
    host = parsed.netloc
    canonical_uri = urllib.parse.quote(parsed.path or "/", safe="/~")
    query_pairs = urllib.parse.parse_qsl(parsed.query, keep_blank_values=True)
    canonical_query = "&".join(
        f"{urllib.parse.quote(k, safe='~')}={urllib.parse.quote(v, safe='~')}"
        for k, v in sorted(query_pairs)
    )

    x_sdk_date = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    signed = {k.lower().strip(): str(v).strip() for k, v in headers.items()}
    signed["host"] = host
    signed["x-sdk-date"] = x_sdk_date

    canonical_headers = "".join(f"{k}:{signed[k]}\n" for k in sorted(signed))
    signed_headers = ";".join(sorted(signed))
    payload_hash = sha256_hex(body or b"")
    canonical_request = "\n".join(
        [method, canonical_uri, canonical_query, canonical_headers, signed_headers, payload_hash]
    )
    string_to_sign = "\n".join(
        ["SDK-HMAC-SHA256", x_sdk_date, sha256_hex(canonical_request.encode("utf-8"))]
    )
    signature = hmac.new(sk.encode("utf-8"), string_to_sign.encode("utf-8"), hashlib.sha256).hexdigest()
    signed["authorization"] = (
        f"SDK-HMAC-SHA256 Credential={ak}/{x_sdk_date[:8]}/{region}/{service}/sdk_request, "
        f"SignedHeaders={signed_headers}, Signature={signature}"
    )
    return signed


def http_request(method, url, headers, body, timeout=20):
    request = urllib.request.Request(url, data=body, headers=headers, method=method)
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as exc:
        return exc.code, exc.read()
    except urllib.error.URLError as exc:
        raise VerifyError(
            f"网络异常，无法连接 {url}",
            "检查服务器能否访问华为云 443 端口、DNS 解析、代理设置或安全组出方向规则。",
        ) from exc
    except TimeoutError as exc:
        raise VerifyError("请求超时", "网络较慢或被拦截，可调大超时时间后重试。") from exc


def describe_error(payload):
    if not payload:
        return ""
    try:
        data = json.loads(payload.decode("utf-8", "replace"))
    except Exception:
        return payload[:300].decode("utf-8", "replace")
    for key in ("error_msg", "message", "error_message"):
        if isinstance(data.get(key), str):
            return data[key]
    error = data.get("error")
    if isinstance(error, dict):
        return str(error.get("message") or error.get("code") or error)
    for key in ("error_code", "code"):
        if key in data:
            return f"{data.get(key)}"
    return json.dumps(data, ensure_ascii=False)[:300]


def verify_sis(ak, sk, project_id, region, endpoint):
    """调用 SIS TTS 接口验证 AK/SK 与 SIS 权限，返回 (耗时毫秒, 音频字节数, trace_id)。"""
    url = endpoint.rstrip("/") + TTS_PATH.format(project_id=project_id)
    body = json.dumps(
        {
            "text": "银铃药守密钥校验",
            "config": {
                "audio_format": "mp3",
                "sample_rate": "16000",
                "property": "chinese_xiaoqi_common",
                "speed": 50,
                "pitch": 50,
                "volume": 50,
            },
        },
        ensure_ascii=False,
    ).encode("utf-8")
    headers = sign_headers("POST", url, {"content-type": "application/json"}, body, ak, sk, region, "sis")

    started = datetime.now()
    status, payload = http_request("POST", url, headers, body)
    elapsed = int((datetime.now() - started).total_seconds() * 1000)

    if status == 200:
        try:
            data = json.loads(payload.decode("utf-8"))
            audio = base64.b64decode(data.get("result", {}).get("data", ""))
            if not audio:
                raise ValueError("返回音频为空")
            return elapsed, len(audio), data.get("trace_id", "")
        except Exception as exc:
            raise VerifyError(f"接口返回 200 但响应无法解析：{exc}", "确认 SIS 接口版本与响应结构未被代理篡改。") from exc

    detail = describe_error(payload)
    hint = {
        401: "AK/SK 不正确、已禁用、临时密钥缺少 security-token，或本机时间与标准时间偏差超过 5 分钟。",
        403: "IAM 权限不足或 SIS 服务未开通；请确认子用户已授予 SIS 权限并在控制台开通语音交互服务。",
        404: "project-id 与 region 不匹配，或 endpoint 地址错误。",
        400: "请求参数被拒绝；确认 project-id 属于该区域且 SIS 接口可用。",
    }.get(status, "请根据错误码在华为云 SIS/IAM 文档中排查。")
    raise VerifyError(f"HTTP {status}：{detail or '无错误详情'}", hint)


def load_csv(path):
    import csv

    with open(path, newline="", encoding="utf-8-sig") as handle:
        rows = list(csv.DictReader(handle))
    if not rows:
        raise SystemExit(f"[错误] CSV 为空：{path}")
    row = rows[0]
    normalized = {k.strip().lower().replace(" ", "").replace("_", ""): v.strip() for k, v in row.items() if k}
    ak = normalized.get("accesskeyid") or normalized.get("ak")
    sk = normalized.get("secretaccesskey") or normalized.get("sk")
    if not ak or not sk:
        raise SystemExit("[错误] CSV 缺少 Access Key Id / Secret Access Key 列。")
    return ak, sk


def prompt_value(label, secret=False, default=None):
    suffix = f"（默认 {default}）" if default else ""
    try:
        if secret:
            value = getpass.getpass(f"{label}{suffix}: ")
        else:
            value = input(f"{label}{suffix}: ")
    except (EOFError, KeyboardInterrupt):
        raise SystemExit("\n[已取消]")
    return value.strip() or (default or "")


def validate_format(ak, sk):
    if not AK_PATTERN.match(ak):
        raise SystemExit("[错误] AK 格式不正确：应为 16~64 位字母或数字。")
    if not SK_PATTERN.match(sk):
        raise SystemExit("[错误] SK 格式不正确：应为 32~128 位字母、数字或 /+=。")


def git_state(path):
    """返回 (是否被 Git 跟踪, 是否被忽略)。非 Git 仓库返回 (False, True)。"""
    directory = str(path.parent if path.parent.exists() else Path.cwd())
    name = path.name
    try:
        tracked = subprocess.run(
            ["git", "-C", directory, "ls-files", "--error-unmatch", name],
            capture_output=True,
        ).returncode == 0
        ignored = subprocess.run(
            ["git", "-C", directory, "check-ignore", "-q", name],
            capture_output=True,
        ).returncode == 0
        return tracked, ignored
    except FileNotFoundError:
        return False, True


def write_env_file(path, values):
    lines = path.read_text(encoding="utf-8").splitlines() if path.exists() else []
    updated = {}
    for index, line in enumerate(lines):
        match = re.match(r"^\s*([A-Z0-9_]+)\s*=", line)
        if match and match.group(1) in ENV_KEYS:
            key = match.group(1)
            lines[index] = f"{key}={values[key]}"
            updated[key] = True

    if lines and lines[-1].strip():
        lines.append("")
    for key in ENV_KEYS:
        if key not in updated:
            lines.append(f"{key}={values[key]}")

    path.parent.mkdir(parents=True, exist_ok=True)
    fd, temp_name = tempfile.mkstemp(prefix=".env.", dir=str(path.parent))
    try:
        with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as handle:
            handle.write("\n".join(lines) + "\n")
        os.replace(temp_name, path)
    finally:
        if os.path.exists(temp_name):
            os.unlink(temp_name)

    if os.name == "nt":
        user = os.environ.get("USERNAME", "")
        subprocess.run(
            ["icacls", str(path), "/inheritance:r", "/grant:r", f"{user}:F"],
            capture_output=True,
        )
    else:
        os.chmod(path, 0o600)


def main():
    setup_console()
    parser = argparse.ArgumentParser(description="华为云 AK/SK 安全录入与 SIS 连通性校验")
    parser.add_argument("--csv", help="从控制台下载的 credentials.csv 读取")
    parser.add_argument("--env-file", default="./.env", help="写入的目标 env 文件（默认 ./.env）")
    parser.add_argument("--region", default=DEFAULT_REGION, help=f"区域，默认 {DEFAULT_REGION}")
    parser.add_argument("--project-id", help="项目 ID；不传则交互输入")
    parser.add_argument("--endpoint", help="SIS 端点；默认 sis-ext.<region>.myhuaweicloud.com")
    parser.add_argument("--security-token", help="临时访问密钥的 security-token（永久密钥留空）")
    parser.add_argument("--skip-verify", action="store_true", help="跳过联网校验")
    parser.add_argument("--dry-run", action="store_true", help="只校验不写文件")
    parser.add_argument("--show-secret", action="store_true", help="输出时完整显示 SK")
    parser.add_argument("--yes", action="store_true", help="跳过写入前确认")
    args = parser.parse_args()

    print("=" * 64)
    print("华为云 AK/SK 安全录入与 SIS 连通性校验")
    print("安全提示：SK 等同账号密码，禁止粘贴到聊天、工单、截图或提交到 Git。")
    print("=" * 64)

    if args.csv:
        ak, sk = load_csv(args.csv)
        print(f"[1/5] 已从 CSV 读取：{args.csv}")
    else:
        ak = prompt_value("AK (Access Key ID)")
        sk = prompt_value("SK (Secret Access Key)", secret=True)

    region = args.region or prompt_value("Region", default=DEFAULT_REGION)
    project_id = args.project_id or prompt_value("Project ID（控制台-我的凭证-项目列表）")
    security_token = args.security_token or ""
    if not security_token and ak.upper().startswith("HPUA"):
        security_token = prompt_value("Security Token（临时密钥必填）", secret=True)

    validate_format(ak, sk)
    if not project_id.strip():
        raise SystemExit("[错误] Project ID 不能为空。")
    print("[2/5] 格式校验通过。")

    print(f"      AK : {mask(ak, True)}")
    print(f"      SK : {mask(sk, args.show_secret)}")
    print(f"      Region     : {region}")
    print(f"      Project ID : {project_id}")

    if args.skip_verify:
        print("[3/5] 已跳过联网校验（--skip-verify）。")
    else:
        endpoint = args.endpoint or DEFAULT_ENDPOINT.format(region=region)
        print(f"[3/5] 正在调用 SIS TTS 校验：{endpoint}")
        try:
            elapsed, size, trace_id = verify_sis(ak, sk, project_id, region, endpoint)
        except VerifyError as exc:
            print(f"\n[校验失败] {exc}")
            if exc.hint:
                print(f"[排查建议] {exc.hint}")
            print("\n未写入任何文件。修正后重试，或加 --skip-verify 仅落盘。")
            return 2
        print(f"      校验成功：HTTP 200，音频 {size} 字节，耗时 {elapsed} ms，trace_id={trace_id or '(无)'}")

    target = Path(args.env_file).expanduser()
    tracked, ignored = git_state(target)
    if tracked:
        print(f"\n[拒绝写入] {target} 已被 Git 跟踪，写入会导致密钥进入版本库。")
        print("请改用未被跟踪的文件（如 /opt/yinling/.env），或先将其移出版本库。")
        return 3
    if not ignored:
        print(f"\n[安全警告] {target} 未被 .gitignore 忽略，请先添加忽略规则，避免误提交。")

    values = {
        "HUAWEI_AK": ak,
        "HUAWEI_SK": sk,
        "HUAWEI_PROJECT_ID": project_id,
        "HUAWEI_REGION": region,
        "HUAWEI_SECURITY_TOKEN": security_token,
    }

    if args.dry_run:
        print(f"[4/5] 试运行：未写入 {target}。")
        return 0

    if not args.yes:
        answer = prompt_value(f"写入 {target} 并设置仅本人可读写？输入 yes 确认")
        if answer.lower() != "yes":
            print("已取消。")
            return 3

    write_env_file(target, values)
    print(f"[4/5] 已写入 {target}（权限：POSIX 600 / Windows 仅当前用户）。")
    print("[5/5] 完成。后续操作：")
    print("      docker compose up -d --no-deps api        # 让容器重新读取环境变量")
    print("      curl -X POST .../api/cloud/probe          # 用应用内自检复核 ASR/TTS")
    print("安全提醒：密钥请妥善保管，定期轮换；不要提交到代码仓库或发送到聊天工具。")
    return 0


if __name__ == "__main__":
    sys.exit(main())