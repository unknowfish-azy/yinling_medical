# 统一身份认证令牌设计方案

| 项目 | 内容 |
| --- | --- |
| 文档版本 | V1.0 |
| 编制日期 | 2026-12-15 |
| 状态 | **已评审通过**（2026-12-15，§14 八项决策按默认建议采纳）· 阶段 1、阶段 2 已实施（见 §16、§17） |
| 适用系统 | 银铃药守 yinling-medguard（后端 `com.example.ylysh` + 前端 `ylysh-web`） |
| 代码基线 | 分支 `poc/config-center`，提交 `f5965b0` |
| 关联文档 | [生产发布前最终检查清单](../../../docs/生产发布前最终检查清单_V1.0.md)、[移动端 UI 差异清单](../v2/mobile-ui-gap-analysis.md)、[KMS 集成设计](../security/kms-integration-design-2026-12-05.md) |
| 约束 | 跨模块兼容、安全合规、性能开销可控（三者同时满足，见 §3） |

---

## 1. 设计目标与范围

### 1.1 目标

1. **一套令牌模型覆盖全系统**：账号类（家属/老人/社区/管理员）、服务间、设备三类身份统一到同一套令牌规范；
2. **可续期**：解决当前 12 小时到期硬掉线、老人端被迫重新登录的问题；
3. **可吊销**：令牌泄露或改密后能立即失效，不依赖自然过期；
4. **可轮换**：签名密钥支持平滑轮换，不再"一把密钥用到底"；
5. **向后兼容**：改造期间旧令牌继续可用，灰度可回滚。

### 1.2 范围

| 在范围内 | 不在范围内 |
| --- | --- |
| 令牌结构、生成、校验、续期、吊销 | 账号注册与密码策略 |
| 五类身份（family / elder / community / admin / service）与设备签名 | 第三方 OAuth 登录（当前无） |
| 前后端令牌传输与存储约定 | 数据域授权规则本身（沿用 `AuthorizationService`） |
| 与 IoT、验收通知、密钥中转、MCP 等特殊通道的适配 | 网关/WAF 层限流策略 |

---

## 2. 现状梳理

### 2.1 令牌清单

| 令牌 | 签发入口 | 主体（sub） | 有效期 | 算法 | 密钥来源 | 位置 |
| --- | --- | --- | --- | --- | --- | --- |
| 家属 | `JwtUtil.generateFamily` | 家属账号 ID | 12h（`jwt.expire-hours` 默认 12） | HS256 | `jwt.secret` ← 环境变量 `JWT_SECRET` | `JwtUtil.java:81-83` |
| 老人 | `JwtUtil.generateElder` | 老人 ID | 同上 | HS256 | 同上 | `JwtUtil.java:86-88` |
| 社区 | `JwtUtil.generateCommunity` | 社区工作人员 ID | 同上 | HS256 | 同上 | `JwtUtil.java:91-93` |
| 管理员 | `JwtUtil.generateAdmin` | 管理员 ID | 同上 | HS256 | 同上 | `JwtUtil.java:96-98` |
| 服务间（验收通知） | 常量比对 `X-Acceptance-Token` | 无 | 不过期 | 对称常量 | 配置项 | `AuthInterceptor.java:198` |
| 服务间（密钥中转） | 常量比对 `X-Key-Relay-Token` | 无 | 不过期 | 对称常量 | 配置项 | `AuthInterceptor.java:241` |
| 平台直连（MCP） | 常量比对 `X-Mcp-Api-Key` | 绑定固定 family 账号 | 不过期 | 对称常量 | 配置项 | `AuthInterceptor.java:92` |
| 设备上报 | HMAC 签名（非令牌） | deviceSn | ±5 分钟时间窗 | HMAC-SHA256 | 设备 `deviceSecret` | `IotSignatureService.java:20-70` |

统一 JWT 的 payload 结构（`JwtUtil.java:100-110`）：

```text
jti      UUID 随机串
sub      主体 ID（字符串）
username 账号名
role     family | elder | community | admin
iat      签发时间
exp      过期时间
```

### 2.2 校验链路

| 环节 | 现状 | 位置 |
| --- | --- | --- |
| 注册范围 | `AuthInterceptor` 挂载 `/api/**`、`/acapi/**`，登录/注册路径显式放行 | `WebMvcConfig.java:32-51` |
| 取令牌 | `Authorization: Bearer <token>`，缺失即 401「未登录，请先登录」 | `AuthInterceptor.java:99-100` |
| 解析 | `JwtUtil.parse`，`JwtException` 一律 401 | `AuthInterceptor.java:103-108` |
| 吊销检查 | 以 `jti` 查黑名单，命中即 401「登录状态已失效」 | `AuthInterceptor.java:111` |
| 角色判定 | 读 `role` 声明；**无 `role` 的旧令牌默认按 family 处理** | `AuthInterceptor.java:114-121` |
| 路径隔离 | admin / community / elder / family 各自路径前缀互斥，越界返回 403 | `AuthInterceptor.java:124-190` |
| 特殊通道 | 验收通知 → 服务令牌或社区/管理员 Bearer；密钥中转 → 仅内部令牌；MCP → API Key；SOS/IoT → 拦截器放行、业务层自校验 | `AuthInterceptor.java:68-96` |
| 黑名单存储 | `SharedStateService`，key `ylysh:token:blacklist:<jti>`，TTL 默认 43200s | `TokenBlacklistService.java:19-47` |
| 设备签名 | 签名串 `deviceSn/timestamp/nonce/eventType/valueInt/valueText`，±5 分钟，nonce 落 `iot_report_nonce` 表去重，24h 清理 | `IotSignatureService.java:20-164`、`SecurityCleanupTask.java:17-49` |

