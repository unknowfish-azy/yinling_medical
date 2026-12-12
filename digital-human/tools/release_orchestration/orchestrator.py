# -*- coding: utf-8 -*-
"""编排器：流程初始化、节点注册、顺序执行、状态同步、回调通知、回滚。

一次 `run()` 的完整生命周期：
    initialize()  → 逐节点 execute_node() → 状态同步（state.json）→ 回调通知 → 汇总结果
"""

from __future__ import annotations

import json
import logging
import subprocess
import sys
import time
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path
from typing import Any, Callable

from .callbacks import Callback
from .config import MEDICAL_ROOT, OrchestrationConfig, load_config, validate_config
from .events import EventBus, EventType, FlowEvent, FlowState, TaskState
from .runner import NodeResult, run_node

LOG = logging.getLogger("dhb.orchestration")

DEFAULT_STATE_FILE = "state.json"


class OrchestrationError(Exception):
    """带「阶段 / 原因 / 处置建议」的编排失败。"""

    def __init__(self, stage: str, message: str, hint: str = "", code: int = 1) -> None:
        super().__init__(message)
        self.stage = stage
        self.message = message
        self.hint = hint
        self.code = code


@dataclass
class FlowResult:
    """整条流程的执行汇总（也是回调 `flow.finished` 的核心载荷）。"""

    flow_name: str
    state: FlowState
    exit_code: int
    started_at: str
    finished_at: str
    nodes: list[NodeResult] = field(default_factory=list)
    results: dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> dict[str, Any]:
        return {
            "flowName": self.flow_name,
            "state": self.state.value,
            "exitCode": self.exit_code,
            "startedAt": self.started_at,
            "finishedAt": self.finished_at,
            "nodes": [node.to_dict() for node in self.nodes],
            "results": self.results,
        }


