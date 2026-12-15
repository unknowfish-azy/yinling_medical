# 密钥管理模块架构设计文档

## 0. 文档信息

- 日期：2026-12-15（v1.2，R-01 / R-03 高风险已解除）
- 模块：密钥管理中台（key-vault）
- 承载工程：`E:\ICT\Medical`（`com.example.ylysh`）
- 技术栈：Spring Boot 3.3.5、Java 17、MyBatis-Plus 3.5.7、MySQL 8、Flyway、Spring Cloud Alibaba（Nacos）
- 关联文档：[密钥安全审计与三层密钥管理架构重构方案](key-management-refactor-plan-2026-12-14.md)、[密钥安全重构验证报告](key-management-verification-report-2026-12-14.md)、[JaCoCo 覆盖率复核报告](key-management-jacoco-review-2026-12-15.md)
- 设计原则：密钥不出管理层、最小权限、默认关闭、密文落库、全链路审计、可观测、可扩展

---

## 1. 模块概述

密钥管理模块（key-vault）是平台的**管理层**核心，负责第三方模型 API 密钥的统一治理，解决历史「环境变量直读 + 明文默认值 + 未接线 KMS」的密钥散落问题。

### 1.1 目标

| 目标 | 说明 |
|---|---|
| 集中管理 | 管理员在统一入口添加、配置、启停、删除第三方密钥与自定义 URL |
| 加密存储 | 全链路 AES-256-GCM 加密，库内、日志、响应均无明文 |
| 密钥中转 | 任务层不持有密钥，统一经管理层按 `credentialId` 中转调用 |
| 生命周期 | 创建 → 启用 → 禁用/轮换 → 销毁，状态机可控 |
| 连接验证 | 上线前连接测试 + 周期性健康探测，失败自动禁用 |
| 审计可追溯 | 创建/更新/启停/删除/测试/中转全量留痕 |
| 残留清理 | 删除即擦除密文；临时文件按策略定期清理 |

### 1.2 术语

| 术语 | 含义 |
|---|---|
| KEK | 主密钥（Key Encryption Key），32 字节，来源环境变量 `KEY_VAULT_KEK` |
| DEK | 数据密钥（Data Encryption Key），每条凭证独立，被 KEK 包裹 |
| credentialId | 凭证主键，任务层仅持有该 ID，不接触密钥 |
| 管理层 | 密钥管理中台及其管理端接口 |
| 任务层 | 业务服务 / Agent 运行时，经中转获取模型能力 |

---

## 2. 核心功能边界

### 2.1 模块内（In Scope）

- 凭证 CRUD、启停、状态机与元数据查询
- 密钥加解密与掩码展示
- 连接测试（OpenAI 兼容 / Anthropic 协议探测）
- 密钥中转代理（注入 `Authorization` / `x-api-key`，透传响应）
- 周期性健康探测与自动禁用
- 临时文件定期清理
- 全量操作审计
- 一次性种子凭证迁移（历史明文密钥入库）

### 2.2 模块外（Out of Scope）

- 不接管平台自身的 JWT、数据库、对象存储等基础设施密钥
- 不实现计费、限流、配额（预留扩展点，见 9.3）
- 不缓存明文（每次中转现解，见 5.4）
- 不做密钥的物理删除（采用软删除 + 密文擦除，见 6.5）

### 2.3 能力边界决策

- **不做明文内存缓存**：避免明文驻留与「禁用即失效」复杂度，安全优先。
- **不做自动密钥生成**：第三方密钥由管理员录入，模块只负责安全存储与分发。
- **不做跨云 KMS 抽象**：KEK 来源当前为环境变量，预留 KMS 适配接口（见 9.3）。

---

## 3. 分层架构设计

### 3.1 三层权限架构

