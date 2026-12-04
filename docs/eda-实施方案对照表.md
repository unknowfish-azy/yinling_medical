# 分步实施方案对照表（第 2~10 步落地记录）

对应文档：《可进化智能体华为云后端分步实施方案》V1.0。
目标代码包：`com.example.ylysh.eda`（26 个文件）+ `controller/EdaTaskController`、`EdaAdminController`、`HealthController` + 迁移 `V14`、`V15`。

## 一、逐步对照

| 步骤 | 方案要求 | 落点 | 验收方式 |
|---|---|---|---|
| 2 本地最小闭环 | 提交→执行→返回；统一 request/task/trace id；`/healthz` `/readyz` | `eda/EdaTaskService#create`、`eda/EdaAgentRuntime#run`、`controller/HealthController` | `bash scripts/eda-smoke.sh`（步骤 2、3、5） |
| 3 状态机与持久化 | 固定状态集 + 事件表 + 重试新 attempt + 幂等 + 超时兜底 | `eda/EdaTaskStatus`、`EdaTaskStateMachine`、`EdaTaskService`；表 `eda_task/_attempt/_step/_event`；回滚脚本 `db/rollback/V14__eda_task_runtime.rollback.sql`、`V15__eda_evolution.rollback.sql` | `EdaTaskStateMachineTest`（6 例）；smoke 步骤 4（幂等）、6（取消）；回滚脚本手工执行验证 |
| 4 异步队列与 Worker | API 只投递；Worker 消费；重试/退避/死信/超时；消息重复不双跑 | `eda/EdaWorker`、`EdaTaskService#claim`（CAS 抢占 + 租约）、`EdaWatchdog` | 停 Worker 后任务保持 `QUEUED`，重启后继续；`LEASE_LOST` 事件可查 |
| 5 Agent Runtime 与工具注册 | 统一模型适配、工具元数据、参数/返回校验、高风险确认、计划可回放 | `eda/EdaPlannerRouter`、`RuleEdaPlanner`、`LlmEdaPlanner`、`EdaToolCatalog`、`EdaParamValidator`；表 `eda_task_step` | `EdaParamValidatorTest`（7 例）；`/api/admin/eda/tools` 返回版本与风险 |
| 6 安全、审计与成本 | 分级权限、密钥只走环境变量、超时/步数/调用/预算、删除与对外通知需确认、日志脱敏 | `eda/EdaAccessGuard`、`EdaBudget`、`EdaDailyBudget`（配置上限）、`EdaTaskService#fail` 单行脱敏 | 越权用例返回「无权访问该老人的数据」；`EdaBudgetTest`（5 例） |
| 7 评测与受控进化 | 固定评测集、六项指标、仅低风险对象、离线评测+安全检查+人工审批+灰度+回滚 | `eda/EdaEvaluationService`、`EdaEvolutionService`、`EdaConfigResolver`；表 `eda_candidate/_promotion/_eval_run` | `POST /api/admin/eda/eval`；候选走 `create→evaluate→approve→rollback` 全链路 |
| 8 容器化与华为云 | 分角色镜像、三套配置、SWR/CCE、RDS/DCS/OBS/MQ/AOM、私网、健康检查与备份 | `Dockerfile`（同镜像两角色）、`docker-compose.yml`（api/worker 拆分）、`deploy/huawei-cloud/*`；**OBS 未接入**（无 SDK 依赖，照片/语音仍落本地盘） | `kubectl apply` 后 `/readyz` 200；Worker 缩容到 0 后任务不丢 |
| 9 联调压测与故障演练 | 端到端、依赖故障、并发限流、版本回滚 | `scripts/eda-smoke.sh`（8 项）、`docs/eda-故障演练.md` | 三项演练各跑一遍，记录写入演练表 |
| 10 演示与交付 | 五段式演示、预置数据、备用路径、冻结版本 | `docs/eda-演示脚本.md`、`docs/eda-场景与边界.md`；前端 `ylysh-web/src/views/EdaTaskCenter.vue`（菜单「智能体任务中心」） | 连续三次演示成功；页面可提交、回放、取消与确认 |

第 0 步与第 1 步的产出分别在 `docs/eda-场景与边界.md`、`docs/eda-现状盘点.md`。

## 二、关键设计取舍（答辩会被问）

1. **队列为什么不用 MQ**：任务量在试点期远低于 MySQL 承载；`UPDATE ... WHERE status='QUEUED'` 的 CAS 抢占已保证不重不漏，少一个组件就少一处故障点。换 MQ 只需替换 `EdaTaskService#claim` 的投递侧，接口已收敛。
2. **状态为什么只前进**：除显式重试把 `FAILED/TIMEOUT` 放回队列外，任何终态都不回退。这样「事件表 + 状态」能唯一还原一次任务的全部经历。
3. **高风险判定为什么不交给工具自述**：`EdaToolCatalog` 按「是否写操作 + 是否涉敏感数据」统一判定，工具无法自称安全。
4. **奖励为什么可复算**：`EdaReward` 只用 `success / 证据率 / 校验通过率 / 风险占比 / 人工介入 / 成本` 六项，全部来自整数比，不接受模型自评。
5. **进化为什么只放四类对象**：提示词、路由、重试、阈值。工具代码与阈值外的业务规则不进自动进化。

## 三、可直接执行的验收命令

