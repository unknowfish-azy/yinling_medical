# 配置中心阶段 3 治理方案：生产实例、权限、监控、审计与回滚

- 版本：V1.0
- 日期：2026-12-15
- 分支：`poc/config-center`
- 关联文档：[迁移台账](config-center-migration-ledger.md)、[阶段 2 总结报告](config-center-stage2-summary-report.md)、[阶段 3 总结报告](config-center-stage3-summary-report.md)、[阶段 3 正式总结报告](config-center-stage3-official-report.md)、[成本评估](config-center-integration-cost-assessment.md)、[华为云部署说明](../../deploy/huawei-cloud/README.md)

## 1. 目标与范围

阶段 3 把配置中心从「开发自测」推进到「生产可治理」，交付四件事：

1. **生产 Nacos 实例**：集群化、持久化、网络隔离，明确交付验收标准；
2. **命名空间与账号权限**：按环境隔离，最小权限，应用账号与运维账号分离；
3. **监控告警与变更审计**：服务端可用性、客户端拉取、配置变更全链路可观测、可追溯；
4. **灰度切流与回滚预案**：配置变更可灰度、可快照、可一键回滚，并演练。

本方案不含真实生产资源申请（需人工在华为云控制台/工单完成），但提供**可直接执行的初始化与运维脚本**（`deploy/nacos/nacos-governance.ps1`）和告警规则（`deploy/nacos/nacos-alert-rules.yaml`）。

## 2. 生产 Nacos 实例交付要求

| 项 | 要求 | 说明 |
| --- | --- | --- |
| 版本 | Nacos 2.3.2（与 POC/测试一致） | 避免客户端与服务端大版本差异 |
| 部署形态 | 3 节点集群（CCE 有状态服务或 ECS） | 单点故障不可接受；跨可用区部署 |
| 持久化 | MySQL 8.0（RDS），**禁止内嵌 Derby 上生产** | Derby 仅用于本地 POC |
| 网络 | 仅内网 VPC 可达，安全组放行 8848/9848；开启 TLS | 不暴露公网；客户端走内网地址 |
| 认证 | 开启 `nacos.core.auth.enabled=true`，使用独立管理员账号 | 默认 `nacos/nacos` 必须修改 |
| 容量 | 按 60–80 动态项规模，单集群足够 | 见成本评估 §容量 |
| 高可用 | 客户端配置 `server-addr` 多地址（逗号分隔） | 单节点故障自动切换 |
| 备份 | MySQL 自动备份 7 天 + binlog；配置快照随发布单归档 | 见 §8 |

交付验收：

- 控制台可登录，namespace/角色/权限可见；
- 应用镜像以 `prod` profile 启动后 `/readyz` 正常，且日志出现 Nacos 拉取成功；
- 断开 Nacos 后应用可降级启动（`optional:` 生效），不阻断业务。

## 3. 命名空间规划

命名空间 id 使用**英文小写 + 短横线**，避免空串歧义（空串是 public）。

| namespace id | 环境 | profile | 用途 | 数据隔离 |
| --- | --- | --- | --- | --- |
| `dev` | 本地/联调 | `dev` | 开发与联调 | 是 |
| `poc` | POC 演示 | `poc` | 阶段 0/1 演示 | 是 |
| `eval` | 评测 | `eval` | 评测任务专用配置 | 是 |
| `prod` | 生产 | `prod` | 生产配置（唯一可信源） | 是 |

约定：

1. 一个环境一个 namespace，**禁止多环境共用 public**；
2. group 统一 `DEFAULT_GROUP`；动态配置 dataId 固定 `yinling-medguard-noncored.yml`；
3. 环境差异值（如生产 `EDA_EVAL_EXECUTE=false`）必须在 `prod` namespace 显式声明，不得复用 `dev` 模板；
4. 敏感项（AK/SK、JWT、DB）**永不进入任何 namespace**，保留 Secret/KMS。

## 4. 账号与权限（RBAC）

Nacos 2.x 权限模型：`角色 + 用户`，权限资源格式 `namespace:*`（全部组）或 `namespace:group:`。

| 账号 | 角色 | 权限范围 | 说明 |
| --- | --- | --- | --- |
| `ylysh-admin` | 内置 admin | 全部 namespace | 仅 2 人持有，用于初始化与应急 |
| `ylysh-ops` | `ops` | `prod`：读写；`dev/eval`：只读 | 发布与回滚执行账号 |
| `ylysh-dev` | `dev` | `dev/poc/eval`：读写；`prod`：只读 | 开发联调 |
| `ylysh-app-dev` | `app` | `dev/poc/eval`：**只读** | 应用客户端使用，禁止写权限 |
| `ylysh-app-prod` | `app` | `prod`：**只读** | 生产应用客户端使用，禁止写权限 |