class ReleaseOrchestrator:
    """发布编排器。

    扩展点：
        - 节点：`register_node()` 或配置 `nodes[]`
        - 回调：`add_callback()` 或配置 `callbacks[]`
        - 状态同步：重写 `_sync_state()`
        - 回滚：重写 `rollback()`
    """

    def __init__(self, config: OrchestrationConfig) -> None:
        self.config = config
        self.bus = EventBus()
        self.nodes: list = list(config.nodes)
        self.callbacks: list[Callback] = []
        self.node_results: list[NodeResult] = []
        self.results: dict[str, Any] = {}
        self._state_by_node: dict[str, str] = {}
        self._flow_state = FlowState.PENDING
        self._started_at = ""

    # ------------------------------------------------------------------ #
    # 装配
    # ------------------------------------------------------------------ #
    @classmethod
    def load(cls, path: str | Path) -> "ReleaseOrchestrator":
        """从 JSON 配置构造编排器。"""
        return cls(load_config(Path(path)))

    def register_node(self, node) -> None:
        """注册任务节点（扩展点）。节点名必须唯一。"""
        if any(existing.name == node.name for existing in self.nodes):
            raise OrchestrationError("节点注册", f"节点名重复：{node.name}", code=2)
        self.nodes.append(node)

    def on(self, event_type: str, handler: Callable[[FlowEvent], None]) -> str:
        """订阅事件（流程状态监听）。返回订阅令牌。"""
        return self.bus.subscribe(event_type, handler)

    def add_callback(self, callback: Callback) -> None:
        """注册回调：订阅全部事件，交由 EventBus 统一异常隔离。"""
        self.callbacks.append(callback)
        self.bus.subscribe_all(callback.on_event)

    # ------------------------------------------------------------------ #
    # 事件与状态
    # ------------------------------------------------------------------ #
    def _emit(self, event_type: str, *, node: str | None = None, state: Any = None, **payload: Any) -> None:
        state_value = state.value if isinstance(state, FlowState) or isinstance(state, TaskState) else state
        self.bus.publish(FlowEvent(event_type, payload=payload, node=node, state=state_value))

    def _now(self) -> str:
        return datetime.now().isoformat(timespec="seconds")

    def _sync_state(self) -> None:
        """执行状态同步：把当前流程/节点状态原子写入 state.json（临时文件 + replace）。"""
        state_path = self.config.work_dir / self.config.state_file
        payload = {
            "flowName": self.config.flow_name,
            "state": self._flow_state.value,
            "updatedAt": self._now(),
            "nodes": dict(self._state_by_node),
        }
        tmp_path = state_path.with_name(state_path.name + ".tmp")
        tmp_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        tmp_path.replace(state_path)

    # ------------------------------------------------------------------ #
    # 生命周期
    # ------------------------------------------------------------------ #
    def initialize(self) -> None:
        """编排流程初始化：配置校验、工作目录、初始状态、flow.started 事件。"""
        problems = validate_config(self.config)
        if problems:
            raise OrchestrationError("配置校验", "；".join(problems), "检查 nodes / callbacks 配置", code=2)
        self.config.work_dir.mkdir(parents=True, exist_ok=True)
        self._started_at = self._now()
        self._flow_state = FlowState.RUNNING
        self._state_by_node = {node.name: TaskState.PENDING.value for node in self.nodes}
        self._sync_state()
        self._emit(
            EventType.FLOW_STARTED,
            state=self._flow_state,
            flowName=self.config.flow_name,
            version=self.config.version,
            workDir=str(self.config.work_dir),
            nodes=[{"name": n.name, "stage": n.stage, "enabled": n.enabled} for n in self.nodes],
        )

    def run(self) -> FlowResult:
        """触发并执行整条编排流程。"""
        self.initialize()
        for node in self.nodes:
            if not node.enabled:
                self._state_by_node[node.name] = TaskState.SKIPPED.value
                self._emit(EventType.TASK_STATE_CHANGED, node=node.name, state=TaskState.SKIPPED)
                continue
            result = self._execute_node(node)
            self.node_results.append(result)
            self._state_by_node[node.name] = result.state.value
            self.results.update(result.results)
            if result.state is FlowState.FAILED:
                if node.on_failure == "rollback" or self.config.rollback_on_failure:
                    self.rollback()
                if node.on_failure == "abort":
                    self._flow_state = FlowState.FAILED
                    break
        else:
            self._flow_state = (
                FlowState.PASSED
                if all(r.state is FlowState.PASSED for r in self.node_results)
                and len(self.node_results) == sum(1 for n in self.nodes if n.enabled)
                else FlowState.FAILED
            )
        return self._finish()

    def _execute_node(self, node) -> NodeResult:
        """执行单个节点：事件通知 + 重试 + 状态同步。"""
        self._state_by_node[node.name] = TaskState.RUNNING.value
        self._emit(
            EventType.TASK_STARTED,
            node=node.name,
            state=TaskState.RUNNING,
            command=list(node.command),
            cwd=node.cwd,
        )
        self._sync_state()

        attempt = 0
        while True:
            attempt += 1
            result = run_node(node, on_stdout=self._on_stdout, on_result=self._on_result)
            if result.state is FlowState.PASSED or attempt > self.config.max_retries:
                break
            LOG.warning("节点 %s 失败（第 %d/%d 次重试）：%s", node.name, attempt, self.config.max_retries, result.error)
            self._emit(
                EventType.TASK_STATE_CHANGED,
                node=node.name,
                state="retrying",
                attempt=attempt,
                error=result.error,
            )
            if self.config.retry_interval_sec:
                time.sleep(self.config.retry_interval_sec)

        self._emit(
            EventType.TASK_FINISHED,
            node=node.name,
            state=result.state,
            exitCode=result.exit_code,
            durationSec=round(result.duration_sec, 3),
            error=result.error,
            results=result.results,
        )
        self._sync_state()
        return result

    def _on_stdout(self, node, line: str) -> None:
        self._emit(EventType.TASK_STDOUT, node=node.name, line=line)

    def _on_result(self, node, marker: str, payload: dict[str, Any]) -> None:
        self._emit(EventType.TASK_STATE_CHANGED, node=node.name, marker=marker, payload=payload)

    def rollback(self) -> None:
        """回滚扩展点：默认调用 `release_solution_b.py --rollback <version>`。

        业务可重写本方法，改为清理临时文件、回切静态资源、还原配置等。
        """
        script = MEDICAL_ROOT / "digital-human" / "tools" / "release_solution_b.py"
        command = [
            sys.executable,
            str(script),
            "--config",
            str(MEDICAL_ROOT / "digital-human" / "tools" / "release.config.json"),
            "--rollback",
            self.config.version,
        ]
        LOG.warning("触发回滚：%s", " ".join(command))
        self._emit(EventType.TASK_STATE_CHANGED, node=None, state="rollback", command=command)
        try:
            completed = subprocess.run(command, cwd=str(MEDICAL_ROOT), capture_output=True, text=True)
        except OSError as exc:
            raise OrchestrationError("回滚", f"启动回滚失败：{exc}", "检查发布脚本路径", code=8) from exc
        if completed.returncode != 0:
            raise OrchestrationError(
                "回滚",
                (completed.stderr or completed.stdout or "")[-500:],
                "检查发布归档与回滚日志",
                code=8,
            )

    def _finish(self) -> FlowResult:
        """流程收尾：flow.finished 事件（触发回调通知）+ 最终状态同步。"""
        finished_at = self._now()
        exit_code = 0
        if self._flow_state is not FlowState.PASSED:
            failed = next((n for n in self.node_results if n.state is FlowState.FAILED), None)
            exit_code = failed.exit_code if failed is not None else 1
        result = FlowResult(
            flow_name=self.config.flow_name,
            state=self._flow_state,
            exit_code=exit_code,
            started_at=self._started_at,
            finished_at=finished_at,
            nodes=list(self.node_results),
            results=dict(self.results),
        )
        self._emit(
            EventType.FLOW_FINISHED,
            state=self._flow_state,
            flowName=result.flow_name,
            exitCode=result.exit_code,
            startedAt=result.started_at,
            finishedAt=result.finished_at,
            nodes=[node.to_dict() for node in result.nodes],
            results=result.results,
        )
        self._sync_state()
        return result
