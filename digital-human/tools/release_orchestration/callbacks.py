# -*- coding: utf-8 -*-
"""回调接口与内置实现（结果回调通知核心）。

扩展点：继承 `Callback` 实现 `on_event()`，然后在 `CALLBACK_TYPES` 注册 `type`，
即可在配置 `callbacks[].type` 中直接引用，无需改动编排器。
"""

from __future__ import annotations

import abc
import json
import logging
import time
import urllib.error
import urllib.request
from pathlib import Path
from typing import Any, Iterable

from .config import CallbackConfig
from .events import EVENT_ALL, EventType, FlowEvent

LOG = logging.getLogger("dhb.orchestration")


def _event_allowed(options: dict[str, Any], event: FlowEvent) -> bool:
    """按回调配置的 `events` 过滤；缺省或 `*` 表示全量。"""
    events: Any = options.get("events", EVENT_ALL)
    if events in (None, "*"):
        return True
    if isinstance(events, str):
        return event.type == events
    if isinstance(events, (list, tuple, set)):
        return event.type in events
    return True


class Callback(abc.ABC):
    """回调基类：所有回调实现统一入口 `on_event`。

    子类只需设置 `type_name` 类属性并实现 `on_event`；构造参数统一为
    `name`（回调名）与 `options`（配置透传字典）。
    """

    type_name: str = "base"

    def __init__(self, name: str = "", options: dict[str, Any] | None = None) -> None:
        self.name = name or self.type_name
        self.options = dict(options or {})

    @abc.abstractmethod
    def on_event(self, event: FlowEvent) -> None:
        """处理事件；抛出异常会被 EventBus 捕获并转成 `callback.failed`。"""

    def __repr__(self) -> str:  # 便于日志排查
        return f"<{self.__class__.__name__} name={self.name!r}>"


class LoggingCallback(Callback):
    """把关键事件写入标准日志（默认回调）。"""

    type_name = "logging"

    _LEVELS = {
        EventType.FLOW_STARTED: logging.INFO,
        EventType.FLOW_FINISHED: logging.INFO,
        EventType.TASK_STARTED: logging.INFO,
        EventType.TASK_STDOUT: logging.DEBUG,
        EventType.TASK_STATE_CHANGED: logging.INFO,
        EventType.TASK_FINISHED: logging.INFO,
        EventType.CALLBACK_FAILED: logging.ERROR,
    }

    def on_event(self, event: FlowEvent) -> None:
        if not _event_allowed(self.options, event):
            return
        level = self._LEVELS.get(event.type, logging.INFO)
        if event.type == EventType.TASK_STDOUT:
            LOG.log(level, "[%s] %s", event.node, event.payload.get("line", ""))
        elif event.type == EventType.TASK_STATE_CHANGED:
            marker = event.payload.get("marker")
            if marker is not None:
                LOG.log(
                    level,
                    "[%s] %s = %s",
                    event.node,
                    marker,
                    json.dumps(event.payload.get("payload"), ensure_ascii=False),
                )
            else:
                LOG.log(level, "[%s] %s", event.node, json.dumps(event.payload, ensure_ascii=False))
        else:
            LOG.log(level, "%s node=%s state=%s %s", event.type, event.node, event.state, event.payload)


class JsonFileCallback(Callback):
    """事件审计：逐条追加 JSONL；流程结束时汇总写 summary.json。

    选项：
        path      : JSONL 路径（默认 `<work_dir>/events.jsonl`）
        summary   : 汇总文件路径（默认 `<work_dir>/summary.json`）
        events    : 事件过滤（同 `_event_allowed`）
    """

    type_name = "json_file"

    def __init__(self, name: str = "", options: dict[str, Any] | None = None) -> None:
        super().__init__(name, options)
        self.path = Path(self.options.get("path") or Path(self.options.get("workDir", ".")) / "events.jsonl")
        self.summary_path = Path(
            self.options.get("summary")
            or (Path(self.options.get("workDir", self.path.parent)) / "summary.json")
        )
        self.path.parent.mkdir(parents=True, exist_ok=True)

    def on_event(self, event: FlowEvent) -> None:
        if not _event_allowed(self.options, event):
            return
        record = {
            "ts": event.ts,
            "type": event.type,
            "node": event.node,
            "state": event.state,
            "payload": event.payload,
        }
        with self.path.open("a", encoding="utf-8") as handle:
            handle.write(json.dumps(record, ensure_ascii=False) + "\n")
        if event.type == EventType.FLOW_FINISHED:
            summary = {
                "flowName": event.payload.get("flowName"),
                "state": event.state,
                "exitCode": event.payload.get("exitCode"),
                "startedAt": event.payload.get("startedAt"),
                "finishedAt": event.payload.get("finishedAt"),
                "nodes": event.payload.get("nodes", []),
            }
            self.summary_path.write_text(
                json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
            )


