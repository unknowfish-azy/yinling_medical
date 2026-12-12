# -*- coding: utf-8 -*-
"""方案 B 数字人资产发布流水线：正式导出、门禁校验、版本标记、发布推送与回滚。

定位
----
把 P1（绑定）/ P2（形态键 + 动作）/ PNG 无损重打包三段能力串成一条生产命令：

    前置校验 → 通道索引门禁 → 备份快照 → 资源打包（Blender 导出）
    → 无损重打包 → 契约/体积/像素门禁 → 版本标记 → 产物归档 → 发布推送 → 发布后冒烟

设计约束
--------
- 仅依赖 Python 标准库：生产机不需要装 Pillow / numpy / boto3 才能跑主流程，
  第三方依赖只出现在被调用的子进程里（PNG 重打包用 Pillow、对象存储按 mode 可选）；
- 不 import `dhb_common`（其顶层 `import bpy`），发布编排与 Blender 内脚本彻底解耦；
- 任意阶段失败立即终止，输出「阶段 / 原因 / 处置建议」三段式错误，退出码分段可用；
- 全流程零静默降级：姿势表校验、契约校验、像素一致性都由被调用脚本断言，
  本脚本只判退出码并留证，不替任何一步“打补丁”；
- 前端「通道索引逻辑」是**扩展点**：新增通道解析方式只需在 `RESOLVERS` 注册一个函数、
  在配置里改 `channelIndex.resolver` 取值，核心流程结构不动。

调用约定（与 tools/41_bind_avaturn.py、42_anim_avaturn.py 对齐）
----------------------------------------------------------
    python tools/release_solution_b.py --config tools/release.config.json
    python tools/release_solution_b.py --config tools/release.config.json --dry-run
    python tools/release_solution_b.py --preflight-only
    python tools/release_solution_b.py --list
    python tools/release_solution_b.py --rollback 1.0.0            # 或完整 releaseId

退出码
------
    0 成功 | 2 用法/配置错误 | 3 前置校验失败 | 4 门禁失败（含通道索引未确认）
    5 打包导出失败 | 6 产物校验失败 | 7 发布失败 | 8 回滚失败 | 130 人工中断
"""

from __future__ import annotations

import copy
import json
import logging
import os
import platform
import shutil
import socket
import struct
import subprocess
import sys
import time
import urllib.error
import urllib.request
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path
from typing import Any, Callable, Sequence

TOOLS_DIR = Path(__file__).resolve().parent
MEDICAL_ROOT = TOOLS_DIR.parents[1]                     # E:\ICT\Medical
WEB_ROOT = MEDICAL_ROOT / "ylysh-web"
DEFAULT_SOURCE_MODEL = Path(r"E:\ICT\research\TalkingHead\avatars\avaturn.glb")
DEFAULT_CONFIG_PATH = TOOLS_DIR / "release.config.json"

SCHEMA = "lingxi.guardianTwin.release.v1"
MODEL_NAME = "guardian-b.glb"
MANIFEST_NAME = "guardian-b.manifest.json"
VERSION_FILE = "version.txt"
RECORD_NAME = "release-record.json"
ARTIFACT_NAMES: tuple[str, ...] = (MODEL_NAME, MANIFEST_NAME)

# 退出码（分段，供 CI / 上游 shell 判断）
EXIT_OK = 0
EXIT_USAGE = 2
EXIT_PREFLIGHT = 3
EXIT_GATE = 4
EXIT_BUILD = 5
EXIT_VERIFY = 6
EXIT_PUBLISH = 7
EXIT_ROLLBACK = 8
EXIT_ABORT = 130

MIN_PYTHON = (3, 9)
MIN_FREE_DISK_BYTES = 256 * 1024 * 1024
GLB_MAGIC = 0x46546C67
CHUNK_JSON = 0x4E4F534A

LOG = logging.getLogger("dhb.release")


# ---------------------------------------------------------------------------
# 0. 异常与错误定位
# ---------------------------------------------------------------------------


class ReleaseError(Exception):
    """带「阶段 / 原因 / 处置建议」的失败，供顶层统一输出错误定位。"""

    def __init__(self, stage: str, message: str, hint: str = "", code: int = 1) -> None:
        super().__init__(message)
        self.stage = stage
        self.message = message
        self.hint = hint
        self.code = code


class UsageError(ReleaseError):
    def __init__(self, message: str) -> None:
        super().__init__("参数", message, "执行 --help 查看调用约定", EXIT_USAGE)


class PreflightError(ReleaseError):
    def __init__(self, stage: str, message: str, hint: str = "") -> None:
        super().__init__(stage, message, hint, EXIT_PREFLIGHT)


class GateError(ReleaseError):
    def __init__(self, message: str, hint: str = "") -> None:
        super().__init__("门禁", message, hint, EXIT_GATE)


class BuildError(ReleaseError):
    def __init__(self, stage: str, message: str, hint: str = "") -> None:
        super().__init__(stage, message, hint, EXIT_BUILD)


class VerifyError(ReleaseError):
    def __init__(self, stage: str, message: str, hint: str = "") -> None:
        super().__init__(stage, message, hint, EXIT_VERIFY)


class PublishError(ReleaseError):
    def __init__(self, stage: str, message: str, hint: str = "") -> None:
        super().__init__(stage, message, hint, EXIT_PUBLISH)


class RollbackError(ReleaseError):
    def __init__(self, message: str, hint: str = "") -> None:
        super().__init__("回滚", message, hint, EXIT_ROLLBACK)


# ---------------------------------------------------------------------------
# 1. 配置（含前端通道索引扩展点）
# ---------------------------------------------------------------------------

CLIP_NAMES: tuple[str, ...] = (
    "Idle_Breathing",
    "Listen",
    "Think",
    "Speak",
    "Greet",
    "Gentle_Smile",
    "Concerned",
    "Nod",
    "Remind",
    "Blink",
)
MORPH_KEYS_REQUIRED: tuple[str, ...] = (
    "Mouth_Open",
    "Mouth_Wide",
    "Mouth_O",
    "Mouth_Close",
    "Jaw_Open",
    "Smile",
    "Cheek_Raise",
    "Blink_Both",
    "Blink_L",
    "Brow_Raise_L",
    "Brow_Raise_R",
    "Brow_Frown",
)
MORPH_KEYS_OPTIONAL: tuple[str, ...] = ("Blink_R", "Eye_Look_In", "Eye_Look_Out")

PUBLISH_MODES: tuple[str, ...] = ("local", "http", "s3", "oss")
BLENDER_CANDIDATES: tuple[str, ...] = (
    r"E:\Tools\Blender\blender-5.3.0-windows-x64\blender.exe",
    r"E:\Tools\Blender\blender-4.2.0-windows-x64\blender.exe",
)

DEFAULTS: dict[str, Any] = {
    "schema": SCHEMA,
    "version": "1.0.0",
    "paths": {
        "sourceModel": DEFAULT_SOURCE_MODEL,
        "inputModel": MEDICAL_ROOT / "digital-human" / "out" / "solution-b-rig" / MODEL_NAME,
        "manifest": MEDICAL_ROOT / "digital-human" / "out" / "solution-b-rig" / MANIFEST_NAME,
        "poseLibrary": TOOLS_DIR / "pose-library.template.json",
        "outDir": MEDICAL_ROOT / "digital-human" / "out" / "solution-b-rig",
        "releaseDir": MEDICAL_ROOT / "digital-human" / "out" / "solution-b-rig" / "releases",
        "publishDir": WEB_ROOT / "public" / "digital-human" / "solution-b",
    },
    "blender": {"executable": "", "python": ""},
    "export": {
        "morphNormals": False,
        "keepSourceMorphs": False,
        "imageFormat": "AUTO",
        "imageQuality": 100,
    },
    "pngRepack": {"enabled": True},
    # 扩展点：前端通道索引逻辑
    # - status=pending 时流程在门禁处终止（exit 4），不会产出/发布任何资产；
    # - resolver 决定「通道怎么对上前端的索引方式」，新增方式见 RESOLVERS；
    # - requiredMorphKeys / clips 为契约清单，随运行时契约变更只改这里。
    "channelIndex": {
        "status": "pending",
        "resolver": "name",
        "requiredMorphKeys": list(MORPH_KEYS_REQUIRED),
        "optionalMorphKeys": list(MORPH_KEYS_OPTIONAL),
        "clips": list(CLIP_NAMES),
        # 固定下标解析器（resolver="index"）专用配置，取值口径与前端
        # `channelIndex.js` 的 resolveByIndex 完全一致：
        # - order：契约顺序，数组位置即下标（等价于 map，与 order 二选一）；
        # - scope：perMesh（各网格独立下标）| global（同名键跨网格下标必须一致）；
        # - allowSparse：允许下标空洞；maxIndex：下标上限。
        # 注意：order 必须与导出产物 `mesh.extras.targetNames` 的顺序一致，
        # 不一致时门禁会明确报出「下标不符」，据此回填或修正导出顺序。
        "order": list(MORPH_KEYS_REQUIRED),
        "map": None,
        "scope": "perMesh",
        "strict": True,
        "allowSparse": True,
        "maxIndex": 255,
    },
    "gates": {
        "maxBytes": 9437184,
        "minFreeDiskBytes": MIN_FREE_DISK_BYTES,
        "forbidMorphNormalTargets": True,
    },
    "publish": {
        "enabled": False,
        "mode": "local",
        "target": WEB_ROOT / "public" / "digital-human" / "solution-b",
        "prefix": "",
        "timeoutSec": 30,
    },
    "credentials": {"accessKeyEnv": "", "secretKeyEnv": ""},
    "timeouts": {"buildSec": 1800, "stepLogKeep": 20},
    "git": {"tag": False, "repoRoot": str(MEDICAL_ROOT)},
}

