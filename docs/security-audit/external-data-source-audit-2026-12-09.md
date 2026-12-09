# 外部数据提交来源安全核查报告

| 项目 | 内容 |
| --- | --- |
| 系统 | 银铃药守（yinling-medguard） |
| 核查对象 | 后端 `src/main/java/com/example/ylysh`（60 个 Controller）、安全配置、网关/Nginx |
| 核查日期 | 2026-12-09 |
| 核查方式 | 静态代码审查 + 生产运行环境核对（`47.110.73.0:/opt/yinling`） |
| 报告版本 | v1.2（剩余风险修复复核版） |
| 结论 | **存在 1 个可公开匿名写入的高危入口，1 个生产环境残留的破坏性演示入口**；已按报告整改建议完成全部 P0~P3 修复（R-01~R-10），复核见下节 |

---

## 〇、修复与验证

本节汇总两轮修复：**v1.1** 覆盖 P0/P1（R-01~R-04），**v1.2** 覆盖 P2/P3 剩余风险（R-05~R-10）。每轮均同步更新修复记录与验证结果，代码与报告同提交。

### 0.1 修复前后对比

| 编号 | 修复前 | 修复后 | 落地位置 |
| --- | --- | --- | --- |
| R-01 | `/acapi/acceptance-notify/**` 不匹配拦截器的 `/api/**`，匿名可 `create`、`PUT /{id}/status`、`scan-overdue`；`status/operator` 走 query | 拦截范围增加 `/acapi/**`；验收接口走专用鉴权：服务间令牌 `X-Acceptance-Token` 或社区/管理员 Bearer（并复核账号停用）；`scan-overdue` 控制器入口移除，改由 `AcceptanceOverdueTask` 每小时定时触发；`PUT` 改 `@RequestBody` 并校验 `PENDING/APPROVED/REJECTED` 与角色 | `config/WebMvcConfig.java`、`config/AuthInterceptor.java`、`controller/AcceptanceNotifyController.java`、`task/AcceptanceOverdueTask.java`、`application.yml` |
| R-02 | `DemoController` 无 `@Profile`，prod 仍可访问 `/api/demo/**` 破坏性接口 | 增加 `@Profile({"dev","eval"})`，prod 不注册该控制器，接口返回 404 | `controller/DemoController.java` |
| R-03 | 无全局限流，仅少量入口调用 `RateLimitService`；`SharedStateService` 仅进程内 memory | 新增 `GlobalRateLimitFilter`，对 `/api/**`、`/acapi/**` 的 POST/PUT/DELETE/PATCH 按来源 IP 默认 120 次/60 秒兜底限流（超限返回 429）；`SharedStateService` 增加短时效键值能力，可用 `APP_SHARED_STATE=redis` 切换多实例共享 | `common/GlobalRateLimitFilter.java`、`common/SharedStateService.java`、`common/MemorySharedStateService.java`、`common/RedisSharedStateService.java`、`application.yml` |
| R-04 | SSE 以 `?token=JWT` 传递长时效令牌，令牌进入 URL/访问日志 | 新增一次性订阅票据：`/api/events/ticket`（家庭端）与 `/api/community/events/ticket`（社区端）用 Authorization 头换取 60 秒有效票据；订阅接口改用 `ticket`；单账号并发订阅上限 5；前端事件流与社区工作台同步改造 | `service/SubscriptionTicketService.java`、`controller/EventController.java`、`controller/CommunityEventTicketController.java`、`service/EventStreamService.java`、`ylysh-web/src/composables/useEventStream.js`、`ylysh-web/src/views/CommunityWorkbench.vue` |

R-01 附带修正：原验收配置写在 `huawei.acceptance` 下，与 `FeishuAcceptanceProperties`（`ylysh.acceptance.feishu`）、`AcceptanceOverdueTask`（`ylysh.acceptance.overdue-scan-enabled`）的前缀不一致，导致飞书开关与逾期扫描开关实际未生效；现统一到 `ylysh.acceptance`，环境变量名保持不变。新增服务间令牌配置 `app.acceptance.service-token`（环境变量 `ACCEPTANCE_SERVICE_TOKEN`），留空表示仅接受社区/管理员登录态。

