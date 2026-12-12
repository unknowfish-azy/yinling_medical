# -*- coding: utf-8 -*-
"""编排配置：结构定义、JSON 加载与静态校验。

可配置参数集中在 `OrchestrationConfig` / `NodeConfig` / `CallbackConfig`；
JSON 配置只写需要覆盖的字段，其余走 `DEFAULTS`。所有路径支持占位符，便于跨机移植。
"""

from __future__ import annotations

import json
import shlex
import tempfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

SCHEMA = "lingxi.guardianTwin.orchestration.v1"

# 本包位置：tools/release_orchestration/config.py → tools → digital-human → Medical
_THIS = Path(__file__).resolve()
TOOLS_DIR = _THIS.parents[1]
DIGITAL_HUMAN_DIR = _THIS.parents[2]
MEDICAL_ROOT = _THIS.parents[3]
WEB_ROOT = MEDICAL_ROOT / "ylysh-web"
SOURCE_MODEL = Path(r"E:\ICT\research\TalkingHead\avatars\avaturn.glb")

# 路径占位符（跨机器移植用；如需新增，在这里加一行并在业务配置里引用）
ENV_TOKENS: tuple[tuple[str, str], ...] = (
    ("${MEDICAL_ROOT}", str(MEDICAL_ROOT)),
    ("${TOOLS_DIR}", str(TOOLS_DIR)),
    ("${WEB_ROOT}", str(WEB_ROOT)),
    ("${SOURCE_MODEL}", str(SOURCE_MODEL)),
    ("${TEMP}", tempfile.gettempdir()),
    ("${WEBHOOK_URL}", ""),  # 占位：由环境变量 WEBHOOK_URL 注入，空则跳过该回调
)

# 退出码 → 阶段名（与 release_solution_b.py 的 EXIT_* 约定一致）
EXIT_CODE_STAGES: dict[int, str] = {
    0: "ok",
    2: "usage",
    3: "preflight",
    4: "gate",
    5: "build",
    6: "verify",
    7: "publish",
    8: "rollback",
    130: "abort",
}

ON_FAILURE_POLICIES: tuple[str, ...] = ("abort", "continue", "rollback")

DEFAULTS: dict[str, Any] = {
    "schema": SCHEMA,
    "flowName": "guardian-twin-release",
    "version": "1.0.0",
    "workDir": "${TEMP}/dhb-orchestration",
    "stateFile": "state.json",
    "rollbackOnFailure": False,
    "maxRetries": 0,
    "retryIntervalSec": 1,
    "nodes": [],
    "callbacks": [{"type": "logging", "name": "default"}],
}


class ConfigError(Exception):
    """配置错误（用法/结构问题），携带退出码供 CLI 直接使用。"""

    def __init__(self, message: str, code: int = 2) -> None:
        super().__init__(message)
        self.code = code


@dataclass
class NodeConfig:
    """单个任务节点配置。

    扩展点：新增字段后，在 `runner.run_node()` 或 `orchestrator` 中按字段驱动即可。
    """

    name: str
    stage: str
    command: list[str]
    cwd: str | None = None
    timeout_sec: int = 1800
    exit_codes_ok: list[int] = field(default_factory=lambda: [0])
    # abort：流程终止（默认）｜continue：记录失败并继续后续节点｜rollback：触发回滚
    on_failure: str = "abort"
    enabled: bool = True
    env: dict[str, str] = field(default_factory=dict)
    description: str = ""


@dataclass
class CallbackConfig:
    """回调配置。

    扩展点：`type` 取 `callbacks.CALLBACK_TYPES` 中已注册的类型；
    新增类型时在该表注册，`options` 即为该类型的构造参数。
    """

    type: str
    name: str = ""
    options: dict[str, Any] = field(default_factory=dict)


@dataclass
class OrchestrationConfig:
    """一份完整编排配置（对应一个 JSON 文件）。"""

    schema: str
    flow_name: str
    version: str
    work_dir: Path
    state_file: str
    nodes: list[NodeConfig]
    callbacks: list[CallbackConfig]
    rollback_on_failure: bool = False
    max_retries: int = 0
    retry_interval_sec: int = 1


def _expand(value: Any) -> Any:
    """展开路径占位符（仅对字符串生效），保证配置可跨机器移植。"""
    if not isinstance(value, str):
        return value
    text = value.replace("\\", "/")
    for token, real in ENV_TOKENS:
        text = text.replace(token, real.replace("\\", "/"))
    return text


def _as_command(raw: Any) -> list[str]:
    """命令统一为字符串列表：字符串按 shell 词法拆分，列表原样使用。"""
    if isinstance(raw, str):
        return shlex.split(raw)
    if isinstance(raw, list) and all(isinstance(item, str) for item in raw):
        return list(raw)
    raise ConfigError(f"节点 command 必须是字符串或字符串数组，实际 {raw!r}")