ENV_TOKENS: tuple[tuple[str, str], ...] = (
    ("${MEDICAL_ROOT}", str(MEDICAL_ROOT)),
    ("${WEB_ROOT}", str(WEB_ROOT)),
    ("${TOOLS_DIR}", str(TOOLS_DIR)),
    ("${SOURCE_MODEL}", str(DEFAULT_SOURCE_MODEL)),
)


def _expand(value: Any) -> Any:
    """展开配置里的路径占位符，保证配置可跨机器移植。"""
    if not isinstance(value, str):
        return value
    text = value.replace("\\", "/")
    for token, real in ENV_TOKENS:
        text = text.replace(token, real.replace("\\", "/"))
    return Path(text)


def _deep_merge(base: dict[str, Any], override: dict[str, Any]) -> dict[str, Any]:
    """深合并：必须复制嵌套结构，否则返回的配置会与 DEFAULTS 共享子对象，
    任何就地修改（例如测试里改 channelIndex.status）都会污染默认值。"""
    merged = copy.deepcopy(base)
    for key, value in override.items():
        if isinstance(value, dict) and isinstance(merged.get(key), dict):
            merged[key] = _deep_merge(merged[key], value)
        else:
            merged[key] = copy.deepcopy(value)
    return merged


def load_config(path: Path, *, allow_partial: bool = True) -> dict[str, Any]:
    """读取配置并与内置默认值合并（配置只写差异项，降低维护成本）。"""
    if not path.exists():
        raise UsageError(f"配置文件不存在：{path}")
    try:
        raw = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as error:
        raise UsageError(f"配置文件不是合法 JSON：{path}（第 {error.lineno} 行：{error.msg}）") from error
    if not isinstance(raw, dict):
        raise UsageError("配置根节点必须是 JSON 对象")
    if raw.get("schema") != SCHEMA:
        raise UsageError(
            f"配置 schema 必须是 {SCHEMA}，实际 {raw.get('schema')!r}；"
            "版本不符时请先迁移配置再执行"
        )
    config = _deep_merge(DEFAULTS, raw) if allow_partial else raw
    config["paths"] = {key: _expand(value) for key, value in config["paths"].items()}
    target = config["publish"].get("target")
    if isinstance(target, str):
        expanded = _expand(target)
        config["publish"]["target"] = str(expanded)
    return config


def validate_config(config: dict[str, Any]) -> list[str]:
    """结构校验：返回问题清单（空 = 可执行）。只做静态检查，不碰外部资源。"""
    problems: list[str] = []
    if config.get("schema") != SCHEMA:
        problems.append(f"配置 schema 必须是 {SCHEMA}，实际 {config.get('schema')!r}")
    version = config.get("version")
    if not isinstance(version, str) or len(version.split(".")) != 3 or not all(
        part.isdigit() for part in version.split(".")
    ):
        problems.append(f"version 必须是 主.次.修订 形式，实际 {version!r}")

    channel = config["channelIndex"]
    if channel.get("status") not in ("pending", "confirmed"):
        problems.append(f"channelIndex.status 只能是 pending / confirmed，实际 {channel.get('status')!r}")
    if channel.get("resolver") not in RESOLVER_NAMES:
        problems.append(
            f"channelIndex.resolver={channel.get('resolver')!r} 未注册，可用：{RESOLVER_NAMES}"
        )
    if not channel.get("requiredMorphKeys"):
        problems.append("channelIndex.requiredMorphKeys 不能为空（运行时契约硬性集合）")
    if not channel.get("clips"):
        problems.append("channelIndex.clips 不能为空（冻结 clip 清单）")

    # 固定下标解析器配置（resolver="index" 时生效，提前静态拦截非法取值）
    order = channel.get("order")
    index_map = channel.get("map")
    if order and index_map:
        problems.append("channelIndex.order 与 channelIndex.map 互斥，只能配置其一")
    if order is not None:
        if not isinstance(order, list) or not order or not all(isinstance(key, str) and key for key in order):
            problems.append("channelIndex.order 必须是非空字符串数组（数组位置即下标）")
        elif len(set(order)) != len(order):
            problems.append("channelIndex.order 存在重复键（下标来源必须唯一）")
    if index_map is not None:
        if not isinstance(index_map, dict) or not index_map:
            problems.append("channelIndex.map 必须是非空对象（键 → 非负整数下标）")
        else:
            for key, value in index_map.items():
                if isinstance(value, bool) or not isinstance(value, int) or value < 0:
                    problems.append(f"channelIndex.map[{key!r}] 必须是非负整数，实际 {value!r}")
    if channel.get("scope", "perMesh") not in ("perMesh", "global"):
        problems.append(f"channelIndex.scope 非法：{channel.get('scope')!r}，只能是 perMesh / global")
    if not isinstance(channel.get("strict", True), bool):
        problems.append("channelIndex.strict 必须是布尔值")
    if not isinstance(channel.get("allowSparse", True), bool):
        problems.append("channelIndex.allowSparse 必须是布尔值")
    max_index = channel.get("maxIndex", 255)
    if isinstance(max_index, bool) or not isinstance(max_index, int) or max_index < 0:
        problems.append(f"channelIndex.maxIndex 必须是非负整数，实际 {max_index!r}")

    export = config["export"]
    if export.get("morphNormals") and channel.get("status") != "confirmed":
        problems.append(
            "export.morphNormals=true 需要 channelIndex.status=confirmed"
            "（形态键法线通道必须等前端通道索引逻辑确认后才能导出）"
        )
    if export.get("imageFormat") not in ("AUTO", "JPEG", "WEBP"):
        problems.append(f"export.imageFormat 非法：{export.get('imageFormat')!r}")
    if not 0 <= int(export.get("imageQuality", 0)) <= 100:
        problems.append("export.imageQuality 必须在 [0,100]")

    publish = config["publish"]
    if publish.get("mode") not in PUBLISH_MODES:
        problems.append(f"publish.mode 非法：{publish.get('mode')!r}，可用：{PUBLISH_MODES}")
    if publish.get("mode") in ("s3", "oss") and not publish.get("bucket"):
        problems.append(f"publish.mode={publish['mode']} 必须配置 publish.bucket")

    for key in ("inputModel", "manifest", "poseLibrary", "outDir", "releaseDir", "publishDir"):
        if key not in config["paths"]:
            problems.append(f"paths.{key} 缺失")
    return problems


# ---------------------------------------------------------------------------
# 2. 通道索引扩展点（新增解析方式只改这里 + 配置）
# ---------------------------------------------------------------------------

RESOLVERS: dict[str, Callable[["ReleaseContext"], dict[str, Any]]] = {}
RESOLVER_NAMES: tuple[str, ...] = ("name", "index")


def resolver(name: str) -> Callable[[Callable[["ReleaseContext"], dict[str, Any]]], Callable[["ReleaseContext"], dict[str, Any]]]:
    """注册通道索引解析器：函数签名 `(ctx) -> 报告字典`。

    报告至少包含 `missing` / `problems` 两个列表；`missing` 非空即门禁失败。
    """

    def wrap(func: Callable[["ReleaseContext"], dict[str, Any]]) -> Callable[["ReleaseContext"], dict[str, Any]]:
        RESOLVERS[name] = func
        return func

    return wrap