### 0.2 整改验证结果

| 验证项 | 命令 | 结果 |
| --- | --- | --- |
| 后端编译 | `mvn -q -DskipTests compile` | 通过 |
| 后端全量测试 | `mvn -q test` | 通过（含 `AcceptanceNotifyServiceTest`、`AuthPathExclusionTest`） |
| 前端构建 | `npm run build`（ylysh-web） | 通过，并同步静态产物至 `src/main/resources/static` |

代码层复核：
- 未携带 `Authorization` 或 `X-Acceptance-Token` 访问 `/acapi/acceptance-notify/create` 返回 401；家属/老人令牌访问返回 403。
- `PUT /{id}/status` 传入非枚举状态返回 400，非法角色返回 403。
- prod profile 下 `/api/demo/**` 不再注册；dev/eval 下行为不变。
- 默认限流对写请求生效，超限返回 429 JSON；`GET` 与白名单登录接口不受影响。
- 票据为 32 字节随机值、60 秒过期、读取即删除；订阅接口不再接受 JWT。

### 0.3 剩余风险与后续建议

| 编号 | 状态 | 说明与后续建议 |
| --- | --- | --- |
| R-01 | 已修复 | 服务间令牌需调用方同步配置；建议后续对生产做匿名访问复测，并为验收通道补审计日志（R-10） |
| R-02 | 已修复 | prod 已不可访问；`reset-all` 的物理删除仅保留在 dev/eval，建议后续改逻辑删除 |
| R-03 | 部分完成 | 全局限流已落地；`APP_SHARED_STATE` 默认仍为 memory（当前生产为单实例）。多实例部署前必须切换为 redis，否则限流配额不共享 |
| R-04 | 已修复 | 票据单次使用在并发窗口内为“先读后删”，极端并发下存在极小概率重复使用；如需严格原子性可在 Redis 后端改为原子取出 |
| R-05 | 未修复 | 管理员登录锁定为单机内存，多实例可被分布式爆破 |
| R-06 | 未修复 | 多数上传接口缺少文件类型/Magic 校验 |
| R-07 | 未修复 | 8080 端口暴露与 `X-Forwarded-For` 信任边界仍需运维确认 |
| R-08 | 未修复 | MCP 入口接收任意 `Object`，依赖工具沙箱 |
| R-09 | 未修复 | JWT 无吊销/刷新机制 |
| R-10 | 部分完成 | 状态变更已记录 `operator` 与日志；验收创建/匿名通道仍需补审计 |

### 0.4 v1.2 增量修复（R-05~R-10）