### 2.3 前端令牌处理

| 项 | 现状 | 位置 |
| --- | --- | --- |
| 存储 | 按角色分四套 key（family / elder / community / admin），同时存 user 与 elders | `ylysh-web/src/utils/auth.js:2-15` |
| 注入 | `resolveToken()` 依据请求 URL 与当前 pathname 推断角色，再拼 `Authorization: Bearer` | `ylysh-web/src/api/request.js:35-58, 94-104` |
| 失效 | 401 时按接口角色清对应凭证并跳对应登录页（老人端跳 `/elder-login`） | `ylysh-web/src/api/request.js:120-143` |
| 路由守卫 | 依据本地 token 判断登录态，`ROLE` 常量集中定义 | `ylysh-web/src/router/index.js:5-10` |

### 2.4 兼容性与缺陷清单

| 编号 | 问题 | 现状证据 | 影响 |
| --- | --- | --- | --- |
| P1 | **无刷新机制**，12 小时到期即掉线 | `JwtUtil.java:38,108`；全仓无 refresh 接口 | 老人端长时间挂机需重新登录，用药提醒场景不可接受 |
| P2 | **单一对称密钥、无 `kid`、无轮换** | `JwtUtil.java:76-78` | 密钥一旦泄露，全站任意角色令牌可伪造；轮换必须全量下线 |
| P3 | **无 `iss` / `aud`**，令牌不带受众 | `JwtUtil.java:100-110` | 令牌跨端可携带，仅靠路径前缀兜底；新增端时隔离规则易漏 |
| P4 | 旧令牌无 `role` 时**默认按 family 放行** | `AuthInterceptor.java:114-121` | 兼容期存在越权面，需限期关闭 |
| P5 | 旧令牌无 `jti` **无法吊销** | `TokenBlacklistService.java:10-14` | 泄露后只能等自然过期 |
| P6 | 401/403 **语义混用**：账号停用返回 401 | `AuthInterceptor.java:152,171,225,230` | 前端无法区分「重新登录」与「账号被停用」 |
| P7 | **五套并行鉴权通道**，模型不统一 | `AuthInterceptor.java:68-96` | 每新增服务间调用都要加一种常量与分支 |
| P8 | 前端靠 URL **猜角色**取令牌 | `ylysh-web/src/api/request.js:35-58` | 多标签页同时登多角色时可能串号 |
| P9 | `sub` 语义随角色变化（family=账号 ID，elder=老人 ID） | `JwtUtil.java:81-88` | 下游授权必须按 `role` 二次解释，易出错 |
| P10 | 设备签名与账号令牌**时钟/错误码/密钥来源不一致** | `IotSignatureService.java:53-70` | 统一 SDK 与统一错误处理难以复用 |
| P11 | 令牌**无设备指纹与绑定** | 全仓无相关字段 | 令牌被复制到其他设备无法感知 |
| P12 | 黑名单 TTL 与令牌有效期强耦合（43200s） | `TokenBlacklistService.java:24-33` | 缩短 access 有效期后黑名单不再必要却仍写入 |

---

## 3. 设计约束与取舍

| 约束 | 具体要求 | 设计应对 | 取舍说明 |
| --- | --- | --- | --- |
| **跨模块兼容** | 改造期间 5 类身份、8 条通道全部可用；旧令牌不得立即失效 | `kid` 双密钥并存；`typ`/`aud` 缺失时按旧规则降级；前端四套 key 保留读取期；所有新能力由开关控制 | 兼容期最长 90 天，超期强制退出旧格式 |
| **安全** | 抗伪造、抗重放、可吊销、可轮换、最小权限 | 非对称算法可选（ES256）+ `kid`；refresh 单次使用与复用检测；`jti` 黑名单 + 用户级 `ver`；`scope` 最小授权 | HS256 保留为默认（性能与改造成本），ES256 作为高安全环境可选项 |
| **性能** | 校验不得引入每请求数据库访问；P99 增量 ≤ 2 ms | 对称校验内存完成（目标 < 0.1 ms）；公钥/密钥内存缓存；黑名单单次 `GET`；`scope` 不做每请求 DB 展开 | 不采用「每请求查用户/权限表」的在线自省方案 |

> 目标值均为设计指标，需在 §11 的压测中验证；未验证前不得作为验收结论。

---

## 4. 统一令牌规范

### 4.1 令牌分类

| 类型 | `typ` | 载体 | 默认有效期 | 用途 |
| --- | --- | --- | --- | --- |
| 访问令牌 | `access` | JWT（签名） | 2 小时 | 携带身份调用业务接口 |
| 刷新令牌 | `refresh` | 不透明随机串（服务端存储） | 家属/社区/管理员 7 天；老人端 30 天 | 换取新的访问令牌 |
| 服务令牌 | `service` | JWT（签名） | 24 小时 | 服务间调用（替代三个常量头） |
| 设备凭证 | `device` | 仍用 HMAC 签名 | 单次（±5 分钟窗口） | 设备上报，不改协议 |

