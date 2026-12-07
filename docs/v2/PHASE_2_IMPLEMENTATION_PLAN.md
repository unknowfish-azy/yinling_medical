# Phase 2 实施计划：统一主体与后端架构改造

> 依据：`docs/v2/audit/*.md`、`docs/v2/care-subject-domain.md`、`docs/v2/authorization-matrix.md`、`docs/v2/phase-1-pr-plan.md`
> 前置：Phase 1 已完成并提交（`c35f1c2`）
> 状态：已批准范围（全量后端改造）；计划随实施推进更新

## 1. 目标与范围

### 1.1 目标

在不破坏现有长者、家属、社区、管理端功能的前提下，完成后端统一主体与授权底座改造：

1. 建立 `care_subject` 统一主体层， elder 作为 `subject_type='elder'` 的一种；
2. 建立 `care_relationship`、`care_subject_grant`、`care_subject_mode`、`subject_consent` 四张支撑表；
3. 让授权判定从「elder_id 直判」升级为「subject_id + grant + relationship」判定，旧接口保持兼容；
4. 打通授权授予/撤销/查询 API，补齐数据域授权与访问审计；
5. 补齐 DTO 校验、事务边界、幂等与迁移回滚；
6. 产出 API 文档、集成测试、压测报告、部署脚本适配与上线操作手册。

### 1.2 硬边界

- 不改 V1–V40 已应用迁移内容；发现重复版本只新增版本修正。
- 不删除、不重命名既有 `elder_id` 字段；新表以 `subject_id` 关联，旧接口语义不变。
- 不在 Phase 2 合并 Agent、数字孪生、3D、知识图谱改造。
- 不直接操作生产数据库；所有迁移只提供脚本、回滚与发布手册。
- 每个子任务独立提交，提交信息含任务编号；不得 push、不得部署生产。

### 1.3 基线事实

- 生产 Flyway 最高版本为 V40（`community_notify_dedupe`），但仓库同时存在 `V40__emergency_delivery_status.sql`，属于重复版本，Flyway 会拒绝执行。
- 仓库无 `care_subject`、`care_relationship`、`care_subject_grant`、`care_subject_mode`、独立 `subject_consent` 表。
- 现有授权表 `caregiver_authorization`、`data_access_log` 已在 V35 建立，但 `grant/revoke/activeGrants` 尚无生产调用方。
- 现有 token 语义：family→`family_user.id`，elder→`elder.id`，community→`community_user.id`，admin→`admin_user.id`。

## 2. 任务批次

### P2-0 迁移卫生与基线冻结

| 项 | 内容 |
| --- | --- |
| 交付 | 重复 V40 修正；迁移测试覆盖新增表；后端基线复测 |
| 修改 | `V40__emergency_delivery_status.sql` → `V41__emergency_delivery_status.sql`；`FlywayMigrationTest`；部署脚本期望版本 |
| 验收 | `mvn -B test` 不回归；Flyway 版本序列无重复；文档口径一致 |
| 回滚 | 单提交回滚；仅版本重命名，无数据迁移 |

### P2-1 统一主体与模式/同意表

| 项 | 内容 |
| --- | --- |
| 交付 | `care_subject`、`care_subject_mode`、`subject_consent` 迁移与实体/Mapper；主体解析服务 |
| 修改 | 新增 V42–V44 迁移、实体、Mapper、`CareSubjectService`、只读查询接口 |
| 验收 | elder 主体映射 1:1；无 elder 时行为与现状一致；迁移可从 V41 连续执行 |
| 回滚 | 新表可整体回滚；旧接口不依赖新表 |

### P2-2 关系与授权 grant 表

| 项 | 内容 |
| --- | --- |
| 交付 | `care_relationship`、`care_subject_grant` 迁移；关系/授权服务；elder→subject 双写适配 |
| 修改 | 新增 V45–V46；`CareRelationshipService`、`CareGrantService`；`FamilyElderService` 绑定/解绑同步 |
| 验收 | 既有绑定/解绑行为不变；新表写入可追溯；重复绑定幂等 |
| 回滚 | 单提交回滚；新表不回写旧表，旧链路可独立运行 |

### P2-3 授权收口与接口校验

| 项 | 内容 |
| --- | --- |
| 交付 | `AuthorizationService` 升级为 subject 优先、elder 兼容；授予/撤销/查询 API；数据访问审计；DTO 校验 |
| 修改 | `AuthorizationService`、`CaregiverAuthorizationController`、相关 Controller 入参 DTO、全局异常处理 |
| 验收 | 旧 elder_id 路径全部兼容；新 subject_id 路径授权正确；无越权；事务边界明确 |
| 回滚 | 单提交回滚；旧路径保留 |

### P2-4 API 文档与契约测试

| 项 | 内容 |
| --- | --- |
| 交付 | 新增/变更 API 的 OpenAPI 注解与文档；契约测试 |
| 修改 | Controller 注解、`docs/api/*`、契约测试 |
| 验收 | 文档与代码一致；关键路径契约测试通过 |
| 回滚 | 单提交回滚 |

### P2-5 集成测试与压测

| 项 | 内容 |
| --- | --- |
| 交付 | 主体/授权集成测试；核心接口压测脚本与报告 |
| 修改 | `src/test`、`scripts/load/*`、`docs/performance/*` |
| 验收 | 迁移集成测试、接口集成测试通过；压测指标达到验收阈值 |
| 回滚 | 测试资产独立提交，不影响生产代码 |

### P2-6 配置、依赖与部署适配

| 项 | 内容 |
| --- | --- |
| 交付 | Flyway 版本、配置项、依赖复核、部署脚本、回滚脚本、上线操作手册 |
| 修改 | `application*.yml`、`pom.xml`（仅必要升级）、`.deploy/*`、`docs/release/*` |
| 验收 | 预发演练通过；回滚手册可执行；生产变更窗口明确 |
| 回滚 | 按发布手册分级回滚 |

## 3. 阶段门禁

全部满足方可提交验收：

1. `mvn -B test` 全绿，后端基线不低于 964 通过。
2. 迁移可从空库连续执行到最新版本，且 V1–V40 校验和不变。
3. 既有前端调用无破坏：家属/社区/老人/管理端关键接口回归通过。
4. 无越权：主体、关系、授权、审计四层均有测试覆盖。
5. 压测报告包含核心接口 P95、错误率、资源水位与结论。
6. 上线操作手册包含备份、执行、验证、回滚、联系人。
7. 每个任务独立提交，未 push、未部署生产。

## 4. 风险与回滚

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| V40 重复版本导致 Flyway 拒绝启动 | 部署阻断 | P2-0 立即修正为 V41，并同步部署期望版本 |
| 主体双写不一致 | 授权判定错误 | 以服务端 subject 解析为准；双写失败可补偿；审计日志可追溯 |
| 授权收口误伤旧路径 | 家属/社区功能不可用 | 旧 elder_id 路径保留；契约测试覆盖旧接口 |
| 迁移在生产执行窗口不足 | 发布失败 | 所有迁移只新增；提供回滚脚本与预发演练 |
| 压测暴露性能瓶颈 | 阶段验收不通过 | 先做索引与查询计划基线，再压测；不达标不上线 |

整体回滚：P2-0～P2-6 独立提交；数据库按迁移回滚脚本执行；代码按提交号 `git revert`；旧接口路径保留，确保回滚后仍可服务。