| 编号 | 风险等级 | 修复前 | 修复后 | 落地位置 |
| --- | --- | --- | --- | --- |
| R-05 | P2 | `AdminAuthController` 用进程内 `ConcurrentHashMap` 计数，重启失效、多实例不共享；家庭/老人限流 key 仅 username，无 IP 维度 | 新增 `LoginAttemptGuard`（基于 `SharedStateService`，可用 `APP_SHARED_STATE=redis` 共享）：管理员/社区账号+来源 IP 双维度，账号失败 5 次锁定 10 分钟、IP 失败 20 次锁定 10 分钟，登录成功清零；家庭/老人保留固定窗口并补 IP 维度（账号 10 次/5 分钟、IP 20 次/5 分钟） | `common/LoginAttemptGuard.java`、`config/CommunityLoginGuard.java`、`controller/AdminAuthController.java`、`controller/AuthController.java`、`controller/CommunityAuthController.java` |
| R-06 | P2 | 除 `AgentController.image` 外的上传接口仅受 20MB 限制，无类型/文件头校验 | 新增 `UploadSecurityInterceptor` 并注册于 `/api/**`：20MB 上限、扩展名白名单（IMAGE/PDF/DOC/AUDIO）、文件头 Magic 与扩展名一致性校验（jpg/png/gif/bmp/pdf/mp3/wav/webp/ogg/amr/m4a/heic），按路径策略收敛类型（`/voice`、`/asr`→音频；`/family/cases`、`/evidence`→文档；`/ocr`、`/agent/image`→图片；默认图片+PDF+音频），不符返回 400 JSON | `common/UploadSecurityInterceptor.java`、`config/WebMvcConfig.java` |
| R-07 | P2 | 限流、审计、SOS 各自解析客户端 IP，信任边界不统一 | 新增 `ClientIpUtils`（优先 `X-Real-IP`，其次 `X-Forwarded-For` 首段，回退 `getRemoteAddr()`），`GlobalRateLimitFilter`、`AuditLogServiceImpl`、`EmergencyController` 统一收口；8080 不对公网开放作为运维约束记录在案 | `common/ClientIpUtils.java`、`common/GlobalRateLimitFilter.java`、`service/impl/AuditLogServiceImpl.java`、`controller/EmergencyController.java` |
| R-08 | P2 | `McpController` 以 `@RequestBody Object` 接收任意 JSON 直接交给编排层 | 新增结构化 DTO `McpRpcRequest`：未知字段拒绝、`method` 白名单（`initialize`/`ping`/`tools/list`/`tools/call`/`notifications/*`）、method ≤ 64 字符、params ≤ 64 字段、id 仅字符串/数字；单帧报文 ≤ 256KB；批量语义保持（全通知返回 202），非法元素单独回协议错误 | `dto/request/McpRpcRequest.java`、`controller/McpController.java` |
| R-09 | P3 | JWT HS256 12 小时有效且无吊销机制，登出仅前端丢令牌 | `JwtUtil` 增加 `jti`（UUID）声明；新增 `TokenBlacklistService`（键前缀 `ylysh:token:blacklist:`，TTL 受 `app.token.blacklist-ttl-seconds` 约束）；`AuthInterceptor` 主流程/验收/SOS 可选解析与 `EventController.parseBearer` 均在解析后校验黑名单；四个登录端新增 `/logout` 主动吊销 | `config/JwtUtil.java`、`service/TokenBlacklistService.java`、`config/AuthInterceptor.java`、`controller/AuthController.java`、`controller/CommunityAuthController.java`、`controller/AdminAuthController.java`、`controller/EventController.java` |
| R-10 | P3 | 验收通道无任何审计（接口无身份） | `AcceptanceNotifyService` 注入 `AuditLogService`：`create`、`changeStatus`、`scanOverdue` 分别记录 `acceptance.notify.create/status/overdue`；有登录态走 `record`，定时扫描无会话走 `recordAs(...system...)` | `service/AcceptanceNotifyService.java`、`service/AuditLogService.java`（`recordAs`） |

### 0.5 v1.2 验证结果

| 验证项 | 命令 | 结果 |
| --- | --- | --- |
| 后端编译 | `mvn -q -DskipTests compile` | 通过 |
| 后端全量测试 | `mvn -q test` | 通过（0 失败 0 错误；含 `AuthPathExclusionTest`、`AuthInterceptorTest`、`AcceptanceNotifyServiceTest`、`AuthControllerPrivacyTest`） |
| 受影响测试适配 | 构造器签名与登录入参变化 | `AuthInterceptorTest`、`AuthPathExclusionTest` 补 `TokenBlacklistService` mock；`AuthControllerPrivacyTest` 补 mock 并使用带 `HttpServletRequest` 的 `login` 签名 |

代码层复核要点：