@resolver("name")
def resolve_by_name(ctx: "ReleaseContext") -> dict[str, Any]:
    """按名称建立通道索引：读 GLB 的 `mesh.extras.targetNames` 与 `manifest.morphKeys`。

    对应前端 `animationController` 的既有实现——`morphTargetDictionary` 以名为键反查
    通道下标，所以只要资产侧名称齐备即可对齐，不依赖导出顺序。
    """
    info = ctx.glb_info
    config = ctx.config["channelIndex"]
    required = list(config["requiredMorphKeys"])
    optional = list(config.get("optionalMorphKeys") or [])
    clips = list(config["clips"])

    found = set(info["morphKeys"])
    missing = [key for key in required if key not in found]
    absent_optional = [key for key in optional if key not in found]
    missing_clips = [name for name in clips if name not in info["animations"]]
    extra_clips = [name for name in info["animations"] if name not in clips]

    problems: list[str] = []
    warnings: list[str] = []
    if missing:
        problems.append(f"缺少必需形态键通道：{missing}")
    if missing_clips:
        problems.append(f"缺少契约动画通道：{missing_clips}")
    if extra_clips:
        warnings.append(f"存在契约外动画通道（运行时不会播放，不影响交付）：{extra_clips}")
    if absent_optional:
        warnings.append(f"可选形态键未导出：{absent_optional}")

    manifest_keys = set(ctx.manifest.get("morphKeys") or []) if ctx.manifest else set()
    if manifest_keys != found:
        problems.append(
            "manifest.morphKeys 与 GLB targetNames 不一致："
            f"仅 manifest 有 {sorted(manifest_keys - found)}，仅 GLB 有 {sorted(found - manifest_keys)}"
        )

    mesh_report = {
        name: len(targets) for name, targets in sorted(info["targets"].items()) if targets
    }
    return {
        "resolver": "name",
        "basis": "mesh.extras.targetNames + manifest.morphKeys（与 morphTargetDictionary 同名反查对齐）",
        "required": required,
        "missing": missing,
        "absentOptional": absent_optional,
        "clips": {"expected": clips, "found": info["animations"], "missing": missing_clips},
        "meshes": mesh_report,
        "morphKeyCount": len(found),
        "warnings": warnings,
        "problems": problems,
    }


@resolver("index")
def resolve_by_index(ctx: "ReleaseContext") -> dict[str, Any]:
    """按固定下标建立通道索引：按 `channelIndex.order`（或 `map`）声明
    「第 N 号通道是哪个键」，再逐网格核对 `mesh.extras.targetNames` 的实际排布。

    与前端 `channelIndex.js` 的 `resolveByIndex` 同口径：下标来源二选一、
    perMesh / global 作用域、稀疏与越界校验、必需/可选通道分级处理。
    """
    info = ctx.glb_info
    config = ctx.config["channelIndex"]
    required = list(config["requiredMorphKeys"])
    optional = list(config.get("optionalMorphKeys") or [])
    clips = list(config["clips"])
    scope = str(config.get("scope") or "perMesh")
    strict = bool(config.get("strict", True))
    allow_sparse = bool(config.get("allowSparse", True))
    max_index = int(config.get("maxIndex", 255))

    problems: list[str] = []
    warnings: list[str] = []
    if scope not in ("perMesh", "global"):
        raise GateError(
            f"channelIndex.scope={scope!r} 非法，只能是 perMesh / global",
            "修正 tools/release.config.json 的 channelIndex.scope",
        )

    # 下标来源归一化：order（数组位置即下标）与 map（键 → 下标）互斥
    raw_order = config.get("order")
    raw_map = config.get("map")
    if raw_order and raw_map:
        raise GateError(
            "channelIndex.order 与 channelIndex.map 互斥，只能配置其一",
            "固定下标解析器只需一种下标来源；保留与 targetNames 同构的 order 即可",
        )
    index_map: dict[str, int] = {}
    if raw_map:
        for key, value in raw_map.items():
            if isinstance(value, bool) or not isinstance(value, int) or value < 0:
                raise GateError(
                    f"channelIndex.map[{key!r}] 必须是非负整数，实际 {value!r}",
                    "下标必须是 0 起的非负整数",
                )
            index_map[str(key)] = value
    elif raw_order:
        for position, key in enumerate(raw_order):
            key = str(key)
            if not key:
                raise GateError(f"channelIndex.order[{position}] 是空键名", "检查配置里的空字符串")
            if key in index_map:
                raise GateError(f"channelIndex.order 中键重复：{key}", "下标来源里每个键只能出现一次")
            index_map[key] = position
    else:
        raise GateError(
            "固定下标解析器缺少 channelIndex.order / channelIndex.map",
            "在 tools/release.config.json 的 channelIndex 里补上契约顺序 order",
        )

    channels: list[dict[str, Any]] = []
    mesh_report: dict[str, int] = {}
    positions: dict[str, list[tuple[str, int]]] = {}
    for mesh_name, names in info["targets"].items():
        if not names:
            continue
        mesh_report[str(mesh_name)] = len(names)
        position_of: dict[str, int] = {}
        for position, key in enumerate(names):
            key = str(key)
            if key in position_of:
                problems.append(f"{mesh_name} 中键重复：{key}（{position_of[key]} 与 {position}）")
                continue
            position_of[key] = position
            positions.setdefault(key, []).append((str(mesh_name), position))

        used: set[int] = set()
        for key, expected in index_map.items():
            actual = position_of.get(key)
            if actual is None:
                continue  # perMesh 作用域下允许该网格没有这个键
            if actual != expected:
                problems.append(f"{mesh_name}.{key} 下标不符：期望 {expected}，实际 {actual}")
                continue
            if actual > max_index:
                problems.append(f"{mesh_name}.{key} 下标越界：{actual} > {max_index}")
                continue
            if actual in used:
                problems.append(f"{mesh_name} 下标 {actual} 被多个键占用")
                continue
            used.add(actual)
            channels.append({"key": key, "mesh": str(mesh_name), "index": actual})
        if not allow_sparse:
            ordered = sorted(used)
            if ordered != list(range(len(ordered))):
                problems.append(f"{mesh_name} 下标不连续：{ordered}")

    if scope == "global":
        for key, hits in positions.items():
            indexes = {index for _, index in hits}
            if len(indexes) > 1:
                detail = ", ".join(f"{name}={index}" for name, index in hits)
                problems.append(f"{key} 跨网格下标不一致：{detail}")

    found = set(info["morphKeys"])
    missing = [key for key in required if key not in found]
    absent_optional = [key for key in optional if key not in found]
    missing_clips = [name for name in clips if name not in info["animations"]]
    extra_clips = [name for name in info["animations"] if name not in clips]

    if missing:
        problems.append(f"缺少必需形态键通道：{missing}")
    if missing_clips:
        problems.append(f"缺少契约动画通道：{missing_clips}")
    if extra_clips:
        warnings.append(f"存在契约外动画通道（运行时不会播放，不影响交付）：{extra_clips}")
    if absent_optional:
        warnings.append(f"可选形态键未导出：{absent_optional}")
    for key in index_map:
        if key not in found:
            warnings.append(f"配置声明但资产中不存在：{key}")

    manifest_keys = set(ctx.manifest.get("morphKeys") or []) if ctx.manifest else set()
    if manifest_keys != found:
        problems.append(
            "manifest.morphKeys 与 GLB targetNames 不一致："
            f"仅 manifest 有 {sorted(manifest_keys - found)}，仅 GLB 有 {sorted(found - manifest_keys)}"
        )

    if not strict and problems:
        warnings.extend(problems)
        problems = []

    return {
        "resolver": "index",
        "basis": "mesh.extras.targetNames 的数组位置 + channelIndex.order/map（固定下标契约）",
        "scope": scope,
        "indexMap": index_map,
        "required": required,
        "channels": channels,
        "missing": missing,
        "absentOptional": absent_optional,
        "clips": {"expected": clips, "found": info["animations"], "missing": missing_clips},
        "meshes": mesh_report,
        "morphKeyCount": len(found),
        "warnings": warnings,
        "problems": problems,
    }


# ---------------------------------------------------------------------------
# 3. 运行时上下文与记录
# ---------------------------------------------------------------------------


@dataclass
class ReleaseContext:
    config: dict[str, Any]
    version: str
    release_id: str = ""
    started_at: str = ""
    release_dir: Path | None = None
    record_path: Path | None = None
    steps: list[dict[str, Any]] = field(default_factory=list)
    outputs: list[dict[str, Any]] = field(default_factory=list)
    inputs: list[dict[str, Any]] = field(default_factory=list)
    gates: list[dict[str, Any]] = field(default_factory=list)
    previous: list[dict[str, Any]] = field(default_factory=list)
    glb_info: dict[str, Any] = field(default_factory=dict)
    manifest: dict[str, Any] | None = None
    channel_report: dict[str, Any] | None = None
    pushed: list[dict[str, Any]] = field(default_factory=list)
    problems: list[str] = field(default_factory=list)
    log_path: Path | None = None
    dry_run: bool = False

    @property
    def out_dir(self) -> Path:
        return Path(self.config["paths"]["outDir"])

    @property
    def glb_path(self) -> Path:
        return self.out_dir / MODEL_NAME

    @property
    def manifest_path(self) -> Path:
        return self.out_dir / MANIFEST_NAME

    def to_record(self) -> dict[str, Any]:
        channel_status = self.config["channelIndex"].get("status")
        if self.channel_report:
            channel_status = self.channel_report.get("status", channel_status)
        return {
            "schema": SCHEMA,
            "releaseId": self.release_id,
            "version": self.version,
            "status": "running" if not self.problems else "failed",
            "createdAt": self.started_at,
            "completedAt": datetime.now().isoformat(timespec="seconds"),
            "operator": os.environ.get("USERNAME") or os.environ.get("USER") or "unknown",
            "host": socket.gethostname(),
            "platform": platform.platform(),
            "channelIndex": {
                "status": channel_status,
                "resolver": self.config["channelIndex"].get("resolver"),
                "report": self.channel_report,
            },
            "paths": {key: str(value) for key, value in self.config["paths"].items()},
            "export": self.config["export"],
            "inputs": self.inputs,
            "outputs": self.outputs,
            "gates": self.gates,
            "steps": self.steps,
            "previous": self.previous,
            "publish": {
                "mode": self.config["publish"].get("mode"),
                "target": self.config["publish"].get("target"),
                "pushed": self.pushed,
            },
            "log": str(self.log_path) if self.log_path else None,
            "problems": self.problems,
        }


