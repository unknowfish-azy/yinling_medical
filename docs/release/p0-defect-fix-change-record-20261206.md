# 全端 P0 缺陷修复 · 代码变更记录

- 执行日期：2026-12-06
- 执行范围：P0-1 ～ P0-6（仅 P0，不含 P1–P3）
- 验证方式：后端 `mvn -o compile`、`mvn -o test`；前端 `vite build`、`vitest run`；浏览器实测登录页与社区消息抽屉
- 说明：P0-1 的域名解析、证书签发、外层网关切换无法在代码仓库内完成，本次交付为可执行的 HTTPS 模板、端口映射与 HTTP 下的功能降级提示

---

## P0-1 全站传输层：HTTPS 与安全头

| 文件 | 位置 | 变更 |
|---|---|---|
| [.deploy/server/web/nginx-https.conf.example](file:///E:/ICT/Medical/.deploy/server/web/nginx-https.conf.example) | 新增文件 | 80 端口 301 跳转 HTTPS、ACME 校验放行、TLS 1.2/1.3、HSTS、`X-Content-Type-Options`/`X-Frame-Options`/`Referrer-Policy`、`X-Forwarded-Proto https` 透传、SSE 长连接配置 |
| [docker-compose.yml](file:///E:/ICT/Medical/.deploy/server/docker-compose.yml#L88-L97) | web 服务 | 增加 `443:443` 端口映射与 `./web/certs` 证书目录挂载（未启用 HTTPS 时无监听，不影响现有部署） |
| [nginx.conf](file:///E:/ICT/Medical/nginx.conf#L1-L12) | HTTP server | 增加基础安全响应头，HSTS 由 HTTPS 网关负责 |
| [ElderlyConfirm.vue](file:///E:/ICT/Medical/ylysh-web/src/views/ElderlyConfirm.vue#L337) | `insecureContext` 计算属性 | 检测非安全上下文 |
| [ElderlyConfirm.vue](file:///E:/ICT/Medical/ylysh-web/src/views/ElderlyConfirm.vue#L2011-L2017) | talk-zone 模板 | HTTP 访问时显示「浏览器禁用麦克风，请用 HTTPS 或直接确认」的老人端大字提示 |

生效步骤见文档内注释：`cp nginx-https.conf.example /opt/yinling/web/nginx.conf` → `nginx -t` → `nginx -s reload`。

## P0-2 老人端 SOS 弹窗被底部操作区遮挡

| 文件 | 位置 | 变更 |
|---|---|---|
| [ElderlyConfirm.vue](file:///E:/ICT/Medical/ylysh-web/src/views/ElderlyConfirm.vue#L1531-L1551) | `sendSos()` | 弹窗期间给 `body` 加 `sos-confirm-open`，`finally` 中移除；同时关闭点击遮罩误关 |
| [ElderlyConfirm.vue](file:///E:/ICT/Medical/ylysh-web/src/views/ElderlyConfirm.vue#L4163-L4172) | 全局样式 | 弹窗期间 `.el-overlay-message-box` 提到 `z-index: 6000`，并隐藏 `.talk-zone`/`.sos-zone`，保证正文与「取消」始终可点 |

## P0-3 SLA 重派死循环刷屏与消息抽屉

| 文件 | 位置 | 变更 |
|---|---|---|
| [CommunityWorkOrderServiceImpl.java](file:///E:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/CommunityWorkOrderServiceImpl.java#L51-L62) | 常量 | 新增升级层级 `normal/street/emergency` |
| [CommunityWorkOrderServiceImpl.java](file:///E:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/CommunityWorkOrderServiceImpl.java#L648-L692) | `redispatchOverdue()` | 已到 `emergency` 的工单不再自动重派（原实现每 30 分钟无限重派并广播）；重派时同步写入 `escalateLevel`/`escalateReason`/`escalateTime`，顺带修复 P0-5 的「已重派仍显示常规处理」 |
| [CommunityNotificationServiceImpl.java](file:///E:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/CommunityNotificationServiceImpl.java#L72-L90) | 新增 `skipDuplicatedUnread()` | 同一工单 + 同一类型已有未读消息时不再重复投递，从源头阻断刷屏 |
| [V40__community_notify_dedupe.sql](file:///E:/ICT/Medical/src/main/resources/db/migration/V40__community_notify_dedupe.sql) | 新增迁移 | 清理历史重复未读消息（同一接收人 + 工单 + 类型仅保留最新一条），并新增 `idx_notify_order_type_read` 索引 |
| [CommunityWorkbench.vue](file:///E:/ICT/Medical/ylysh-web/src/views/CommunityWorkbench.vue#L148-L155) | 消息中心状态 | 新增每页 20 条、上限 100 条的按需加载 |
| [CommunityWorkbench.vue](file:///E:/ICT/Medical/ylysh-web/src/views/CommunityWorkbench.vue#L895-L910) | `openNotifications()` / `loadMoreNotifications()` | 每次打开重置到第一页；新增「加载更多」 |
| [CommunityWorkbench.vue](file:///E:/ICT/Medical/ylysh-web/src/views/CommunityWorkbench.vue#L3621-L3645) | 消息抽屉模板 | 宽度改 `min(420px, 92vw)`，增加分页加载入口 |

## P0-4 社区端抽屉/弹窗裁切、溢出与穿透

| 文件 | 位置 | 变更 |
|---|---|---|
| [CommunityWorkbench.vue](file:///E:/ICT/Medical/ylysh-web/src/views/CommunityWorkbench.vue#L3492-L3498) | 现场跟进抽屉 | `size="min(480px, 92vw)"` |
| [CommunityWorkbench.vue](file:///E:/ICT/Medical/ylysh-web/src/views/CommunityWorkbench.vue#L4571-L4596) | 样式 | 抽屉/弹窗最大宽度 92vw、背景改纯白不透明（原为 84% 透明，导致头部透出底层搜索/建单按钮）；弹窗正文 `max-height: 68vh; overflow-y: auto`，时间线不再溢出白色卡片 |
| [CommunityElderProfile.vue](file:///E:/ICT/Medical/ylysh-web/src/components/CommunityElderProfile.vue#L210-L218) | 360° 档案抽屉 | `size="min(760px, 94vw)"`，窄视口不再裁掉右侧图表与预测列 |
| [CommunityElderProfile.vue](file:///E:/ICT/Medical/ylysh-web/src/components/CommunityElderProfile.vue#L487-L497) | 样式 | 抽屉背景纯白；内容 `overflow-x: hidden` |
| [global.css](file:///E:/ICT/Medical/ylysh-web/src/styles/global.css#L684-L691) | `.el-message` | 全局提示下移到 `top: 76px`，不再压住顶部搜索与建单按钮 |

## P0-5 工单统计口径、按钮显隐与升级状态

| 文件 | 位置 | 变更 |
|---|---|---|
| [CommunityWorkOrderServiceImpl.java](file:///E:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/CommunityWorkOrderServiceImpl.java#L1045-L1056) | 新增 `isOverdue()` | 统一判定：未完成且（状态=已超时 或 已过 SLA 时限），统计/列表/筛选共用 |
| [CommunityWorkOrderServiceImpl.java](file:///E:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/CommunityWorkOrderServiceImpl.java#L504-L514) | `dashboard()` | 待接单/处理中/已完成/已超时改为互斥计数，分项之和恒等于全部 |
| [CommunityWorkOrderServiceImpl.java](file:///E:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/CommunityWorkOrderServiceImpl.java#L119-L129) | `list()` 状态筛选 | 待接单/处理中排除已超时；已超时包含「状态=3」或「已过 SLA」，与统计完全一致 |
| [CommunityWorkOrderServiceImpl.java](file:///E:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/CommunityWorkOrderServiceImpl.java#L169-L179) | `pageOrders()` 状态筛选 | 同上，分页列表与看板同口径 |
| [CommunityWorkOrderServiceImpl.java](file:///E:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/CommunityWorkOrderServiceImpl.java#L730-L734) | `toVo()` | 行内 `overdue` 改用 `isOverdue()`，消除「统计 3 条、列表 5 条标红」 |
| [CommunityWorkOrderServiceImpl.java](file:///E:/ICT/Medical/src/main/java/com/example/ylysh/service/impl/CommunityWorkOrderServiceImpl.java#L786-L789) | `toVo()` | `canAccept` 增加「未接单」条件，已接过的超时单不再显示「接单」 |

## P0-6 登录/注册协议前置勾选

| 文件 | 位置 | 变更 |
|---|---|---|
| [LoginView.vue](file:///E:/ICT/Medical/ylysh-web/src/views/LoginView.vue#L29-L38) | 状态与 `ensureAgreed()` | 默认未勾选；未勾选时提示并阻断提交 |
| [LoginView.vue](file:///E:/ICT/Medical/ylysh-web/src/views/LoginView.vue#L162-L185) | `submitLogin()` / `submitRegister()` | 提交前校验协议 |
| [LoginView.vue](file:///E:/ICT/Medical/ylysh-web/src/views/LoginView.vue#L250-L263) | 登录表单 | 提交按钮上方新增协议勾选，含《用户协议》《隐私政策》链接 |
| [LoginView.vue](file:///E:/ICT/Medical/ylysh-web/src/views/LoginView.vue#L301-L314) | 注册表单 | 同上 |
| [LoginView.vue](file:///E:/ICT/Medical/ylysh-web/src/views/LoginView.vue#L335-L351) | 用户协议弹窗 | 摘要 + 「我已阅读并同意」一键勾选 |
| [LoginView.vue](file:///E:/ICT/Medical/ylysh-web/src/views/LoginView.vue#L403-L417) | 样式 | 未勾选提交时红框高亮 |

---

## 验证结果

| 验证项 | 命令 / 方式 | 结果 |
|---|---|---|
| 后端编译 | `mvn -o -q -DskipTests compile` | BUILD SUCCESS |
| 后端社区相关单测 | `mvn -o -Dtest=CommunityControllerTest,AdminControllerCockpitTest,EmergencyControllerTest test` | 32 例全通过 |
| 前端构建 | `npx vite build` | 构建成功 |
| 前端单测 | `npx vitest run` | 30 个测试文件、216 例全通过 |
| P0-6 浏览器实测 | `/login` 未勾选点登录 | 出现协议提示且停留原页；勾选后可正常发起登录（PASS） |
| P0-3/P0-4 浏览器实测 | 社区工作台首次点铃铛 | 抽屉一次展开 420px、背景 `rgb(255,255,255)` 不透明（PASS） |

## 需现场完成的事项

1. 域名解析 + 证书签发后，按 `nginx-https.conf.example` 替换生产 `web/nginx.conf`，验证 301 跳转与 HSTS；
2. 部署新版本后由 Flyway 执行 V40：先备份 `community_notification`，再确认重复未读消息被清理、`idx_notify_order_type_read` 已建立；
3. P0-2 的 SOS 层级建议在真机（iOS Safari / Android Chrome）上复测一次，确认底部安全区与弹窗不重叠；
4. P0-1 完成后，在 HTTPS 域名下验证老人端麦克风录音可正常授权。

## 已知边界

- P0-1 属于运维交付：仓库内只能提供模板与端口映射，无法代替域名备案、证书申请与网关切换。
- V40 会删除历史重复的未读站内消息（保留每个「用户 + 工单 + 类型」的最新一条），已读消息不受影响；该迁移不可逆，需在备份后执行。