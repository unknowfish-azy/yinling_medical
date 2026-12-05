# P0 基线差距矩阵

- 基线版本：P0-BASELINE-2026-12-05
- 核对日期：2026-12-05
- 核对对象：仓库 `HEAD = 7a33cf5`；生产 `47.110.73.0`（最近发布 `20261205-105500`）
- 结论：**P0 未通过**。共核对 35 项，达标 5 项、部分达标 17 项、未达标 12 项、未验证 1 项。
- 阻断项：HTTPS、KMS 生产切换、隐私同意与撤回、OCR 低置信度确认、V32 上线、功能状态矩阵全量对账。

## 一、P0 基线定义

P0 只解决“可信基线”问题，不新增业务功能：

| 域 | 基线要求 | 出口标准 |
| --- | --- | --- |
| P0-00 版本真实性 | 仓库、制品、生产、文档描述一致 | 任一演示能力可追溯到提交、制品 SHA、数据库版本与验收记录 |
| P0-01 功能状态治理 | 每项能力有唯一状态 | 状态矩阵覆盖全部 P0/P1 能力，禁止“文档写了=已完成” |
| P0-02 OCR 药品识别安全 | 字段级置信度、低置信度人工确认、药品标准化 | 真实药盒集逐字段准确率 ≥95%，低置信度 100% 进入确认队列 |
| P0-03 用药事实模型 | 计划、应服、自述、确认、漏服分开 | 状态机测试通过，任一事实可追溯证据与操作人 |
| P0-04 隐私授权 | 录音/照片/位置/健康分别授权，可撤回、可删除 | 授权、撤回、删除均有记录与审计，缺授权时功能不可用 |
| P0-05 生产安全 | HTTPS、密钥托管、最小权限、备份恢复、告警 | 无明文密钥、无 HTTP 公网入口、恢复演练通过 |

状态枚举：`PASS` 达标 / `PARTIAL` 部分达标 / `FAIL` 未达标 / `UNVERIFIED` 未验证。

## 二、差距矩阵

### P0-00 版本真实性与功能状态治理

| ID | 基线要求 | 当前证据 | 状态 | 差距细节 | 影响范围 | 责任 |
| --- | --- | --- | --- | --- | --- | --- |
| RM-01 | 正式 Release Manifest | 初版已建立：`docs/p0-baseline/RELEASE_MANIFEST.md`；仍需脚本自动生成并与 HEAD 构建制品对账 | PARTIAL | 清单存在，但尚未由发布流水线自动生成；HEAD 未构建上线 | 答辩、审计、回滚 | 发布负责人 |
| RM-02 | 功能状态矩阵 | 已建立 `docs/p0-baseline/FEATURE-STATUS.md`，覆盖 25 项能力，状态由 `features.json` 生成 | PARTIAL | 矩阵已可用于 P0 核心能力；仍需与 README/需求全量对账 | 评审、验收 | 技术负责人 |
| RM-03 | 文档版本一致 | [README.md](../../README.md) 写 `V1–V31`，仓库已有 `V32`；生产验收写 `31/31`；README 同时列 Compose 与 K8s，生产为 Compose | PARTIAL | 至少 3 处口径不一致：迁移数、部署拓扑、能力状态 | 评审可信度 | 文档负责人 |
| RM-04 | 每项能力可追溯 | 已有大量执行/验收报告与 SHA256SUMS | PARTIAL | 报告分散，未形成“需求—代码—测试—部署”一表追溯 | 研发管理 | 技术负责人 |

### P0-01 功能状态治理与测试证据

| ID | 基线要求 | 当前证据 | 状态 | 差距细节 | 影响范围 | 责任 |
| --- | --- | --- | --- | --- | --- | --- |
| FG-01 | 统一状态枚举 | `FEATURE-STATUS.md` 使用 `PLANNED/IN_PROGRESS/IMPLEMENTED/UNIT_TESTED/DOCUMENTED/PRODUCTION_VERIFIED/BLOCKED` | PASS | 已统一状态口径，并由 CI `-Check` 防止过期 | 验收结论 | 技术负责人 |
| FG-02 | 发布证据链 | 生产验收含 `/opt/yinling/releases/20261205-105500/`、jar `77053178…`、前端 `15d7e71b…`、source `e7249daa…` | PARTIAL | 有证据，未纳入正式清单；当前 `HEAD=7a33cf5` 与已部署 source 不同 | 发布追溯 | 发布负责人 |
| FG-03 | CI 覆盖集成与 E2E | [ci.yml](../../.github/workflows/ci.yml) 仅后端单测、基线评测与前端构建/单测 | PARTIAL | 无 MySQL 集成、API E2E、权限专项流水线 | 回归质量 | 测试负责人 |

### P0-02 OCR 药品识别安全

