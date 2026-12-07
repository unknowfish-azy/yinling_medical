# Phase 2 同步优化方案（对齐 Muse「银铃药守优化空间」）

> 输入：Muse 空间 `https://muse.ai/s/yin-ling-yao-shou-you-hua-aac2f096-xln6xwv3gxoxthxl/cAPUZ3eNBNiYM4XXrfdmhlSVkCSsf8FbJXzmrVVd8JM`
> 关联：`PHASE_2_IMPLEMENTATION_PLAN.md`、`audit/*.md`、`P0_SECURITY_REMEDIATION_REPORT.md`
> 状态：建议稿，未实施；工作区未冻结

## 0. 可读性说明（重要）

Muse 正文位于跨域 iframe（`xln6xwv3gxoxthxl.cf.metaaiusercontent.com`），顶层导航会被其脚本重定向回分享页，父页 `contentDocument` 为 null，页面无正文导出入口。**本轮只能读取预览层统计**：

| 项 | 数值 |
| --- | --- |
| 条目总数 | 25 |
| P0 安全 | 4 |
| P1 可靠性 | 8 |
| 知识库补充 | 6 |
| P2 工程与治理 | 7 |
| 代码规模 | 628 Java 源文件 / 152 测试文件 / 40 Flyway 迁移 |
| 核心工具 | 25（17 只读 + 8 写入） |

因此本方案的**分类框架与优先级以 Muse 预览为准**，**具体条目内容以本地已证实缺口映射**（下表标注「推断」处需正文校准）。若需逐条对齐，请粘贴 Muse 正文或导出文本。

## 1. 已核实的现状基线

| 事实 | 证据 |
| --- | --- |
| HEAD `c35f1c2`（P1-6），Phase 1 六个提交已落地 | `git log` |
| 后端 `mvn -B test` 964 通过 / 0 失败 / 2 跳过 | `audit/quality-baseline.md` S1 |
| 前端 38 文件 / 470 用例通过（P1 收口口径） | P1-6 门禁 |
| **工作区脏**：38+ 未提交修改 + 多个未跟踪文件 | `git status` |
| 未提交存量含：P0 安全整改代码（`AuthInterceptor`/`EmergencyController`/`McpServerService`/`GlobalExceptionHandler` 等）、`docs/v2/audit/` 全部、两份 PHASE 计划、`V41__emergency_delivery_status.sql` | `git status --short` |
| Flyway 修正已做未提交：`V40__community_notify_dedupe` 保留，`V41__emergency_delivery_status` 未跟踪 | 迁移目录 |
| 部署脚本期望版本仍为 **40**，与 V41 不一致 | `.deploy/server/r1_deploy.sh:33` |
| 授权模型「只判不放」：`grant/revoke/activeGrants` 无生产调用方 | `audit/multi-population-domain.md` C-05 |
| Controller 参数校验曾 0 覆盖（79 处 `Map`），P0 整改已改未提交 | `P0_SECURITY_REMEDIATION_REPORT.md` B-R1 |
| 无 HTTP 层权限集成测试；迁移测试依赖 Docker（本机跳过） | `audit/quality-baseline.md` S6/S7 |
| 工具/安全 100 项缺失，CI `--allow-missing-tool-suite` 不阻断 | `audit/quality-baseline.md` S4 |

**结论**：当前不具备「直接开始 Phase 2 改造」的条件——存量未提交改动与 Phase 2 改造会混提交，无法独立回滚。

## 2. Muse 25 项 → 本地映射（推断需校准）

### 2.1 P0 安全（4 项）

| 推断条目 | 本地已证实缺口 | 现有交付物 | 状态 |
| --- | --- | --- | --- |
| Controller 参数校验缺失 | 79 处 `@RequestBody Map`，`@Valid` 曾 0 命中 | P0 报告 B-R1（已改未提交） | 待提交 |
| SOS 免登录链路（设备身份/归属/限流） | 无设备 SN/签名；匿名不校验归属；无限流 | B-R2、G-R1、G-R2（已改未提交） | 待提交 |
| MCP/EDA 旁路越权写 | MCP 仅 `confirm=true`；EDA 只读成员可确认写 | D-R1~D-R3（已改未提交） | 待提交 |
| 工具安全测试集缺失且 CI 不阻断 | `tool-security-100.jsonl` 缺失，manifest `status=missing` | I-R1（报告标已闭环，需核实实物） | **待核实** |

