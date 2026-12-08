#!/usr/bin/env python3
"""数据授权 / 去标识化 / 访问审计 现状覆盖自检。

只使用 Python 标准库，读取仓库文件做静态核对，不连接数据库。
校验内容：
  1. 授权与审计相关 Flyway 迁移、实体/服务类存在；
  2. data_access_log 覆盖「调用者/时间/用途/结果/涉及老人」五要素；
  3. audit_log 覆盖调用者、角色、动作、对象、老人、详情、IP、时间；
  4. 授权数据域 6 类与同意事项 2 类枚举存在；
  5. 统一脱敏工具缺口被明确报告（不阻断，仅提示）。

退出码：0 通过，1 校验失败。

用法：
  python scripts/event-schema/check_governance_coverage.py --repo .
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

REQUIRED_MIGRATIONS = {
    "V1__baseline.sql": "audit_log 基线",
    "V35__caregiver_authorization.sql": "照护数据域授权 + 数据访问审计",
    "V37__privacy_consent.sql": "家属隐私同意记录",
    "V43__subject_consent.sql": "主体同意记录",
}

REQUIRED_CLASSES = {
    "src/main/java/com/example/ylysh/entity/CaregiverAuthorization.java": "授权实体",
    "src/main/java/com/example/ylysh/entity/DataAccessLog.java": "数据访问审计实体",
    "src/main/java/com/example/ylysh/entity/AuditLog.java": "安全审计实体",
    "src/main/java/com/example/ylysh/service/AuthorizationService.java": "授权判定服务",
    "src/main/java/com/example/ylysh/service/AuditLogService.java": "审计写入服务",
    "src/main/java/com/example/ylysh/common/ConsentMatter.java": "同意事项枚举",
}

DATA_ACCESS_LOG_FIELDS = [
    "actor_type",
    "actor_id",
    "elder_id",
    "data_domain",
    "access_action",
    "resource_type",
    "resource_id",
    "decision",
    "reason",
    "created_at",
]

AUDIT_LOG_FIELDS = [
    "user_id",
    "username",
    "role",
    "action",
    "target_type",
    "target_id",
    "elder_id",
    "detail",
    "ip",
    "create_time",
]

AUTH_DATA_DOMAINS = ["MEDICATION", "RECORD", "LOCATION", "PHOTO", "HEALTH", "RISK"]
CONSENT_MATTERS = ["PRIVACY", "LOCATION"]


class Result:
    def __init__(self) -> None:
        self.errors: list[str] = []
        self.notes: list[str] = []
        self.warnings: list[str] = []

    def error(self, message: str) -> None:
        self.errors.append(message)

    def warn(self, message: str) -> None:
        self.warnings.append(message)

    def note(self, message: str) -> None:
        self.notes.append(message)


def read(path: Path, result: Result) -> str | None:
    if not path.exists():
        result.error(f"缺少文件：{path}")
        return None
    return path.read_text(encoding="utf-8", errors="replace")


def main() -> int:
    parser = argparse.ArgumentParser(description="数据授权与访问审计覆盖自检")
    parser.add_argument("--repo", default=".")
    args = parser.parse_args()

    repo = Path(args.repo)
    if not repo.exists():
        print(f"[FAIL] 仓库目录不存在：{repo}")
        return 1

    result = Result()

    migration_dir = repo / "src/main/resources/db/migration"
    for name, purpose in REQUIRED_MIGRATIONS.items():
        if not (migration_dir / name).exists():
            result.error(f"缺少迁移 {name}（{purpose}）")
        else:
            result.note(f"迁移存在：{name}（{purpose}）")

    for relative, purpose in REQUIRED_CLASSES.items():
        if not (repo / relative).exists():
            result.error(f"缺少类 {relative}（{purpose}）")
        else:
            result.note(f"类存在：{relative}")

    v35 = read(migration_dir / "V35__caregiver_authorization.sql", result)
    if v35:
        missing = [field for field in DATA_ACCESS_LOG_FIELDS if field not in v35]
        if missing:
            result.error(f"data_access_log 缺少字段：{missing}")
        else:
            result.note("data_access_log 五要素字段齐全")
        missing_domains = [item for item in AUTH_DATA_DOMAINS if item not in v35]
        if missing_domains:
            result.error(f"授权数据域缺少：{missing_domains}")

    v1 = read(migration_dir / "V1__baseline.sql", result)
    if v1:
        start = v1.find("CREATE TABLE `audit_log`")
        block = v1[start:start + 1600] if start >= 0 else ""
        missing = [field for field in AUDIT_LOG_FIELDS if f"`{field}`" not in block]
        if missing:
            result.error(f"audit_log 缺少字段：{missing}")
        else:
            result.note("audit_log 字段齐全")

    consent = read(repo / "src/main/java/com/example/ylysh/common/ConsentMatter.java", result)
    if consent:
        missing = [item for item in CONSENT_MATTERS if item not in consent]
        if missing:
            result.error(f"ConsentMatter 缺少同意事项：{missing}")

    # 统一脱敏工具：现状为散落的 maskPhone，属已知缺口，仅提示不阻断
    java_files = list((repo / "src/main/java").rglob("*.java"))
    mask_private = [
        path for path in java_files
        if "maskPhone" in path.read_text(encoding="utf-8", errors="replace")
    ]
    if mask_private:
        names = ", ".join(path.name for path in mask_private)
        result.warn(
            f"脱敏逻辑散落在 {len(mask_private)} 个类的私有方法中（{names}），"
            "建议收敛为统一脱敏工具（任务 7 待办）"
        )
    else:
        result.warn("未发现手机号脱敏实现")

    for message in result.notes:
        print(f"[INFO] {message}")
    for message in result.warnings:
        print(f"[WARN] {message}")
    for message in result.errors:
        print(f"[FAIL] {message}")

    if result.errors:
        print(f"[RESULT] FAIL，共 {len(result.errors)} 项问题")
        return 1
    print("[RESULT] PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