原则：

- **应用账号只读**，杜绝应用自身误改配置；写操作只能由运维账号执行；
- 生产写权限仅 `ylysh-ops`，且发布走脚本留痕（§6）；
- 账号密码走 K8s Secret / CSMS，不写入镜像与 ConfigMap；
- 定期轮换（建议 90 天），离职即禁用。

初始化由 `nacos-governance.ps1 init` 完成，幂等可重复执行。

## 5. 监控告警

### 5.1 服务端指标

Nacos 2.x 支持 Prometheus 指标（`/nacos/actuator/prometheus`，需服务端开启 `management.endpoints`）。

| 指标 | 含义 | 告警建议 |
| --- | --- | --- |
| `nacos_monitor_server` | 服务端节点状态 | 非健康即告警 |
| `nacos_config_listener` | 客户端监听连接数 | 突降为 0 告警 |
| `nacos_config_publish` / `nacos_config_rt` | 发布次数与耗时 | 耗时 P95 突增告警 |

### 5.2 应用侧指标

应用已暴露 `/actuator/prometheus`（`micrometer-registry-prometheus`）。阶段 3 新增/复用：

| 指标 | 类型 | 含义 |
| --- | --- | --- |
| `config_refresh_total{result}` | Counter | `EnvironmentChangeEvent` 触发次数（成功/失败） |
| `config_refresh_duration_seconds` | Timer | 单次刷新耗时（应 ≈1.3 ms 量级） |
| `nacos_config_import_errors_total` | Counter | 导入/解析失败（降级次数） |
| `config_change_listener_errors_total` | Counter | 监听器异常（当前被隔离，仅计数） |

> 应用侧指标埋点为阶段 3 待实施项（见 §10），告警规则文件已按上述名称预留。

### 5.3 告警规则与通道

- 规则文件：`deploy/nacos/nacos-alert-rules.yaml`（PrometheusRule / AOM 通用表达式）；
- 通道：AOM 告警 → 短信/邮件/钉钉（按值班表）；
- 必配告警：Nacos 不可用、配置拉取失败率、刷新耗时突增、生产配置变更（审计事件）。

## 6. 配置变更流程与审计

```text
变更申请（工单/评审）
  → 脚本发布到 dev namespace 验证
  → 灰度发布到 prod（分批：先只读验证 → 单副本 → 全量）
  → 应用自动刷新并产生 ConfigChangeEvent
  → 审计记录（发布人/时间/dataId/前后值/工单号）
  → 观察期（核心指标无异常）
```

审计来源（三者互补）：

1. **Nacos 配置历史**：`/nacos/v1/cs/history` 可追溯每次变更的时间、操作类型、来源 IP。注意 Nacos 2.3.2 该接口不返回历史内容，**仅用于审计定位，不作为回滚数据源**；
2. **脚本快照**：`nacos-governance.ps1 publish/rollback` 在写操作前自动导出全量配置快照（保留 30 份），回滚数据源以快照为准；
3. **应用侧事件**：`ConfigChangeEvent` 日志（哪些实例、哪些 key 生效）。

回滚触发条件（任一）：核心指标异常、`/readyz` 非 200 持续 2 次、业务反馈「改了没生效/生效错误」。

## 7. 灰度切流方案

| 阶段 | 动作 | 验证点 |
| --- | --- | --- |
| 0 | dev namespace 发布 + 应用重启/刷新 | 值生效、无异常日志 |
| 1 | prod namespace **只读验证**（不推危险项） | 优先级链正确（命令行 > Nacos > 本地） |
| 2 | 单副本灰度（API 1/2 副本先接 Nacos） | `/readyz`、刷新耗时、错误率 |
| 3 | 全量 | 全部实例日志确认导入成功 |
| 4 | 观察 30 分钟 | 核心业务指标无回归 |

危险项（LLM 开关、限流阈值、灰度档位、核心照护阈值）变更必须走单独评审，禁止与其它配置合并发布。

## 8. 回滚预案

1. **配置回滚**：用 `nacos-governance.ps1 rollback -RollbackFile <快照文件>` 把指定快照重新发布；应用自动刷新到新（旧）值，无需重启。回滚前脚本会再次快照当前线上配置，保证回滚本身可逆。
2. **快照备份**：每次 `publish`/`rollback` 前自动 `snapshot` 导出当前 namespace 全部配置（本地保留 30 份），发布单需归档快照路径；建议同步对象存储长期保留。
3. **镜像回滚**：`kubectl -n ylysh rollout undo deploy/ylysh-api`（配置不受影响，可独立回滚）。
4. **降级**：Nacos 不可达时 `optional:` 导入失败被容忍，应用回落本地 `application.yml` 默认值。
5. **演练**：2026-12-24 前完成一次「发布 → 回滚 → 验证」演练并记录（见阶段 4 计划 §12.2）。