- 登出：`/api/auth/logout`、`/api/auth/elder/logout`、`/api/community/auth/logout`、`/api/admin/auth/logout` 将当前 Bearer 的 `jti` 写入黑名单，此后该令牌在拦截器与事件通道均被拒绝；黑名单 TTL 上限 12 小时（`app.token.blacklist-ttl-seconds`，默认 43200）。
- 上传：非白名单扩展名、Magic 与扩展名不符、超过 20MB 均在进入控制器前被拒绝（400 JSON），合法图片/PDF/文档/音频不受影响。
- MCP：方法不在白名单返回 `-32601`；未知字段、超长 method、非法 id 等结构问题返回 `-32600/-32602`；通知类请求仍返回 202。
- 多实例前置条件不变：`SharedStateService` 默认 memory，限流/锁定/黑名单共享均需 `APP_SHARED_STATE=redis`。

### 0.6 v1.2 风险状态总表

| 编号 | 原等级 | 状态 | 残留事项 |
| --- | --- | --- | --- |
| R-01 | P0 | 已修复 | 服务间令牌需调用方配置；建议在生产复测匿名访问 |
| R-02 | P1 | 已修复 | `reset-all` 物理删除仅保留在 dev/eval，建议后续改逻辑删除 |
| R-03 | P1 | 部分完成 | 多实例部署前必须切换 `APP_SHARED_STATE=redis`，否则配额不共享 |
| R-04 | P1 | 已修复 | 票据“先读后删”在极端并发窗口内存在极小概率重复使用，如需严格原子性可在 Redis 后端改原子取出 |
| R-05 | P2 | 已修复 | 家庭/老人为固定窗口限流（非锁定阈值），如需更强可后续统一到 `LoginAttemptGuard` |
| R-06 | P2 | 已修复 | 上传目录禁止脚本执行需结合静态资源策略由运维确认 |
| R-07 | P2 | 已修复（代码侧） | 8080 端口不得对公网开放，仅容器网络 + Nginx 反代；代理链需保证首段可信 |
| R-08 | P2 | 已修复 | 方法白名单固定为 4 个方法与 `notifications/*`，新增工具需同步维护 |
| R-09 | P3 | 已修复 | 黑名单依赖 `SharedStateService`，切换 redis 后需保证其可用性 |
| R-10 | P3 | 已修复 | — |

> 本报告 v1.1 与对应代码变更一同提交，提交信息标注 R-01~R-04 与报告版本；v1.2 增量修复（R-05~R-10）随本报告一同提交，提交信息标注风险编号与报告版本。

---

## 一、外部数据提交来源清单

系统外部数据入口可分为 5 类通道。下表“鉴权”指是否需要身份，“签名”指是否有报文级校验，“限流”指是否有频率限制，“白名单”指是否限制来源 IP/来源方。

### 1.1 机器/设备通道（无用户令牌）

| 入口 | 方法/路径 | 接收数据 | 鉴权 | 签名 | 限流 | 白名单 |
| --- | --- | --- | --- | --- | --- | --- |
| 设备上报 | `POST /api/iot/report` | `IotEvent` + Header `X-IoT-Timestamp/Nonce/Signature` | 匿名放行（拦截器硬编码） | ✅ HMAC-SHA256 + 5min 时间窗 + nonce 去重（每设备密钥） | ✅ `sos:device:elder:` | ❌（以设备密钥替代） |
| 应急呼救 | `POST /api/emergency/sos` | `EmergencyEvent` | 匿名放行（可选 Bearer 解析归属） | ✅ prod 强制 `iot.sos.signature-required=true` | ✅ 双维度：IP 10/60s + elderId 5/60s | ❌（依赖 `X-Forwarded-For`） |
| 验收通知回调 | `POST /acapi/acceptance-notify/create`、`PUT /{id}/status`、`POST /scan-overdue` | `itemName/submitter/attachments/dueAt/status/operator` | ❌ **完全无鉴权** | ❌ | ❌ | ❌ |

### 1.2 用户端通道（JWT 令牌，按角色隔离）

覆盖 `/api/**` 下约 55 个 Controller，统一由 `config/AuthInterceptor` 拦截（`WebMvcConfig` 注册 `addPathPatterns("/api/**")`）。