# ---------------------------------------------------------------------------
# 4. 通用工具
# ---------------------------------------------------------------------------


def human(size: float) -> str:
    if size >= 1024 * 1024:
        return f"{size / 1024 / 1024:.2f}MB"
    if size >= 1024:
        return f"{size / 1024:.1f}KB"
    return f"{size}B"


def sha256_file(path: Path) -> str:
    import hashlib

    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def file_entry(path: Path, role: str = "") -> dict[str, Any]:
    return {
        "role": role,
        "name": path.name,
        "path": str(path),
        "size": path.stat().st_size,
        "sha256": sha256_file(path),
    }


def describe_glb(path: Path) -> dict[str, Any]:
    """解析 GLB 头部与 JSON 块，取出契约校验所需的结构信息（纯标准库实现）。"""
    data = path.read_bytes()
    magic, version, total = struct.unpack_from("<III", data, 0)
    if magic != GLB_MAGIC:
        raise ValueError(f"{path.name} 不是 GLB（magic=0x{magic:08X}）")
    offset, gltf, bin_length = 12, None, 0
    while offset + 8 <= min(total, len(data)):
        length, ctype = struct.unpack_from("<II", data, offset)
        chunk = data[offset + 8 : offset + 8 + length]
        if ctype == CHUNK_JSON:
            gltf = json.loads(chunk.decode("utf-8"))
        elif ctype == 0x004E4942:
            bin_length = length
        offset += 8 + length + ((4 - length % 4) % 4)
    if not isinstance(gltf, dict):
        raise ValueError(f"{path.name} 缺少 JSON 块")

    animations = sorted(
        str(item.get("name")) for item in gltf.get("animations") or [] if item.get("name")
    )
    targets: dict[str, list[str]] = {}
    primitive_targets: list[list[str]] = []
    for mesh in gltf.get("meshes") or []:
        names = [str(item) for item in (mesh.get("extras") or {}).get("targetNames") or []]
        targets[str(mesh.get("name") or "")] = names
        for primitive in mesh.get("primitives") or []:
            # glTF 规范中 targets 是属性映射数组（[{POSITION:0},{NORMAL:1}]），
            # 少数导出器会简写成单个映射对象，这里两种都接受。
            raw = primitive.get("targets") or []
            if isinstance(raw, dict):
                raw = [raw]
            keys = sorted({str(key) for item in raw if isinstance(item, dict) for key in item})
            primitive_targets.append(keys)
    images = [
        {"name": str(image.get("name") or ""), "mimeType": str(image.get("mimeType") or "")}
        for image in gltf.get("images") or []
    ]
    return {
        "size": len(data),
        "gltfVersion": version,
        "binaryBytes": bin_length,
        "animations": animations,
        "targets": targets,
        "primitiveTargetKeys": primitive_targets,
        "morphKeys": sorted({name for names in targets.values() for name in names}),
        "images": images,
        "bufferViews": len(gltf.get("bufferViews") or []),
        "accessors": len(gltf.get("accessors") or []),
        "skins": len(gltf.get("skins") or []),
    }


def inspect_glb(path: Path, stage: str) -> dict[str, Any]:
    """解析产物结构，失败统一转成对应阶段的错误定位信息。"""
    try:
        return describe_glb(path)
    except (ValueError, json.JSONDecodeError, UnicodeDecodeError) as error:
        raise BuildError(stage, f"产物结构解析失败：{path}（{error}）", "确认 GLB 未被截断或写坏") from error


def read_manifest(path: Path) -> dict[str, Any]:
    try:
        payload = json.loads(path.read_text(encoding="utf-8"))
    except FileNotFoundError:
        return {}
    except json.JSONDecodeError as error:
        raise VerifyError("校验", f"manifest 不是合法 JSON：{path}（{error.msg}）") from error
    if not isinstance(payload, dict):
        raise VerifyError("校验", f"manifest 根节点必须是对象：{path}")
    return payload


def run_step(
    ctx: ReleaseContext,
    stage: str,
    cmd: Sequence[str],
    *,
    cwd: Path | None = None,
    timeout: int = 1800,
    env: dict[str, str] | None = None,
) -> subprocess.CompletedProcess:
    """执行子步骤：全程留痕（命令、退出码、耗时、独立日志），失败即抛 BuildError。"""
    command = [str(item) for item in cmd]
    started = time.time()
    LOG.info("[%s] 执行：%s", stage, " ".join(command))
    merged_env = dict(os.environ)
    if env:
        merged_env.update(env)
    try:
        proc = subprocess.run(
            command,
            cwd=str(cwd) if cwd else None,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            timeout=timeout,
            env=merged_env,
        )
    except FileNotFoundError as error:
        raise BuildError(stage, f"可执行文件不存在：{command[0]}", "先执行前置校验（--preflight-only）") from error
    except subprocess.TimeoutExpired as error:
        raise BuildError(
            stage, f"执行超时（>{timeout}s）：{' '.join(command)}", "检查卡死的子进程后重试，或上调 timeouts.buildSec"
        ) from error

    duration = round(time.time() - started, 2)
    stdout = proc.stdout or ""
    stderr = proc.stderr or ""
    for line in (stdout + ("\n" + stderr if stderr else "")).splitlines():
        if line.strip():
            LOG.info("[%s] %s", stage, line)

    step = {
        "stage": stage,
        "cmd": command,
        "exitCode": proc.returncode,
        "durationSec": duration,
        "stdout": stdout[-20000:],
        "stderr": stderr[-5000:],
    }
    ctx.steps.append(step)
    if ctx.release_dir:
        logs_dir = ctx.release_dir / "logs"
        logs_dir.mkdir(parents=True, exist_ok=True)
        (logs_dir / f"{len(ctx.steps):02d}-{stage}.log").write_text(
            "$ " + " ".join(command) + f"\n\n[exit {proc.returncode}] {duration}s\n\n{stdout}\n{stderr}",
            encoding="utf-8",
        )
    if proc.returncode != 0:
        tail = "\n".join((stderr or stdout).strip().splitlines()[-8:])
        raise BuildError(
            stage,
            f"子步骤失败（exit {proc.returncode}）：{' '.join(command[:2])}",
            f"完整输出见步骤日志；末 8 行：\n{tail}",
        )
    return proc


def probe_write(path: Path, *, label: str, cleanup: bool = False) -> None:
    """写权限探针：创建并删除临时文件，避免只看目录属性误判 ACL。

    `cleanup=True` 时，若目录是本函数为探针新建的且仍为空，则一并移除，
    保证 `--dry-run` 不留下任何目录痕迹。
    """
    created = not path.exists()
    path.mkdir(parents=True, exist_ok=True)
    probe = path / f".write-probe-{os.getpid()}.tmp"
    try:
        probe.write_text("ok", encoding="utf-8")
    except OSError as error:
        raise PreflightError(
            "权限",
            f"{label}不可写：{path}（{error.strerror or error}）",
            "确认运行账号对该目录有写权限；网络盘/对象存储挂载需确认已授权",
        ) from error
    finally:
        probe.unlink(missing_ok=True)
        if cleanup and created:
            try:
                path.rmdir()
            except OSError:
                pass


def ensure_parent(path: Path) -> None:
    parent = path.parent
    if not parent.exists():
        raise PreflightError(
            "权限", f"父目录不存在：{parent}", "修正配置 paths.* 或先创建目录结构"
        )


# ---------------------------------------------------------------------------
# 5. 前置校验（环境依赖 / 权限 / 连通性）
# ---------------------------------------------------------------------------


def resolve_blender(config: dict[str, Any]) -> Path:
    configured = str(config["blender"].get("executable") or "").strip()
    candidates: list[str] = []
    if configured:
        candidates.append(configured)
    env_value = os.environ.get("DHB_BLENDER", "").strip()
    if env_value:
        candidates.append(env_value)
    candidates.extend(BLENDER_CANDIDATES)
    candidates.append("blender")
    for candidate in candidates:
        resolved = shutil.which(candidate) or (candidate if os.path.isabs(candidate) and Path(candidate).exists() else None)
        if resolved and Path(resolved).exists():
            return Path(resolved)
    raise PreflightError(
        "环境依赖",
        "找不到 Blender 可执行文件",
        "配置 blender.executable，或设置环境变量 DHB_BLENDER，或把 blender 加入 PATH",
    )


def resolve_python(config: dict[str, Any]) -> str:
    configured = str(config["blender"].get("python") or "").strip()
    if configured:
        return configured
    return sys.executable


