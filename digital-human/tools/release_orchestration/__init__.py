# -*- coding: utf-8 -*-
"""发布编排接入示例（release_orchestration）。

一套可直接参考复用的发布编排接入骨架，串联：
    编排触发 → 任务节点定义 → 执行状态同步 → 结果回调通知 → 异常处理

模块划分
--------
- config       : 编排配置结构、JSON 加载与静态校验（可配置参数集中地）
- events       : 流程 / 任务状态模型与事件总线（流程状态监听）
- callbacks    : 回调接口与内置实现（日志 / JSONL / HTTP Webhook / 发布记录）
- runner       : 任务节点执行器（子进程、输出流解析、超时、退出码映射）
- orchestrator : 编排器（初始化、节点注册、顺序执行、状态同步、回调通知、回滚）
- __main__     : 命令行触发入口

快速使用（在 digital-human/tools 目录下执行）
------------------------------------------
    # 1) 校验配置
    python -m release_orchestration validate --config examples/orchestration.config.example.json

    # 2) 触发编排（示例配置，含真实发布节点；--dry-run 只打印执行计划）
    python -m release_orchestration trigger --config examples/orchestration.config.example.json --dry-run
    python -m release_orchestration trigger --config examples/orchestration.config.example.json

    # 3) 基础验证（无害演示节点，不触碰真实资产）
    python -m release_orchestration trigger --config examples/orchestration.demo.json

    # 4) 在现有项目中接入（最小代码）
    from release_orchestration import ReleaseOrchestrator

    orchestrator = ReleaseOrchestrator.load("examples/orchestration.demo.json")
    orchestrator.add_callback(my_callback)      # 扩展点：自定义回调
    result = orchestrator.run()                 # 触发编排
    raise SystemExit(result.exit_code)

扩展点
------
- 任务节点   : `ReleaseOrchestrator.register_node()`，或配置 `nodes[]`
- 回调       : 继承 `callbacks.Callback`，在 `build_callbacks()` 注册新的 `type`
- 结果解析   : `runner.parse_result_markers()`，约定为 `<NAME>_RESULT <json>` 单行
- 回滚策略   : 重写 `ReleaseOrchestrator.rollback()`
- 状态同步   : 重写 `ReleaseOrchestrator._sync_state()`（默认原子写 state.json）
"""

from .callbacks import (
    Callback,
    HttpWebhookCallback,
    JsonFileCallback,
    LoggingCallback,
    ReleaseRecordCallback,
    build_callbacks,
)
from .config import (
    EXIT_CODE_STAGES,
    OrchestrationConfig,
    validate_config,
)
from .config import load_config
from .events import EventBus, EventType, FlowEvent, FlowState, TaskState
from .orchestrator import FlowResult, ReleaseOrchestrator
from .runner import NodeResult, parse_result_markers, run_node

__all__ = [
    "Callback",
    "HttpWebhookCallback",
    "JsonFileCallback",
    "LoggingCallback",
    "ReleaseRecordCallback",
    "build_callbacks",
    "EXIT_CODE_STAGES",
    "OrchestrationConfig",
    "validate_config",
    "load_config",
    "EventBus",
    "EventType",
    "FlowEvent",
    "FlowState",
    "TaskState",
    "FlowResult",
    "ReleaseOrchestrator",
    "NodeResult",
    "parse_result_markers",
    "run_node",
]