> 若 Muse 第 4 项为「多人群主体模型」而非测试集，则该 4 项对应 C-01/C-04/C-05/C-06/C-10 架构性缺口，已在 Phase 2 计划 P2-1/P2-2 覆盖。

### 2.2 P1 可靠性（8 项，推断）

| # | 推断条目 | 本地证据 | Phase 2 对应 |
| --- | --- | --- | --- |
| 1 | 多表写无事务边界 | `EmergencyController.sos` 四步独立提交；`DoseTaskService.markManual` | P2-3 / P2-0 |
| 2 | 幂等与补偿不足 | 仅 3 处写接口有幂等；EDA 重试可重复写 | P2-3 |
| 3 | 授权只判不放 | `grant/revoke/activeGrants` 无调用方 | P2-2 / P2-3 |
| 4 | 迁移回滚缺失 | 36/40 迁移无回滚脚本 | P2-0 / P2-6 |
| 5 | 部署期望版本不一致 | `EXPECTED_FLYWAY=40` vs V41 | P2-0 |
| 6 | 生产配置不入库 | `application-prod.yml` 被 ignore | P2-6 |
| 7 | 无 HTTP 权限集成测试 | 全库无 `@SpringBootTest`/`MockMvc` | P2-5 |
| 8 | 迁移测试依赖 Docker | `FlywayMigrationTest` 静默跳过 | P2-0 / P2-5 |

### 2.3 知识库补充（6 项，推断）

| # | 推断条目 | 本地证据 |
| --- | --- | --- |
| 1 | 300 题仅做路由护栏，无语义评测 | `AgentDatasetRouteRegressionTest` 不调模型 |
| 2 | 检索/RAG 评测未接入 CI | `retrieval-golden-set.json` 60 条，无对应 CI job |
| 3 | 幻觉/事实一致性集未门禁化 | `HallucinationSetTest`(14)、`FactConsistencyBenchmarkTest`(24) 无阈值门禁 |
| 4 | 工具契约文档不完整 | `AgentToolCatalog` 变更未提交；无契约快照 |
| 5 | 知识图谱/知识内容缺口 | `kg` 包 5 类，覆盖率未知 |
| 6 | 不确定性表达/免责声明口径 | 已实现于主链路，未见统一规范 |

### 2.4 P2 工程与治理（7 项，推断）

| # | 推断条目 | 本地证据 |
| --- | --- | --- |
| 1 | 无覆盖率门禁 | `pom.xml` 无 jacoco；前端无 coverage 脚本 |
| 2 | 无 E2E | 无 `*.spec.js`；playwright 仅用于脚本 |
| 3 | Redis/链路追踪配而不用 | `shared-state=memory`、`TRACING_ENABLED=false` |
| 4 | 依赖治理缺失 | 无 `dependency:analyze` |
| 5 | 证据文件无持久化 | OBS 未接入，照片/语音落本地盘 |
| 6 | CI 工具集可缺失仍通过 | `--allow-missing-tool-suite` |
| 7 | 文档与实物不一致 | 300 题路径错误（P1-6 已修）等 |

## 3. 同步优化设计：三阶段

### 阶段 A：存量冻结（必须先做，独立于 Phase 2）

| 步骤 | 动作 | 交付 |
| --- | --- | --- |
| A1 | 全量盘点未提交改动，按主题分组（P0 安全 / IoT与急救 / 文档 / 迁移） | 分组清单 |
| A2 | P0 安全整改独立提交（含 `docs/v2/P0_SECURITY_REMEDIATION_REPORT.md`） | 1 个提交 |
| A3 | 审计文档与两份 PHASE 计划独立提交 | 1 个提交 |
| A4 | `V41` 迁移 + 部署期望版本修正独立提交 | 1 个提交 |
| A5 | 复测基线：后端 964、前端 470 | 门禁记录 |

> 未冻结前不得开始 P2-1 及之后任何改造。

### 阶段 B：Phase 2 改造（沿用已批准计划）

顺序：P2-0 迁移卫生 → P2-1 统一主体与模式/同意表 → P2-2 关系与授权 grant 表 → P2-3 授权收口与接口校验 → P2-4 API 文档与契约 → P2-5 集成测试与压测 → P2-6 配置/依赖/部署适配。

与 Muse 的对齐补充：