```text
┌──────────────┐   ① 内部服务令牌 + credentialId
│   任务层      │ ───────────────────────────────┐
│ Agent / 服务  │                                ▼
└──────────────┘                        ┌──────────────┐
                                        │   管理层      │
┌──────────────┐   ② ROLE_ADMIN        │  key-vault   │
│   管理端      │ ────────────────────▶ │ key-relay    │ ──▶ 第三方模型
│ 管理员控制台  │                        │ key-lifecycle│
└──────────────┘                        │ key-audit    │
                                        └──────────────┘
用户层（家属/老人/社区）：仅使用平台能力，不接触任何密钥
```

- **用户层**：不接触、不配置密钥，仅使用平台业务能力。
- **管理层**：`/api/admin/credentials/**` 仅 `ROLE_ADMIN`；负责密钥全生命周期。
- **任务层**：持内部服务令牌 + `credentialId` 调用 `/keyrelay/v1/proxy`，永不获得明文。

### 3.2 代码分层

| 层 | 组件 | 职责 |
|---|---|---|
| 接入层 | `CredentialAdminController` | 管理端路由、参数校验、`Result` 包装 |
| 接入层 | `CredentialRelayController` | 中转路由、状态与正文透传 |
| 鉴权层 | `AuthInterceptor` | `/api/admin/**` 管理员分支、`/keyrelay/**` 内部令牌分支 |
| 服务层 | `ApiCredentialService(+Impl)` | 凭证 CRUD、状态机、连接测试、中转解析、审计 |
| 服务层 | `CredentialRelayService(+Impl)` | 密钥注入与上游转发 |
| 加密层 | `KeyVaultCrypto` | AES-256-GCM 加解密、掩码 |
| 配置层 | `KeyVaultProperties` / `KeyVaultHealthProperties` / `KeyVaultCleanupProperties` | 配置绑定 |
| 装配层 | `KeyVaultConfiguration` | `@EnableConfigurationProperties` + 条件装配 |
| 数据层 | `ApiCredential` / `ApiCredentialAudit` + Mapper | 密文与审计持久化 |
| 调度层 | `CredentialHealthProbeTask` / `CredentialTempCleanupTask` | 周期探测与清理 |
| 初始化层 | `CredentialSeedRunner` | 一次性种子迁移 |

### 3.3 包结构

```text
com.example.ylysh
├── controller  CredentialAdminController, CredentialRelayController
├── service     ApiCredentialService, CredentialRelayService
├── service.impl ApiCredentialServiceImpl, CredentialRelayServiceImpl
├── entity      ApiCredential, ApiCredentialAudit
├── mapper      ApiCredentialMapper, ApiCredentialAuditMapper
├── dto         ApiCredentialRequest, ApiCredentialTestResult
├── security.vault
│   ├── KeyVaultProperties / KeyVaultHealthProperties / KeyVaultCleanupProperties
│   ├── KeyVaultConfiguration
│   ├── KeyVaultCrypto
│   ├── CredentialSeedRunner
│   ├── CredentialHealthProbeTask
│   └── CredentialTempCleanupTask
└── config      AuthInterceptor（管理端 / 中转鉴权分支）
```

---

## 4. 数据模型

### 4.1 `sys_api_credential`（凭证主表）

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | BIGINT PK | 凭证 ID（credentialId） |
| `name` | VARCHAR(64) | 凭证名称（管理员可读） |
| `provider` | VARCHAR(32) | `official` / `custom` |
| `channel` | VARCHAR(32) | 渠道：`llm` / `feishu` / `huawei` / ... |
| `endpoint` | VARCHAR(512) | 第三方接口地址 |
| `model` | VARCHAR(128) | 模型标识 |
| `secret_cipher` | VARCHAR(1024) | AES-GCM 密文（Base64，含 IV/Tag） |
| `dek_cipher` | VARCHAR(512) | 被 KEK 包裹的 DEK（Base64） |
| `secret_mask` | VARCHAR(64) | 掩码，形如 `sk-28a7****37` |
| `key_version` | INT | 密钥版本，轮换递增 |
| `status` | VARCHAR(16) | `ACTIVE` / `DISABLED` / `DELETED` |
| `last_used_at` | DATETIME | 最近一次中转时间 |
| `remark` / `created_by` / `created_at` / `updated_at` | — | 备注与审计字段 |

