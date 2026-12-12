# -*- coding: utf-8 -*-
"""最小接入示例：在现有项目中初始化编排、注册回调、触发流程并处理结果。

运行（在 digital-human/tools 目录下）：
    python examples/integrate_existing_project.py

把 `orchestration.config.example.json` 换成你自己的配置，或改用
`ReleaseOrchestrator.register_node()` 在代码里动态注册节点。
"""

from __future__ import annotations

import logging
from pathlib import Path

from release_orchestration import (
    Callback,
    FlowEvent,
    OrchestrationError,
    ReleaseOrchestrator,
    build_callbacks,
)


class MyTeamCallback(Callback):
    """自定义回调（扩展点示例）：把流程结果推送到团队看板 / 群消息。

    在 `callbacks.CALLBACK_TYPES` 注册 `type_name` 后，即可在配置
    `callbacks[].type` 中直接引用；这里仅演示代码式注册。
    """

    type_name = "my_team"

    def on_event(self, event: FlowEvent) -> None:
        if event.type == "flow.finished":
            print(
                f"[my_team] flow={event.payload.get('flowName')} "
                f"state={event.state} exitCode={event.payload.get('exitCode')}"
            )


def main() -> int:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")

    config_path = Path(__file__).with_name("orchestration.config.example.json")
    orchestrator = ReleaseOrchestrator.load(config_path)

    # 1) 按配置装配内置回调（日志 / JSONL / Webhook / 发布记录）
    for callback in build_callbacks(orchestrator.config.callbacks, orchestrator.config.work_dir):
        orchestrator.add_callback(callback)
    # 2) 追加自定义回调（扩展点）
    orchestrator.add_callback(MyTeamCallback(name="team"))

    try:
        result = orchestrator.run()  # 3) 触发编排：初始化 → 执行 → 状态同步 → 回调通知
    except OrchestrationError as exc:
        print(f"编排失败：stage={exc.stage} message={exc.message} hint={exc.hint}")
        return exc.code
    print(f"编排完成：state={result.state.value} exitCode={result.exit_code}")
    return result.exit_code


if __name__ == "__main__":
    raise SystemExit(main())