def _node_from_dict(index: int, raw: dict[str, Any]) -> NodeConfig:
    if not isinstance(raw, dict):
        raise ConfigError(f"nodes[{index}] 必须是 JSON 对象，实际 {raw!r}")
    name = raw.get("name")
    stage = raw.get("stage")
    if not name or not isinstance(name, str):
        raise ConfigError(f"nodes[{index}].name 必须是非空字符串")
    if not stage or not isinstance(stage, str):
        raise ConfigError(f"nodes[{index}].stage 必须是非空字符串")
    if "command" not in raw:
        raise ConfigError(f"nodes[{index}].command 缺失")
    on_failure = raw.get("onFailure", "abort")
    if on_failure not in ON_FAILURE_POLICIES:
        raise ConfigError(
            f"nodes[{index}].onFailure 只能是 {' / '.join(ON_FAILURE_POLICIES)}，实际 {on_failure!r}"
        )
    timeout = int(raw.get("timeoutSec", 1800))
    if timeout <= 0:
        raise ConfigError(f"nodes[{index}].timeoutSec 必须为正整数，实际 {timeout}")
    exit_codes = raw.get("exitCodesOk", [0])
    if not isinstance(exit_codes, list) or not all(isinstance(c, int) for c in exit_codes):
        raise ConfigError(f"nodes[{index}].exitCodesOk 必须是整数数组，实际 {exit_codes!r}")
    return NodeConfig(
        name=name,
        stage=stage,
        command=_as_command(raw["command"]),
        cwd=_expand(raw["cwd"]) if raw.get("cwd") else None,
        timeout_sec=timeout,
        exit_codes_ok=list(exit_codes),
        on_failure=on_failure,
        enabled=bool(raw.get("enabled", True)),
        env={str(k): str(v) for k, v in (raw.get("env") or {}).items()},
        description=str(raw.get("description", "")),
    )


def _callback_from_dict(raw: dict[str, Any]) -> CallbackConfig:
    if not isinstance(raw, dict):
        raise ConfigError(f"callbacks[] 必须是 JSON 对象，实际 {raw!r}")
    cb_type = raw.get("type")
    if not cb_type or not isinstance(cb_type, str):
        raise ConfigError("callbacks[].type 必须是非空字符串")
    options = raw.get("options") or {}
    if not isinstance(options, dict):
        raise ConfigError("callbacks[].options 必须是 JSON 对象")
    return CallbackConfig(
        type=cb_type,
        name=str(raw.get("name", "")),
        options={str(k): _expand(v) for k, v in options.items()},
    )


def load_config(path: Path) -> OrchestrationConfig:
    """读取并合并配置（配置只写差异项）。"""
    if not path.exists():
        raise ConfigError(f"配置文件不存在：{path}")
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as error:
        raise ConfigError(f"配置文件不是合法 JSON：{path}（第 {error.lineno} 行：{error.msg}）") from error
    if not isinstance(raw, dict):
        raise ConfigError("配置根节点必须是 JSON 对象")
    if raw.get("schema") != SCHEMA:
        raise ConfigError(
            f"配置 schema 必须是 {SCHEMA}，实际 {raw.get('schema')!r}；版本不符请先迁移配置"
        )
    nodes_raw = raw.get("nodes", DEFAULTS["nodes"])
    callbacks_raw = raw.get("callbacks", DEFAULTS["callbacks"])
    if not isinstance(nodes_raw, list) or not isinstance(callbacks_raw, list):
        raise ConfigError("nodes 与 callbacks 必须是数组")
    return OrchestrationConfig(
        schema=SCHEMA,
        flow_name=str(raw.get("flowName", DEFAULTS["flowName"])),
        version=str(raw.get("version", DEFAULTS["version"])),
        work_dir=Path(_expand(raw.get("workDir", DEFAULTS["workDir"]))),
        state_file=str(raw.get("stateFile", DEFAULTS["stateFile"])),
        nodes=[_node_from_dict(i, item) for i, item in enumerate(nodes_raw)],
        callbacks=[_callback_from_dict(item) for item in callbacks_raw],
        rollback_on_failure=bool(raw.get("rollbackOnFailure", DEFAULTS["rollbackOnFailure"])),
        max_retries=int(raw.get("maxRetries", DEFAULTS["maxRetries"])),
        retry_interval_sec=int(raw.get("retryIntervalSec", DEFAULTS["retryIntervalSec"])),
    )


def validate_config(config: OrchestrationConfig) -> list[str]:
    """结构校验：返回问题清单（空 = 可执行）。只做静态检查，不碰外部资源。"""
    problems: list[str] = []
    if config.schema != SCHEMA:
        problems.append(f"schema 必须是 {SCHEMA}，实际 {config.schema!r}")
    if not config.flow_name.strip():
        problems.append("flowName 不能为空")
    if not config.nodes:
        problems.append("nodes 至少需要一个任务节点")
    names: set[str] = set()
    for node in config.nodes:
        if node.name in names:
            problems.append(f"节点名重复：{node.name}")
        names.add(node.name)
        if not node.command:
            problems.append(f"节点 {node.name} 的 command 为空")
        if node.on_failure not in ON_FAILURE_POLICIES:
            problems.append(
                f"节点 {node.name} 的 onFailure 非法：{node.on_failure!r}"
                f"（可选 {' / '.join(ON_FAILURE_POLICIES)}）"
            )
        if node.cwd and not Path(node.cwd).exists():
            problems.append(f"节点 {node.name} 的 cwd 不存在：{node.cwd}")
    if config.max_retries < 0:
        problems.append("maxRetries 不能为负数")
    if config.retry_interval_sec < 0:
        problems.append("retryIntervalSec 不能为负数")
    return problems
