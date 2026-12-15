# 配置中心阶段 3 总结报告：生产治理体系

- 版本：V1.0
- 日期：2026-12-15
- 分支：`poc/config-center`
- 关联文档：[阶段 3 治理方案](config-center-stage3-governance-plan.md)、[阶段 3 正式总结报告](config-center-stage3-official-report.md)、[迁移台账](config-center-migration-ledger.md)、[阶段 2 总结报告](config-center-stage2-summary-report.md)

## 1. 阶段目标完成情况

阶段 3 目标：把配置中心从「开发自测」推进到「生产可治理」，建立生产实例、权限隔离、监控审计、灰度与回滚能力。

| 目标 | 状态 | 说明 |
| --- | --- | --- |
| 生产 Nacos 实例交付要求与验收标准 | 已定义 | 版本、集群、持久化、网络、认证、容量、备份、验收项（方案 §2）；实例资源待人工申请 |
| namespace 隔离规划 | 已定义 | dev / poc / eval / prod 四命名空间，禁止共用 public（方案 §3） |
| 账号与权限（RBAC） | 已定义 + 脚本化 | 5 类账号，应用账号只读、生产写权限收敛到运维账号（方案 §4；脚本 `init`） |
| 监控告警 | 已交付规则 | 服务端、客户端、审计三组告警规则；AOM 通道待人工配置（方案 §5、`nacos-alert-rules.yaml`） |
| 变更审计 | 已交付 | 脚本快照 + Nacos 历史 + 应用事件三源互补（方案 §6；脚本 `audit`） |
| 灰度切流 | 已定义流程 | 4 阶段灰度（方案 §7） |
| 回滚预案 | 已交付 + 实测 | 快照回滚、镜像回滚、降级、演练（方案 §8；脚本 `rollback` 本地实测通过） |
| prod 应用侧接入开关 | 已实现 | `application-prod.yml` 的 `NACOS_ENABLED`（默认 false，行为不变） |

整体进度：治理体系**设计与工具链已完成**，生产资源与监控通道**待人工推进**。

## 2. 已实现功能清单

### 2.1 文档与方案
| 交付物 | 路径 |
| --- | --- |
| 阶段 3 治理方案 | `docs/architecture/config-center-stage3-governance-plan.md` |
| 阶段 3 总结报告 | `docs/architecture/config-center-stage3-summary-report.md` |
| 迁移台账（§4.3 阶段 3 交付明细） | `docs/architecture/config-center-migration-ledger.md` |

### 2.2 脚本与规则
| 交付物 | 路径 | 子命令/内容 |
| --- | --- | --- |
| Nacos 治理脚本 | `deploy/nacos/nacos-governance.ps1` | `init` / `ns-list` / `publish` / `snapshot` / `audit` / `rollback` |
| 告警规则 | `deploy/nacos/nacos-alert-rules.yaml` | nacos-server、ylysh-config-client、ylysh-config-audit 三组 |

### 2.3 应用配置
| 交付物 | 路径 | 说明 |
| --- | --- | --- |
| prod 接入开关 | `src/main/resources/application-prod.yml` | `NACOS_ENABLED`、`NACOS_SERVER_ADDR`、`NACOS_NAMESPACE`、`NACOS_GROUP`、`NACOS_USERNAME`、`NACOS_PASSWORD` |
| 基线注释同步 | `src/main/resources/application.yml` | prod 开关口径说明 |

### 2.4 脚本能力明细

| 子命令 | 功能 |
| --- | --- |
| `init` | 幂等创建 dev/poc/eval/prod 命名空间；创建运维账号并授予角色与按 namespace 的读写权限 |
| `ns-list` | 列出命名空间及配置数 |
| `publish` | 发布前自动全量快照 → 发布 → 读回校验，工单号留痕 |
| `snapshot` | 导出 namespace 全部配置，本地保留最近 30 份 |
| `audit` | 输出 dataId 变更历史（时间、操作类型、来源 IP） |
| `rollback` | 回滚前再快照当前配置（保证回滚可逆）→ 用指定快照文件重新发布 |

## 3. 技术要点说明

