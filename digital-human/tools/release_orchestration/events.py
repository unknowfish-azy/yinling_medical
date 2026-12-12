# -*- coding: utf-8 -*-
"""流程 / 任务状态模型与事件总线（流程状态监听核心）。

监听方式：`EventBus.subscribe(event_type, handler)` 或 `subscribe_all(handler)`。
回调处理器抛出的异常会被总线捕获，转成 `callback.failed` 事件，绝不中断编排主流程。
"""

from __future__ import annotations

import logging
import time
from dataclasses import dataclass, field
from enum import Enum
from typing import Any, Callable

LOG = logging.getLogger("dhb.orchestration")

# 订阅通配符：接收全部事件
EVENT_ALL = "*"


class FlowState(str, Enum):
    """整条编排流程的状态。"""

    PENDING = "pending"
    RUNNING = "running"
    PASSED = "passed"
    FAILED = "failed"
    SKIPPED = "skipped"
    ABORTED = "aborted"


class TaskState(str, Enum):
    """单个任务节点的状态。"""

    PENDING = "pending"
    RUNNING = "running"
    PASSED = "passed"
    FAILED = "failed"
    SKIPPED = "skipped"
    ABORTED = "aborted"


class EventType:
    """事件类型常量（与回调配置的 `events` 过滤项一致）。"""

    FLOW_STARTED = "flow.started"
    FLOW_FINISHED = "flow.finished"
    TASK_STARTED = "task.started"
    TASK_STDOUT = "task.stdout"
    TASK_STATE_CHANGED = "task.state_changed"
    TASK_FINISHED = "task.finished"
    CALLBACK_FAILED = "callback.failed"


@dataclass(frozen=True)
class FlowEvent:
    """一次状态变化的事件载荷。

    attributes:
        type: 事件类型，见 `EventType`
        node: 关联节点名（流程级事件为 None）
        state: 关联状态（FlowState / TaskState 的 value）
        payload: 业务数据（如 `_RESULT` 解析结果、退出码、输出行等）
        ts: 事件时间戳（time.time()）
    """

    type: str
    payload: dict[str, Any] = field(default_factory=dict)
    node: str | None = None
    state: str | None = None
    ts: float = field(default_factory=time.time)


Handler = Callable[[FlowEvent], None]


class EventBus:
    """轻量进程内事件总线：按类型订阅、异常隔离。"""

    def __init__(self) -> None:
        self._handlers: dict[str, list[tuple[str, Handler]]] = {}
        self._seq = 0

    def subscribe(self, event_type: str, handler: Handler) -> str:
        """订阅某一类事件，返回订阅令牌（用于取消订阅）。"""
        self._seq += 1
        token = f"{event_type}#{self._seq}"
        self._handlers.setdefault(event_type, []).append((token, handler))
        return token

    def subscribe_all(self, handler: Handler) -> list[str]:
        """订阅全部事件，返回订阅令牌列表。"""
        return [self.subscribe(EVENT_ALL, handler)]

    def unsubscribe(self, token: str) -> None:
        """按令牌取消订阅。"""
        for bucket in self._handlers.values():
            bucket[:] = [(t, h) for t, h in bucket if t != token]

    def publish(self, event: FlowEvent) -> None:
        """发布事件：依次调用「精确类型」与「通配」订阅者，单个处理器异常不影响其它订阅者。"""
        handlers = list(self._handlers.get(event.type, ())) + list(self._handlers.get(EVENT_ALL, ()))
        for _, handler in handlers:
            try:
                handler(event)
            except Exception as exc:  # noqa: BLE001 - 回调异常必须被隔离，不能中断编排
                LOG.exception("事件处理器异常：type=%s node=%s", event.type, event.node)
                if event.type != EventType.CALLBACK_FAILED:
                    # 递归保护：callback.failed 自身不再触发新的 callback.failed
                    self.publish(
                        FlowEvent(
                            EventType.CALLBACK_FAILED,
                            {"error": str(exc), "sourceType": event.type, "node": event.node},
                        )
                    )