> refresh 采用**不透明串**而非 JWT：服务端可即时失效、可单次使用、可检测重放；避免"长期令牌无法吊销"的根本缺陷。

### 4.2 JWT 结构

Header：

```json
{ "alg": "HS256", "typ": "JWT", "kid": "k-2026-12" }
```

Payload：

| 声明 | 必填 | 说明 | 与现状关系 |
| --- | --- | --- | --- |
| `iss` | 是 | 固定 `ylysh-medguard` | 新增 |
| `aud` | 是 | `family` / `elder` / `community` / `admin` / `service` | 新增（替代 P3） |
| `sub` | 是 | 主体 ID；**一律为账号或设备在各自域的 ID**，语义由 `aud` 定 | 沿用，补充语义约定（P9） |
| `role` | 是 | 与 `aud` 同值，保留冗余便于旧代码读取 | 沿用 |
| `scope` | 是 | 权限串数组，如 `["medication:write","alert:read"]` | 新增 |
| `typ` | 是 | `access` / `service` | 新增 |
| `ver` | 是 | 主体令牌版本号，改密/强制下线时递增 | 新增（实现"全端失效"） |
| `jti` | 是 | 随机 UUID，吊销键 | 沿用 |
| `iat` / `nbf` / `exp` | 是 | 签发 / 生效 / 过期 | 补 `nbf`（对齐设备时间窗） |
| `username` | 否 | 展示用账号名 | 沿用 |
| `did` | 否 | 设备指纹哈希（P11） | 新增，默认不强制 |

**禁止放入**：手机号、地址、姓名、角色明细权限表、任何密钥。`scope` 只放**粗粒度能力**，数据范围（能看哪几位老人）不进令牌，由 `AuthorizationService` 实时判定。

### 4.3 生成规则

1. 签名密钥由 `jwt.secret`（HS256）或 KMS 托管私钥（ES256）提供，**保留现状的生产强校验**（`JwtUtil.java:50-74`）：生产必须 ≥32 位随机值，禁止仓库占位值；
2. `kid` 取自配置项 `app.token.active-kid`，与密钥映射表 `app.token.keys.<kid>` 关联，支持新旧并存；
3. `jti` 使用 UUIDv4；
4. `ver` 来自账号表的 `token_version`（新增列，默认 0），改密/强制下线时 `+1`；
5. `scope` 由服务端按角色模板生成，不接受前端传参；
6. 签发与校验共用同一 `iss` 常量，避免多模块自行拼装。

### 4.4 有效期管理

| 身份 | access | refresh | 说明 |
| --- | --- | --- | --- |
| family | 2h | 7d | 原 12h 单令牌改为「短访问 + 长续期」 |
| community | 2h | 7d | 同家属 |
| admin | 1h | 12h | 管理端更短，敏感操作二次校验 |
| elder | 4h | 30d | 老人端交互低频，放宽访问期并显著延长续期 |
| service | 24h | 不提供 | 由部署清单注入，定期轮换 |

- 续期采用**滑动窗口**：refresh 每次使用即轮换（旧的立即作废），连续 7 天（老人端 30 天）未使用则失效；
- 访问令牌**不做服务端滑动续期**，避免每请求写存储；
- 时钟偏移容忍 ±60 秒（设备通道维持 ±5 分钟不变）。

### 4.5 加密算法

| 场景 | 算法 | 理由 |
| --- | --- | --- |
| 默认 | HS256（对称） | 校验 O(1) 内存完成，性能最优；现状已用，改造成本最低 |
| 高安全环境（可选） | ES256（非对称）+ `kid` | 校验方只需公钥，泄露私钥面收窄；为未来多服务校验预留 |
| refresh 存储 | 存 `SHA-256(refresh)`，不存明文 | 存储泄露不可直接使用 |
| 设备签名 | HMAC-SHA256（不变） | 设备侧算力与既有固件兼容 |

HTTPS 必选：令牌一律走 TLS，禁止在 URL query 携带（现状已满足，`AuthInterceptor` 只读 Header）。

### 4.6 刷新机制

```text
POST /api/auth/token/refresh
Body: { "refreshToken": "<opaque>" }

成功 200 → { accessToken, refreshToken(新), expiresIn }
失败 401 → { code: "TOKEN_REFRESH_INVALID", message: "登录已失效，请重新登录" }
```

规则：

1. refresh 单次使用，成功即作废旧值并返回新值（轮换）；
2. **复用检测**：同一 refresh 被第二次使用，判定为泄露 → 吊销该主体全部令牌（`ver +1`）并记安全审计；
3. 刷新时重新计算 `scope` 与 `ver`，权限收回可在下一次刷新生效；
4. 老人端允许"静默续期"（进入页面自动刷新），家属端允许"临期 5 分钟自动刷新"。

### 4.7 吊销

