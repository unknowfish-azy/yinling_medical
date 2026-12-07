# Phase 0 · Flyway 与环境版本核验

> 目标：确认仓库迁移版本、各环境 Flyway 行为差异、回滚能力与线上版本口径。
> 只读审计；未连接任何数据库。

## 1. 仓库迁移清单（`src/main/resources/db/migration`）

共 40 个版本化脚本，V1 基线 + V2–V40 增量：

```
V1__baseline.sql                     V21__rehearsal_live_room.sql
V2__elder_nurse.sql                  V22__drop_rehearsal_room.sql
V3__family_care_upgrade.sql          V23__elder_medical_case.sql
V4__community_enhance.sql            V24__agent_trajectory.sql
V5__admin_user.sql                   V25__elder_agent_preference.sql
V6__admin_ops.sql                    V26__agent_long_memory.sql
V7__model_version.sql                V27__community_admin_extension.sql
V8__agent_pending_and_indexes.sql    V28__family_care_extensions.sql
V9__agent_feedback.sql               V29__agent_care_task.sql
V10__knowledge_gap.sql               V30__agent_automation.sql
V11__dose_task.sql                   V31__emergency_client_event.sql
V12__drug_clinical.sql               V32__medication_plan_versioning.sql
V13__agent_proactive_dialog.sql      V33__medication_event.sql
V14__eda_task_runtime.sql            V34__operation_idempotency.sql
V15__eda_evolution.sql               V35__caregiver_authorization.sql
V16__care_knowledge_graph.sql        V36__ocr_field_confirmation.sql
V17__community_visit_and_care_message.sql  V37__privacy_consent.sql
V18__notify_governance.sql           V38__perf_bottleneck_indexes.sql
V19__notify_hourly_budget.sql        V39__contact_relation_encoding_guard.sql
                                         V40__community_notify_dedupe.sql
```

- `事实`：存在破坏性脚本 `V22__drop_rehearsal_room.sql`，说明历史上允许 drop，但需确认其幂等与回滚策略。
- `事实`：命名规范统一 `V{n}__{desc}.sql`，Flyway 默认 `validate-on-migrate` 会校验已应用脚本的 checksum。

## 2. Flyway 配置

`application.yml:34-44`：

```yaml
spring:
  flyway:
    locations: classpath:db/migration
    baseline-on-migrate: true
    baseline-version: 1
    validate-on-migrate: true
    table: flyway_schema_history
```

`application-prod.yml:22-28` 复述同样配置（`enabled: true` 显式开启）。

- `事实`：`baseline-on-migrate=true` + `baseline-version=1` 表示已存在但未受管的老库会被直接基线化到 V1，**不会**补建 V1 之前结构；这对含演示数据的生产库是既定策略。
- `事实`：`validate-on-migrate=true` 会拒绝任何已应用脚本被改动（checksum 校验）。**禁止**在 V2.0 中修改 V1–V40 已有脚本，只能新增版本。
- `事实`：未配置 `out-of-order`，默认 false，晚于已应用版本的脚本才能执行。
- `事实`：仓库中未见 Flyway 回滚脚本（`U{n}__...sql` 形式），仅有少量手工回滚说明（V14/V15/V34/V35 相关，见部署文档）。

## 3. 环境差异

| 环境 | 配置 | 数据源 | 证据 |
| --- | --- | --- | --- |
| dev | `application-dev.yml` | `jdbc:mysql://localhost:3306/ylysh_db` | `application-dev.yml:5-7` |
| eval | `application-eval.yml` | `jdbc:mysql://127.0.0.1:3307/ylysh_db` | `application-eval.yml:7-9` |
| prod | `application-prod.yml` | `${DB_URL}` / `${DB_USERNAME}` / `${DB_PASSWORD}` | `application-prod.yml:14-16` |

- `事实`：生产凭证全部走环境变量，仓库内无明文生产库地址。
- `已核实（2026-12-06）`：线上 `flyway_schema_history` 共 42 行（1 baseline + 40 SQL），`success=0` 为 0 条，最高版本 **V40**。详见 `flyway-version-audit-report.md`。

## 4. 版本口径差（已核实）

- `事实`：仓库最新脚本为 `V40__community_notify_dedupe.sql`。
- `事实`：生产文档与 `.deploy/server/r1_deploy.sh` 口径仍称 Flyway 版本为 31。
- `结论（已实测）`：**线上实际已是 V40，与仓库一致；文档/部署脚本口径 31 已过时。** 需立即把 `r1_deploy.sh` 的 `EXPECTED_FLYWAY` 更新为 40，否则部署 preflight 会误判 FAIL。
- `事实`：eval(3307) 停在 V39（缺 V40），dev(3306) 因无凭证未能核验。三方对比见 `flyway-version-audit-report.md` §3。

## 5. 风险与建议

1. 禁止改写 V1–V40；V2.0 只允许新增 `V41+`。
2. 每个新增迁移必须附可执行的向前兼容说明与回滚预案（新增列用可空/默认值，禁止直接 drop 生产列）。
3. 上线前在预发库用 `flyway info` 比对，确认 `validate-on-migrate` 不会因 checksum 失败而中断启动。
4. 将「线上 Flyway 版本」纳入发布检查单，与镜像 tag 一同记录。
5. `.deploy/server/` 手工 SQL 与 K8s 编排需明确哪条是生产唯一入口，避免双写导致结构漂移。
