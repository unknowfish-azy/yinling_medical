# RAG 知识问答系统上线验收报告

> 本模板由 `scripts/rag/render_acceptance_report.py` 自动填充：端到端指标来自 `rag_e2e_latest.json`，
> 门禁数据来自 `format_gate_latest.json`。所有双花括号占位符必须被替换，缺失字段会直接报错，避免报告带空值交付。

## 1. 文档信息

| 项目 | 内容 |
| --- | --- |
| 报告名称 | RAG 知识问答系统上线验收报告 |
| 被测版本 | {{version}} |
| 验收环境 | {{env_name}} |
| 服务地址 | {{base_url}}{{endpoint}} |
| 知识库条目 | {{knowledge_entries}} 条（{{knowledge_md}}） |
| 执行人 | {{operator}} |
| 报告生成时间 | {{generated_at}} |

## 2. 测试环境说明

| 维度 | 说明 |
| --- | --- |
| 应用 | Spring Boot 3 / Java 17，RAG 链路：查询预处理 → 向量检索 → 重排序 → 大模型生成 → 溯源标注 |
| 外部依赖 | 嵌入模型与对话模型由环境变量注入；未配置时链路自动降级为关键词召回 |
| 数据 | 知识库为 Markdown 条目，向量落 `knowledge_chunk_vector`，切片与条目一一对应 |
| 压测方式 | 脚本按 {{concurrency}} 并发发起真实 HTTP 请求，单请求超时 {{timeout}} 秒 |
| 指标口径 | 幻觉率 = 1 − 有依据答复占比；匹配度 = 答案与引用原文的二元组覆盖率；延迟为客户端实测 |

## 3. 测试用例覆盖情况

端到端共执行 {{e2e_total}} 条用例（错误 {{e2e_errors}} 条，耗时 {{e2e_duration}}），覆盖常规、边界、模糊、诱导与域外拒答五类场景：

{{scenario_table}}

单元与集成层另有 59 条 RAG 用例（解析入库 13、召回 4、生成 7、边界 19、性能 4、接口 5、链路基础 7），
执行命令 `mvn -B test -Dtest="Rag*Test,KnowledgeVectorStoreTest,KnowledgeRagControllerTest"`，最近一次全部通过。

## 4. 端到端指标汇总

{{metrics_table}}

### 4.1 验收判定

{{criteria_table}}

## 5. 格式门禁校验效果统计

对入库目录执行 `format_gate.py`，结果如下：

{{gate_summary_table}}

拦截原因分布：

{{gate_reason_table}}

> 门禁策略：扩展名白名单、空文件与大小上限、PDF `%PDF-`/`%%EOF`/加密标记、DOCX ZIP 完整性与必需部件、
> 编码与乱码比例、二级标题规范、敏感内容正则初筛（默认告警，可配置为拦截）。

## 6. 边界场景测试结果

{{boundary_table}}

## 7. 已知问题与风险评估

| 编号 | 风险 | 等级 | 现状 | 处置建议 |
| --- | --- | --- | --- | --- |
| R-01 | PDF/Word 无原生解析，未转换会以乱码条目入库 | 高 | 本次门禁拦截 {{gate_rejected}} 个文件；告警 {{gate_warnings}} 条 | 门禁前置 + PDF/DOCX 先经文本抽取/OCR 再入库 |
| R-02 | 真实模型幻觉率、匹配度受模型版本影响 | 高 | 本次实测幻觉率 {{hallucination_rate}} | 固定模型版本，预发布回归后才允许放量 |
| R-03 | 同名条目按标题覆盖，可能静默丢失修订 | 中 | 未在本次验收覆盖 | 入库前比对 content_hash，冲突告警 |
| R-04 | 相似度阈值与上下文预算为硬编码常量 | 中 | 当前 0.25 / 2400 字 / 400 字 | 抽为 `care.rag.*` 配置并纳入变更评审 |
| R-05 | 指标为进程内聚合，重启清零 | 低 | 本次以脚本报告为准 | 接入 Prometheus 做长期趋势与告警 |

未通过用例明细：

{{failures_table}}

## 8. 上线可行性结论与建议

**验收结论：{{verdict}}**

{{verdict_reason}}

上线前必须完成：

1. 在预发布环境用真实嵌入与对话模型重跑本报告同款脚本，幻觉率 ≤5%、匹配度 ≥95%；
2. 入库目录接入格式门禁，被拦截文件清零或完成转换后重新入库；
3. 确认 `GET /api/admin/knowledge/rag/stats` 中 `vectorReady=true`、`embeddingModel` 与配置一致；
4. 保留本报告与两份 JSON 原始数据作为评审附件，归档至版本发布记录。

## 9. 复现命令

```bash
# 端到端指标
python scripts/rag/rag_e2e_test.py --base-url {{base_url}} --token "$RAG_TOKEN" \
  --cases scripts/rag/cases/rag_e2e_cases.jsonl --out-dir scripts/rag/reports

# 入库格式门禁
python scripts/rag/format_gate.py --input <入库目录> \
  --config scripts/rag/format_gate_config.json

# 生成本报告
python scripts/rag/render_acceptance_report.py \
  --e2e scripts/rag/reports/rag_e2e_latest.json \
  --gate scripts/rag/reports/format_gate_latest.json \
  --env "{{env_name}}" --version "{{version}}" --operator "{{operator}}"
```

## 10. 评审签署

| 角色 | 姓名 | 意见 | 日期 |
| --- | --- | --- | --- |
| 开发负责人 |  |  |  |
| 测试负责人 |  |  |  |
| 产品/业务 |  |  |  |
| 运维负责人 |  |  |  |