| 手段 | 粒度 | 触发 | 实现 |
| --- | --- | --- | --- |
| `jti` 黑名单 | 单令牌 | 主动退出登录、检测到 refresh 复用 | 沿用 `TokenBlacklistService`，TTL 改为「令牌剩余有效期」 |
| `ver` 版本号 | 主体全部令牌 | 改密、账号停用、强制下线、角色变更 | 令牌 `ver` 与账号表 `token_version` 不一致即 401 |
| refresh 删除 | 单设备 | 退出登录 | 删除服务端记录 |

> `ver` 校验需要读取账号版本号。为满足性能约束，版本号进入**进程内缓存（TTL 60s）**，最坏情况下线延迟 60 秒，换取零每请求 DB 访问。

---

## 5. 传输方式

### 5.1 统一约定

| 项 | 约定 |
| --- | --- |
| 主通道 | `Authorization: Bearer <access token>` |
| 刷新通道 | `POST /api/auth/token/refresh`，body 传 refresh（**不走 Header**，避免被日志采集） |
| 错误响应体 | `{ "code": "TOKEN_EXPIRED", "message": "...", "requestId": "..." }`，HTTP 状态码语义见 §6.3 |
| 禁止 | URL query、Cookie、Referer 可泄露的任何位置 |

### 5.2 特殊通道收敛

现状 5 套通道（P7）收敛为 2 类，其余保留但纳入统一模型：

| 通道 | 现状 | 目标 | 迁移方式 |
| --- | --- | --- | --- |
| 验收通知 | `X-Acceptance-Token` 常量 | **改用 `service` 令牌** | 兼容期双读：先认 `service` JWT，回退常量；常量下线在阶段 3 |
| 密钥中转 | `X-Key-Relay-Token` 常量 | **改用 `service` 令牌（`scope=keyrelay:proxy`）** | 同上 |
| MCP 直连 | `X-Mcp-Api-Key` 常量 | 保留（外部平台无法签发 JWT） | 增加与 `service` 令牌共存的校验顺序说明 |
| 设备上报 | HMAC 签名 | **保留**（协议不变） | 仅错误码与审计字段对齐 |
| SOS 匿名 | 拦截器放行 + 业务校验 | **保留**（安全需求：老人可能未登录） | 增加频率限制与审计，不要求令牌 |

---

## 6. 校验逻辑

### 6.1 校验顺序（固定）

```text
1. 通道识别（是否特殊通道 / 是否公开路径）
2. 令牌存在性         → 缺失 401 TOKEN_MISSING
3. 结构解析（base64/JSON）→ 失败 401 TOKEN_INVALID
4. kid 查找密钥       → 未知 kid 401 TOKEN_KEY_UNKNOWN
5. 签名校验           → 失败 401 TOKEN_SIGNATURE_INVALID
6. 时间校验（nbf/exp） → 过期 401 TOKEN_EXPIRED
7. 吊销检查（jti）     → 命中 401 TOKEN_REVOKED
8. 版本检查（ver）     → 不一致 401 TOKEN_REVOKED
9. 受众检查（aud）     → 不匹配 403 AUDIENCE_MISMATCH（旧令牌跳过）
10. 路径/角色隔离      → 越界 403 FORBIDDEN
11. 数据域授权         → 由 AuthorizationService 判定 403 DATA_SCOPE_DENIED
```

前 8 步在统一 `TokenVerifier` 内完成，拦截器只做 9~11 的编排；特殊通道在步骤 1 分流，不进入 JWT 流程。

### 6.2 降级与兼容

| 场景 | 处理 | 失效条件 |
| --- | --- | --- |
| 令牌无 `aud`（旧格式） | 按 `role` 推断受众，记审计 `legacy_token=true` | 阶段 3 结束后拒绝 |
| 令牌无 `jti`（最旧格式） | 跳过吊销检查 | 阶段 3 结束后拒绝 |
| 令牌无 `scope` | 按角色默认全量 scope（等价现状） | 阶段 3 结束后按最小集 |
| `kid` 未配置 | 回退默认密钥 | 不设失效期（保留应急） |

### 6.3 HTTP 语义约定（修正 P6）

| 状态码 | 语义 | 典型 code |
| --- | --- | --- |
| 401 | **未通过认证**：无令牌、过期、签名错、已吊销、账号停用 | `TOKEN_MISSING` / `TOKEN_EXPIRED` / `TOKEN_REVOKED` / `ACCOUNT_DISABLED` |
| 403 | **已认证但无权**：受众不符、角色越界、数据域不足、服务端权限不足 | `AUDIENCE_MISMATCH` / `FORBIDDEN` / `DATA_SCOPE_DENIED` |
| 429 | 触发频率限制（SOS、设备上报） | `RATE_LIMITED` |

> 变更点：账号停用由现状 401「该管理员账号已停用」（`AuthInterceptor.java:152`）改为 `401 + ACCOUNT_DISABLED`，前端据此提示"账号已停用"而非跳登录页。

---

## 7. 权限绑定规则

### 7.1 三元组模型

```text
identity = (aud, sub, ver)
permission = (scope[], role)
dataScope = 由 AuthorizationService 依据绑定关系实时计算（不入令牌）
```