def check_connectivity(config: dict[str, Any]) -> list[str]:
    """按发布模式检查目标可达性与凭据配置，返回问题清单。"""
    publish = config["publish"]
    mode = publish.get("mode")
    problems: list[str] = []
    target = str(publish.get("target") or "")
    creds = config.get("credentials") or {}

    if mode == "local":
        path = Path(target)
        if not path.exists():
            problems.append(f"发布目录不存在：{path}（本地模式要求目录已存在或由流程自动创建）")
        else:
            probe = path / f".connectivity-probe-{os.getpid()}.tmp"
            try:
                probe.write_text("ok", encoding="utf-8")
                probe.unlink(missing_ok=True)
            except OSError as error:
                problems.append(f"发布目录不可写：{path}（{error.strerror or error}）")
        return problems

    if mode == "http":
        base = target.rstrip("/")
        if not base.lower().startswith(("http://", "https://")):
            problems.append(f"http 模式 publish.target 必须是 http(s) URL，实际 {target!r}")
            return problems
        timeout = int(publish.get("timeoutSec", 30))
        try:
            request = urllib.request.Request(base, method="GET")
            with urllib.request.urlopen(request, timeout=timeout) as response:  # noqa: S310 - 配置内网地址
                response.read(1)
        except urllib.error.HTTPError as error:
            if error.code in (401, 403):
                problems.append(f"目标鉴权失败（HTTP {error.code}）：{base}")
            # 其余 HTTP 状态（404/405）说明网络可达，视为通过
        except Exception as error:  # URLError / timeout / DNS
            problems.append(f"目标不可达：{base}（{error}）")
        for env_name in (creds.get("accessKeyEnv"), creds.get("secretKeyEnv")):
            if env_name and not os.environ.get(env_name):
                problems.append(f"凭据环境变量未设置：{env_name}")
        return problems

    if mode in ("s3", "oss"):
        dependency = "boto3" if mode == "s3" else "oss2"
        try:
            __import__(dependency)
        except ImportError:
            problems.append(f"{mode} 模式需要可选依赖 {dependency}（生产机按需安装，未安装不影响其它步骤）")
            return problems
        for env_name in (creds.get("accessKeyEnv"), creds.get("secretKeyEnv")):
            if env_name and not os.environ.get(env_name):
                problems.append(f"凭据环境变量未设置：{env_name}")
        try:
            head_remote_bucket(mode, publish, creds)
        except PreflightError as error:
            problems.append(error.message)
        return problems

    problems.append(f"未知的 publish.mode：{mode!r}")
    return problems


def head_remote_bucket(mode: str, publish: dict[str, Any], creds: dict[str, Any]) -> None:
    """对象存储连通性：head_bucket 等价操作，不做任何写入。"""
    bucket = str(publish.get("bucket") or "")
    if mode == "s3":
        import boto3

        client = boto3.client(
            "s3",
            region_name=publish.get("region") or None,
            aws_access_key_id=os.environ.get(creds.get("accessKeyEnv") or "", ""),
            aws_secret_access_key=os.environ.get(creds.get("secretKeyEnv") or "", ""),
            endpoint_url=publish.get("endpoint") or None,
        )
        try:
            client.head_bucket(Bucket=bucket)
        except Exception as error:
            raise PreflightError("连通性", f"S3 桶不可访问：{bucket}（{error}）") from error
        return
    import oss2

    auth = oss2.Auth(
        os.environ.get(creds.get("accessKeyEnv") or "", ""),
        os.environ.get(creds.get("secretKeyEnv") or "", ""),
    )
    remote = oss2.Bucket(auth, str(publish.get("endpoint") or ""), bucket)
    try:
        if remote.list_objects(prefix=str(publish.get("prefix") or ""), max_keys=1).objects is None:
            raise RuntimeError("列举结果为空")
    except Exception as error:
        raise PreflightError("连通性", f"OSS 桶不可访问：{bucket}（{error}）") from error


def preflight(config: dict[str, Any], ctx: ReleaseContext) -> dict[str, Any]:
    """环境依赖 / 权限 / 连通性前置校验，返回校验报告。"""
    report: dict[str, Any] = {"python": {}, "blender": {}, "deps": {}, "disk": {}, "permissions": {}, "connectivity": {}}
    problems: list[str] = []

    if sys.version_info < MIN_PYTHON:
        problems.append(f"Python 版本过低：{sys.version.split()[0]}，要求 ≥ {'.'.join(map(str, MIN_PYTHON))}")

    blender = resolve_blender(config)
    try:
        proc = subprocess.run([str(blender), "--version"], capture_output=True, text=True, timeout=60)
    except Exception as error:
        raise PreflightError("环境依赖", f"Blender 无法执行：{blender}（{error}）") from error
    first_line = (proc.stdout or "").strip().splitlines()[0] if proc.stdout else ""
    report["blender"] = {"path": str(blender), "version": first_line}
    if proc.returncode != 0:
        problems.append(f"Blender 自检失败（exit {proc.returncode}）：{first_line}")
    else:
        major = 0
        for token in first_line.replace(".", " ").split():
            if token.isdigit():
                major = int(token)
                break
        if major and major < 4:
            problems.append(f"Blender 版本过旧：{first_line}，本流程要求 ≥ 4.0（导出参数不同）")

    python_exe = resolve_python(config)
    report["python"] = {"path": python_exe}
    if config["pngRepack"].get("enabled", True):
        probe = subprocess.run(
            [python_exe, "-c", "import PIL; print(PIL.__version__)"],
            capture_output=True,
            text=True,
            timeout=60,
        )
        if probe.returncode != 0:
            problems.append(
                f"PNG 重打包依赖缺失：{python_exe} 无法 import PIL（{(probe.stderr or '').strip()[:120]}）"
            )
        else:
            report["deps"]["pillow"] = (probe.stdout or "").strip()

    out_dir = Path(config["paths"]["outDir"])
    release_dir = Path(config["paths"]["releaseDir"])
    publish_dir = Path(config["paths"]["publishDir"])
    for label, path in (("输出目录", out_dir), ("归档目录", release_dir)):
        try:
            probe_write(path, label=label, cleanup=ctx.dry_run)
            report["permissions"][label] = str(path)
        except PreflightError as error:
            problems.append(error.message)

    for key, label in (("inputModel", "输入模型"), ("manifest", "上游 manifest"), ("poseLibrary", "姿势表")):
        path = Path(config["paths"][key])
        if not path.exists():
            problems.append(f"{label}不存在：{path}")
        elif not os.access(path, os.R_OK):
            problems.append(f"{label}不可读：{path}")
    report["permissions"]["输入"] = "可读"

    free = shutil.disk_usage(out_dir if out_dir.exists() else TOOLS_DIR).free
    need = int(config["gates"].get("minFreeDiskBytes", MIN_FREE_DISK_BYTES))
    report["disk"] = {"free": free, "required": need}
    if free < need:
        problems.append(f"磁盘剩余空间不足：{human(free)} < {human(need)}")

    if config["publish"].get("enabled"):
        for problem in check_connectivity(config):
            problems.append(problem)
        report["connectivity"] = {"mode": config["publish"].get("mode"), "target": config["publish"].get("target")}
    else:
        report["connectivity"] = {"mode": "disabled"}

    if problems:
        raise PreflightError("前置校验", "；".join(problems), "逐项处理后再执行，或用 --preflight-only 复验")
    LOG.info(
        "前置校验通过：Blender=%s / Pillow=%s / 输出=%s",
        report["blender"].get("version", "?"),
        report["deps"].get("pillow", "-"),
        out_dir,
    )
    return report


# ---------------------------------------------------------------------------
# 6. 通道索引门禁
# ---------------------------------------------------------------------------


def run_channel_gate(ctx: ReleaseContext) -> dict[str, Any]:
    """前端通道索引门禁：未确认直接终止，绝不进入导出/发布。"""
    channel = ctx.config["channelIndex"]
    status = str(channel.get("status") or "pending")
    if status != "confirmed":
        raise GateError(
            "前端通道索引逻辑未确认（channelIndex.status=pending），按既定约束禁止导出与发布。",
            "待前端确认通道索引逻辑后，把 tools/release.config.json 的 "
            "channelIndex.status 改为 confirmed（或执行时加 --approve-channel-index）再运行。",
        )
    resolver = RESOLVERS[str(channel.get("resolver") or "name")]
    report = resolver(ctx)
    report["status"] = "confirmed"
    ctx.channel_report = report
    for warning in report.get("warnings") or []:
        LOG.warning("[通道索引] %s", warning)
    problems = list(report.get("problems") or [])
    if problems:
        raise GateError("通道索引对齐失败：" + "；".join(problems), "按缺失通道修正资产或契约清单后重跑")
    LOG.info(
        "通道索引对齐通过（resolver=%s）：形态键 %d 个 / 动画 %d 段",
        report.get("resolver"),
        report.get("morphKeyCount", 0),
        len(report.get("clips", {}).get("found", [])),
    )
    return report


# ---------------------------------------------------------------------------
# 7. 打包 / 导出 / 重打包
# ---------------------------------------------------------------------------