索引：`idx_channel_status(channel,status)`、`idx_provider(provider)`。

### 4.2 `sys_credential_audit`（审计表）

| 字段 | 说明 |
|---|---|
| `credential_id` | 凭证 ID |
| `action` | `CREATE/UPDATE/ENABLE/DISABLE/DELETE/TEST/RELAY` |
| `operator` | 操作人（管理端为 `admin:{userId}`，探测为 `system:health-check`） |
| `result` | `SUCCESS/FAIL` |
| `detail` | 明细（**禁止明文**，仅状态/版本/端点/掩码等非敏感信息） |
| `created_at` | 时间 |

索引：`idx_credential(credential_id)`、`idx_action(action)`。

迁移脚本：`src/main/resources/db/migration/V55__api_credential.sql`；回滚：`db/rollback/V55__api_credential.rollback.sql`。

---

## 5. 安全机制设计

### 5.1 加密存储

- 算法：**AES-256-GCM**（认证加密，防篡改）。
- 报文格式：`Base64(IV(12B) ‖ 密文 ‖ Tag(16B))`，IV 每次随机。
- 两级密钥：`KEK → DEK → 业务密钥`；每条凭证独立 DEK。
- KEK 来源：环境变量 `KEY_VAULT_KEK`（32 字节 Base64）；缺失或长度错误**启动即失败**，不静默降级。
- 落库仅 `secret_cipher`、`dek_cipher`、`secret_mask`，**禁止任何明文字段**。
- 掩码规则：保留首 7 位与末 2 位，其余打码；长度 ≤ 9 时整体打码。

### 5.2 访问权限控制

| 端点 | 身份 | 规则 |
|---|---|---|
| `/api/admin/credentials/**` | 管理端 | 仅 `ROLE_ADMIN` 放行；匿名 401，其他角色 403 |
| `/keyrelay/v1/proxy` | 任务层 | 仅内部令牌 `X-Key-Relay-Token`；未配置/不匹配一律 401 |
| 其他端点 | 用户层 | 不可达管理层与中转层 |

- 内部令牌比较使用 `MessageDigest.isEqual` 常量时间比较，防时序侧信道。
- 操作人取自登录态（`UserContext`），**不接受客户端传入**。
- 管理端接口不接受明文/密文回显：响应仅掩码与元数据。

### 5.3 操作审计日志

- 覆盖动作：`CREATE / UPDATE / ENABLE / DISABLE / DELETE / TEST / RELAY`。
- 记录内容：操作人、结果、时间、非敏感明细（如 `keyRotated=true`、`keyVersion=2`、`httpStatus=200`）。
- 约束：`detail` 与日志均**禁止写入密钥明文/密文**；测试用例 `CredentialLogSafetyTest` 固化该约束。
- 审计与业务同事务写入，保证「操作发生即有留痕」。

### 5.4 明文最小化

- 明文仅在 `resolve()` 返回的内存对象 `ResolvedCredential` 中存在，作用于单次请求。
- 不引入明文内存缓存；禁用/删除后下一次解析立即失败。
- 中转响应不回传密钥；第三方返回体原样透传。

### 5.5 传输与运行时

- 管理端与中转均建议置于内网/网关之后，HTTPS 终止由网关负责。
- KEK、内部令牌仅通过环境变量注入，不写入仓库与配置文件。
- 临时文件仅白名单目录、超保留期清理，不新增明文落盘。

---

## 6. 密钥全生命周期管理流程

### 6.1 状态机

```text
         create
           │
           ▼
      ┌─────────┐  test 通过 + enable   ┌────────┐
      │ DISABLED│ ─────────────────────▶ │ ACTIVE │
      └─────────┘ ◀───────────────────── └────────┘
           ▲            disable              │
           │                                 │ delete
           └─────────────────────────────────┘
                    DELETED（密文擦除）
```

