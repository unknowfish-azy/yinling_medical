# Agent 结构化输入输出协议 v1.0（仓库内说明）

- 规范正文：`E:\ICT\docs\Agent结构化输入输出协议_V1.0.md`
- 机器可读 Schema：`agent-protocol-v1.json`（顶层 `kind` 区分五类报文，`definitions` 一一对应）
- 示例报文：`examples/`（request / response / stream-events / inter_agent_message / tool_call_request）
- 校验脚本：`scripts/agent-protocol/validate_agent_protocol.py`

```bash
python scripts/agent-protocol/validate_agent_protocol.py --root docs/agent-protocol/v1
```

字段语义、与现有实现的映射与落地策略见规范正文。

## Policy Gateway（任务 9）

- 策略模型：`policy-gateway-v1.json`（九步流程 / 风险分级 / 授权 / 幂等 / 工具策略）
- 越权用例：`examples/policy-cases.json`（12 条，含未授权写入率断言）
- 校验脚本：`scripts/agent-protocol/validate_policy_gateway.py`

```bash
python scripts/agent-protocol/validate_policy_gateway.py --root docs/agent-protocol/v1
```