def build_command(ctx: ReleaseContext) -> list[str]:
    export = ctx.config["export"]
    paths = ctx.config["paths"]
    cmd = [
        str(resolve_blender(ctx.config)),
        "--background",
        "--python",
        str(TOOLS_DIR / "42_anim_avaturn.py"),
        "--",
        "--phase",
        "p2",
        "--model",
        str(paths["inputModel"]),
        "--out",
        str(paths["outDir"]),
        "--version",
        ctx.version,
        "--image-format",
        str(export.get("imageFormat") or "AUTO"),
        "--image-quality",
        str(int(export.get("imageQuality", 100))),
    ]
    if paths.get("poseLibrary") and Path(paths["poseLibrary"]).exists():
        cmd += ["--pose-library", str(paths["poseLibrary"])]
    if export.get("keepSourceMorphs"):
        cmd += ["--keep-source-morphs"]
    if export.get("morphNormals"):
        cmd += ["--morph-normals"]
    return cmd


def parse_p2_result(stdout: str) -> dict[str, Any]:
    """从 P2 脚本标准输出里取 `P2_RESULT {...}` 行。"""
    for line in reversed(stdout.strip().splitlines()):
        if line.strip().startswith("P2_RESULT"):
            return json.loads(line.strip()[len("P2_RESULT") :].strip())
    raise BuildError("打包", "P2 脚本未输出 P2_RESULT，无法判定产物是否通过契约校验")


def stage_build(ctx: ReleaseContext) -> None:
    """资源打包：调用 Blender 完成 P2 导出（形态键派生 + 动作 + manifest）。"""
    ctx.inputs = [file_entry(Path(ctx.config["paths"]["inputModel"]), "上游 P1 产物")]
    if Path(ctx.config["paths"]["poseLibrary"]).exists():
        ctx.inputs.append(file_entry(Path(ctx.config["paths"]["poseLibrary"]), "关键姿势表"))

    proc = run_step(ctx, "build", build_command(ctx), cwd=MEDICAL_ROOT, timeout=int(ctx.config["timeouts"].get("buildSec", 1800)))
    result = parse_p2_result(proc.stdout or "")
    ctx.problems.extend(result.get("problems") or [])
    if not result.get("passed"):
        raise BuildError(
            "打包",
            "P2 契约校验未通过：" + "；".join(result.get("problems") or ["未知问题"]),
            "先修姿势表/资产，再重跑本流程（已产出的中间文件保留在归档目录便于定位）",
        )
    LOG.info(
        "P2 导出通过：动作 %d 段 / 裁剪源形态键 %d 个",
        len(result.get("built") or []),
        int(result.get("prunedMorphKeys") or 0),
    )

    # 导出前快照，便于定位问题（不参与发布回滚，发布回滚只针对已发布文件）
    ctx.glb_info = inspect_glb(ctx.glb_path, "打包")
    ctx.manifest = read_manifest(ctx.manifest_path)
    ctx.outputs = [file_entry(ctx.glb_path, "模型"), file_entry(ctx.manifest_path, "清单")]


def stage_repack(ctx: ReleaseContext) -> None:
    """无损重打包：PNG zlib 最高压缩 + 未引用 bufferView 回收，像素逐位一致才落盘。"""
    if not ctx.config["pngRepack"].get("enabled", True):
        LOG.info("已关闭 PNG 重打包（pngRepack.enabled=false），跳过")
        return
    before = ctx.glb_path.stat().st_size
    run_step(
        ctx,
        "repack",
        [resolve_python(ctx.config), str(TOOLS_DIR / "png_lossless.py"), "--glb", str(ctx.glb_path), "--out", str(ctx.glb_path)],
        cwd=MEDICAL_ROOT,
        timeout=int(ctx.config["timeouts"].get("buildSec", 1800)),
    )
    after = ctx.glb_path.stat().st_size
    ctx.glb_info = inspect_glb(ctx.glb_path, "重打包")
    ctx.manifest = read_manifest(ctx.manifest_path)
    ctx.outputs = [file_entry(ctx.glb_path, "模型（无损重打包）"), file_entry(ctx.manifest_path, "清单")]
    LOG.info("无损重打包：%s → %s（%.1f%%）", human(before), human(after), (1 - after / before) * 100 if before else 0)

    run_step(
        ctx,
        "verify-png",
        [resolve_python(ctx.config), str(TOOLS_DIR / "png_lossless.py"), "--verify-glb", str(ctx.glb_path)],
        cwd=MEDICAL_ROOT,
        timeout=600,
    )


# ---------------------------------------------------------------------------
# 8. 门禁
# ---------------------------------------------------------------------------


def run_gates(ctx: ReleaseContext) -> list[dict[str, Any]]:
    """产物门禁：齐备性 / 契约 / 通道结构 / 体积 / manifest 一致性。"""
    gates: list[dict[str, Any]] = []
    info = ctx.glb_info
    manifest = ctx.manifest or {}

    def add(name: str, passed: bool, detail: str) -> None:
        gates.append({"name": name, "passed": bool(passed), "detail": detail})
        LOG.info("[门禁] %s %s：%s", "PASS" if passed else "FAIL", name, detail)

    model_ok = ctx.glb_path.exists() and ctx.manifest_path.exists()
    add("G1 产物齐备", model_ok, f"{MODEL_NAME} + {MANIFEST_NAME}")

    if model_ok:
        stable = sha256_file(ctx.glb_path)
        add("G1b 产物稳定", stable == sha256_file(ctx.glb_path), "SHA256 复算一致（无并发写入）")

    required = list(ctx.config["channelIndex"]["requiredMorphKeys"])
    missing_keys = [key for key in required if key not in info["morphKeys"]]
    add(
        "G2 形态键契约",
        not missing_keys,
        f"必需 {len(required)} 个 / GLB 实有 {len(info['morphKeys'])} 个" + (f"，缺 {missing_keys}" if missing_keys else ""),
    )

    expected_clips = list(ctx.config["channelIndex"]["clips"])
    missing_clips = [name for name in expected_clips if name not in info["animations"]]
    add(
        "G3 动画契约",
        not missing_clips,
        f"契约 {len(expected_clips)} 段 / GLB 实有 {len(info['animations'])} 段"
        + (f"，缺 {missing_clips}" if missing_clips else ""),
    )

    if ctx.config["gates"].get("forbidMorphNormalTargets", True) and not ctx.config["export"].get("morphNormals"):
        bad: list[str] = []
        for keys in info["primitiveTargetKeys"]:
            bad.extend(key for key in keys if key.upper() in ("NORMAL", "TANGENT"))
        add("G4 形态键法线通道", not bad, "未导出 NORMAL/TANGENT 形变通道" if not bad else f"检出非法通道：{sorted(set(bad))}")

    size = ctx.glb_path.stat().st_size
    limit = int(ctx.config["gates"].get("maxBytes") or 0)
    add("G5 体积门禁", size <= limit, f"{human(size)} / 上限 {human(limit)}")

    stats = manifest.get("stats") or {}
    stats_ok = stats.get("bytes") == size
    add("G6 manifest 同步", stats_ok, f"stats.bytes={stats.get('bytes')} / 实际 {size}")

    manifest_morphs = sorted(manifest.get("morphKeys") or [])
    add(
        "G7 manifest 形态键",
        manifest_morphs == info["morphKeys"],
        f"manifest {len(manifest_morphs)} 个 / GLB {len(info['morphKeys'])} 个",
    )

    failed = [item for item in gates if not item["passed"]]
    ctx.gates = gates
    if failed:
        raise GateError(
            "产物门禁未通过：" + "；".join(f"{item['name']}（{item['detail']}）" for item in failed),
            "按失败项修正后重跑；中间产物与步骤日志保留在归档目录，便于定位",
        )
    return gates


# ---------------------------------------------------------------------------
# 9. 归档 / 版本标记 / 发布 / 回滚
# ---------------------------------------------------------------------------


def stage_snapshot(ctx: ReleaseContext) -> None:
    """发布前快照：把目标位置现有文件备份进归档目录，作为回滚依据。"""
    publish = ctx.config["publish"]
    mode = publish.get("mode")
    if mode == "local":
        target = Path(str(publish.get("target") or ""))
        if not target.exists():
            return
        for name in ARTIFACT_NAMES + (VERSION_FILE,):
            source = target / name
            if source.exists():
                ctx.previous.append(file_entry(source, "发布前备份"))
        backup = ctx.release_dir / "backup"
        backup.mkdir(parents=True, exist_ok=True)
        for entry in list(ctx.previous):
            source = Path(entry["path"])
            shutil.copy2(source, backup / source.name)
    else:
        ctx.previous = []  # 远端备份由发布实现按对象粒度处理


def write_version_tag(ctx: ReleaseContext) -> Path:
    """版本标记：产物旁写 version.txt（前端缓存刷新与运维排障都以此为准）。"""
    path = ctx.out_dir / VERSION_FILE
    path.write_text(ctx.version + "\n", encoding="utf-8")
    ctx.outputs.append(file_entry(path, "版本标记"))
    return path