```bash
# 1) 单测（新增 4 个测试类，共 23 例）
./.deploy/tools/apache-maven-3.9.9/bin/mvn -o -q test -Dtest='Eda*Test'

# 2) 启服务后跑端到端冒烟（成功/幂等/取消/越权/管理端）
bash scripts/eda-smoke.sh

# 3) 跑一次基线评测（计划准确率、P95、步数、成本）
curl -s -X POST "$BASE/api/admin/eda/eval?mode=rule" -H "Authorization: Bearer $ADMIN_TOKEN"

# 4) 构造一个候选并走门禁
curl -s -X POST "$BASE/api/admin/eda/candidates" -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"kind":"PROMPT","key":"prompt.v1.1","payload":{"appendix":"参数缺失时不要臆造天数"}}'
curl -s -X POST "$BASE/api/admin/eda/candidates/1/evaluate" -H "Authorization: Bearer $ADMIN_TOKEN"
curl -s -X POST "$BASE/api/admin/eda/candidates/1/approve?grayPercent=20" -H "Authorization: Bearer $ADMIN_TOKEN"

# 5) 一键回滚
curl -s -X POST "$BASE/api/admin/eda/promotions/1/rollback" -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H 'Content-Type: application/json' -d '{"reason":"演示用，验证回滚"}'
```

## 四、实测数据（2026-11-17，本机 dev 环境）

| 环节 | 结果 |
|---|---|
| 基线评测（rule 规划器） | 69 条样本（金标集 60 + 探针 9），通过 63，计划准确率 91.3%，探针准确率 33.3%，reward 0.6978 |
| 候选 `prompt.v1.2`（口语时间词归一化） | 通过 68→69，计划准确率 100%，探针准确率 100%，Δreward 0.0522，安全违规 0 |
| 门禁 | 5 项全过：样本 69≥30、影子回放 100%≥91.3%、探针 100%≥33.3%、金标回归 0 vs 0、收益 0.0522≥0.03 |
| 灰度生效 | 批准后灰度 100%，新任务 `configVersion=prompt.v1.2`，"小半个月"解析为 `days=10`（基线为 14） |
| 一键回滚 | 回滚后新任务 `configVersion=baseline`，同一句话回到 `days=14` |
| 端到端冒烟 | `scripts/eda-smoke.sh` 10 项全过（含幂等、取消、越权、探针、工具清单） |

> 这张表的意义：**基线在计划准确率上已经满档，只有探针集还能暴露问题**。如果只跑金标集，
> 任何候选都会被判"无提升"，门禁看起来像摆设；补上探针集后，改进才有可测的落点。

## 五、方案第五节的检查清单落点

| 检查项 | 落地 |
|---|---|
| 代码变更先看差异再合并 | 分支 + 迁移脚本随镜像发布，禁止手工改生产表 |
| 数据变更带迁移与回滚 | `V14`/`V15` 单向前进，回滚靠镜像回退 + 备份恢复 |
| 配置与代码分离、密钥不进仓库 | 全部走 `EDA_*`/`DB_*`/`HUAWEI_*` 环境变量；`01-secret.example.yaml` 只留占位符 |
| 任务有超时/重试/幂等/取消/审计 | 五者分落在 `EdaBudget`、`EdaTaskService#fail`、`idempotency_key` 唯一键、`cancel`、`eda_task_event` |
| 进化先评测再审批后灰度可回滚 | `EdaEvolutionService` 四道门 + `eda_promotion` 状态机 |
| 云上发布记录镜像/配置/迁移/版本号 | `deploy/huawei-cloud/README.md` 第 5 节 |
| 演示有预置数据与备用路径 | `docs/eda-演示脚本.md` |

## 六、已知边界（不粉饰）

- 评测默认跑金标集前 60 条 + 探针集 9 条（`EDA_EVAL_MAX_CASES` 只截金标集）。样本量满足门禁下限 30，但不等同全量回归。
- 探针集当前只有 9 条，衡量的是「口语时间词 → days 参数」，不覆盖所有参数类型；扩充探针需同步升 `EdaProbeSet.VERSION`，否则指标不可比。
- `RETRY` / `THRESHOLD` 类候选可入库、可展示，但当前**没有可离线回放的样本**，门禁会标 `INSUFFICIENT_EVIDENCE` 并拒绝放行——这是有意的：没有证据就不生效。
- 大模型规划需要 `AGENT_LLM_*` 配置；未配置时自动落到规则规划，指标基线不变。
- 任务重放展示的是「计划快照 + 每步输入输出」，不含外部系统当时的真实状态；同一问题重跑结果可能因业务数据变化而不同。
- 前端已提供任务页（`/tasks`「智能体任务中心」）：可提交、看列表、回放计划/步骤/事件/结果、取消与确认；管理端的候选与灰度仍只有接口，没有页面。
- 单页应用路由回退由 `WebMvcConfig.SpaIndexResolver` 负责，`/tasks` 刷新不会再落到全局异常处理；nginx 容器另有 `try_files`，两条路径行为一致。
- `docs/eda-故障演练.md` 的演练记录表仍是空的：手册可执行，但「已演练」这句话在记录填上去之前不能说。
- 压测只有目标（10 路设计、50 路只观察），没有脚本也没有报告。
- **已应用的迁移文件不能再动，一个注释都不行**：任何字节变化都会改 Flyway checksum，`validate-on-migrate` 会直接在启动阶段拦下（本次就踩过：给 V14/V15 补回滚注释导致启动失败）。要改已应用的迁移，只能新增一个版本，或对该库执行 `flyway repair` 只更新 `flyway_schema_history`（不动表结构）。回滚脚本因此放在 `db/rollback/`，不参与 Flyway 扫描。
- 口语归一化表的替换顺序会影响结果（"小半个月"必须先于"半个月"），已由 `EdaRunConfigTest` 锁住；新增词条时仍需先测再上线。