| ID | 基线要求 | 当前证据 | 状态 | 差距细节 | 影响范围 | 责任 |
| --- | --- | --- | --- | --- | --- | --- |
| OCR-01 | 字段级结构化与置信度 | `OcrStructuredDocument.Field` 含 `confidence`；`OcrStructureService` 对 <0.75 打 `LOW_CONFIDENCE` | PASS | 已有字段、坐标、置信度、标签与警告 | 用药数据底座 | 后端 |
| OCR-02 | 低置信度人工确认队列 | 仅 `LOW_CONFIDENCE_BLOCK` 警告；`AgentPendingAction` 只处理写操作，不是 OCR 字段确认 | FAIL | 无字段级待确认队列、无人工校验回写、无阈值配置 | 错药/错剂量风险 | 后端 + 前端 |
| OCR-03 | 药品标准化 | 可抽 `drug_name/specification/approval_number/manufacturer/expiry_date` 等；标签含通用名/商品名但统一落到 `drug_name` | PARTIAL | 无通用名/商品名分列、无药品字典匹配与标准编码 | 药品对齐、相互作用校验 | 后端 + 药学 |
| OCR-04 | 真实药盒评测集 | `OcrStructuredAccuracyTest` 为离线小样本，字段级 100% | FAIL | 无真实药盒图片集、无逐字段准确率报告、无低置信度召回统计 | 医学安全声明 | 测试 + 算法 |
| OCR-05 | OCR 不自动生效为用药方案 | 当前 OCR 只返回结构化结果，未自动创建/启用计划；写操作有二次确认 | PARTIAL | 缺少端到端测试证明“识别成功≠计划生效” | 用药安全 | 后端 + 测试 |

### P0-03 用药事实模型

| ID | 基线要求 | 当前证据 | 状态 | 差距细节 | 影响范围 | 责任 |
| --- | --- | --- | --- | --- | --- | --- |
| MED-01 | 计划与应服剂次分离 | `MedicationPlan` / `DoseTask` / `DoseLedger`；V32 版本化 | PASS | 计划、台账、版本快照已分层 | 依从率口径 | 后端 |
| MED-02 | 自述、确认、实际服药分开 | `DoseTask` 状态含待服/已服/漏服/跳过/取消；`source` 仅 auto/manual；`recordId` 关联语音/照片 | PARTIAL | `STATUS_TAKEN` 混合语音、照片、家属代确认；无确认来源枚举与核验级别 | 事实可信度 | 后端 + 产品 |
| MED-03 | 状态机测试 | `DoseTask.canTransit/assertCanTransit`；`DoseLedgerTest`、`DoseRulesTest` | PASS | 终态不可回退等规则有测试 | 记录一致性 | 后端 |
| MED-04 | 事件时间线与审计 | `audit_log` 记录关键操作；剂次有 `recordId` | PARTIAL | 无统一“医嘱—计划—提醒—确认—漏服—处置”时间线 | 答辩演示、追责 | 后端 |
| MED-05 | V32 已部署 | 仓库有 `V32__medication_plan_versioning.sql`；生产验收仍为 `31/31` | FAIL | 代码已合入，生产 schema 仍为 31；当前 HEAD 未发布 | 版本化能力不可用 | 运维 + 后端 |

### P0-04 隐私授权

| ID | 基线要求 | 当前证据 | 状态 | 差距细节 | 影响范围 | 责任 |
| --- | --- | --- | --- | --- | --- | --- |
| PRV-01 | 隐私政策与同意勾选 | [compliance-mapping.md](../compliance-mapping.md) 明确“注册页未提供独立隐私政策勾选” | FAIL | 无政策文本、无版本留痕 | 合规、上线 | 产品 + 法务 |
| PRV-02 | 录音/照片/位置/健康分别授权 | 仅 `elder_location_setting` 有 `consent_by/consent_time` | PARTIAL | 录音、照片、健康数据无单独授权记录 | 敏感个人信息 | 后端 + 前端 |
| PRV-03 | 撤回同意 | 无撤回接口与流程；仅通知偏好可关闭 | FAIL | 无法撤回健康数据处理同意 | 合规 | 后端 + 前端 |
| PRV-04 | 账号注销与数据删除 | 无自助注销/删除入口 | FAIL | 无删除申请、执行与审计闭环 | 合规 | 后端 + 前端 |
| PRV-05 | 访问与删除审计 | `audit_log` 覆盖照片/轨迹/工单等访问 | PARTIAL | 无删除动作审计（因无删除能力） | 追责 | 后端 |
| PRV-06 | 数据保留与清理 | 录音/照片/TTS 默认 30 天，每日 03:10 清理 | PASS | 已有自动清理 | 数据最小化 | 后端 |

### P0-05 生产安全

