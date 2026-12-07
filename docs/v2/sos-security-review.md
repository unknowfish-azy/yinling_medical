# Phase 0 · SOS 免登录接口安全专项审计

> 对象：`POST /api/emergency/sos`。
> 结论先行：**免登录是既定产品需求（设备端/老人端无账号可呼救），不能简单取消**；但当前实现缺少设备身份、签名、限流与来源审计，属发布前必须专项处理的安全边界。
> 本报告只读，未验证线上是否已被利用，不做「已发生攻击」的断言。

## 1. 调用链与放行点

| 环节 | 事实 | 证据 |
| --- | --- | --- |
| 拦截器放行 | `POST /api/emergency/sos` 直接 `return true`，不解析 token | `AuthInterceptor.java:27,42-45` |
| 控制器 | `sos(@RequestBody EmergencyEvent event)`，无 `@RequestParam` 身份 | `EmergencyController.java:57-58` |
| 幂等 | `clientEventId` 归一化（trim、最长 64）后查重复用 | `:60-66,131-152` |
| 时间窗 | 仅接受最近 24h 内、且不超过当前 1 分钟的 `createTime` | `:74-78` |
| 档案校验 | `elderId` 为空 → 只落库不广播；档案不存在 → 拒绝 | `:83-94` |
| 归属广播 | `elderId` 非空 → 覆盖姓名字段后广播给绑定家属 | `:95-100,285-300` |
| 触达 | 通知第一联系人 + 自动创建社区工单 | `:102-113` |
| 实体字段 | `emergency_event` 无设备 SN / 签名 / IP / 来源字段 | `EmergencyEvent.java`（无 device 列） |
| 幂等约束 | `uk_emergency_client_event` 唯一键 | `V31__emergency_client_event.sql` |

## 2. 现有防护（值得保留）

- 幂等键 + 唯一约束，能挡住同一 `clientEventId` 的重复补发。
- `elderId` 必须命中真实档案，否则拒绝，避免「无人认领工单」。
- 无 `elderId` 的呼救不广播，只落库留痕，避免向全体家属推送任意文案。
- 离线补发时间被限制在 24h 窗口，降低脏时间影响升级判断。

## 3. 缺口与风险（按严重度）

| # | 缺口 | 证据 | 可能后果 |
| --- | --- | --- | --- |
| S1 | **无设备身份**：任何匿名调用只要知道某个 `elderId` 即可触发呼救 | `EmergencyController.java:57-95` | 伪造呼救、触发家属通知与社区工单 |
| S2 | **无限流**：控制器未调用 `RateLimitService`（对比登录接口 `AuthController.java:57`） | `EmergencyController.java:57-115` | 告警轰炸、工单洪水、通知费用放大 |
| S3 | **无签名/防篡改**：`elderlyName` 虽被档案覆盖，但 `eventType` 直接参与通知文案拼接 | `:108-112` | `eventType` 注入可影响工单描述文本 |
| S4 | **无来源审计**：实体不落设备 SN/IP/UA/渠道 | `EmergencyEvent.java` | 事后无法追溯是哪个设备/入口触发 |
| S5 | **归属不校验令牌**：若调用方携带家属/老人 token，后端也不校验 `elderId` 是否属于该 token 主体 | `EmergencyController.java:57-95` | 越权代他人呼救（即便档案存在） |
| S6 | **事件归属可伪造**：`elderId` 完全来自请求体 | `:58,88,91` | 与 S1 同源 |

## 4. 处置建议（不改变「免登录可用」前提）

1. **设备身份**：为设备端签发设备令牌（或 `deviceSn + HMAC(时间窗, 密钥)` 签名），`EmergencyEvent` 增加 `deviceSn`、`source`、`signatureVerified` 字段；无设备身份的匿名呼救降级为「只落库 + 人工核实」，不自动建工单。
2. **限流**：复用 `RateLimitService`，按 `elderId`、IP、设备 SN 多维度限流；超限返回明确错误并记录。
3. **签名与防重放**：设备请求带 `nonce + timestamp + signature`，服务端校验时间窗与 nonce 一次性。
4. **来源审计**：落库 `source`（device/app/web）、`ip`、`userAgent`、`channel`，并纳入 `/api/audit` 可查。
5. **文案白名单**：`eventType` 只做枚举映射，不直接拼入通知/工单文案。
6. **归属校验**：若请求带 token，校验 `elderId` 必须属于该 token 主体（`familyElderService.eldersOf` / 老人 token 主体）。
7. **告警**：同一 `elderId` 短时间多次呼救、同一设备跨 `elderId` 呼救，触发风控告警。

## 5. 待补证（不得臆断）

- 线上是否已出现伪造 `elderId` 的呼救记录（查 `emergency_event` 来源分布与设备字段）。
- 网关/WAF 是否已在更外层做了限流或设备鉴权。
- 现有设备端（`IotController`、`DemoController`）实际如何调用 SOS，是否已带可复用凭据。
- 社区工单自动创建的幂等策略，是否会被伪造呼救打出重复工单。

## 6. 对 Phase 1 的硬性要求

- SOS 专项方案必须先于「统一主体适配层」落地评审；在设备身份与限流补齐前，不得把 SOS 纳入新角色/新端的默认权限。
- 任何改造不得直接删除免登录分支，只能在其上加校验层。