| 层级 | 判定依据 | 位置 |
| --- | --- | --- |
| 身份与受众 | `aud` + `sub` + `ver` | 新增 `TokenVerifier` |
| 接口级 | 路径前缀 ↔ 受众映射（沿用现状规则） | `AuthInterceptor.java:124-190` |
| 能力级 | `scope` 声明 | 新增，方法级注解 `@RequireScope("medication:write")` |
| 数据级 | `AuthorizationService` 绑定关系与显式授权 | `AuthorizationService.java:362-409` 不变 |

### 7.2 路径 ↔ 受众映射

| 路径前缀 | 允许受众 | 现状 |
| --- | --- | --- |
| `/api/admin/**` | `admin` | 已隔离 |
| `/api/community/**` | `community`（部分仅社区管理员） | 已隔离 |
| `/api/elder/**`、`/api/auth/elder/**` | `elder` | 已隔离 |
| 其余 `/api/**` | `family` | 已隔离 |
| `/acapi/**` | `service` 或 `community`/`admin` | 已隔离（验收通知） |

### 7.3 老人端与服务端的特殊约定

- 老人端 `sub = elderId`：令牌只代表"这一位老人"，禁止代表其家属；
- 家属访问老人数据必须通过 `AuthorizationService` 的绑定校验（现状已实现，保持）；
- `service` 令牌必须带 `scope`，且默认**最小集**；无 `scope` 的服务令牌仅可调用白名单路径。

---

## 8. 各业务模块适配方案

| 模块 | 现状 | 改造点 | 开关 | 回滚 |
| --- | --- | --- | --- | --- |
| 家属登录 | `POST /api/auth/login` 签发 12h 令牌 | 返回 `accessToken` + `refreshToken`；保留 `token` 字段别名 | `app.token.dual-write=true` | 关闭开关即回旧格式 |
| 老人登录 | `POST /api/auth/elder/login` | 同家属；老人端 refresh 30d、静默续期 | 同上 | 同上 |
| 社区登录 | `POST /api/community/auth/login` | 同家属 | 同上 | 同上 |
| 管理员登录 | `POST /api/admin/auth/login` | access 1h + refresh 12h；敏感操作二次校验 | 同上 | 同上 |
| 拦截器 | 单拦截器承载全部逻辑 | 抽出 `TokenVerifier`；拦截器只编排；错误体统一 | `app.token.verifier=v2` | 切回 `v1` 走旧逻辑 |
| 黑名单 | `jti` + 固定 TTL | TTL 改为剩余有效期；新增 `ver` 校验 | `app.token.ver-check=true` | 关闭即只查 `jti` |
| 验收通知 | 常量头 | 接受 `service` JWT，回退常量 | `app.token.service-jwt=true` | 回退常量 |
| 密钥中转 | 常量头 | 同上（`scope=keyrelay:proxy`） | 同上 | 同上 |
| MCP | API Key 常量 | 保留，纳入统一审计字段 | 无 | 无 |
| IoT | HMAC + nonce 表 | 协议不变；错误码映射到统一表；审计字段统一 | 无 | 无 |
| SOS 匿名 | 放行 + 业务校验 | 增加限流与审计（`RATE_LIMITED`） | `app.sos.rate-limit` | 关闭限流 |
| 前端 | 四套 key + URL 猜角色 | 统一 `authStore`：按 `aud` 存令牌；`resolveToken` 改为按 API 声明而非 URL 推断 | `VITE_TOKEN_V2` | 关闭回旧逻辑 |
| 路由守卫 | 本地 token 判断 | 增加 `access` 临期自动刷新；失败统一跳对应登录页 | 同上 | 同上 |

> 所有开关默认 `false`（除双写外），按 §12 分阶段开启，每一阶段都可单独回滚。

---

## 9. 兼容性设计

| 兼容项 | 措施 | 期限 |
| --- | --- | --- |
| 旧令牌（无 `aud`/`scope`） | 按 `role` 降级推断，审计标记 | 90 天 |
| 最旧令牌（无 `jti`） | 跳过吊销检查，仅记审计 | 90 天 |
| 密钥轮换 | 新旧 `kid` 并存，`active-kid` 切换 | 常驻能力 |
| 登录响应字段 | 同时返回 `token`（旧）与 `accessToken`/`refreshToken`（新） | 90 天 |
| 前端存储 key | 旧 key 只读兼容，新 key 写入 | 90 天 |
| 常量服务通道 | 与新 `service` JWT 双读 | 阶段 3 下线 |
| 错误码 | 旧文案保留在 `message`，新增 `code` | 常驻 |

---

## 10. 安全设计

| 威胁 | 应对 |
| --- | --- |
| 令牌伪造 | HS256 强密钥校验（现状保留）+ ES256 可选 + `kid` 校验 |
| 令牌泄露 | 短 access（1~4h）+ `ver` 立即失效 + 泄露检测（refresh 复用） |
| 重放 | `nbf`/`exp` + 设备 nonce + 敏感操作二次校验 |
| 密钥硬编码 | 密钥只经环境变量 / KMS / CSMS 注入，禁止入库入镜像 |
| 越权 | `aud` + 路径隔离 + `scope` + 数据域授权四层 |
| 审计缺失 | 统一审计字段：`sub`/`aud`/`jti`/`kid`/`ip`/`path`/结果 |
| 暴力破解 | 沿用账号锁定（现状已实现），登录接口限流 |

