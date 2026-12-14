# 密钥安全审计与三层密钥管理架构重构方案

## 0. 文档信息

- 日期：2026-12-14
- 范围：本地 `C:\Users\33908\.claude\settings.json` 治理 + `E:\ICT\Medical` 密钥体系重构
- 状态：审计完成；方案待评审。**代码改造尚未开始**（按约定先文档后实施）
- 依据：只读审计证据（见第 8 节）
- 约束：中文注释；临时文件/构建产物不入库；所有代码改动需逐次授权

---

## 1. 审计结论

### 1.1 本地 `~/.claude/settings.json`

事实：

- `ANTHROPIC_AUTH_TOKEN` 明文存储（`sk-` 前缀，DeepSeek 通道），并含 `ANTHROPIC_BASE_URL=https://api.deepseek.com/anthropic`。
- 文件位于用户目录 `C:\Users\33908\.claude\`，不在 git 仓库内；`settings.local.json` 经核查仅含权限项，无密钥。
- `SKILLS_HOME=D:\ClaudeSkills`。

风险：明文密钥驻留磁盘；一旦目录被同步/备份/误拷贝即泄露；无轮换机制。

### 1.2 Medical 项目

正向事实：

- 生产配置均走环境变量占位（`application.yml:137/170/473/489` 等）。
- `service/LlmClientService.java` 支持多端点与私有 OpenAI 兼容（`fallbacks`/`routing`），具备 `test()`（:583-626）连通性探测与 `status()`（:644）；日志仅打印 label/model/endpoint，**未发现 apiKey 明文日志**。
- 全项目未发现密钥写盘或临时文件缓存逻辑。
- 已存在 `security/kms/*`（SecretProvider、KmsSecretProvider 等）及测试。

缺陷与风险清单：

| 编号 | 位置 | 问题 | 等级 |
|---|---|---|---|
| R-01 | `config/application-dev.yml:8` | 硬编码真实形态 GLM api-key（文件被 `.gitignore:40` 忽略，但磁盘存在） | 高 |
| R-02 | `.env:13` | `JWT_SECRET` 明文 dev 密钥（被 `.gitignore:31` 忽略） | 中 |
| R-03 | `application.yml:78` | JWT 默认弱密钥 `...change-me-please` | 中 |
| R-04 | `docker-compose.yml:44,85` | 默认 `change-me-in-production-please-32-bytes-min` | 中 |
| R-05 | `application-dev.yml:11-12` | dev 库 `root` + 空密码默认 | 中 |
| R-06 | `security/kms/KmsSecretProvider.java` | 仅 HTTP 拉取 + 进程内明文缓存；无 AES/主密钥字段 | 高（设计） |
| R-07 | 全项目 | `SecretProvider` 无任何业务注入点，KMS 处于「已建未接线」 | 高（落地） |
| R-08 | — | 无管理员密钥管理、密钥中转、在线轮换入口 | 高（能力） |

### 1.3 结论

现状为「环境变量直读 + 明文默认值 + 未接线的 KMS」，不满足三层架构与「禁止明文存储」要求，需按本方案重构。

---

## 2. 目标架构（三层）

- **用户层**：智能体/终端用户仅发起任务与使用平台能力，**不接触、不配置任何 API 密钥**。
- **管理层**：独立密钥管理中台，负责密钥加密存储、生命周期、密钥中转、模型管理、连接测试、审计。
- **任务层**：业务服务/Agent 运行时统一通过管理层中转获取授权，**不持有密钥**。

数据流：

```text
任务层 --(内部服务令牌 + credentialId)--> 管理层中转 --> 解密 --> 注入 Authorization --> 第三方模型
```

密钥全程不出管理层；任务层永远拿不到明文。

组件清单：

| 组件 | 职责 |
|---|---|
| key-admin | 管理端 Controller/Service（仅 ROLE_ADMIN） |
| key-vault | 加密存储（凭证表 + DEK/KEK） |
| key-relay | 密钥中转代理 |
| key-lifecycle | 状态机 + 定期清理调度 |
| key-audit | 操作与调用审计 |

---

## 3. 管理层密钥管理模块设计

### 3.1 数据模型

`sys_api_credential`：`id`、`name`、`provider`（官方/私有）、`channel`（llm/feishu/huawei/...）、`endpoint`、`model`、`secret_cipher`、`secret_mask`、`key_version`、`status`、`created_by`、`created_at`、`updated_at`、`last_used_at`、`remark`。

`sys_credential_audit`：`id`、`credential_id`、`action`（CREATE/UPDATE/ENABLE/DISABLE/DELETE/TEST/RELAY）、`operator`、`result`、`detail`、`created_at`。

迁移脚本纳入 `src/main/resources/db/migration/`。

### 3.2 加密存储

- 算法：AES-256-GCM，随机 12B IV + 16B tag，密文与 IV 一并落库。
- 两级密钥：KEK（主密钥，来源为环境变量 `KEY_VAULT_KEK` 或 KMS）包裹 DEK；DEK 包裹业务密钥。
- 落库仅 `secret_cipher` 与 `secret_mask`（形如 `sk-28a7****37`），**禁止任何明文**。
- 与现有 KMS 集成：将 `KmsSecretProvider` 明确为 KEK 来源并接线；业务侧改为注入 `SecretProvider` 取值。

### 3.3 生命周期状态机

创建 → 启用 →（禁用 ⇄ 启用）→ 删除。

- 禁用：立即停止中转，密文保留（可重新启用）。
- 删除：先禁用 → 异步擦除（3.7）→ 标记 `DELETED`（默认软删以保留审计，物理删除可配）。

### 3.4 密钥中转服务

- 统一 `RelayController`，由任务层持内部服务令牌 + `credentialId` 调用。
- 管理层按 id 取密文 → 解密 → 注入 `Authorization` → 转发第三方。
- 响应不回传密钥；支持限流与全量审计。

### 3.5 模型管理（官方/私有）

- 支持「官方模型」与「自定义私有模型」（endpoint + model + credential）。
- 连接测试：复用 `LlmClientService.test()` 思路，测试结果写审计；测试未通过不得置为启用。
- 有效性验证：周期性探测（周期可配），失败自动禁用并告警。

### 3.6 缓存与临时文件清理

- 内存缓存 TTL 可配，禁用即失效。
- `@Scheduled` 定期清理临时 TXT/导出/缓存目录，策略可配（保留天数/大小）。
- 不新增明文落盘；历史明文（`config/application-dev.yml`、`.env`）需迁移并清理。

### 3.7 删除无残留

- 删除 DEK（密文即不可解）+ 覆写/清空敏感字段。
- 清理：内存缓存、本地临时文件、审计敏感字段（仅留掩码）、日志（不记明文，已有约束）。
- 数据库可选物理删除，并同步清理备份。

### 3.8 权限隔离

- 管理层端点仅 `ROLE_ADMIN`（复用 `config/AuthInterceptor.java` 的管理端分支，新增路径规则）。
- 任务层仅持内部服务令牌，不能读取密文或明文。
- 普通用户（`ROLE_FAMILY`/`ROLE_ELDER`/`ROLE_COMMUNITY`）不可达管理层。

---

## 4. 本地 `settings.json` 治理方案

1. 迁移：`ANTHROPIC_AUTH_TOKEN` 移出文件 → 用户级环境变量或加密凭据库（Windows 凭据管理器/加密文件）。
2. 最小化：文件仅保留非敏感项（model、base_url、permissions）。
3. 权限收敛：确认仅当前用户可读写。
4. 残留排查：检查 `.claude/backups`、`shell-snapshots`、`paste-cache`、`file-history` 是否含该密钥。
5. 轮换建议：该密钥曾以明文存在，建议在 DeepSeek 侧轮换。

---

## 5. 分阶段实施计划

| 阶段 | 内容 | 交付 |
|---|---|---|
| 1 | 方案评审确认（本阶段） | 本文档 |
| 2 | 清理现有明文残留（`.env`、`config/application-dev.yml`、`settings.json`） | 清理记录 |
| 3 | 凭证表 + AES-GCM 加密 + 管理端 CRUD + 权限 | 代码 + 迁移脚本 |
| 4 | 中转服务 + `LlmClientService` 接入 | 代码 |
| 5 | 生命周期/定期清理/审计 + 连接测试 | 代码 |
| 6 | 全量验证与回归 | 验证报告 |

---

## 6. 验证方案

| 用例 | 步骤 | 预期 |
|---|---|---|
| V-01 明文扫描 | 全仓/磁盘扫描密钥模式 | 无明文密钥 |
| V-02 权限隔离 | 普通用户/未登录调用管理端点 | 403 |
| V-03 加密存储 | 查库凭证表 | 仅密文 + 掩码 |
| V-04 中转调用 | 任务层经中继调用 LLM | 成功，第三方鉴权正确 |
| V-05 连接测试 | 管理端执行 test | 返回状态/耗时/模型 |
| V-06 生命周期 | 禁用→调用失败；启用→恢复 | 符合状态机 |
| V-07 删除清理 | 删除后查库/缓存/临时文件 | 无明文与密文残留 |
| V-08 缓存清理 | 触发定期任务 | 临时文件按策略清除 |
| V-09 日志审计 | 检查运行日志 | 无密钥明文 |
| V-10 回归 | 现有 LLM/飞书/JWT 功能 | 无回归 |

---

## 7. 风险与回归

- 改造 `LlmClientService` 取 Key 路径可能影响现有调用：需保留环境变量直读兜底。
- 权限规则变更需回归 `AuthInterceptor` 角色矩阵（ROLE_FAMILY/ROLE_ELDER/ROLE_COMMUNITY/ROLE_ADMIN/ROLE_SERVICE）。
- 测试规范：JUnit5 + Mockito + MockMvc（`standaloneSetup` + `setControllerAdvice(new GlobalExceptionHandler())`）。
- 所有改动逐次授权；临时文件与构建产物不入库。

---

## 8. 附录：证据索引

- `C:\Users\33908\.claude\settings.json`：明文 `ANTHROPIC_AUTH_TOKEN`、`ANTHROPIC_BASE_URL`。
- `E:\ICT\Medical\config\application-dev.yml:8`：硬编码 GLM api-key。
- `E:\ICT\Medical\.env:13`：明文 `JWT_SECRET`。
- `E:\ICT\Medical\src\main\resources\application.yml:78,137,170,473,489`：JWT 默认值、LLM/飞书密钥占位。
- `E:\ICT\Medical\src\main\java\com\example\ylysh\security\kms\`：SecretProvider/KmsSecretProvider/KmsSecretProperties/KmsSecretConfiguration。
- `E:\ICT\Medical\src\main\java\com\example\ylysh\service\LlmProperties.java:22,29,31,33,99,115`。
- `E:\ICT\Medical\src\main\java\com\example\ylysh\service\LlmClientService.java:88-105,111,121,178-180,372-374,515-517,583-626,644`。
- `E:\ICT\Medical\src\main\java\com\example\ylysh\config\AuthInterceptor.java:87-192`。
- `E:\ICT\Medical\docs\security-audit\external-data-source-audit-2026-12-09.md`（既有审计）。