1. **成功码与响应结构**：Nacos Open API 成功码为 `code=200`（不是 0）；配置列表与历史接口返回**顶层 `pageItems`**，无 `data` 包裹。脚本已按此实现并实测。
2. **认证降级**：服务端未开启认证时登录返回字面量 `AUTH_DISABLED`，脚本按匿名处理，避免误判。
3. **回滚数据源**：Nacos 2.3.2 历史接口**不返回历史内容**（实测 content 为空），因此回滚以**发布前快照**为准，历史接口仅用于审计定位；回滚前会再次快照，保证回滚可逆。
4. **应用账号只读**：应用侧仅授予只读权限，杜绝应用误改配置；写操作只能由运维账号经脚本执行。
5. **prod 接入约束**：`spring.config.import` 在 ConfigData 的 profile 阶段解析，早于 `application-prod.yml` 加载，因此**不在 prod profile 静态声明 import**，启用时由部署清单命令行注入 `--spring.config.import=optional:nacos:<dataId>` 与 `--spring.cloud.nacos.config.enabled=true`。
6. **默认零行为变化**：`NACOS_ENABLED=false` 且不注入 `spring.config.import` 时，应用行为与接入前完全一致；Nacos 不可达时 `optional:` 容忍失败，回落本地默认值。
7. **权限资源格式**：脚本采用 `namespace:*`，需在开启认证的生产实例上首次执行时按控制台语法核对。

## 4. 遇到的问题及解决方案

| 编号 | 问题 | 根因 | 解决方案 | 状态 |
| --- | --- | --- | --- | --- |
| I1 | 脚本对命名空间接口报「code=200 即失败」 | Nacos Open API 成功码是 200，脚本误按 0 判定 | 修正成功判定为 `code == 200` | 已解决 |
| I2 | 登录返回 `AUTH_DISABLED` 被当作失败 | 本地 Nacos 未开启认证 | 识别该字面量并按匿名处理 | 已解决 |
| I3 | 配置列表/历史解析为空 | 响应为顶层 `pageItems`，无 `data` 包裹 | 改为读取 `$resp.pageItems` | 已解决 |
| I4 | 历史详情接口取不到内容（404/空） | Nacos 2.3.2 历史接口不返回内容 | 回滚改用快照文件，历史仅审计 | 已解决 |
| I5 | 权限/账号接口无法本地验证 | 本地实例未开启认证 | 标注为风险，待生产实例首次执行核对 | 待生产验证 |
| I6 | 新建文档被并行构建的 `git clean` 清除 | 工作区存在并发改动与清理操作 | 重建并立即本地提交保护（`da45b0c`） | 已规避 |

## 5. 验证结果

| 项 | 结果 |
| --- | --- |
| 全量回归（`mvn -o -B clean test`） | `Tests run: 1652, Failures: 0, Errors: 0, Skipped: 2`，BUILD SUCCESS |
| 治理脚本只读命令 | `ns-list`、`audit` 本地 Nacos 2.3.2 实测通过 |
| 快照与回滚 | `snapshot`（194 个配置）、`rollback`（快照重新发布 + 读回校验）实测通过 |
| PowerShell 语法 | 解析检查通过 |

## 6. 下一阶段工作建议

1. **生产资源落地**（申请 2026-12-16，交付 2026-12-21）：申请 Nacos 2.3.2 三节点集群 + MySQL，开启认证与内网隔离；用 `init` 初始化 namespace 与账号，核对权限资源格式。
2. **监控接入**（埋点 2026-12-18，接入 2026-12-22）：核对服务端指标名，导入 `nacos-alert-rules.yaml`；实施应用侧指标埋点（`config_refresh_total`、`config_refresh_duration_seconds`、`nacos_config_import_errors_total`、`config_change_listener_errors_total`）；配置 AOM 告警通道。
3. **灰度切流演练**（2026-12-23）：按方案 §7 执行 dev → prod 只读 → 单副本 → 全量。
4. **回滚演练与验收**（演练 2026-12-24，验收 2026-12-28）：完成「发布 → 回滚 → 验证」演练，验收阶段 3。
5. **批次 B/C 收尾**：迁移 59 处构造器注入到 `@ConfigurationProperties` / `@RefreshScope`，与阶段 3 并行推进。
6. **长期治理**：快照同步对象存储、账号 90 天轮换、变更工单与审计留痕常态化。

> 上述节点已统一至[阶段 4 治理计划 §12.2](config-center-stage4-governance-plan.md)。
