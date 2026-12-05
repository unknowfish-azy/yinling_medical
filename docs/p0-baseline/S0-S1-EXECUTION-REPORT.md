# S0 / S1 执行日报（Day 0）

- 日期：2026-12-05
- 阶段：S0 基线治理、S1 生产安全
- 总体状态：S0 完成；S1 开发与本地验证完成，生产落地待资源/变更窗口
- 生产变更：**未执行**。未修改生产数据库、未重启生产服务、未替换密钥

## 一、S0 完成项

| 交付 | 路径 | 状态 | 证据 |
| --- | --- | --- | --- |
| 功能注册表 | `docs/p0-baseline/features.json` | 完成 | 25 项功能，含描述、负责人、节点、验收、依赖、阻塞 |
| 功能清单 | `docs/p0-baseline/FEATURE-INVENTORY.md` | 完成 | 自动生成，25 项 |
| 功能状态矩阵 | `docs/p0-baseline/FEATURE-STATUS.md` | 完成 | 自动生成，状态统计：BLOCKED 1、DOCUMENTED 11、IMPLEMENTED 8、IN_PROGRESS 3、PLANNED 2 |
| 状态 JSON | `docs/p0-baseline/feature-status.json` | 完成 | 供看板/脚本消费 |
| 自动采集脚本 | `scripts/p0-feature-status.ps1` | 完成 | 支持生成与 `-Check`，连续两次校验通过 |
| CI 强制校验 | `.github/workflows/ci.yml` | 完成 | 后端 job 增加 `pwsh ... -Check` |

S0 判定：**完成**。清单与矩阵同源，任何手工修改会导致 CI 校验失败。

## 二、S1 KMS 完成项

| 项 | 状态 | 证据 |
| --- | --- | --- |
| KMS 方案设计 | 完成 | `docs/security/kms-integration-design-2026-12-05.md` |
| `SecretProvider` 抽象 | 完成 | `security/kms/SecretProvider.java` |
| HTTP Provider | 完成 | `KmsSecretProvider`，缓存、失效、超时、404、非法 JSON |
| 配置与条件装配 | 完成 | `KmsSecretProperties`、`KmsSecretConfiguration`，默认关闭 |
| 本地联调测试 | 通过 | `KmsSecretProviderTest` 10/10 |
| 生产接入 | 阻塞 | 缺 KMS 资源、网关地址、RAM 角色 |
| 生产明文清理 | 未执行 | 仍在 `.env` 与容器环境变量 |

S1 KMS 判定：**开发完成，生产未完成**。不得对外宣称“KMS 已上线”。

## 三、S1 数据库最小权限完成项

| 项 | 状态 | 证据 |
| --- | --- | --- |
| 账号与权限边界 | 完成 | `docs/security/db-least-privilege.md` |
| 配置 SQL | 完成 | `scripts/db-least-privilege.sql` |
| 执行脚本 | 完成 | `scripts/apply-db-least-privilege.ps1`，支持 `-DryRun` |
| 审计 SQL | 完成 | `scripts/verify-db-privileges.sql` |
| 干跑验证 | 通过 | 脱敏 SQL 输出正常，密码未落盘 |
| 生产执行 | 阻塞 | 需变更窗口；需先配置 `SPRING_FLYWAY_USER/PASSWORD` |

S1 DB 判定：**脚本就绪，生产未落地**。执行前必须先让 Flyway 使用独立账号，否则回收 DDL 会导致启动迁移失败。

## 四、验证记录

```text
S0 生成：25 项
S0 校验：P0 功能状态已同步：25 项；BLOCKED 1，DOCUMENTED 11，IMPLEMENTED 8，IN_PROGRESS 3，PLANNED 2
KMS 测试：10/10 通过
DB DryRun：通过（密码脱敏）
后端全量：862 tests，0 failures，0 errors，2 skipped，BUILD SUCCESS
```

## 五、风险与阻塞

| 风险 | 等级 | 影响 | 处理 |
| --- | --- | --- | --- |
| KMS 资源/RAM 角色未就绪 | 高 | 生产密钥仍明文 | OPS/SEC 今日提交资源申请 |
| Flyway 仍可能使用 `ylysh_app` | 高 | 回收 DDL 后迁移失败 | 先配 `SPRING_FLYWAY_USER`，预发验证 |
| 生产 DB 变更窗口未定 | 高 | 权限无法落地 | RM 今日确认窗口 |
| 域名/备案未完成 | 高 | HTTPS 无法收口 | PO/OPS 立即启动 |
| 功能矩阵未覆盖全部 P1 | 中 | 状态仍可能不完整 | 下周与 README/需求逐项对账 |
| KMS Provider 尚未接入 JwtUtil/DataSource | 中 | 代码存在但未真正取密钥 | 生产切换 PR 单独评审 |

## 六、未来 24 小时

1. OPS 提交 KMS 实例、凭据、RAM 角色申请，拿到网关地址。
2. RM 确认数据库变更窗口，预发执行权限脚本。
3. BE 增加 `SPRING_FLYWAY_USER/PASSWORD` 配置说明并在预发验证 V32。
4. PO 启动域名/备案流程。
5. 将 KMS Provider 接入 `JwtUtil` 与数据源的改造拆成独立 PR，附回滚。
6. 每日 18:00 更新本报告与 `FEATURE-STATUS.md`。

## 七、日报模板

```markdown
## YYYY-MM-DD
- 完成：
- 证据：
- 测试：
- 风险/阻塞：
- 需要协调：
- 明日计划：
```