class HttpWebhookCallback(Callback):
    """HTTP Webhook 通知：把事件 POST 到 CI / 群机器人 / 内部网关。

    选项：
        url       : 必填；为空则该回调被跳过（见 `build_callbacks`）
        timeoutSec: 单次超时（默认 5）
        retries   : 失败重试次数（默认 2，重试间隔按 1s 递增）
        headers   : 额外请求头（默认 Content-Type: application/json）
        events    : 事件过滤（建议只订阅 flow.started / flow.finished，避免噪声）
    """

    type_name = "http_webhook"

    def __init__(self, name: str = "", options: dict[str, Any] | None = None) -> None:
        super().__init__(name, options)
        self.url = str(self.options.get("url", "")).strip()
        self.timeout_sec = float(self.options.get("timeoutSec", 5))
        self.retries = int(self.options.get("retries", 2))
        self.headers = {"Content-Type": "application/json"}
        extra = self.options.get("headers") or {}
        if isinstance(extra, dict):
            self.headers.update({str(k): str(v) for k, v in extra.items()})

    def on_event(self, event: FlowEvent) -> None:
        if not self.url or not _event_allowed(self.options, event):
            return
        body = json.dumps(
            {
                "ts": event.ts,
                "type": event.type,
                "node": event.node,
                "state": event.state,
                "payload": event.payload,
            },
            ensure_ascii=False,
        ).encode("utf-8")
        last_error: Exception | None = None
        for attempt in range(self.retries + 1):
            try:
                request = urllib.request.Request(self.url, data=body, headers=self.headers, method="POST")
                with urllib.request.urlopen(request, timeout=self.timeout_sec) as response:
                    response.read()
                    if 200 <= response.status < 300:
                        return
                    last_error = RuntimeError(f"HTTP {response.status}")
            except (urllib.error.URLError, OSError, RuntimeError) as exc:
                last_error = exc
            if attempt < self.retries:
                time.sleep(1.0 * (attempt + 1))
        LOG.error("Webhook 通知失败：name=%s url=%s error=%s", self.name, self.url, last_error)


class ReleaseRecordCallback(Callback):
    """发布记录通知：流程结束后读取 release-record.json，推送标准化结果摘要。

    这是「与现有发布脚本对接」的回调示例：把发布产物信息归一化成一条通知。

    选项：
        releaseDir : 归档根目录（默认 `${MEDICAL_ROOT}/digital-human/out/solution-b-rig/releases`）
        webhookUrl  : 可选，填写后把摘要 POST 到该地址
        events      : 事件过滤（默认只处理 flow.finished）
    """

    type_name = "release_record"

    def __init__(self, name: str = "", options: dict[str, Any] | None = None) -> None:
        super().__init__(name, options)
        from .config import MEDICAL_ROOT  # 延迟导入，避免模块级循环

        default_dir = MEDICAL_ROOT / "digital-human" / "out" / "solution-b-rig" / "releases"
        self.release_dir = Path(self.options.get("releaseDir", default_dir))
        self.webhook_url = str(self.options.get("webhookUrl", "")).strip()

    def on_event(self, event: FlowEvent) -> None:
        if event.type != EventType.FLOW_FINISHED or not _event_allowed(self.options, event):
            return
        record = self._latest_record()
        summary = {
            "flowName": event.payload.get("flowName"),
            "state": event.state,
            "exitCode": event.payload.get("exitCode"),
            "release": record,
        }
        LOG.info("发布记录摘要：%s", json.dumps(summary, ensure_ascii=False))
        if self.webhook_url:
            self._post(summary)

    def _latest_record(self) -> dict[str, Any] | None:
        """读取归档目录下最新一份 release-record.json（按目录名时间倒序）。"""
        try:
            candidates = sorted(
                (p for p in self.release_dir.glob("*/release-record.json") if p.is_file()),
                key=lambda p: p.parent.name,
                reverse=True,
            )
        except OSError as exc:
            LOG.warning("读取发布归档失败：dir=%s error=%s", self.release_dir, exc)
            return None
        if not candidates:
            return None
        try:
            return json.loads(candidates[0].read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError) as exc:
            LOG.warning("解析发布记录失败：path=%s error=%s", candidates[0], exc)
            return None

    def _post(self, payload: dict[str, Any]) -> None:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        request = urllib.request.Request(
            self.webhook_url, data=body, headers={"Content-Type": "application/json"}, method="POST"
        )
        try:
            with urllib.request.urlopen(request, timeout=5) as response:
                response.read()
        except (urllib.error.URLError, OSError) as exc:
            LOG.error("发布记录推送失败：url=%s error=%s", self.webhook_url, exc)


# 回调注册表：配置里的 type → 实现类。新增类型在此登记即可（扩展点）。
CALLBACK_TYPES: dict[str, type[Callback]] = {
    LoggingCallback.type_name: LoggingCallback,
    JsonFileCallback.type_name: JsonFileCallback,
    HttpWebhookCallback.type_name: HttpWebhookCallback,
    ReleaseRecordCallback.type_name: ReleaseRecordCallback,
}


def build_callbacks(configs: Iterable[CallbackConfig], work_dir: Path) -> list[Callback]:
    """按配置构造回调实例。

    - 未注册的 `type` 记录告警并跳过（不中断编排）；
    - `http_webhook` 在 url 为空时跳过。
    """
    callbacks: list[Callback] = []
    for config in configs:
        cls = CALLBACK_TYPES.get(config.type)
        if cls is None:
            LOG.warning("未注册的回调类型：%r（已跳过，可选：%s）", config.type, sorted(CALLBACK_TYPES))
            continue
        options = dict(config.options)
        options.setdefault("workDir", str(work_dir))
        if cls is HttpWebhookCallback and not str(options.get("url", "")).strip():
            LOG.warning("回调 %s 未提供 url，已跳过", config.name or config.type)
            continue
        callbacks.append(cls(name=config.name, options=options))
    return callbacks