**密钥管理**：继续沿用密钥中台（`AES-256-GCM` 两级 KEK/DEK，`KeyVaultCrypto.java:12-63`）；JWT 签名密钥建议纳入同一 KEK 体系托管，避免两套密钥来源。

---

## 11. 性能开销评估

| 环节 | 现状开销 | 目标开销 | 措施 |
| --- | --- | --- | --- |
| 签名校验 | HS256，内存计算 | < 0.1 ms | 密钥对象缓存，不每次重建 `SecretKey` |
| 吊销检查 | 每请求 1 次 `SharedStateService.get` | 1 次 GET（Redis 内网 < 0.5 ms） | 命中率优化：仅当 `jti` 存在才查（现状已如此） |
| 版本检查 | 无 | 0 次 DB（缓存 60s） | 进程内缓存 + 事件失效 |
| 刷新 | 无 | 仅在临期调用 | 前端临期 5 分钟才触发 |
| 端到端 | — | **P99 增量 ≤ 2 ms** | 上述合计 |

**需要压测验证的指标**：单实例 QPS 1000 下 `Authorization` 校验 CPU 占比、Redis GET P99、缓存穿透率。压测未通过则回退 §11 目标值。

---

## 12. 实施阶段（评审通过后启动）

| 阶段 | 交付 | 门禁 |
| --- | --- | --- |
| 阶段 0 | 本设计评审通过；决策点（§14）全部关闭 | 评审签字 |
| 阶段 1 | `TokenVerifier` + 统一错误码 + 单测；不开任何开关 | 单测覆盖 11 步校验顺序 —— **已完成**（见 §16） |
| 阶段 2 | refresh 接口 + 双写 + 前端适配；开关灰度（先 admin → community → family → elder） | 兼容矩阵全绿、可一键回滚 —— **已完成**（见 §17） |
| 阶段 3 | `service` 令牌替代常量通道；关闭旧格式接受；常量下线 | 90 天兼容期结束、审计 `legacy_token=0` |
| 阶段 4 | ES256 可选能力（按需） | 高安全环境验收 |

---

## 13. 测试策略

| 类型 | 覆盖点 |
| --- | --- |
| 单测 | 11 步校验各失败分支；`kid` 未知；`ver` 不一致；refresh 复用检测 |
| 集成 | 四端登录→调用→续期→退出的完整链路；黑名单生效；账号停用 |
| 兼容矩阵 | 旧令牌（无 `aud`/无 `jti`）/ 新令牌 / 双密钥 / 常量通道 两两组合 |
| 安全用例 | 篡改 payload、过期令牌、跨受众使用、refresh 重放、时钟偏移边界 |
| 性能 | §11 三项指标压测 |
| 回归 | 现有 `AuthInterceptorTest`、`AuthInterceptorMcpApiKeyTest`、`AuthInterceptorKeyRelayTest`、`AuthPathExclusionTest` 必须全绿 |

---

## 14. 待评审决策点

| 编号 | 决策点 | 选项 | 默认建议 |
| --- | --- | --- | --- |
| D1 | 是否引入 refresh token | ① 引入（长续期+可吊销）② 仅延长 access 至 24h | ①：②无法吊销，与安全约束冲突 |
| D2 | 算法 | ① 统一 HS256 ② HS256 + ES256 可选 | ②：保留迁移弹性 |
| D3 | refresh 存储 | ① `SharedStateService`（Redis）② 独立表 | ①：与现有黑名单同源，少一套存储 |
| D4 | `ver` 校验缓存 TTL | ① 60s ② 0（实时查库） | ①：满足性能约束，最坏延迟 60s |
| D5 | 老人端 access 时长 | ① 4h ② 2h（与家属一致） | ①：老人端交互低频 |
| D6 | 常量服务通道下线时间 | ① 阶段 3 立即 ② 保留一年 | ①：统一模型优先 |
| D7 | `scope` 命名规范 | ① `资源:动作` ② 层级点号 | ①：与现有路径风格一致 |
| D8 | MCP API Key 是否改造 | ① 保留常量 ② 改为 `service` 令牌 | ①：外部平台无法签发 JWT |

---

## 15. 附录

### A. 错误码表

| code | HTTP | 含义 | 前端处理 |
| --- | --- | --- | --- |
| `TOKEN_MISSING` | 401 | 未携带令牌 | 跳对应登录页 |
| `TOKEN_INVALID` | 401 | 结构损坏 | 清凭证 + 跳登录 |
| `TOKEN_EXPIRED` | 401 | 已过期 | 尝试 refresh，失败再跳登录 |
| `TOKEN_REVOKED` | 401 | 已吊销 / 版本失效 / 复用检测 | 清凭证 + 跳登录 |
| `TOKEN_SIGNATURE_INVALID` | 401 | 签名不通过 | 清凭证 + 跳登录 |
| `TOKEN_NOT_YET_VALID` | 401 | 尚未生效（`nbf` 在未来） | 校时后重试 |
| `ACCOUNT_DISABLED` | 401 | 账号停用 | 提示联系管理员，不跳登录 |
| `AUDIENCE_MISMATCH` | 403 | 受众不符 | 提示切换对应端 |
| `FORBIDDEN` | 403 | 角色越界 | 提示无权限 |
| `DATA_SCOPE_DENIED` | 403 | 数据域不足 | 提示无权限 |
| `TOKEN_REFRESH_INVALID` | 401 | refresh 无效/已用 | 跳登录 |
| `RATE_LIMITED` | 429 | 触发限流 | 提示稍后再试 |