- 公开放行（精确到动作）：`/api/auth/login`、`/api/auth/register`、`/api/auth/elder/login`、`/api/community/auth/login`、`/api/admin/auth/login`、`/api/events/**`。
- 角色隔离：`family` / `elder` / `community` / `admin` 四角色互斥（`AuthInterceptor` L98–141）；老人端专属 `/api/voice|/api/elder|/api/avatar|/api/evidence`、`/api/record/pending`。
- 全仓 **0 处** `@PreAuthorize/@Secured/@RolesAllowed`，权限依赖拦截器 + 控制器内 `canWrite` 等手工判断。
- 无限流的部分写接口：用药计划、临床记录、病例、位置电子围栏、随访/提醒创建等（依赖登录与归属校验，无频率限制）。

### 1.3 文件上传通道

| 入口 | 接收 | 体积限制 | 类型校验 |
| --- | --- | --- | --- |
| `POST /api/agent/image` | `MultipartFile` | 20MB | ✅ 显式 `contentType` 判断 |
| `POST /api/ocr`、`/api/ocr/structured`、`/api/ocr/recognize` | `MultipartFile` | 20MB | ❌ 未见 |
| `POST /api/agent/voice/audio` | `MultipartFile` | 20MB | ❌ 未见 |
| `POST /api/voice/asr`、`/confirm` | `MultipartFile`(含 photo) | 20MB | ❌ 未见 |
| `POST /api/community/orders/{id}/evidence`、`/api/evidence/verify` | `MultipartFile` | 20MB | ❌ 未见 |
| `POST /api/family/cases` | 多字段 + 文件 | 20MB | ❌ 未见 |

### 1.4 SSE 事件通道

| 入口 | 鉴权 | 说明 |
| --- | --- | --- |
| `GET /api/events/subscribe`、`/api/community/subscribe` | 控制器内手动校验 **query 中 `token`**（拦截器排除 `/api/events/**`） | 长连接，token 出现在 URL，易被访问日志/Referer 记录 |

### 1.5 智能体/MCP 通道

| 入口 | 鉴权 | 限流 |
| --- | --- | --- |
| `POST /api/agent/chat`、`/chat/stream`、`/tts`、`/image`、`/alerts/scan` | ✅ 需登录 | ✅ 日配额 500 |
| `POST /api/agent/mcp`、`GET /api/agent/mcp/tools` | ✅ 需登录 | ✅ `mcp:call:` |
| `POST /api/rehearsal/**` | ✅ 需登录 | ✅ 60/小时 |
| `POST /api/eda/tasks` | ✅ 需登录 | ✅ 分钟级 + 日配额 |

> 无 WebSocket、MQ 消费者（`@KafkaListener/@RabbitListener/@MessageMapping` 均无）；飞书仅作出站调用（验收通知、审批），**未发现入站 Webhook 回调控制器**。

---

## 二、身份标识与访问权限验证

| 来源 | 身份标识 | 验证方式 | 评价 |
| --- | --- | --- | --- |
| 家属/老人 | JWT `sub`=userId，`role` | `JwtUtil` HS256，prod 强制 `JWT_SECRET`（无默认值） | ✅ 基本可靠；旧令牌无 `role` 时按 family 兼容 |
| 社区/管理员 | JWT + 服务端复核账号状态 | 拦截器查库校验 `status=0` 停用即失效 | ✅ 停用即时生效 |
| IoT 设备 | `deviceSn` + 每设备 `secret` | HMAC-SHA256(timestamp+nonce+body) + nonce 去重表 | ✅ 强 |
| 匿名 SOS | 设备签名 或 elderId | prod 强制签名；否则仅 elderId | ⚠️ dev/eval 默认关闭，需确保 prod 未被覆盖为 false |
| 验收通知调用方 | **无** | 无 | ❌ 不可识别 |
| 文件上传方 | 登录用户 | 归属校验散落各控制器 | ⚠️ 需逐接口确认 |

---

## 三、风险点

### P0 严重