| ID | 基线要求 | 当前证据 | 状态 | 差距细节 | 影响范围 | 责任 |
| --- | --- | --- | --- | --- | --- | --- |
| SEC-01 | 全站 HTTPS | [nginx.conf](../../nginx.conf) 仅 `listen 80`；生产验收 PC-02 记录“仅 HTTP（80）” | FAIL | 无 443、无证书、无 HSTS；域名/备案为外部依赖 | 传输安全、麦克风权限 | 运维 |
| SEC-02 | KMS/Vault 密钥托管 | 应用侧 `KmsSecretProvider` 完成，10 条联调测试通过；生产仍为 `.env` 明文、无 RAM 角色 | PARTIAL | Provider 已就绪；生产网关/资源/切换未完成，密钥仍在 `.env` 与 `docker inspect` | 密钥泄露 | 运维 + 安全 |
| SEC-03 | 密钥轮换 | 无轮换机制；存在 `.env.bak-*` 历史明文 | FAIL | 旧密钥未销毁，无 90 天轮换与到期告警 | 泄露面扩大 | 安全 |
| SEC-04 | 数据库最小权限 | `ylysh_app` 已专用，但拥有 `ALL PRIVILEGES`；`root@%` 仍存在 | PARTIAL | 运行账号可 DDL/DROP；root 来源未限制 | 数据破坏 | 运维 |
| SEC-05 | 备份恢复演练 | 生产验收有 dump/gzip 完整性校验；无恢复演练报告 | PARTIAL | 备份可用，未证明可按 RTO 恢复 | 灾备 | 运维 |
| SEC-06 | 外部告警 | 生产验收 PC-04：未接 Alertmanager | FAIL | 5xx、健康失败、OOM、磁盘无自动告警 | 可用性 | 运维 |
| SEC-07 | JWT 弱默认值 fail-fast | `application-prod.yml`/`JwtUtil` 有生产校验；仓库 Compose 仍保留默认回退值 | PARTIAL | 环境变量缺失场景存在弱回退风险 | 鉴权 | 后端 + 运维 |
| SEC-08 | worker 部署 | 生产验收 PC-05：worker 未部署 | FAIL | 异步 EDA 任务不在生产执行 | 功能完整性 | 运维 |

### P0-06 模型与云能力真实性

| ID | 基线要求 | 当前证据 | 状态 | 差距细节 | 影响范围 | 责任 |
| --- | --- | --- | --- | --- | --- | --- |
| MOD-01 | 风险模型 15/15 维 | 模型卡与生产报告均为 `11/15`，缺 `heartAlert7/fall7/nightBox7/photoMismatch14` | FAIL | 不能宣称完整多模态模型 | 科研与答辩 | 算法 |
| MOD-02 | 模型校准/亚组/外部验证 | `model-evaluation.md` 有离线说明；无外部验证与校准报告 | UNVERIFIED | 缺 Brier、校准曲线、亚组与外部数据 | 结论可信度 | 算法 |
| MOD-03 | 云 ASR 状态真实 | 生产验收 PC-01：`cloudAsr=false`，浏览器识别可用 | FAIL | 文档若表述为“云端语音能力”即失实 | 能力声明 | 产品 + 后端 |
| MOD-04 | 智能体评测可复现 | `AgentGoldenSet.VERSION=2.0`；报告记录 prompt/intent/golden 版本 | PARTIAL | 缺逐题结果与固定测试集产物的统一发布 | 效果声明 | 算法 + 测试 |

## 三、P0 出口判定

| 出口条件 | 当前 | 结论 |
| --- | --- | --- |
| 版本清单与状态矩阵可核对 | 清单与矩阵初版已建立，未完成全量对账 | 不通过 |
| OCR 低置信度人工确认闭环 | 未建立 | 不通过 |
| 用药事实可区分来源与证据 | 部分 | 不通过 |
| 隐私授权/撤回/删除 | 未建立 | 不通过 |
| HTTPS 与 KMS | 未建立 | 不通过 |
| 备份恢复演练与告警 | 部分 | 不通过 |
| 15/15 模型或明确降级声明 | 11/15 | 不通过 |
| 全量测试通过 | 862 条通过、2 跳过 | 通过 |

**判定：P0 基线未关闭，禁止以“P0 已完成”对外表述。** 可对外表述为“P0 技术核对完成，安全与合规项整改中”。

## 四、复核方式

```bash
# 仓库与迁移
git rev-parse HEAD
ls src/main/resources/db/migration | sort -V | tail -1

# 后端测试
mvn -B test

# 前端构建与测试
cd ylysh-web
npx vitest run
npm run build

# 生产核对（只读，禁止输出密钥明文）
ssh root@47.110.73.0 "cd /opt/yinling && docker compose ps && ls -l releases/current"
curl -s -o /dev/null -w "%{http_code}\n" http://47.110.73.0/backend/actuator/health
```

复核记录需附：执行时间、命令、关键输出、执行人。涉及密钥的命令只输出键名与长度，不输出值。