- **P0 4 项**：A2 提交后应逐项「实物核对」（尤其 I-R1 测试集是否真的补齐），避免报告标闭环而文件仍缺失。
- **P1 8 项**：全部落入 P2-0/P2-3/P2-5/P2-6，无需新增批次。
- **知识库 6 项**：**不在已批准 Phase 2 范围内**，建议单独立项「知识库与评测补全」，或作为 Phase 2 的 P2-7 追加（需批准）。
- **P2 7 项**：覆盖率/E2E/OBS 属工程加固，建议与 P2-6 合并或独立立项，避免与主体改造混提交。

### 阶段 C：门禁收口

沿用 `PHASE_2_IMPLEMENTATION_PLAN.md` 第 3 节 7 条门禁，另加：

8. Muse 25 项逐条有「已闭环 / 已排期 / 明确不做」结论，无静默遗漏。
9. 存量未提交清零，Phase 2 每个任务独立提交、未 push、未部署生产。

## 4. 关键设计建议

1. **迁移版本治理优先于一切改造**：V41 修正 + `EXPECTED_FLYWAY` 同步 + `FlywayMigrationTest` 去 Docker 化（H2 或提供 Docker 的 CI job），否则每次发布 preflight 都可能误报。
2. **授权收口用「兼容层」而非重写**：保留 `elder_id` 直判路径，新增 `subject_id` 解析；`AuthorizationService` 内部先解析 subject 再判定，旧接口行为不变，用契约测试锁住。
3. **主体双写要可补偿**：elder→subject 映射写入失败不得阻断旧链路；提供对账脚本与审计，双写不一致以 subject 解析为准。
4. **测试门禁先补 HTTP 层**：四角色 × 关键端点的 MockMvc 权限矩阵，比继续加 Mockito 单测收益更高；工具安全 100 项补传后立即移除 `--allow-missing`。
5. **知识库与评测单独立项**：300 题语义评测、检索评测、幻觉门禁属于「能力证明」，与「架构改造」混在一起会导致两边都收不了口。
6. **不做的事**：不合并 Agent/数字孪生/3D/知识图谱改造进 Phase 2；不追根治架构性 P0（C-01~C-10 只按已确认口径做过渡控制）；不直接操作生产库。

## 5. 阶段 A 执行记录（2026-12-07）

存量冻结已按主题分 4 个提交完成，工作区仅剩 1 个并行进程产物未处理。

| 提交 | 主题 | 内容 |
| --- | --- | --- |
| `381060d` | docs(v2) | Phase 0 审计 9 份、PHASE 1/2 计划、Muse 同步方案、评测报告 |
| `6ab9456` | test(agent) | `tool-security-100.jsonl`（100 条，校验 PASS）+ manifest + CI 门禁收紧 |
| `b66e9e4` | feat(p0) | 79 处 `Map` 请求体强类型化、SOS 设备身份/归属/限流、MCP/EDA 写权限、用药计划校验 |
| `8149f0b` | chore(db) | 重复 V40 修正为 `V41__emergency_delivery_status.sql` |

验证（提交前在相同内容上执行）：

- 后端 `mvn -B test`：**990 通过 / 0 失败 / 2 跳过**，BUILD SUCCESS（基线 964 → 990）。
- 前端 `npx vitest run`：**40 文件 / 470 用例全通过**；`npm run build` 成功，构建产物已清理。
- `validate_dataset.py --check-manifest`：PASS（I-R1 实物核实）。

遗留与风险：

1. `.deploy/server/r1_deploy.sh` 仍 `EXPECTED_FLYWAY=40`，`.deploy/` 被 `.gitignore` 排除，无法随提交修正；V41 上线后部署 preflight 会误判，需授权单独处理（强制添加该单文件，或改为入库的部署脚本）。
2. 并行进程在 15:17 新写 `docs/v2/PHASE_2_BACKLOG_REGISTER.md`（未提交），非本阶段授权范围，待确认后再处理。
3. 未 push、未部署生产。

## 6. 待确认项

| # | 待确认 | 影响 |
| --- | --- | --- |
| 1 | Muse 正文（尤其 P0 4 项、知识库 6 项） | 决定映射是否需重排、是否新增 P2-7 |
| 2 | 阶段 A 是否授权执行（提交存量） | 未授权则 Phase 2 无法启动 |
| 3 | 知识库 6 项与 P2 工程 7 项是否纳入本次范围 | 影响批次与门禁 |