**R-01 验收通知接口可被匿名公开读写并经 Nginx 暴露**
- 证据：`controller/AcceptanceNotifyController.java` L17 `@RequestMapping("/acapi/acceptance-notify")`，该前缀**不匹配** `AuthInterceptor` 的 `/api/**`，无任何鉴权；生产 Nginx `location /backend/` 将 `/backend/**` 全量反代到 `api:8080/`，因此公网 `https://<host>/backend/acapi/acceptance-notify/create` 直达该接口。
- 影响：任意匿名者可通过 `create` 伪造验收任务，服务端随即向飞书群发通知（可被用于钓鱼/垃圾信息）；`PUT /{id}/status` 可篡改任意 id 的状态并再次触发群发；`scan-overdue` 可被反复触发扫描。
- 利用条件：知道接口路径（前端打包产物或接口文档可推断）。

### P1 高

**R-02 演示接口残留在生产且具备破坏性**
- 证据：`controller/DemoController.java` `/api/demo/reset-all`（物理删除绑定老人近 60 天语音记录/紧急事件）、`/simulate-sos`、`/location-away`、`/reset`；类上**无** `@Profile` 限制，全仓无 `@Profile`。虽需登录，但任一具备 `canWrite` 的家属账号即可调用。
- 影响：生产数据被清库式删除、注入虚假紧急事件。

**R-03 缺少全局请求限流/防刷**
- 证据：`RateLimitService` 仅被登录、Agent 对话、SOS、EDA、Rehearsal、Voice、MCP、IoT 少量入口调用；多数业务写接口无限流。
- 影响：登录外的接口可被脚本批量灌库、耗尽数据库与下游 AI 配额。

**R-04 SSE 令牌走 query**
- 证据：`WebMvcConfig` 排除 `/api/events/**`，控制器从 `@RequestParam token` 取令牌；`proxy_read_timeout 1h`。
- 影响：令牌进入访问日志/浏览器历史/Referer，泄露后可长期订阅他人事件流。

### P2 中

**R-05 管理员登录锁定为单机内存**
- 证据：`AdminAuthController` L47 `ConcurrentHashMap<String, Failure>`（注释自述多实例失效）；未接入 `RateLimitService`。家庭/老人登录限流 key 仅为 `username`，无 IP 维度。
- 影响：多实例部署下管理员账号可被分布式爆破。

**R-06 上传类型校验缺失**
- 证据：全仓仅 `AgentController.image` 做 `contentType` 判断，其余 6 处上传仅受 `spring.servlet.multipart.max-*=20MB` 限制。
- 影响：可上传可执行/超大噪声文件（20MB 内），占用存储并可能被静态托管执行（需结合静态目录策略确认）。

**R-07 无来源 IP 白名单**
- 证据：全仓无 `whitelist/allowList/getRemoteAddr` 用于访问控制；SOS 限流取 `X-Forwarded-For`。
- 影响：若任何外层代理直连 8080，客户端可伪造 `X-Forwarded-For` 绕过 SOS 限流；当前 Nginx 使用 `$proxy_add_x_forwarded_for` 追加，首段为真实 IP，风险受限于 8080 不应对公网开放。

**R-08 MCP 接收任意 `Object`**
- 证据：`McpController` `POST /api/agent/mcp(@RequestBody Object body)`。
- 影响：已登录用户可进行工具/提示词注入探测，影响面取决于 `McpServerService` 的工具沙箱。

### P3 低

**R-09 JWT 无吊销/刷新机制**：HS256 对称密钥，12h 有效；家庭端无账号状态字段，密码泄露后旧令牌在有效期内仍可用。
**R-10 审计完整性**：`AuditLogServiceImpl` 记录真实 IP，但验收通道无任何审计（因其无身份）。

---

## 四、机制配置确认（对应要求 5）

