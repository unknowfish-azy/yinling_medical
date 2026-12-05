# KMS 密钥接入设计与联调记录

- 版本：2026-12-05
- 目标：生产密钥不落 `.env`、不写入镜像、不出现在 `docker inspect`
- 当前状态：应用侧 Provider 与本地 KMS 网关联调完成；生产 KMS 资源/RAM 角色/网关地址待开通
- 代码：`src/main/java/com/example/ylysh/security/kms/`
- 测试：`src/test/java/com/example/ylysh/security/kms/KmsSecretProviderTest.java`（10 条通过）

## 一、方案选择

结合现有 [KMS/Vault 实施方案](../kms-vault-implementation-2026-12-05.md)，保留两条可切换路径：

| 模式 | 适用 | 优点 | 限制 |
| --- | --- | --- | --- |
| A. 初始化容器 + configtree | 阿里云 KMS Secrets Manager | 应用零改造，Spring 直接读取 `/run/secrets` | 依赖 `aliyun` CLI 与 RAM 角色 |
| B. 应用侧 KMS Gateway Provider | 已有内部 KMS 网关/跨云 | 可按需读取、缓存、失效、审计 | 需要网关提供 HTTP 接口 |

本次完成模式 B 的 Provider；模式 A 作为生产首选，二者不冲突：

```text
阿里云 KMS Secrets Manager
  ├─ 模式 A：secrets-init 容器 → /run/secrets → Spring configtree
  └─ 模式 B：KMS Gateway → KmsSecretProvider → SecretProvider 接口
```

## 二、接口契约

```http
GET {endpoint}/v1/secrets/{name}
Authorization: Bearer <gateway-token>
Accept: application/json
```

成功响应：

```json
{"name":"yinling/prod/jwt-secret","value":"<secret>","version":"ACSCurrent"}
```

约束：

- `name` 允许 `A-Z a-z 0-9 _ . / -`，长度 1–128；禁止 `..`、`?`、`#`。
- 非 200 一律失败；错误信息只包含名称与状态码，不返回响应体。
- 超时、连接失败、空值、非法 JSON 均抛 `KmsSecretException`。
- 缓存默认 10 分钟；轮换后调用 `invalidate(name)` 或重启。
- 不记录密钥值；日志与异常只保留名称。

## 三、配置

```yaml
security:
  kms:
    enabled: false          # 默认关闭，生产切换时开启
    endpoint: https://kms-gateway.internal
    token: ${KMS_GATEWAY_TOKEN:}
    timeout: 3s
    cache-ttl: 10m
```

装配规则：

- `security.kms.enabled=false`：不创建 Provider，现有环境变量注入保持不变。
- `security.kms.enabled=true`：创建 `SecretProvider`；endpoint 为空或 timeout 非法时启动失败（fail-fast）。
- `KmsSecretConfiguration` 使用 `@ConditionalOnProperty`，不会影响现有测试与本地启动。

## 四、代码结构

| 类 | 职责 |
| --- | --- |
| `SecretProvider` | 密钥读取抽象，业务只依赖接口 |
| `KmsSecretProvider` | HTTP 读取、缓存、失效、异常封装 |
| `KmsSecretProperties` | endpoint/token/timeout/cache-ttl |
| `KmsSecretConfiguration` | 条件装配，默认关闭 |
| `KmsSecretException` | 只含名称与状态码的异常 |

后续接入点（本次未改，避免影响现有启动链路）：

1. `JwtUtil` 的 `jwt.secret` 改为从 `SecretProvider` 读取；
2. 数据源密码通过 `SPRING_DATASOURCE_PASSWORD` 或自定义 `DataSource` 解析；
3. LLM Key 由 `LlmClientService` 从 Provider 读取；
4. 密钥轮换后调用 `invalidate` 或滚动重启。

## 五、本地联调结果

测试使用 JDK 内置 HTTP Server 模拟 KMS 网关，不依赖外网：

| 场景 | 结果 |
| --- | --- |
| 正常读取并携带 Bearer Token | 通过 |
| TTL 内缓存，重复读取只请求一次 | 通过 |
| TTL 过期后重新读取 | 通过 |
| 主动 `invalidate` 后读取新值 | 通过 |
| 404 返回 `KmsSecretException` | 通过 |
| 非法 JSON / 空值 | 通过 |
| 非法密钥名称不发起请求 | 通过 |
| 请求超时 | 通过 |
| endpoint 为空构造失败 | 通过 |

执行命令：

```bash
mvn -B "-Dtest=KmsSecretProviderTest" test
```

结果：`Tests run: 10, Failures: 0, Errors: 0, Skipped: 0`。

## 六、生产接入步骤

### 6.1 资源准备

1. 开通阿里云 KMS / Secrets Manager（与 ECS 同地域）。
2. 创建凭据：
   - `yinling/prod/jwt-secret`
   - `yinling/prod/db-password`
   - `yinling/prod/agent-llm-api-key`
3. 为 ECS 绑定 RAM 角色 `yinling-prod-kms-reader`，只授予 `kms:GetSecretValue`，禁止 List/Create/Delete/Put。
4. 部署 KMS Gateway 或使用初始化容器，确认网关地址与访问令牌。

### 6.2 切换

1. 先启用模式 A 或 B，保持旧 `.env` 作为回滚副本（权限 600）。
2. 设置 `security.kms.enabled=true` 与 endpoint/token。
3. 删除 `.env` 与 compose 中的 `JWT_SECRET/DB_PASSWORD/AGENT_LLM_API_KEY`。
4. 重启 API，验证：
   - `/actuator/health` 为 UP；
   - `docker inspect yinling-api --format '{{json .Config.Env}}'` 不含密钥；
   - 登录、数据库连接、LLM 调用正常。
5. 观察 24 小时，销毁 `.env.bak` 与旧密钥。

### 6.3 轮换

- JWT：KMS 新增版本 → 滚动重启 → 旧 token 失效公告。
- DB：KMS 新增版本 → `ALTER USER` → 重启 API → 验证 → 24 小时后禁用旧版本。
- LLM Key：供应商新建 → KMS 更新 → 重启 → 验证 → 禁用旧 Key。
- 轮换后必须 `invalidate` 缓存或滚动重启，避免 10 分钟旧值窗口。

## 七、回滚

1. 将 `security.kms.enabled` 改回 `false`；
2. 恢复上一版 `.env`（仅限受控主机，权限 600）；
3. 重启 API；
4. 确认健康检查与核心链路；
5. 保留 KMS 凭据，不删除，待问题定位后再切换。

回滚不等于恢复明文长期使用：24 小时内必须重新安排 KMS 接入。

## 八、验收与责任

| 项 | 标准 | 责任 |
| --- | --- | --- |
| Provider 单测 | 10/10 通过 | BE |
| 生产无明文密钥 | `docker inspect` 0 命中 | SEC |
| 启动 fail-fast | endpoint 缺失/超时启动失败 | BE |
| 轮换演练 | JWT/DB/LLM 各一次 | OPS + SEC |
| 回滚演练 | 5 分钟内恢复 | OPS |
| 审计 | KMS 调用可追溯 | SEC |

当前结论：**代码与本地联调完成；生产接入因 KMS 资源与 RAM 角色未就绪，状态为 IN_PROGRESS，不得宣称已完成生产 KMS 接入。**