def stage_package(ctx: ReleaseContext) -> Path:
    """产物归档：把最终 GLB / manifest / 版本标记复制进 releases/<id>/package。"""
    package = ctx.release_dir / "package"
    package.mkdir(parents=True, exist_ok=True)
    for name in ARTIFACT_NAMES + (VERSION_FILE,):
        source = ctx.out_dir / name
        if source.exists():
            shutil.copy2(source, package / name)
    ctx.outputs = [file_entry(package / MODEL_NAME, "发布包·模型"), file_entry(package / MANIFEST_NAME, "发布包·清单")]
    version_entry = package / VERSION_FILE
    if version_entry.exists():
        ctx.outputs.append(file_entry(version_entry, "发布包·版本标记"))
    LOG.info("产物归档：%s", package)
    return package


def stage_publish(ctx: ReleaseContext) -> list[dict[str, Any]]:
    """发布推送：把 packages 推到目标（本地目录 / HTTP / 对象存储），随后逐项冒烟比对。"""
    publish = ctx.config["publish"]
    if not publish.get("enabled"):
        LOG.info("发布未启用（publish.enabled=false），仅归档")
        return []
    if ctx.config["publish"].get("mode") == "local":
        return publish_local(ctx)
    if ctx.config["publish"].get("mode") == "http":
        return publish_http(ctx)
    return publish_object_storage(ctx)


def publish_local(ctx: ReleaseContext) -> list[dict[str, Any]]:
    publish = ctx.config["publish"]
    target = Path(str(publish.get("target") or ""))
    ensure_parent(target)
    package = ctx.release_dir / "package"
    pushed: list[dict[str, Any]] = []
    for name in ARTIFACT_NAMES + (VERSION_FILE,):
        source = package / name
        if not source.exists():
            continue
        destination = target / name
        shutil.copy2(source, destination)
        pushed.append({"name": name, "target": str(destination)})
        LOG.info("发布 → %s", destination)
    verify_publish_local(ctx, target, pushed)
    return pushed


def verify_publish_local(ctx: ReleaseContext, target: Path, pushed: list[dict[str, Any]]) -> None:
    for item in pushed:
        local = (ctx.release_dir / "package" / item["name"]).stat()
        remote = (target / item["name"]).stat()
        if local.st_size != remote.st_size or sha256_file(ctx.release_dir / "package" / item["name"]) != sha256_file(target / item["name"]):
            raise PublishError(
                "发布后冒烟",
                f"发布前后不一致：{item['name']}（本地 {local.st_size}B / 目标 {remote.st_size}B）",
                "目标可能被其它进程占用或磁盘异常，检查后重跑发布步骤",
            )
    LOG.info("发布后冒烟通过：%d 个文件 SHA256 与体积均一致", len(pushed))


def publish_http(ctx: ReleaseContext) -> list[dict[str, Any]]:
    publish = ctx.config["publish"]
    base = str(publish.get("target") or "").rstrip("/")
    prefix = str(publish.get("prefix") or "").strip("/")
    timeout = int(publish.get("timeoutSec", 30))
    package = ctx.release_dir / "package"
    pushed: list[dict[str, Any]] = []
    for name in ARTIFACT_NAMES + (VERSION_FILE,):
        source = package / name
        if not source.exists():
            continue
        url = f"{base}/{prefix}/{name}" if prefix else f"{base}/{name}"
        payload = source.read_bytes()
        request = urllib.request.Request(url, data=payload, method="PUT", headers={"Content-Type": "application/octet-stream"})
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:  # noqa: S310 - 配置内网地址
                body = response.read()
        except urllib.error.HTTPError as error:
            raise PublishError("发布", f"上传失败 {url}（HTTP {error.code}）", error.read()[:300].decode("utf-8", "replace")) from error
        except Exception as error:
            raise PublishError("发布", f"上传失败 {url}（{error}）", "确认网络/鉴权/目标写入权限后重跑") from error
        pushed.append({"name": name, "target": url, "bytes": len(payload), "response": body[:120].decode("utf-8", "replace")})
        LOG.info("发布 → %s（%s）", url, human(len(payload)))

    for item in pushed:
        url = item["target"]
        try:
            with urllib.request.urlopen(urllib.request.Request(url, method="GET"), timeout=timeout) as response:  # noqa: S310
                remote = response.read()
        except Exception as error:
            raise PublishError("发布后冒烟", f"回读失败：{url}（{error}）") from error
        if len(remote) != item["bytes"]:
            raise PublishError("发布后冒烟", f"回读长度不一致：{url}（{item['bytes']} ≠ {len(remote)}）")
    return pushed


def publish_object_storage(ctx: ReleaseContext) -> list[dict[str, Any]]:
    publish = ctx.config["publish"]
    creds = ctx.config.get("credentials") or {}
    bucket = str(publish.get("bucket") or "")
    prefix = str(publish.get("prefix") or "").strip("/")
    package = ctx.release_dir / "package"
    pushed: list[dict[str, Any]] = []

    if publish.get("mode") == "s3":
        import boto3

        client = boto3.client(
            "s3",
            region_name=publish.get("region") or None,
            aws_access_key_id=os.environ.get(creds.get("accessKeyEnv") or "", ""),
            aws_secret_access_key=os.environ.get(creds.get("secretKeyEnv") or "", ""),
            endpoint_url=publish.get("endpoint") or None,
        )
        for name in ARTIFACT_NAMES + (VERSION_FILE,):
            source = package / name
            if not source.exists():
                continue
            key = f"{prefix}/{name}" if prefix else name
            client.upload_file(str(source), bucket, key)
            head = client.head_object(Bucket=bucket, Key=key)
            pushed.append({"name": name, "target": f"s3://{bucket}/{key}", "bytes": head["ContentLength"]})
            LOG.info("发布 → s3://%s/%s（%s）", bucket, key, human(head["ContentLength"]))
        return pushed

    import oss2

    auth = oss2.Auth(
        os.environ.get(creds.get("accessKeyEnv") or "", ""),
        os.environ.get(creds.get("secretKeyEnv") or "", ""),
    )
    remote = oss2.Bucket(auth, str(publish.get("endpoint") or ""), bucket)
    for name in ARTIFACT_NAMES + (VERSION_FILE,):
        source = package / name
        if not source.exists():
            continue
        key = f"{prefix}/{name}" if prefix else name
        remote.put_object_from_file(key, str(source))
        head = remote.head_object(key)
        pushed.append({"name": name, "target": f"oss://{bucket}/{key}", "bytes": head.content_length})
        LOG.info("发布 → oss://%s/%s（%s）", bucket, key, human(head.content_length))
    return pushed