### 6.2 生成（录入）

1. 管理员在管理端提交 `name/provider/channel/endpoint/model/secret`。
2. 服务端校验必填（名称、密钥），默认 `provider=custom`、`channel=llm`。
3. 生成新 DEK，加密业务密钥，落库密文与掩码，`status=DISABLED`，`keyVersion=1`。
4. 写 `CREATE` 审计。

### 6.3 存储

- 密文 + 掩码入库；KEK 仅存于环境变量。
- 数据层字段级 `@JsonIgnore`（`secretCipher`/`dekCipher`）防止序列化外泄。
- 列表/详情接口不返回密文字段。

### 6.4 分发（中转）

```text
任务层 ──(X-Key-Relay-Token, credentialId, path, body)──▶ CredentialRelayController
   │
   ▼
CredentialRelayService.relay
   ├─ ApiCredentialService.resolve(credentialId)   // 校验 ACTIVE + 解密
   ├─ 注入 Authorization: Bearer <secret> 或 x-api-key
   ├─ 转发第三方，透传 status / contentType / body
   └─ recordRelay(credentialId)                    // 更新 last_used_at + RELAY 审计
```

- 仅 `ACTIVE` 凭证可解析；禁用/删除立即失败。
- 密钥不出管理层，任务层仅见 `credentialId`。

### 6.5 轮换

- 更新时若传入新 `secret`：重新生成 DEK 加密，覆盖两段密文与掩码，`keyVersion + 1`。
- 未传 `secret` 时仅更新元数据，**不清空原密钥**。
- 写 `UPDATE` 审计，`detail` 记 `keyRotated` 与版本号。
- 轮换后旧密文不可用（DEK 已替换）。

### 6.6 销毁（删除）

1. 置 `status=DELETED`。
2. 清空 `dekCipher`、`secretCipher`、`secretMask`（密文不可解即等同彻底删除）。
3. 写 `DELETE` 审计（`cipher-erased,status=DELETED`）。
4. 列表/详情不再可见；解析与中转拒绝。
5. 关联临时文件按 6.7 策略清理。

### 6.7 定期清理与健康探测

| 任务 | 默认周期 | 行为 |
|---|---|---|
| `CredentialHealthProbeTask` | 每日 04:10 | 遍历 `ACTIVE` 凭证，失败自动置 `DISABLED` 并写审计；未配置地址跳过 |
| `CredentialTempCleanupTask` | 每日 04:20 | 白名单目录中超过保留天数（默认 7）的普通文件删除 |

---

## 7. 接口定义

### 7.1 管理端 `/api/admin/credentials`（仅 `ROLE_ADMIN`）

| 方法 | 路径 | 入参 | 出参 |
|---|---|---|---|
| POST | `/create` | `ApiCredentialRequest` | `Result<ApiCredential>`（不含密文） |
| PUT | `/{id}` | `ApiCredentialRequest` | `Result<ApiCredential>` |
| POST | `/{id}/status` | `{status: ACTIVE/DISABLED}` | `Result<ApiCredential>` |
| DELETE | `/{id}` | — | `Result<Void>` |
| POST | `/{id}/test` | — | `Result<ApiCredentialTestResult>` |
| GET | `/list?channel=` | 渠道（可空） | `Result<List<ApiCredential>>` |
| GET | `/{id}` | — | `Result<ApiCredential>` |

`ApiCredentialRequest`：`name`、`provider`、`channel`、`endpoint`、`model`、`secret`（`@JsonIgnore`）、`remark`。

### 7.2 中转端 `/keyrelay/v1/proxy`（仅内部令牌）

- `POST`，请求体 `RelayRequest{credentialId, path, method(默认 POST), body}`。
- 响应：`ResponseEntity<String>`，原样透传第三方状态码、`Content-Type` 与正文。
- 鉴权头：`X-Key-Relay-Token`（常量时间比较）。

