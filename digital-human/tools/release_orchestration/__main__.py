# -*- coding: utf-8 -*-
"""命令行触发入口：`python -m release_orchestration <command>`。

命令：
    validate  仅校验配置（不执行任何节点）
    trigger   触发编排流程（--dry-run 只打印执行计划）
"""

from __future__ import annotations

import argparse
import logging
import sys
from pathlib import Path

from .callbacks import build_callbacks
from .config import load_config, validate_config
from .orchestrator import OrchestrationError, ReleaseOrchestrator

LOG = logging.getLogger("dhb.orchestration")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="release_orchestration",
        description="发布编排触发入口（编排触发 / 状态监听 / 回调通知）",
    )
    subparsers = parser.add_subparsers(dest="command", required=True)

    validate = subparsers.add_parser("validate", help="仅校验配置，不执行节点")
    validate.add_argument("--config", required=True, help="编排配置 JSON 路径")

    trigger = subparsers.add_parser("trigger", help="触发编排流程")
    trigger.add_argument("--config", required=True, help="编排配置 JSON 路径")
    trigger.add_argument("--work-dir", default=None, help="覆盖配置中的 workDir")
    trigger.add_argument("--dry-run", action="store_true", help="只打印执行计划，不真正执行")
    return parser


def _print_plan(config) -> None:
    print(f"流程：{config.flow_name}（version={config.version}）")
    print(f"工作目录：{config.work_dir}")
    print(f"回滚策略：rollbackOnFailure={config.rollback_on_failure}，maxRetries={config.max_retries}")
    for index, node in enumerate(config.nodes, start=1):
        flag = "启用" if node.enabled else "跳过"
        print(f"  [{index}] {node.name}（{node.stage}，{flag}，onFailure={node.on_failure}）")
        print(f"      command: {' '.join(node.command)}")
        if node.cwd:
            print(f"      cwd: {node.cwd}")


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s | %(message)s",
        stream=sys.stderr,
    )
    try:
        config = load_config(Path(args.config))
        if getattr(args, "work_dir", None):
            config.work_dir = Path(args.work_dir)

        problems = validate_config(config)
        if args.command == "validate":
            if problems:
                for problem in problems:
                    print(f"配置问题：{problem}")
                return 2
            print(f"配置校验通过：{config.flow_name}（节点 {len(config.nodes)} 个）")
            return 0

        if problems:
            raise OrchestrationError("配置校验", "；".join(problems), "检查 nodes / callbacks 配置", code=2)

        if args.dry_run:
            _print_plan(config)
            return 0

        orchestrator = ReleaseOrchestrator(config)
        for callback in build_callbacks(config.callbacks, config.work_dir):
            orchestrator.add_callback(callback)

        result = orchestrator.run()
        print(
            f"流程结束：state={result.state.value} exitCode={result.exit_code} "
            f"节点={len(result.nodes)} 结果标记={sorted(result.results)}"
        )
        for node in result.nodes:
            print(f"  - {node.name}: {node.state.value} (exit={node.exit_code}, {node.duration_sec:.2f}s)")
        return result.exit_code
    except OrchestrationError as exc:
        hint = f" | 建议：{exc.hint}" if exc.hint else ""
        LOG.error("[%s] %s%s", exc.stage, exc.message, hint)
        return exc.code
    except KeyboardInterrupt:
        LOG.warning("人工中断编排")
        return 130
    except Exception:  # noqa: BLE001 - 顶层兜底，保证 CLI 始终返回退出码
        LOG.exception("编排未捕获异常")
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
