# 统一事件 Schema v1.0（仓库内说明）

- 规范正文：`E:\ICT\docs\统一事件Schema_V1.0.md`
- 机器可读 Schema：`event-schema-v1.json`
- 五类事件示例：`examples/`（`verification_transitions.json` 是状态迁移夹具，供 `validate_evidence_semantics.py` 使用，不是事件示例）
- 校验脚本：`scripts/event-schema/validate_event_schema.py`

```bash
python scripts/event-schema/validate_event_schema.py --root docs/event-schema/v1
```

字段语义、五类事件映射表与落地策略见规范正文。