### 7.3 连接测试探测协议

| 顺序 | 协议 | 端点 | 鉴权头 |
|---|---|---|---|
| 1 | OpenAI 兼容 | `{endpoint}/chat/completions` | `Authorization: Bearer` |
| 2 | Anthropic（404 回退） | `{endpoint}/messages` | `x-api-key` |

结果：`ApiCredentialTestResult{success, httpStatus, costMs, message}`，并写 `TEST` 审计。

---

## 8. 部署架构

### 8.1 拓扑

```text
                    ┌───────────────────────────────┐
  管理员 ─HTTPS────▶ │ 网关（HTTPS 终止 / 限流）      │
                    └───────────────┬───────────────┘
                                    │ 内网
                    ┌───────────────▼───────────────┐
                    │  Medical 服务（无状态，多实例） │
                    │  key-admin / key-relay        │
                    │  key-lifecycle / key-audit    │
                    └───────┬───────────────┬───────┘
                            │               │
                     ┌──────▼─────┐   ┌─────▼──────┐
                     │ MySQL 8    │   │ 第三方模型  │
                     │ 主 / 从    │   │ DeepSeek/… │
                     └────────────┘   └────────────┘
```

- 服务无状态，可水平扩展；KEK/令牌由编排平台按实例注入。
- MySQL 建议主从 + 定期备份；备份需加密存储。
- 定时任务在多实例下需避免重复执行（见 9.2）。

### 8.2 配置项

```yaml
security:
  key-vault:
    enabled: ${KEY_VAULT_ENABLED:false}
    kek: ${KEY_VAULT_KEK:}
    relay-token: ${KEY_VAULT_RELAY_TOKEN:}
    seed-api-key: ${KEY_VAULT_SEED_API_KEY:}
    seed-name: ${KEY_VAULT_SEED_NAME:migrated-settings}
    seed-endpoint: ${KEY_VAULT_SEED_ENDPOINT:}
    seed-model: ${KEY_VAULT_SEED_MODEL:}
    health:
      enabled: ${KEY_VAULT_HEALTH_ENABLED:true}
      cron: ${KEY_VAULT_HEALTH_CRON:0 10 4 * * ?}
    cleanup:
      enabled: ${KEY_VAULT_CLEANUP_ENABLED:true}
      cron: ${KEY_VAULT_CLEANUP_CRON:0 20 4 * * ?}
      retention-days: ${KEY_VAULT_CLEANUP_RETENTION_DAYS:7}
      directories: []
```

约束：`enabled=true` 时必须提供合法 `KEY_VAULT_KEK`，否则启动失败。

---

## 9. 可扩展性与可维护性

### 9.1 扩展点

| 扩展点 | 当前实现 | 扩展方式 |
|---|---|---|
| 渠道 | `channel` 字符串（llm/feishu/huawei/...） | 新增渠道常量 + 对应中转协议适配器，无需改表 |
| 协议适配器 | 连接测试的 chat/messages 双探测 | 抽象 `ProbeProtocol`，按 endpoint 选择 |
| KEK 来源 | 环境变量 | 抽象 `KeySupplier`，接入 KMS / Vault |
| 限流配额 | 未实现 | 在 `CredentialRelayService` 前置限流组件 |
| 物理删除 | 软删除 | 增加 `physical-delete` 开关 + 归档任务 |

### 9.2 可维护性

- 所有 Bean 条件装配（`@ConditionalOnProperty`），关闭开关不影响存量功能。
- 分层清晰、中文注释、构造器注入、参数化 SQL。
- 定时任务建议后续引入分布式锁/单实例执行，避免多副本重复探测与清理。
- 统一响应 `Result`，错误提示中文。

### 9.3 可观测性

- 健康探测/清理任务输出 INFO/WARN 日志（不含密钥）。
- 审计表可支撑「谁、何时、对哪个凭证、做了什么、结果如何」的追溯查询。

