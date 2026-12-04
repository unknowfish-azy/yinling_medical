# 合规与安全对照说明

> 用途：对照《个人信息保护法》《数据安全法》与网络安全等级保护 2.0 的相关要求，说明本系统已经落地的技术措施、对应代码位置，以及仍需在正式上线前补齐的事项。
> 说明：本文是工程自查材料，不替代律师意见或第三方等保测评结论。

---

## 一、数据分类

| 数据 | 敏感级别 | 存放位置 |
| --- | --- | --- |
| 老人姓名、年龄、手机号、住址 | 个人信息 | `elder` |
| 服药录音、服药现场照片 | 敏感个人信息（健康） | 服务器文件目录 + `voice_report` 关联 |
| 语音转写文本、情绪/不适表达 | 敏感个人信息（健康） | `voice_report` |
| 实时位置、轨迹、电子围栏 | 敏感个人信息（行踪） | `elder_location_point`、`elder_geofence` |
| 家属账号、社区人员账号 | 个人信息 | `family_user`、`community_user` |
| 操作审计 | 安全日志 | `audit_log` |

---

## 二、身份鉴别与访问控制

| 要求 | 已落地措施 | 代码位置 |
| --- | --- | --- |
| 身份鉴别 | 三端独立登录，签发 HS256 JWT，含 `sub`、`role`、过期时间 | `config/JwtUtil.java`、`controller/AuthController.java`、`controller/CommunityAuthController.java` |
| 口令强度 | 口令以 BCrypt 散列存储，不落明文 | `AuthController`、`CommunityAuthController`、`DemoDataInitializer` |
| 访问控制（端隔离） | 拦截 `/api/**`，按 `role` 拒绝跨端访问：家属端、老人端、社区端互相隔离 | `config/AuthInterceptor.java`、`config/WebMvcConfig.java` |
| 访问控制（行级隔离） | 家属只能访问已绑定老人；社区人员只能访问本社区老人、设备与工单 | `service/FamilyElderService.java`、`controller/CommunityController.communityElderIds()` |
| 越权留痕 | 越权操作写审计并在前端返回明确提示 | `CommunityController.auditDenied()` 等 |
| 会话失效 | 令牌过期后统一返回 401，避免长期有效凭据 | `AuthInterceptor.preHandle()` |
| 生产密钥 | 生产环境禁用默认密钥，缺失或长度不足直接启动失败 | `JwtUtil.validateSecret()`、`application-prod.yml` |

---

## 三、安全审计

| 要求 | 已落地措施 | 代码位置 |
| --- | --- | --- |
| 记录敏感操作 | 照片查看、轨迹查看、工单建单/接单/完成/转派、模型训练/评测等写入 `audit_log` | `service/impl/AuditLogServiceImpl.java` |
| 审计要素 | 操作人 ID、账号、角色、动作、对象类型/ID、关联老人、详情、IP、时间 | `entity/AuditLog.java` |
| 审计查询 | 家属端/社区端按权限查询审计记录 | `controller/AuditController.java` |
| 日志追踪 | 每个请求生成 traceId，写入响应头 `X-Trace-Id` 与全部日志 | `config/TraceIdFilter.java`、`resources/logback-spring.xml` |
| 审计不可篡改 | 应用层只提供新增与查询，不提供修改/删除接口 | `AuditController`（仅 `GET /api/audit/list`） |

---

## 四、数据最小化与去标识

| 要求 | 已落地措施 | 代码位置 |
| --- | --- | --- |
| 最小必要 | 家属端列表默认只返回必要字段；社区端按社区范围裁剪 | `RecordController`、`CommunityController` |
| 手机号脱敏 | 短信日志与模拟通道只打印 `138****0001` 形式 | `service/sms/SmsService.java`、`service/sms/HuaweiSmsSender.java` |
| 文件类型限制 | 服药照片只允许常见图片后缀；上传体积上限 20MB | `VoiceRecordController` 照片保存逻辑、`application.yml` multipart 配置 |
| 存储周期 | 录音、照片、TTS 音频默认保留 30 天，每日 03:10 自动清理 | `service/StorageCleanupService.java` |
| 演示数据隔离 | 演示账号与种子数据仅在 `dev` profile 初始化，生产不会自动创建弱口令账号 | `config/DemoDataInitializer.java`（`@Profile("dev")`） |

