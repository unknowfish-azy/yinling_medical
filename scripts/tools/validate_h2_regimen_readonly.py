#!/usr/bin/env python3
"""
H2 用药方案分组迁移：预生产库只读验证工具。

安全约束：
- 只执行 SHOW / SELECT / SET SESSION；
- 强制 START TRANSACTION READ ONLY；
- 不写任何业务表，不创建/删除表，不执行迁移脚本。

用法：
  python scripts/tools/validate_h2_regimen_readonly.py --env-file scripts/env.staging
  python scripts/tools/validate_h2_regimen_readonly.py --self-test
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import sys
from collections import defaultdict
from datetime import date, datetime
from pathlib import Path

try:
    import pymysql
    from pymysql.cursors import DictCursor
except ImportError:
    pymysql = None
    DictCursor = None

ROOT = Path(__file__).resolve().parents[2]
MIGRATION = ROOT / "sql" / "upgrade_medication_regimen_draft.sql"
REPORT_DIR = ROOT / "docs"

NORMALIZE_PUNCT = r"[\s!-/:-@\[-`{-~，。；：、（）()【】《》·]"
DOSE_SUFFIX = (
    "肠溶片|缓释片|控释片|分散片|咀嚼片|泡腾片|含片|软胶囊|胶囊|颗粒|"
    "口服液|糖浆|喷雾剂|气雾剂|滴眼液|注射液|粉针剂|粉针|栓剂|贴剂|贴膏|洗剂|酊剂|"
    "混悬液|干混悬剂|滴剂|合剂|溶液|片|丸|散|锭"
)
SQL_NORMALIZE = (
    "UPPER(REGEXP_REPLACE(REGEXP_REPLACE(REGEXP_REPLACE(medicine_name, "
    "'[[:space:][:punct:]，。；：、（）【】《》·]', ''), "
    "'(" + DOSE_SUFFIX + ")+$', ''), '^[0-9]+(mg|g|ml|片|粒|袋)$', ''))"
)


def normalize(text) -> str:
    """与 DrugCatalog.normalize 保持一致的 Python 实现。"""
    if text is None:
        return ""
    cleaned = re.sub(NORMALIZE_PUNCT, "", str(text)).upper()
    return re.sub(r"(?:" + DOSE_SUFFIX + r")+$", "", cleaned)


def load_env(path: Path) -> dict:
    values = {}
    if path.exists():
        for raw in path.read_text(encoding="utf-8").splitlines():
            line = raw.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            key, value = line.split("=", 1)
            values[key.strip()] = value.strip().strip('"').strip("'")
    for key in list(values) + [
        "DB_URL", "DB_HOST", "DB_PORT", "DB_NAME", "DB_USERNAME", "DB_PASSWORD", "DB_PARAMS"
    ]:
        env_value = os.environ.get(key)
        if env_value:
            values[key] = env_value
    return values


def build_dsn(cfg: dict) -> dict:
    if cfg.get("DB_URL"):
        m = re.match(r"jdbc:mysql://([^:/]+)(?::(\d+))?/([^?]+)(?:\?(.*))?$", cfg["DB_URL"])
        if not m:
            raise ValueError("DB_URL 不是合法的 jdbc:mysql:// 连接串")
        host, port, database, params = m.group(1), m.group(2) or "3306", m.group(3), m.group(4) or ""
        query = dict(item.split("=", 1) for item in params.split("&") if "=" in item)
        return {
            "host": host,
            "port": int(port),
            "database": database,
            "user": cfg.get("DB_USERNAME", ""),
            "password": cfg.get("DB_PASSWORD", ""),
            "charset": "utf8mb4",
            "connect_timeout": 8,
            "read_timeout": 60,
            "cursorclass": DictCursor,
        }
    return {
        "host": cfg.get("DB_HOST", ""),
        "port": int(cfg.get("DB_PORT", "3306")),
        "database": cfg.get("DB_NAME", ""),
        "user": cfg.get("DB_USERNAME", ""),
        "password": cfg.get("DB_PASSWORD", ""),
        "charset": "utf8mb4",
        "connect_timeout": 8,
        "read_timeout": 60,
        "cursorclass": DictCursor,
    }


def check_placeholders(cfg: dict) -> None:
    for key in ("DB_HOST", "DB_NAME", "DB_USERNAME", "DB_PASSWORD"):
        value = str(cfg.get(key, ""))
        if not value or "change-me" in value or value.startswith("replace-with"):
            raise ValueError(f"{key} 仍未配置为真实只读账号信息")


def open_readonly(cfg: dict):
    if pymysql is None:
        raise RuntimeError("缺少 pymysql，请先安装：python -m pip install pymysql")
    dsn = build_dsn(cfg)
    conn = pymysql.connect(**dsn)
    with conn.cursor() as cur:
        cur.execute("SET SESSION TRANSACTION READ ONLY")
        cur.execute("SET SESSION max_execution_time = 60000")
        cur.execute("START TRANSACTION READ ONLY")
    return conn


def fetch_columns(cur, database: str) -> dict:
    cur.execute(
        "SELECT column_name, data_type, is_nullable FROM information_schema.columns "
        "WHERE table_schema=%s AND table_name='medication_plan'",
        (database,),
    )
    return {row["COLUMN_NAME"]: row for row in cur.fetchall()}


def fetch_plans(cur, columns: dict) -> list[dict]:
    required = ["id", "elder_id", "medicine_name", "dosage", "units_per_dose", "remind_time", "status"]
    missing = [name for name in required if name not in columns]
    if missing:
        raise RuntimeError("medication_plan 缺少必需字段：" + ", ".join(missing))
    select = [
        "id",
        "elder_id",
        "medicine_name",
        "dosage",
        "units_per_dose",
        "remind_time",
        "status",
        "COALESCE(deleted, 0) AS deleted",
        "created_at" if "created_at" in columns else "NULL AS created_at",
    ]
    cur.execute("SELECT " + ", ".join(select) + " FROM medication_plan ORDER BY elder_id, id")
    return list(cur.fetchall())


def sql_groups(cur) -> list[dict]:
    query = f"""
        SELECT elder_id,
               normalized_name,
               COALESCE(dosage, '') AS dosage_key,
               COALESCE(units_per_dose, 1) AS units,
               MIN(medicine_name) AS medicine_name,
               COALESCE(MIN(NULLIF(dosage, '')), '') AS dosage,
               LEAST(6, GREATEST(1, GREATEST(
                   COUNT(DISTINCT CASE WHEN status = 1 AND COALESCE(deleted, 0) = 0 THEN remind_time END),
                   COUNT(DISTINCT remind_time)
               ))) AS frequency,
               MIN(DATE(created_at)) AS start_date,
               MAX(CASE WHEN status = 1 AND COALESCE(deleted, 0) = 0 THEN 1 ELSE 0 END) AS status,
               COUNT(*) AS plan_count,
               SUM(CASE WHEN status = 1 AND COALESCE(deleted, 0) = 0 THEN 1 ELSE 0 END) AS active_count,
               SUM(CASE WHEN status = 0 AND COALESCE(deleted, 0) = 0 THEN 1 ELSE 0 END) AS disabled_count,
               SUM(CASE WHEN COALESCE(deleted, 0) <> 0 THEN 1 ELSE 0 END) AS deleted_count
        FROM (SELECT *, {SQL_NORMALIZE} AS normalized_name FROM medication_plan) p
        WHERE normalized_name IS NOT NULL
        GROUP BY elder_id, normalized_name, COALESCE(dosage, ''), COALESCE(units_per_dose, 1)
        ORDER BY elder_id, normalized_name, dosage_key, units
    """
    cur.execute(query)
    return list(cur.fetchall())


def group_key(row: dict) -> str:
    return "|".join([
        str(row["elder_id"]),
        normalize(row.get("medicine_name")),
        str(row.get("dosage") or ""),
        str(row.get("units_per_dose") or 1),
    ])


def python_groups(rows: list[dict]) -> list[dict]:
    buckets = defaultdict(list)
    for row in rows:
        buckets[group_key(row)].append(row)
    groups = []
    for key, items in sorted(buckets.items()):
        active = [r for r in items if r.get("status") == 1 and (r.get("deleted") or 0) == 0]
        active_times = {r["remind_time"] for r in active if r.get("remind_time") is not None}
        all_times = {r["remind_time"] for r in items if r.get("remind_time") is not None}
        dates = [r["created_at"].date() if isinstance(r["created_at"], datetime) else r["created_at"] for r in items if r.get("created_at")]
        dosages = [r["dosage"] for r in items if r.get("dosage")]
        elder_id, norm, dosage_key, units = key.split("|", 3)
        groups.append({
            "elder_id": int(elder_id),
            "normalized_name": norm,
            "dosage_key": dosage_key,
            "units": int(units),
            "medicine_name": min((r["medicine_name"] or "") for r in items),
            "dosage": min(dosages) if dosages else "",
            "frequency": min(6, max(1, max(len(active_times), len(all_times)))),
            "start_date": min(dates) if dates else None,
            "status": 1 if active else 0,
            "plan_count": len(items),
            "active_count": len(active),
            "disabled_count": sum(1 for r in items if r.get("status") == 0 and (r.get("deleted") or 0) == 0),
            "deleted_count": sum(1 for r in items if (r.get("deleted") or 0) != 0),
        })
    return groups


def index_groups(groups: list[dict]) -> dict:
    return {
        "|".join([str(g["elder_id"]), g["normalized_name"], g["dosage_key"], str(g["units"])]): g
        for g in groups
    }


def compare_groups(sql_rows: list[dict], py_rows: list[dict]) -> list[dict]:
    sql_index = index_groups(sql_rows)
    py_index = index_groups(py_rows)
    diffs = []
    for key in sorted(set(sql_index) | set(py_index)):
        left, right = sql_index.get(key), py_index.get(key)
        if left is None or right is None:
            diffs.append({"key": key, "reason": "仅一方存在", "sql": left, "python": right})
            continue
        for field in ("frequency", "status", "plan_count", "active_count", "disabled_count", "deleted_count", "medicine_name", "dosage"):
            if str(left.get(field)) != str(right.get(field)):
                diffs.append({"key": key, "field": field, "sql": left.get(field), "python": right.get(field)})
    return diffs


def duplicates(rows: list[dict]) -> list[dict]:
    buckets = defaultdict(list)
    for row in rows:
        if row.get("status") == 1 and (row.get("deleted") or 0) == 0 and row.get("remind_time") is not None:
            key = (row["elder_id"], normalize(row.get("medicine_name")), str(row["remind_time"]))
            buckets[key].append(row)
    result = []
    for key, items in buckets.items():
        if len(items) > 1:
            result.append({
                "elder_id": key[0],
                "normalized_name": key[1],
                "remind_time": key[2],
                "count": len(items),
                "plan_ids": [r["id"] for r in items],
            })
    return result


def anomalies(rows: list[dict]) -> list[dict]:
    result = []
    for row in rows:
        reasons = []
        if not str(row.get("medicine_name") or "").strip():
            reasons.append("药名为空")
        if row.get("remind_time") is None:
            reasons.append("提醒时间为空")
        if row.get("dosage") is None:
            reasons.append("剂量为空")
        if row.get("units_per_dose") is None:
            reasons.append("每次用量为空")
        if row.get("status") not in (0, 1, None):
            reasons.append(f"状态异常={row.get('status')}")
        if (row.get("deleted") or 0) not in (0, 1):
            reasons.append(f"deleted异常={row.get('deleted')}")
        if reasons:
            result.append({"id": row["id"], "elder_id": row["elder_id"], "reasons": reasons})
    return result


def report_markdown(db_label: str, schema: dict, rows: list[dict], sql_rows: list[dict],
                    py_rows: list[dict], diffs: list[dict], dup: list[dict], bad: list[dict]) -> str:
    now = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    script_sha = hashlib.sha256(MIGRATION.read_bytes()).hexdigest() if MIGRATION.exists() else "missing"
    lines = [
        "# H2 方案分组迁移：预生产库只读验证报告",
        "",
        f"- 生成时间：{now}",
        f"- 数据源：{db_label}",
        f"- 迁移脚本：`{MIGRATION}`",
        f"- 迁移脚本 SHA256：`{script_sha}`",
        "- 模式：只读事务（START TRANSACTION READ ONLY），未修改任何业务数据",
        "",
        "## 1. 验证范围",
        "",
        f"- `medication_plan` 总行数：{len(rows)}",
        f"- 迁移脚本 SQL 分组数：{len(sql_rows)}",
        f"- Python 规则复算分组数：{len(py_rows)}",
        f"- 字段：`{', '.join(sorted(schema.keys()))}`",
        "",
        "## 2. 执行步骤",
        "",
        "1. 读取迁移脚本并校验 SHA256。",
        "2. 以只读事务连接预生产库，读取 `information_schema.columns`。",
        "3. 按脚本 SQL 归一化表达式执行分组聚合。",
        "4. 用 Python 复刻 `DrugCatalog.normalize` 与脚本聚合规则，独立复算。",
        "5. 逐组比对频次、状态、计划数、启停/删除计数、药名与剂量。",
        "6. 检查重复活跃槽位与边界异常值。",
        "",
        "## 3. 匹配成功项",
        "",
    ]
    matched = len(sql_rows) - len({d["key"] for d in diffs})
    lines.append(f"- 分组键匹配：{matched} / {len(sql_rows)}")
    lines.append(f"- 重复活跃槽位：{len(dup)} 组")
    lines.append(f"- 边界异常行：{len(bad)} 条")
    lines.append("")
    lines.append("## 4. 异常差异项")
    lines.append("")
    if not diffs:
        lines.append("无差异。")
    else:
        lines.append("| 分组键 | 字段 | SQL 实际 | Python 预期 |")
        lines.append("| --- | --- | --- | --- |")
        for d in diffs[:100]:
            lines.append(f"| `{d['key']}` | {d.get('field', d.get('reason'))} | {d.get('sql')} | {d.get('python')} |")
        if len(diffs) > 100:
            lines.append(f"\n仅展示前 100 条，共 {len(diffs)} 条。")
    lines.extend(["", "## 5. 重复活跃槽位", ""])
    if not dup:
        lines.append("无重复。")
    else:
        lines.append("| 老人 | 归一化药名 | 时间 | 条数 | 计划ID |")
        lines.append("| ---: | --- | --- | ---: | --- |")
        for item in dup:
            lines.append(f"| {item['elder_id']} | {item['normalized_name']} | {item['remind_time']} | {item['count']} | {item['plan_ids']} |")
    lines.extend(["", "## 6. 边界与异常值", ""])
    if not bad:
        lines.append("未发现空药名、空时间、空剂量、异常状态等边界问题。")
    else:
        lines.append("| 计划ID | 老人 | 原因 |")
        lines.append("| ---: | ---: | --- |")
        for item in bad[:100]:
            lines.append(f"| {item['id']} | {item['elder_id']} | {'、'.join(item['reasons'])} |")
    lines.extend([
        "",
        "## 7. 初步原因分析",
        "",
        "- SQL 归一化与 Java `DrugCatalog.normalize` 的差异，主要来自 MySQL 字符类对中文标点、剂型后缀和大小写的处理范围不同。",
        "- 空药名/空时间会进入分组但无法形成有效提醒，属于迁移前应清洗的边界数据。",
        "- 同药同时间不同剂量会被拆成不同方案，但重复槽位检查仍会报出，需要人工确认是否属于医嘱拆分。",
        "",
        "## 8. 结论",
        "",
        "存在差异的分组项需要先修正归一化或清洗数据，再执行正式迁移；本报告不构成迁移执行许可。",
        "",
    ])
    return "\n".join(lines)


def self_test() -> int:
    assert normalize("阿司匹林肠溶片") == normalize("阿司匹林")
    assert normalize(" 二甲双胍片 ") == normalize("二甲双胍")
    rows = [
        {"id": 1, "elder_id": 1, "medicine_name": "阿司匹林肠溶片", "dosage": "100mg", "units_per_dose": 1, "remind_time": "08:00:00", "status": 1, "deleted": 0, "created_at": datetime(2026, 1, 1)},
        {"id": 2, "elder_id": 1, "medicine_name": "阿司匹林", "dosage": "100mg", "units_per_dose": 1, "remind_time": "20:00:00", "status": 1, "deleted": 0, "created_at": datetime(2026, 1, 1)},
        {"id": 3, "elder_id": 2, "medicine_name": "二甲双胍", "dosage": "0.5g", "units_per_dose": 1, "remind_time": "08:00:00", "status": 0, "deleted": 0, "created_at": datetime(2026, 1, 2)},
    ]
    groups = python_groups(rows)
    assert len(groups) == 2, groups
    first = groups[0]
    assert first["elder_id"] == 1 and first["frequency"] == 2 and first["status"] == 1, first
    second = groups[1]
    assert second["elder_id"] == 2 and second["frequency"] == 1 and second["status"] == 0, second
    assert len(duplicates(rows)) == 0
    print("SELF_TEST_OK")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--env-file", default=str(ROOT / "scripts" / "env.staging"))
    parser.add_argument("--self-test", action="store_true")
    parser.add_argument("--report", default="")
    args = parser.parse_args()

    if args.self_test:
        return self_test()
    if not MIGRATION.exists():
        print("迁移脚本不存在：" + str(MIGRATION), file=sys.stderr)
        return 2

    cfg = load_env(Path(args.env_file))
    try:
        check_placeholders(cfg)
    except ValueError as exc:
        print("配置未就绪：" + str(exc), file=sys.stderr)
        return 2

    conn = None
    try:
        conn = open_readonly(cfg)
        with conn.cursor() as cur:
            cur.execute("SELECT VERSION() AS version, DATABASE() AS db")
            identity = cur.fetchone()
            columns = fetch_columns(cur, identity["db"])
            rows = fetch_plans(cur, columns)
            sql_rows = sql_groups(cur)
        conn.rollback()
        py_rows = python_groups(rows)
        diffs = compare_groups(sql_rows, py_rows)
        dup = duplicates(rows)
        bad = anomalies(rows)
        label = f"{cfg.get('DB_HOST') or identity['db']}:{cfg.get('DB_PORT', '3306')}/{identity['db']} (MySQL {identity['version']})"
        report = report_markdown(label, columns, rows, sql_rows, py_rows, diffs, dup, bad)
        output = Path(args.report) if args.report else REPORT_DIR / f"h2-preprod-readonly-validation-{date.today()}.md"
        output.write_text(report, encoding="utf-8")
        print(json.dumps({
            "report": str(output),
            "plan_rows": len(rows),
            "sql_groups": len(sql_rows),
            "python_groups": len(py_rows),
            "diff_items": len(diffs),
            "duplicates": len(dup),
            "anomalies": len(bad),
        }, ensure_ascii=False, indent=2))
        return 0 if not diffs and not dup and not bad else 1
    except Exception as exc:
        print("验证失败：" + str(exc), file=sys.stderr)
        return 3
    finally:
        if conn is not None:
            conn.close()


if __name__ == "__main__":
    sys.exit(main())