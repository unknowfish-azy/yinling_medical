# -*- coding: utf-8 -*-
"""任务节点执行器：子进程运行、输出流解析、超时控制、退出码映射。

机器可读结果约定（与 release_solution_b.py 一致）：
    子进程在标准输出打印单行 `<NAME>_RESULT <json>`，本模块逐行解析并汇总。
扩展点：`RESULT_LINE_RE` 调整标记命名；`parse_result_markers()` 可扩展为多行 JSON。
"""

from __future__ import annotations

import json
import logging
import os
import re
import subprocess
import sys
import time
from dataclasses import dataclass, field
from typing import Any, Callable

from .config import EXIT_CODE_STAGES, NodeConfig
from .events import FlowState

LOG = logging.getLogger("dhb.orchestration")

# 匹配形如 `RELEASE_RESULT {...}` 的单行标记；body 允许任意 JSON 文本
RESULT_LINE_RE = re.compile(r"^(?P<marker>[A-Z][A-Z0-9_]*?_RESULT)\s+(?P<body>\{.*\})\s*$")

# 进程超时时的虚拟退出码（类 Unix 惯例 124）
EXIT_TIMEOUT = 124

OnStdout = Callable[[NodeConfig, str], None]
OnResult = Callable[[NodeConfig, str, dict[str, Any]], None]


@dataclass
class NodeResult:
    """单个节点的执行结果（供状态同步与回调使用）。"""

    name: str
    stage: str
    exit_code: int
    state: FlowState
    results: dict[str, Any] = field(default_factory=dict)
    stdout: str = ""
    duration_sec: float = 0.0
    error: str | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "name": self.name,
            "stage": self.stage,
            "exitCode": self.exit_code,
            "state": self.state.value,
            "results": self.results,
            "durationSec": round(self.duration_sec, 3),
            "error": self.error,
        }


def parse_result_markers(text: str) -> dict[str, Any]:
    """从输出文本中解析全部 `<NAME>_RESULT <json>` 行。

    解析失败的标记不会抛异常，而是记录 `_parseError`，保证编排不因单个坏行中断。
    """
    results: dict[str, Any] = {}
    for line in text.splitlines():
        match = RESULT_LINE_RE.match(line.strip())
        if not match:
            continue
        marker = match.group("marker")
        body = match.group("body")
        try:
            results[marker] = json.loads(body)
        except json.JSONDecodeError as exc:
            results[marker] = {"_parseError": str(exc), "_raw": body}
    return results


def _kill_process_tree(pid: int) -> None:
    """终止进程树（Windows 用 taskkill /T；POSIX 用进程组信号）。"""
    if sys.platform.startswith("win"):
        subprocess.run(
            ["taskkill", "/PID", str(pid), "/T", "/F"],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            check=False,
        )
    else:
        try:
            import os
            import signal

            os.killpg(os.getpgid(pid), signal.SIGKILL)
        except (ProcessLookupError, PermissionError, OSError):
            pass


def run_node(
    node: NodeConfig,
    *,
    env: dict[str, str] | None = None,
    on_stdout: OnStdout | None = None,
    on_result: OnResult | None = None,
) -> NodeResult:
    """执行单个任务节点。

    职责：
        1. 以子进程方式运行 `node.command`，实时读取输出（不缓冲到结束）；
        2. 逐行回调 `on_stdout`，并解析 `<NAME>_RESULT <json>` 标记；
        3. 超时强杀进程树，返回 `EXIT_TIMEOUT`；
        4. 按 `exit_codes_ok` 判定 PASSED / FAILED，并生成可读错误信息。

    异常策略：不抛异常，所有失败都编码进 `NodeResult.error`，由编排器决策。
    """
    started = time.monotonic()
    run_env = {**os.environ, **node.env, **(env or {})}
    LOG.info("执行节点 %s（stage=%s）", node.name, node.stage)
    try:
        process = subprocess.Popen(
            node.command,
            cwd=node.cwd,
            env=run_env,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            encoding="utf-8",
            errors="replace",
            bufsize=1,
        )
    except OSError as exc:
        return NodeResult(
            name=node.name,
            stage=node.stage,
            exit_code=1,
            state=FlowState.FAILED,
            error=f"启动失败：{exc}",
            duration_sec=time.monotonic() - started,
        )

    lines: list[str] = []
    results: dict[str, Any] = {}
    timed_out = False
    try:
        assert process.stdout is not None
        for raw_line in process.stdout:
            line = raw_line.rstrip("\n")
            lines.append(line)
            if on_stdout is not None:
                on_stdout(node, line)
            for marker, payload in parse_result_markers(line).items():
                results[marker] = payload
                if on_result is not None:
                    on_result(node, marker, payload)
        process.wait(timeout=node.timeout_sec)
    except subprocess.TimeoutExpired:
        timed_out = True
        _kill_process_tree(process.pid)
        process.wait()
    except Exception as exc:  # noqa: BLE001 - 任何读取异常都转为节点失败
        _kill_process_tree(process.pid)
        process.wait()
        return NodeResult(
            name=node.name,
            stage=node.stage,
            exit_code=1,
            state=FlowState.FAILED,
            stdout="\n".join(lines),
            results=results,
            error=f"读取输出异常：{exc}",
            duration_sec=time.monotonic() - started,
        )

    duration = time.monotonic() - started
    exit_code = EXIT_TIMEOUT if timed_out else int(process.returncode)
    passed = (not timed_out) and exit_code in node.exit_codes_ok
    error: str | None = None
    if timed_out:
        error = f"执行超时（>{node.timeout_sec}s），已终止进程树"
    elif not passed:
        stage_name = EXIT_CODE_STAGES.get(exit_code, "unknown")
        error = f"退出码 {exit_code}（阶段 {stage_name}）不在允许集合 {node.exit_codes_ok}"
    return NodeResult(
        name=node.name,
        stage=node.stage,
        exit_code=exit_code,
        state=FlowState.PASSED if passed else FlowState.FAILED,
        results=results,
        stdout="\n".join(lines),
        duration_sec=duration,
        error=error,
    )