回滚后必须核对：`/actuator/env` 或启动日志中的生效值、应用侧 `config_refresh_total` 计数、核心接口抽样。

## 9. 应用侧接入（prod）

`application-prod.yml` 支持开关，默认关闭，行为与现状完全一致：

```yaml
spring:
  cloud:
    nacos:
      config:
        enabled: ${NACOS_ENABLED:false}
        server-addr: ${NACOS_SERVER_ADDR:}
        namespace: ${NACOS_NAMESPACE:}
        group: ${NACOS_GROUP:DEFAULT_GROUP}
        username: ${NACOS_USERNAME:}
        password: ${NACOS_PASSWORD:}
```

`spring.config.import` **不在 prod profile 中静态声明**，而是在启用时由部署清单以命令行参数注入：

```bash
--spring.config.import=optional:nacos:${NACOS_DATA_ID:-yinling-medguard-noncored.yml}
--spring.cloud.nacos.config.enabled=true
--spring.cloud.nacos.config.server-addr=${NACOS_SERVER_ADDR}
--spring.cloud.nacos.config.namespace=${NACOS_NAMESPACE}
--spring.cloud.nacos.config.username=${NACOS_USERNAME}
--spring.cloud.nacos.config.password=${NACOS_PASSWORD}
```

> 注意：`spring.config.import` 在 ConfigData 的 profile 阶段解析，早于 `application-prod.yml` 加载，因此必须用命令行显式传 `enabled=true` 与连接参数（阶段 2 实测约束，见台账 §4.1）。默认 `NACOS_ENABLED=false` 且不注入 `spring.config.import` 时，行为与接入前完全一致。

## 10. 交付物与时间节点

| 交付物 | 路径 | 状态 |
| --- | --- | --- |
| 治理方案 | `docs/architecture/config-center-stage3-governance-plan.md` | 已完成（本文） |
| 阶段 3 总结报告 | `docs/architecture/config-center-stage3-summary-report.md` | 已完成 |
| 阶段 3 正式总结报告 | `docs/architecture/config-center-stage3-official-report.md` | 已完成 |
| 治理脚本 | `deploy/nacos/nacos-governance.ps1` | 已完成（本地 Nacos 2.3.2 验证 `ns-list`/`audit`/`snapshot`/`rollback`） |
| 告警规则 | `deploy/nacos/nacos-alert-rules.yaml` | 已完成（指标名需按实际版本核对） |
| prod 接入开关 | `application-prod.yml`（`NACOS_ENABLED`） | 已完成 |
| 应用侧指标埋点 | `config/ConfigChangeMetrics` | 已移交阶段 4（2026-12-18 完成，见阶段 4 计划 §12.2） |
| 生产实例交付 | 华为云 Nacos 集群 + MySQL | 已移交阶段 4（2026-12-21 交付，见阶段 4 计划 §12.2） |
| 监控接入 | AOM 告警通道 | 已移交阶段 4（2026-12-22 接入，见阶段 4 计划 §12.2） |

**阶段 3 起止：2026-12-12 ~ 2026-12-15（方案与工具链交付，已完成）。** 上表三项生产侧执行项不属于方案交付范围，统一移交阶段 4 执行，节点以[阶段 4 治理计划 §12.2](config-center-stage4-governance-plan.md)为准。

## 11. 风险

1. **生产实例未就绪**：所有治理脚本可先在本地 Nacos 2.3.2 验证，实例就绪后仅需改 `server-addr/namespace`。
2. **应用账号误写**：应用账号仅只读，写权限收敛到 `ylysh-ops`。
3. **环境差异漂移**：`prod` 必须显式声明差异项，禁止复用 dev 模板（台账 §5）。
4. **危险项误发**：走单独评审与灰度，保留一键回滚。
5. **认证与 RBAC 接口未在本地验证**：本地 Nacos 未开启认证（`AUTH_DISABLED`），`init` 的账号/角色/权限接口需在开启认证的生产实例上首次执行并核对；权限资源格式（`namespace:*`）以 Nacos 2.3.2 控制台实际语法为准。
6. **告警指标名随版本变化**：`nacos-*` 指标需在目标实例 `/nacos/actuator/prometheus` 核对后再导入规则。