### B. 与现状的字段对照

| 现状字段 | 新规范 | 兼容处理 |
| --- | --- | --- |
| `role` | `role` + `aud` | 双写，旧代码读 `role` |
| — | `scope` | 缺失时按角色默认集 |
| `jti` | `jti`（必填） | 缺失跳过吊销 |
| — | `ver` | 缺失视为 0 |
| `username` | 保留 | — |
| — | `iss` / `nbf` / `did` | 新增，校验可选 |

---

## 16. 阶段 1 实施记录

### 16.1 交付文件

| 文件 | 作用 |
| --- | --- |
| `security/token/TokenErrorCode.java` | 13 个统一错误码，含 HTTP 状态与默认文案（§15.A） |
| `security/token/TokenProperties.java` | `app.token.*` 配置：`mode`（默认 `v1`）、`active-kid`、`keys`、`issuer`、`clock-skew-seconds`、`verify-version`、`legacy-audience-inference` |
| `security/token/TokenVerificationException.java` | 携带错误码的校验异常 |
| `security/token/TokenVerificationResult.java` | 校验结果（`subjectId`/`role`/`audience`/`scopes`/`version`/`jti`/`kid`/`legacy`） |
| `security/token/TokenVerifier.java` | §6.1 第 1~8 步校验：存在性 → 结构 → kid → 签名 → 时间 → 吊销 → 版本 → 声明自洽 |
| `security/token/TokenVersionProvider.java` | 主体令牌版本号扩展点（阶段 2 接账号表 + 缓存） |
| `security/token/NoopTokenVersionProvider.java` | 阶段 1 占位实现，恒返回 0 |
| `src/test/java/.../security/token/TokenVerifierTest.java` | 16 个用例 |
| `TokenVerifierTest` | 覆盖：缺失、结构损坏、未知 kid、签名错、过期、`nbf` 未生效、黑名单命中、版本不一致、旧令牌推断受众、无 `jti` 跳过黑名单、完整声明解析、`scope` 字符串形式、非法角色、签发方不符、轮换 kid 通过、错误码与状态码 |

### 16.2 行为影响

- 拦截器**未改动**，`app.token.mode` 默认 `v1`，线上行为与改造前完全一致；
- 新增 Bean 不参与任何现有请求链路，仅在阶段 2 由开关启用；
- 现有鉴权用例回归：`AuthInterceptorTest`、`AuthPathExclusionTest`、`AuthInterceptorMcpApiKeyTest`、`AuthInterceptorKeyRelayTest` 共 17 例全部通过。

### 16.3 验证结果

| 项 | 命令 | 结果 |
| --- | --- | --- |
| 定向单测 | `mvn -o -B test -Dtest=TokenVerifierTest` | Tests run 16，Failures 0，Errors 0 |
| 鉴权回归 | `mvn -o -B test -Dtest=AuthInterceptorTest,AuthPathExclusionTest,AuthInterceptorMcpApiKeyTest,AuthInterceptorKeyRelayTest` | Tests run 17，Failures 0，Errors 0 |

> 记录于 2026-12-15。全量回归不在阶段 1 门禁内（阶段 2 开启开关前执行）。

### 16.4 阶段 2 待办

1. 账号表新增 `token_version`，实现真实 `TokenVersionProvider` + 60s 缓存；
2. `AuthInterceptor` 按 `app.token.mode` 切换到 `TokenVerifier`，统一错误响应体 `{code, message, requestId}`；
3. `/api/auth/token/refresh` 与四端登录的双写；
4. 前端 `authStore` 与临期自动续期。

---

## 17. 阶段 2 实施记录

状态：**已完成**（2026-12-15）。所有能力均由开关控制，默认值与阶段 1 相同，未开启时不改变任何现有行为。

### 17.1 交付文件