def rollback(release_ref: str, config: dict[str, Any]) -> dict[str, Any]:
    """回滚：按归档记录把发布位置的产物恢复为该次发布前的版本。"""
    release_root = Path(config["paths"]["releaseDir"])
    record_path = Path(release_ref) if Path(release_ref).exists() else release_root / release_ref / RECORD_NAME
    if not record_path.exists():
        raise RollbackError(f"找不到发布记录：{record_path}", "用 --list 查看可回滚的 releaseId")
    record = json.loads(record_path.read_text(encoding="utf-8"))
    archive = record_path.parent
    publish = config["publish"]
    if publish.get("mode") != "local":
        raise RollbackError(
            f"当前 publish.mode={publish.get('mode')}，仅本地目录支持自动回滚",
            "远端回滚请在对应控制台按记录里的 outputs.sha256 手工还原",
        )
    target = Path(str(publish.get("target") or ""))
    backup = archive / "backup"
    restored: list[str] = []
    removed: list[str] = []
    for name in ARTIFACT_NAMES + (VERSION_FILE,):
        source = backup / name
        destination = target / name
        had_previous = any(item.get("name") == name for item in record.get("previous") or [])
        if source.exists():
            shutil.copy2(source, destination)
            restored.append(str(destination))
        elif had_previous:
            raise RollbackError(f"备份缺失且该文件此前已发布：{destination}", "归档不完整，需人工介入")
        elif destination.exists():
            destination.unlink()
            removed.append(str(destination))
    entry = {
        "schema": SCHEMA,
        "rollbackOf": record.get("releaseId"),
        "version": record.get("version"),
        "rolledBackAt": datetime.now().isoformat(timespec="seconds"),
        "operator": os.environ.get("USERNAME") or os.environ.get("USER") or "unknown",
        "restored": restored,
        "removed": removed,
    }
    (archive / "rollback-record.json").write_text(
        json.dumps(entry, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    LOG.info("回滚完成：恢复 %d 个 / 移除 %d 个", len(restored), len(removed))
    return entry


# ---------------------------------------------------------------------------
# 10. 命令行与主流程
# ---------------------------------------------------------------------------


def build_parser() -> Any:
    import argparse

    parser = argparse.ArgumentParser(
        prog="release_solution_b.py",
        description="方案 B 数字人资产发布流水线（导出 → 门禁 → 归档 → 发布 → 回滚）",
    )
    parser.add_argument("--config", default=str(DEFAULT_CONFIG_PATH), help="发布配置文件（默认 tools/release.config.json）")
    parser.add_argument("--version", help="覆盖配置里的版本号（形如 1.0.0）")
    parser.add_argument("--dry-run", action="store_true", help="只跑前置校验 + 通道索引门禁 + 执行计划，不产出/不发布")
    parser.add_argument("--preflight-only", action="store_true", help="只跑前置校验后退出")
    parser.add_argument("--approve-channel-index", action="store_true", help="本次执行显式确认前端通道索引逻辑（会记入发布记录）")
    parser.add_argument("--publish", action="store_true", help="无视配置的 publish.enabled，强制发布")
    parser.add_argument("--no-publish", action="store_true", help="无视配置的 publish.enabled，强制不发布")
    parser.add_argument("--rollback", metavar="RELEASE", help="按 releaseId 回滚到该次发布前的状态")
    parser.add_argument("--list", action="store_true", help="列出归档目录里的发布记录")
    return parser


def print_plan(ctx: ReleaseContext) -> None:
    paths = ctx.config["paths"]
    print("执行计划")
    print(f"  版本        {ctx.version}")
    print(f"  输入        {paths['inputModel']}")
    print(f"  姿势表      {paths['poseLibrary']}")
    print(f"  输出        {paths['outDir']}")
    print(f"  归档        {paths['releaseDir']}")
    print(f"  形态键法线  {'开启' if ctx.config['export']['morphNormals'] else '关闭'}")
    print(f"  PNG 重打包  {'启用' if ctx.config['pngRepack'].get('enabled', True) else '关闭'}")
    print(
        "  发布        "
        + (
            f"{ctx.config['publish'].get('mode')} → {ctx.config['publish'].get('target')}"
            if ctx.config["publish"].get("enabled")
            else "禁用（仅归档）"
        )
    )
    print(f"  通道索引    resolver={ctx.config['channelIndex'].get('resolver')} status={ctx.config['channelIndex'].get('status')}")


def list_releases(config: dict[str, Any]) -> int:
    root = Path(config["paths"]["releaseDir"])
    if not root.exists():
        print(f"归档目录不存在：{root}")
        return 0
    rows: list[tuple[str, str, str, str, str]] = []
    for record_path in sorted(root.glob(f"*/{RECORD_NAME}")):
        try:
            record = json.loads(record_path.read_text(encoding="utf-8"))
        except json.JSONDecodeError:
            continue
        outputs = record.get("outputs") or []
        size = next((int(item.get("size") or 0) for item in outputs if item.get("role", "").endswith("模型")), 0)
        rows.append(
            (
                str(record.get("releaseId") or record_path.parent.name),
                str(record.get("version") or "-"),
                str(record.get("status") or "-"),
                str(record.get("createdAt") or "-"),
                human(size),
            )
        )
    if not rows:
        print(f"没有发布记录：{root}")
        return 0
    print(f"{'releaseId':32s} {'版本':10s} {'状态':10s} {'创建时间':20s} {'模型体积':>9s}")
    for row in rows:
        print(f"{row[0]:32s} {row[1]:10s} {row[2]:10s} {row[3]:20s} {row[4]:>9s}")
    return 0


def run_release(args: dict[str, Any]) -> int:
    config = load_config(Path(args["config"]))
    if args.get("version"):
        config["version"] = args["version"]
    problems = validate_config(config)
    if problems:
        raise UsageError("配置校验失败：" + "；".join(problems))

    if args.get("approve_channel_index"):
        config["channelIndex"]["status"] = "confirmed"
        LOG.info("本次执行已显式确认前端通道索引逻辑（--approve-channel-index）")

    if args.get("publish"):
        config["publish"]["enabled"] = True
    elif args.get("no_publish"):
        config["publish"]["enabled"] = False

    version = str(config["version"])
    timestamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    ctx = ReleaseContext(config=config, version=version, release_id=f"{version}-{timestamp}", started_at=datetime.now().isoformat(timespec="seconds"))
    ctx.release_dir = Path(config["paths"]["releaseDir"]) / ctx.release_id
    ctx.dry_run = bool(args.get("dry_run"))

    if args.get("preflight_only"):
        preflight(config, ctx)
        print("PREFLIGHT_RESULT " + json.dumps({"passed": True, "config": args["config"]}, ensure_ascii=False))
        return EXIT_OK

    # 先做前置校验（不写盘），再做通道索引门禁（同样不写盘）
    preflight(config, ctx)

    # 门禁需要先读到 GLB 结构：未确认通道索引时不允许产出新资产，因此复用输入模型做一次结构预演
    preview = ctx.glb_path if ctx.glb_path.exists() else Path(config["paths"]["inputModel"])
    if not preview.exists():
        raise GateError("缺少可用于通道索引预演的模型", "先跑 P1/P2，或检查 paths.inputModel")
    try:
        ctx.glb_info = describe_glb(preview)
    except (ValueError, json.JSONDecodeError, UnicodeDecodeError) as error:
        raise GateError(f"预览模型结构解析失败：{preview}（{error}）", "确认 GLB 未被损坏或使用错误版本") from error
    try:
        ctx.manifest = read_manifest(Path(config["paths"]["manifest"]))
    except VerifyError:
        ctx.manifest = None
    run_channel_gate(ctx)

    print_plan(ctx)
    if args.get("dry_run"):
        print("DRY_RUN_RESULT " + json.dumps({"passed": True, "note": "未产出、未发布、未写入任何产物"}, ensure_ascii=False))
        return EXIT_OK

    # 正式流程开始留痕
    ctx.release_dir.mkdir(parents=True, exist_ok=True)
    ctx.record_path = ctx.release_dir / RECORD_NAME
    ctx.log_path = ctx.release_dir / "release.log"
    handler = logging.FileHandler(ctx.log_path, encoding="utf-8")
    handler.setFormatter(logging.Formatter("[dhb] %(levelname)s %(message)s"))
    LOG.addHandler(handler)
    record = ctx.to_record()
    record["status"] = "running"
    ctx.record_path.write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")

    try:
        stage_snapshot(ctx)
        stage_build(ctx)
        stage_repack(ctx)
        run_gates(ctx)
        write_version_tag(ctx)
        stage_package(ctx)
        ctx.pushed = stage_publish(ctx)
    except ReleaseError as error:
        ctx.problems.append(f"[{error.stage}] {error.message}")
        record = ctx.to_record()
        record["status"] = "failed"
        record["hint"] = error.hint
        ctx.record_path.write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")
        LOG.error("发布失败（阶段=%s）：%s", error.stage, error.message)
        if error.hint:
            LOG.error("处置建议：%s", error.hint)
        raise

    record = ctx.to_record()
    record["status"] = "released"
    record["completedAt"] = datetime.now().isoformat(timespec="seconds")
    ctx.record_path.write_text(json.dumps(record, ensure_ascii=False, indent=2), encoding="utf-8")

    if config["git"].get("tag"):
        tag = f"digital-human/solution-b@{version}"
        try:
            subprocess.run(["git", "tag", "-a", tag, "-m", f"方案B 数字人资产 {version}"], cwd=str(config["git"].get("repoRoot") or MEDICAL_ROOT), check=True)
            LOG.info("已打 git 标签：%s", tag)
        except Exception as error:
            LOG.warning("git 标签写入失败（不影响发布结果）：%s", error)

    summary = {
        "passed": True,
        "releaseId": ctx.release_id,
        "version": version,
        "channelIndex": {"status": "confirmed", "resolver": ctx.config["channelIndex"].get("resolver")},
        "outputs": [
            {"name": item["name"], "size": item["size"], "sha256": item["sha256"][:16]}
            for item in ctx.outputs
        ],
        "gates": [{"name": item["name"], "passed": item["passed"]} for item in ctx.gates],
        "published": [item["name"] for item in ctx.pushed],
        "record": str(ctx.record_path),
        "log": str(ctx.log_path),
    }
    print("RELEASE_RESULT " + json.dumps(summary, ensure_ascii=False))
    return EXIT_OK


def main(argv: Sequence[str] | None = None) -> int:
    if not LOG.handlers:
        handler = logging.StreamHandler(sys.stdout)
        handler.setFormatter(logging.Formatter("[dhb] %(levelname)s %(message)s"))
        LOG.addHandler(handler)
    LOG.setLevel(logging.INFO)

    args = vars(build_parser().parse_args(list(sys.argv[1:] if argv is None else argv)))

    try:
        if args.get("rollback"):
            config = load_config(Path(args["config"]))
            rollback(args["rollback"], config)
            return EXIT_OK
        if args.get("list"):
            return list_releases(load_config(Path(args["config"])))
        return run_release(args)
    except ReleaseError as error:
        LOG.error("[%s] %s", error.stage, error.message)
        if error.hint:
            LOG.error("处置建议：%s", error.hint)
        return error.code
    except KeyboardInterrupt:
        LOG.error("[中断] 收到 Ctrl+C，流程已终止；已产出的中间文件保留在归档目录")
        return EXIT_ABORT


if __name__ == "__main__":
    raise SystemExit(main())