---

## 10. 性能指标要求

| 指标 | 要求 | 说明 |
|---|---|---|
| 加解密（单次） | p95 < 1 ms | AES-256-GCM 本地运算 |
| 中转额外开销 | p95 < 20 ms（不含上游） | 解密 + 转发封装 |
| 中转端到端 | p95 < 1.5 s | 依赖上游模型响应 |
| 管理端列表 | p95 < 100 ms | 不含密文字段 |
| 连接测试超时 | ≤ 10 s | 单次探测，双协议回退各 10 s 上限 |
| 健康探测 | 单凭证 ≤ 10 s，错峰执行 | 避免集中触发 |
| 审计写入 | 与业务同事务，不额外阻塞 | 失败回滚 |

---

## 11. 灾备与高可用方案

### 11.1 高可用

- 服务无状态，多实例部署，任一实例可处理管理端与中转请求。
- MySQL 主从切换时服务自动重连；密文与 KEK 分离，数据库泄露不导致明文泄露。
- 定时任务分布式锁，保证单实例执行。

### 11.2 备份与恢复

- 数据库每日全量 + 增量备份，备份文件加密存储，保留周期 ≥ 30 天。
- KEK 独立备份于 KMS / 密钥托管，与数据库备份**分离保存**（避免同时泄露即可解密）。
- 每季度执行恢复演练：仅凭备份 + KEK 可还原密文并解析。

### 11.3 故障场景

| 场景 | 处置 |
|---|---|
| KEK 丢失 | 已存密文不可解，需从独立备份恢复 KEK；否则相关凭证需重新录入 |
| 第三方密钥失效 | 健康探测自动禁用并告警，管理员重录后启用 |
| 中转上游不可达 | 抛出异常并透传，任务层降级（重试/切换凭证） |
| 审计写入失败 | 与业务同事务回滚，避免「有操作无留痕」 |

---

## 12. 安全合规要求

| 合规项 | 设计落点 |
|---|---|
| 敏感数据加密存储 | AES-256-GCM 密文落库，KEK/DEK 两级，库内无明文 |
| 传输安全 | 网关 HTTPS；内网调用；令牌常量时间比较 |
| 访问权限控制 | 管理端仅 `ROLE_ADMIN`；中转仅内部令牌；任务层无密钥 |
| 最小权限 | 任务层仅持 `credentialId`；响应不回显密文 |
| 操作审计日志 | 七类动作全量留痕，含操作人/结果/时间，明细脱敏 |
| 密钥轮换 | 更新即轮换并递增版本，旧密钥不可用 |
| 销毁无残留 | 删除擦除密文 + 掩码，临时文件定期清理 |
| 默认安全 | 模块默认关闭；KEK 缺失即启动失败，不静默降级 |
| 密钥分离 | KEK 与数据分离存储，备份分离 |

---

## 13. 测试策略

### 13.1 单元测试

- 加密：`KeyVaultCryptoTest`（往返、独立 DEK、KEK 不匹配、篡改、掩码、非法 KEK、非法密文）。
- 服务：`ApiCredentialServiceImplTest`（CRUD、生命周期、删除擦除、更新轮换与「不传密钥不轮换」、列表排除 `DELETED` + `channel` 过滤、元数据正常返回与拒绝删除/缺失、状态审计、缺省值与 trim、解析约束、中转审计）。
- 连接测试：`ApiCredentialConnectionTest`（成功、404 回退、401 失败、空地址、上游不可达、端点尾斜杠）。
- 中转：`CredentialRelayServiceImplTest`（注入、透传、401、异常、不可达、方法归一化、空正文不带 Content-Type）。
- 控制器：`CredentialAdminControllerTest`、`CredentialRelayControllerTest`。
- 鉴权：`AuthInterceptorKeyRelayTest`（未配置/无效/有效令牌、常量时间比较）、`CredentialAdminAccessTest`（匿名/家属/社区/管理员）。
- 调度：`CredentialHealthProbeTaskTest`（状态与地址过滤、成功/失败、`test` 与 `changeStatus` 异常隔离、空列表、失败日志脱敏）、`CredentialTempCleanupTaskTest`（开关、保留期、子目录递归、默认白名单目录、禁用）。
- 装配：`KeyVaultConfigurationTest`（KMS 命中优先、provider 缺失回退、密钥名缺失/空白回退、无 KEK 返回 null）。
- 初始化：`CredentialSeedRunnerTest`（空种子、非空跳过、迁入、缺 KEK 失败）。
- 日志：`CredentialLogSafetyTest`。