| 文件 | 作用 |
| --- | --- |
| `db/migration/V56__auth_token_version.sql` | `family_user` / `elder` / `community_user` / `admin_user` 新增 `token_version`（默认 0） |
| `entity/{FamilyUser,Elder,CommunityUser,AdminUser}.java` | 补充 `tokenVersion` 字段映射 |
| `security/token/CachedTokenVersionProvider.java` | 账号表版本号读取 + 进程内缓存（默认 60s）+ `bump`/`invalidate`（替换阶段 1 的 `NoopTokenVersionProvider`） |
| `security/token/TokenIssuer.java` | 新格式访问令牌签发：`iss`/`aud`/`role`/`scope`/`typ`/`ver`/`jti`/`nbf`/`kid`，按端区分有效期 |
| `security/token/RefreshTokenService.java` | 不透明刷新令牌：`SHA-256` 落库键、单次使用轮换、复用检测触发版本号自增 |
| `security/token/LoginTokenAssembler.java` | 登录响应双写装配（`accessToken`/`refreshToken`/`expiresIn`） |
| `controller/AuthTokenController.java` | `POST /api/auth/token/refresh`，失败返回 `{code, message, requestId}` |
| `config/AuthInterceptor.java` | 按 `app.token.mode` 分支：`v1` 原逻辑 / `v2` 走 `TokenVerifier`；403、账号停用统一错误码 |
| `config/WebMvcConfig.java` | 放行清单新增 `/api/auth/token/refresh`（换取令牌动作，本身无访问令牌） |
| `controller/{AuthController,AdminAuthController,CommunityAuthController}.java` | 四端登录响应双写；管理员/社区自助改密后递增版本号 |
| `controller/{AdminController,CommunityController}.java` | 重置密码、停用账号后递增版本号 |
| `src/main/resources/application.yml` | 新增 `app.token.*` 开关（默认全部关闭） |
| `ylysh-web/src/utils/auth.js` | 四端刷新令牌存储、`accessToken` 优先、按角色读写令牌 |
| `ylysh-web/src/api/request.js` | `VITE_TOKEN_V2` 开关、临期 5 分钟自动续期、401 续期后重放、`ACCOUNT_DISABLED` 不跳登录页 |

### 17.2 开关与回滚

| 开关 | 默认 | 打开后的行为 |
| --- | --- | --- |
| `app.token.mode`（`APP_TOKEN_MODE`） | `v1` | `v2` 时拦截器改用 `TokenVerifier`，错误体统一为 `{code, message, requestId, data}` |
| `app.token.dual-write`（`APP_TOKEN_DUAL_WRITE`） | `false` | 登录响应追加 `accessToken`/`expiresIn`（并在刷新开启时追加 `refreshToken`） |
| `app.token.refresh-enabled`（`APP_TOKEN_REFRESH_ENABLED`） | `false` | 开放 `/api/auth/token/refresh` |
| `app.token.verify-version`（`APP_TOKEN_VERIFY_VERSION`） | `false` | 校验令牌 `ver` 与账号表版本号一致，改密/停用后全端立即失效 |
| `app.token.ver-cache-ttl-seconds`（`APP_TOKEN_VER_CACHE_TTL`） | `60` | 版本号缓存时长，`0` 表示每次查库 |
| `VITE_TOKEN_V2`（前端） | 未设置 | `true` 时启用刷新令牌与临期自动续期 |

回滚：把上述开关改回默认即可，**无需回滚数据库**（`token_version` 列不参与旧逻辑）。前端回滚只需去掉 `VITE_TOKEN_V2`。

### 17.3 行为影响

- 默认全关：登录响应字段、错误响应体、令牌格式与改造前完全一致；新增的 `token_version` 列默认 0，旧令牌（无 `ver`）按 0 处理；
- `mode=v2` 后：缺令牌/过期/吊销等 401 携带 `code` 与 `requestId`；路径越界统一 `FORBIDDEN`；账号停用返回 `ACCOUNT_DISABLED`（前端提示但不跳登录页）；服务令牌调用业务接口返回 `AUDIENCE_MISMATCH`；
- 验收通知、密钥中转、SOS、IoT 四条特殊通道在两种模式下逻辑不变（阶段 3 收敛）；
- 版本号自增点：管理员自助改密、社区自助改密、管理员重置社区密码、社区管理员重置同社区密码、管理员/社区管理员停用账号。

### 17.4 验证结果

| 项 | 命令 | 结果 |
| --- | --- | --- |
| 新增令牌用例 | `mvn -o -B test -Dtest=CachedTokenVersionProviderTest,RefreshTokenServiceTest,TokenIssuerTest,AuthTokenControllerTest,AuthInterceptorTokenV2Test,TokenVerifierTest` | Tests run 38，Failures 0 |
| 鉴权与控制器回归 | `mvn -o -B test -Dtest=AuthInterceptorTest,AuthPathExclusionTest,AuthInterceptorKeyRelayTest,CredentialAdminAccessTest,AuthControllerPrivacyTest,AdminControllerCockpitTest,CommunityControllerTest` | Tests run 45，Failures 0 |
| 全量回归 | `mvn -o -B test -Dtest=!AuthInterceptorMcpApiKeyTest` | Tests run 1793，Failures 0，Errors 0，Skipped 2 |

> 全量回归排除 `AuthInterceptorMcpApiKeyTest`：MCP 直连鉴权已由并行任务迁移到 `AgentArtsInvocationService`，
> 拦截器不再处理 `X-Mcp-Api-Key`，该用例需随该任务收敛（本阶段未触碰其断言，只同步了构造参数）。

### 17.5 遗留与阶段 3 输入

1. `X-Acceptance-Token` / `X-Key-Relay-Token` 常量通道仍在用，需切换为 `service` 令牌后下线；
2. 旧格式令牌（无 `aud`/`jti`）仍接受，`legacy-audience-inference` 需在 90 天兼容期结束后关闭；
3. 退出登录只吊销访问令牌，刷新令牌记录仍保留至自然过期（设计 §4.7 的可选项，阶段 3 补齐）；
4. `scope` 目前只签发、不做每请求校验，数据范围仍由 `AuthorizationService` 判定。