---

## 五、数据完整性与传输安全

| 要求 | 已落地措施 | 代码位置 |
| --- | --- | --- |
| IoT 上报完整性 | HMAC-SHA256 签名 + 时间窗校验 + nonce 去重，防止伪造与重放 | `service/IotSignatureService.java`、`controller/IotController.java` |
| 防重放 | nonce 落库唯一约束，重复上报直接拒绝 | `iot_report_nonce` 表、`IotSignatureService.registerNonce()` |
| 传输加密 | 生产建议由 Nginx/负载均衡终止 HTTPS，并保留 `X-Forwarded-Proto` | `nginx.conf`、`server.forward-headers-strategy` |
| 数据库凭据 | 开发库允许无密码；生产必须通过环境变量注入，缺失即启动失败 | `application-dev.yml`、`application-prod.yml` |

---

## 六、个人信息权利与告知

| 要求 | 当前情况 | 待补事项 |
| --- | --- | --- |
| 告知同意 | 项目为比赛演示，注册页未提供独立隐私政策勾选 | 上线前补充隐私政策文本、单独同意勾选与版本留痕 |
| 查阅/更正 | 家属端可查看老人档案与用药记录，社区端可查看健康档案 | 增加"申请更正"入口与处理时限 |
| 删除/注销 | 未提供自助注销 | 上线前提供账号注销与数据删除申请流程，删除动作写审计 |
| 撤回同意 | 通知偏好可关闭通道、设置免打扰 | 增加"撤回健康数据处理同意"的完整流程 |
| 敏感信息单独同意 | 录音/照片属于敏感个人信息，目前无单独同意记录 | 上线前增加录音、照片、位置的单独授权开关与留痕 |

---

## 七、等保 2.0 三级相关对照（自查）

| 控制项 | 状态 | 说明 |
| --- | --- | --- |
| 身份鉴别 | 部分满足 | 已有口令 + 令牌；未接入短信验证码/多因素认证 |
| 访问控制 | 满足 | 三端角色隔离 + 行级数据隔离 |
| 安全审计 | 满足 | 敏感操作全量留痕，含操作人、对象、IP、时间 |
| 入侵防范 | 部分满足 | 参数校验、文件类型白名单；未部署 WAF |
| 恶意代码防范 | 不适用/待补 | 依赖容器与宿主机防护 |
| 数据完整性 | 部分满足 | IoT 签名校验；业务数据未做字段级签名 |
| 数据保密性 | 部分满足 | 传输层建议 HTTPS；数据库字段未加密 |
| 数据备份恢复 | 待补 | 依赖云数据库备份策略，仓库内未提供备份脚本 |
| 个人信息保护 | 部分满足 | 已做最小化与脱敏，告知同意流程待补 |
| 剩余信息保护 | 部分满足 | 录音/照片 30 天清理；数据库删除未做物理擦除 |

---

## 八、正式上线前必须补齐

1. **HTTPS**：域名 + 证书，Nginx 开启 TLS 1.2+，HTTP 强制跳转。
2. **数据库加固**：独立业务账号、强密码、仅内网访问、开启审计与自动备份。
3. **隐私政策与单独同意**：录音、照片、位置、健康数据分别授权并可撤回。
4. **账号生命周期**：注销、数据删除、离职人员账号停用。
5. **等保测评**：委托有资质机构做正式测评，本文仅作自查。
6. **渗透测试**：至少覆盖越权、文件上传、SSRF、重放、JWT 伪造。
7. **应急响应**：数据泄露预案、联系人、72 小时上报流程（按监管要求）。

---

## 九、可复核的演示路径

1. 用家属令牌访问 `/api/community/orders` → 返回 403，证明端隔离；
2. 用社区令牌访问 `/api/record/list` → 返回 403，证明反向隔离；
3. 社区 A 账号尝试处理社区 B 的工单 → 返回"无权处理该工单"，并写入 `community.order.accept.denied` 审计；
4. 家属查看服药照片 → `audit_log` 新增 `record.photo.view` 记录；
5. 重复提交同一 IoT 上报 nonce → 第二次被拒绝，证明防重放生效。