### 13.2 覆盖率指标（JaCoCo 0.8.12）

核心 9 类聚合：**行 92.1%、分支 81.1%、指令 92.9%、方法 94.2%**（原高风险 R-01 / R-03 已解除；聚合值因并行改动新增代码而回落，见第 14 章）。

| 类 | 行 | 分支 |
|---|---|---|
| `KeyVaultCrypto` | 96.3% | 90.0% |
| `CredentialSeedRunner` | 100% | 100% |
| `CredentialHealthProbeTask` | 100% | 100% |
| `CredentialTempCleanupTask` | 73.1% | 75.0% |
| `ApiCredentialServiceImpl` | 96.7% | 80.8% |
| `CredentialRelayServiceImpl` | 95.5% | 72.2% |
| `CredentialAdminController` | 88.9% | — |
| `CredentialRelayController` | 90.0% | 57.1% |
| `KeyVaultConfiguration` | 71.4% | 100% |

详见第 14 章与[覆盖率复核报告](key-management-jacoco-review-2026-12-15.md)。

### 13.3 集成测试

- `KeyManagementIntegrationTest`：真实加密层 + 服务层 + 中转层 + 控制器，内存态持久化 + 本地 stub 上游，覆盖正常链路、异常场景与边界条件。

### 13.4 验证用例映射

| 用例 | 覆盖 |
|---|---|
| V-01 明文扫描 | 仓库无明文密钥 |
| V-02 权限隔离 | 匿名/非管理员不可达管理端 |
| V-03 加密存储 | 仅密文 + 掩码 |
| V-04 中转调用 | 注入正确、透传正确 |
| V-05 连接测试 | 状态/耗时/回退 |
| V-06 生命周期 | 状态机约束 |
| V-07 删除清理 | 密文擦除 |
| V-08 缓存清理 | 临时文件策略 |
| V-09 日志审计 | 无明文 |
| V-10 回归 | 全量测试通过 |

---

## 14. JaCoCo 覆盖率复核与高风险区域

> 本章数据来自 JaCoCo 0.8.12 实测，完整明细见附件[密钥管理模块 JaCoCo 覆盖率复核报告](key-management-jacoco-review-2026-12-15.md)。

### 14.1 复核概述

- 方式：JaCoCo agent 插桩运行 14 个密钥管理测试类（含集成测试），解析 `target/site/jacoco/jacoco.xml`。
- 结果：91 项测试通过，0 失败；核心类聚合行覆盖 92.1%、分支 81.1%。
- 达标线：核心类行 ≥ 95%、分支 ≥ 85%。原高风险 R-01（列表过滤）、R-03（KEK 来源选择）已补测解除；聚合值回落源于并行改动新增的校验 / 白名单逻辑尚未同步补测，剩余差距集中在 `update` 字段空值分支、清理任务与中转层边角路径。

### 14.2 未覆盖路径与架构一致性