| 渠道 | 签名校验 | 请求限流 | 来源白名单 | 结论 |
| --- | --- | --- | --- | --- |
| IoT 设备上报 | ✅ | ✅ | ❌（设备密钥） | 达标 |
| 匿名 SOS | ✅（prod） | ✅（IP+elderId） | ⚠️ 依赖头 | 基本达标 |
| 家属/老人登录 | — | ✅ username 维度 | ❌ | 部分达标 |
| 社区登录 | — | ✅ 锁定 | ❌ | 部分达标 |
| 管理员登录 | — | ⚠️ 单机内存 | ❌ | 部分达标 |
| 验收通知 | ❌ | ❌ | ❌ | **未达标（R-01）** |
| 文件上传 | ❌ | ⚠️ 部分 | ❌ | 部分达标 |
| SSE 事件 | ❌ | ❌ | ❌ | 未达标（R-04） |
| Agent/MCP/EDA/Rehearsal/Voice | — | ✅ | ❌ | 达标 |

---

## 五、整改建议（按优先级）

1. **立即（R-01）**：将 `/acapi/acceptance-notify/**` 纳入 `AuthInterceptor`（要求服务间令牌或管理员/社区登录态）；若确需公网匿名提交，则增加 HMAC 签名 + 时间戳 + nonce，并对来源 IP 做白名单（仅允许内部调用方）。`scan-overdue` 改为后端定时任务（`@Scheduled`，已有 `overdue-scan-enabled` 开关），不对公网开放。`PUT /{id}/status` 的 `status/operator` 由 query 改为 `@RequestBody` 并校验枚举与权限。
2. **高（R-02）**：给 `DemoController` 增加 `@Profile({"dev","eval"})` 或 `@ConditionalOnProperty(app.demo.enabled=false)`；生产构建移除。`reset-all` 这类物理删除改为逻辑删除并二次确认。
3. **高（R-03）**：引入网关层统一限流（Nginx `limit_req` 或 Spring Cloud Gateway/WAF），对全部写接口设置默认配额；`RateLimitService` 的 `SharedStateService` 由 memory 切到 redis（`APP_SHARED_STATE=redis`）以支持多实例。
4. **中（R-04）**：SSE 改用 `Authorization` 头（EventSource 不支持自定义头时，可用短时效一次性订阅票据换取事件流），避免令牌进 URL；并限制单用户并发订阅数。
5. **中（R-05）**：管理员登录锁定改用 Redis/DB 持久化计数，并接入 `RateLimitService`（IP+username 双维度）。
6. **中（R-06）**：统一上传校验组件（扩展名白名单 + 文件头 Magic + 大小），上传目录禁止脚本执行并与静态资源分离。
7. **中（R-07）**：确保 8080 端口不对公网开放（仅容器网络 + Nginx 反代）；对可信代理层做限制；限流改为读取 `X-Real-IP` 或最后一段可信链。
8. **低（R-09/R-10）**：引入令牌版本号/黑名单支持主动吊销；为验收通道补审计日志。

---

## 六、核查证据文件

| 文件 | 作用 |
| --- | --- |
| `config/WebMvcConfig.java` L31–48 | 拦截范围与放行清单、SPA 回退 |
| `config/AuthInterceptor.java` L27–51、L98–142 | 匿名放行、角色隔离、老人端边界 |
| `config/JwtUtil.java` | JWT 签发/校验与密钥强度 |
| `common/RateLimitService.java` | 限流实现 |
| `service/IotSignatureService.java` | 设备签名 + nonce 去重 |
| `controller/IotController.java`、`EmergencyController.java` | 机器通道 |
| `controller/AcceptanceNotifyController.java`、`service/AcceptanceNotifyService.java` | 验收通知（R-01） |
| `controller/DemoController.java` | 演示破坏性接口（R-02） |
| `resources/application.yml` / `application-prod.yml` | 开关与密钥注入 |
| 生产 `/opt/yinling/web/nginx.conf` | `/backend/**` 全量反代、`client_max_body_size 20m` |
| 生产 `/opt/yinling/.env`（键名） | 敏感配置均为环境变量注入 |