| 区域 | 覆盖现状 | 架构设计目标 | 差距 |
|---|---|---|---|
| `ApiCredentialServiceImpl#list` | 4 / 4 行，4 / 4 分支（已补测） | 列表不得返回 `DELETED`，按 `channel` 过滤 | **无**：已验证排除 `DELETED`、`channel` 非空过滤、null/空白不过滤 |
| `ApiCredentialServiceImpl#update` | 24 / 26 行，19 / 28 分支 | 未传 `secret` 不得清空密钥（6.5） | `secret` 分支已验证，其余字段空值分支缺失 |
| `ApiCredentialServiceImpl#getMeta` | 1 / 1 行（已补测） | 详情不返回密文（6.3） | **无**：正常返回路径已验证 |
| `KeyVaultConfiguration#resolveKek` | 4 / 4 行，6 / 6 分支（已补测） | KMS 优先、回退环境变量（5.1） | **无**：KMS 命中、provider 缺失、名称缺失/空白、无 KEK 均验证 |
| `CredentialRelayServiceImpl#relay` | 20 / 21 行，13 / 18 分支 | 仅 `ACTIVE` 可解析（6.4） | `endpoint == null`、`method` 缺省分支缺失 |
| `CredentialTempCleanupTask#cleanDirectory` | 14 / 18 行，5 / 6 分支 | 超期清理、失败降级（6.7） | `IOException` 分支缺失；新增 `isExpired`/`cleanRootTempFiles` 亦待补 |
| `CredentialRelayController#proxy` | 8 / 8 行，1 / 2 分支 | 状态与正文透传（7.2） | `Content-Type` 分支缺失 |

### 14.3 高风险区域与优化建议

| 编号 | 区域 | 风险 | 建议 / 处置 |
|---|---|---|---|
| R-01 | `ApiCredentialServiceImpl#list` | ~~高~~ **已解除** | 已补测：排除 `DELETED` + `channel` 过滤（4/4 行、4/4 分支） |
| R-02 | `ApiCredentialServiceImpl#update` 空值分支 | 高 | 补字段空值分支矩阵，重点验证不误清空密钥 |
| R-03 | `KeyVaultConfiguration#resolveKek` | ~~高~~ **已解除** | 已补测：KMS 可用 / provider 不可用 / 名称缺失或空白 / 无 KEK（4/4 行、6/6 分支） |
| R-04 | `CredentialRelayServiceImpl#relay` endpoint 空值 | 高 | 补 `endpoint == null` 与 `method` 缺省用例 |
| R-05 | `CredentialTempCleanupTask` 异常分支 | 中 | 以可注入 `FileSystem` 或集成测试覆盖失败降级 |
| R-06 | `CredentialRelayController` Content-Type | 中 | 补非空与非法值用例 |
| R-07 | `AuthInterceptor#handleKeyRelay` 未配置分支 | 中 | 补断言 401 的用例 |
| R-08 | `KeyVaultCrypto#encryptWith` 兜底 | 低 | 接受残余风险（正常路径无法触发） |

### 14.4 架构优化建议

1. **列表查询可测性**：`list` 的过滤条件已通过对 `LambdaQueryWrapper` 的 SQL 段与参数断言完成验证；若后续字段扩充，建议抽出可单测的谓词构造方法（如 `buildVisibleQuery(channel)`）以降低回归成本。
2. **KEK 来源可测性**（已完成）：`resolveKek` 已由 `KeyVaultConfigurationTest` 直接调用覆盖；后续接入真实 KMS 时保持该用例为回归基线。
3. **字段更新策略显式化**：`update` 的多字段空值分支建议以「字段级补丁」语义固化（仅非空字段生效），并通过参数化测试覆盖矩阵，避免后续字段扩充时回归。
4. **残余风险接受**：`encryptWith` 的 `GeneralSecurityException` 兜底、`cleanDirectory` 的 `IOException` 分支在单元测试中难以自然触发，建议纳入故障演练或集成测试，并在报告中标注残余风险。

### 14.5 一致性声明

本章与[覆盖率复核报告](key-management-jacoco-review-2026-12-15.md)、`target/site/jacoco/jacoco.xml` 数据一致；第 1-12 章的架构设计未因复核结果发生变更，仅第 13、14 章补充了测试与覆盖率约束。
